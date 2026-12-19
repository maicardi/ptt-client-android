package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.PttLog
import com.github.devapro.pttdroid.audio.VoicePlayerContract
import com.github.devapro.pttdroid.audio.AudioConfig
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.history.HistoryStore
import com.github.devapro.pttdroid.history.VoiceRecord
import com.github.devapro.pttdroid.history.Wav
import com.github.devapro.pttdroid.network.ChannelAccessException
import com.github.devapro.pttdroid.network.ChannelAccessIssue
import com.github.devapro.pttdroid.network.ChannelDirectoryClient
import com.github.devapro.pttdroid.network.ConnectionEvent
import com.github.devapro.pttdroid.network.KtorPttConnection
import com.github.devapro.pttdroid.network.PttEndpoint
import com.github.devapro.pttdroid.network.TenantChannel
import com.github.devapro.pttdroid.network.ChannelCatalog
import com.github.devapro.pttdroid.network.TenantAccess
import com.github.devapro.pttdroid.network.protocol.Floor
import com.github.devapro.pttdroid.network.protocol.Ping
import com.github.devapro.pttdroid.network.protocol.Welcome
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class MultiRxState(
    val enabled: Boolean = false,
    val connected: Set<Int> = emptySet(),
    val issues: Map<Int, ChannelAccessIssue> = emptyMap(),
    val current: RxSpeaker? = null,
    val waiting: Int = 0,
    val busy: Boolean = false,
    val listeners: Map<Int, List<String>> = emptyMap(),
    val tenantConnected: Set<TenantChannel> = emptySet(),
    val tenantIssues: Map<TenantChannel, ChannelAccessIssue> = emptyMap(),
    val tenantListeners: Map<TenantChannel, List<String>> = emptyMap(),
)

/** Extra receive-only sockets, independent of the primary TX session. No extra microphone. */
class MultiRxCoordinator(
    private val directory: ChannelDirectoryClient,
    private val player: VoicePlayerContract,
    private val history: HistoryStore,
    private val clock: UtcClock,
    private val scope: CoroutineScope,
    private val delivery: DeliverySession? = null,
    private val latestReplay:LatestRadioReplay?=null,
) {
    private val _state = MutableStateFlow(MultiRxState())
    val state = _state.asStateFlow()
    private val _rxMeter = MutableStateFlow<RadioAudioSample?>(null)
    val rxMeter = _rxMeter.asStateFlow()
    private val running = MutableStateFlow<Run?>(null)
    private data class Monitor(val endpoint: PttEndpoint, val job: Job)
    private data class Snapshot(val cfg: AppSettings, val legacy: ChannelCatalog?, val catalogs: Map<String,ChannelCatalog>, val memberships: List<TenantAccess>)

    private inner class Run(
        val canPlay: () -> Boolean,
        val onIncoming: () -> Unit,
        val onAlert: (String?,String?) -> Unit,
    ) {
        val lock = Mutex()
        val queue = RxQueue(clock::nowMs, ::archive)
        val desired = MutableStateFlow<Set<RxSource>>(emptySet())
        var job: Job? = null
        var dnd = false
        val alertHolders=mutableMapOf<RxSource,String>()
        suspend fun receiveCue() {
            if (canPlay() && player.prepare()) AudioConfig.broadcastStartBipFrames().forEach { player.play(it) }
        }
        fun publish() {
            if (running.value !== this) return
            _state.update { it.copy(current = queue.current, waiting = queue.waiting, busy = queue.busy) }
        }
        fun update(block: (MultiRxState) -> MultiRxState) {
            if (running.value === this) _state.update(block)
        }
        fun replaySource(source:RxSource)=LatestRadioReplay.Source(source.tenantId,source.channel)
        suspend fun end(source: RxSource) = lock.withLock {
            latestReplay?.finish(replaySource(source),complete=false)
            alertHolders.remove(source);queue.finish(source,interrupted=true); publish()
        }
        suspend fun floor(source: RxSource, floor: Floor) = lock.withLock {
            if (running.value !== this || !state.value.enabled ||
                (!source.primary && source !in desired.value)) return@withLock
            if (floor.isSelf || floor.holderId == null) { latestReplay?.finish(replaySource(source));alertHolders.remove(source);queue.finish(source) }
            else {
                onIncoming()
                val key=floor.deliveryId ?: floor.holderId
                latestReplay?.begin(replaySource(source),key,floor.deliveryId)
                if(alertHolders.put(source,key)!=key)onAlert(floor.deliveryId,floor.holderName)
                if (queue.begin(source, floor.holderId, speaker(source, floor.holderName), dnd,floor.deliveryId,floor.deliveryStartedAtMs)) receiveCue()
            }
            publish()
        }
        suspend fun audio(source: RxSource, pcm: ByteArray) = lock.withLock {
            if (running.value !== this || !state.value.enabled ||
                (!source.primary && source !in desired.value)) return@withLock
            onIncoming()
            latestReplay?.frame(replaySource(source),pcm)
            if (queue.audio(source, speaker(source, null), pcm, dnd)) receiveCue()
            publish()
        }
        fun speaker(source: RxSource, sender: String?): RxSpeaker {
            val catalog = if (source.tenantId == null) directory.catalog.value else directory.tenantCatalogs.value[source.tenantId]
            return RxSpeaker(source.channel, catalog?.channels?.firstOrNull { it.id == source.channel }?.name.orEmpty(), sender,
                source.tenantId, directory.tenantMemberships.value.firstOrNull { it.tenant.id == source.tenantId }?.tenant?.name)
        }
        fun connected(source: RxSource) = update {
            val key = source.tenantId?.let { id -> TenantChannel(id, source.channel) }
            if (key == null) it.copy(connected = it.connected + source.channel, issues = it.issues - source.channel)
            else it.copy(tenantConnected = it.tenantConnected + key, tenantIssues = it.tenantIssues - key)
        }
        fun disconnected(source: RxSource, issue: ChannelAccessIssue? = null) = update {
            val key = source.tenantId?.let { id -> TenantChannel(id, source.channel) }
            if (key == null) it.copy(connected = it.connected - source.channel, listeners = it.listeners - source.channel,
                issues = if (issue == null) it.issues else it.issues + (source.channel to issue))
            else it.copy(tenantConnected = it.tenantConnected - key, tenantListeners = it.tenantListeners - key,
                tenantIssues = if (issue == null) it.tenantIssues else it.tenantIssues + (key to issue))
        }
        fun names(source: RxSource, names: List<String>) = update {
            val key = source.tenantId?.let { id -> TenantChannel(id, source.channel) }
            if (key == null) it.copy(listeners = it.listeners + (source.channel to names))
            else it.copy(tenantListeners = it.tenantListeners + (key to names))
        }
    }

    fun start(changes: Flow<AppSettings>, canPlay: () -> Boolean, onIncoming: () -> Unit) = start(changes,canPlay,onIncoming) { _,_ -> }

    fun start(changes: Flow<AppSettings>, canPlay: () -> Boolean, onIncoming: () -> Unit, onAlert: (String?,String?) -> Unit) {
        if (running.value != null) return
        val run = Run(canPlay, onIncoming, onAlert)
        if (!running.compareAndSet(null, run)) return
        run.job = scope.launch {
            coroutineScope {
                launch { playback(run) }
                val monitors = mutableMapOf<RxSource, Monitor>()
                combine(changes, directory.catalog, directory.tenantCatalogs, directory.tenantMemberships) { cfg, legacy, catalogs, memberships ->
                    Snapshot(cfg, legacy, catalogs, memberships)
                }.collect { snapshot ->
                    val cfg = snapshot.cfg
                    val multiEnabled = !cfg.childMode && directory.supported(cfg) &&
                        (if (cfg.tenantId == null) cfg.multiRxEnabled && cfg.rxChannels.isNotEmpty() else cfg.tenantRx.isNotEmpty())
                    val enabled = multiEnabled
                    run.lock.withLock {
                        if(cfg.doNotDisturb && !run.dnd && run.queue.busy){run.queue.interruptPlayback();player.stop();run.publish()}
                        run.dnd = cfg.doNotDisturb
                    }
                    val wanted = if (!multiEnabled) emptySet() else if (cfg.tenantId == null) {
                        cfg.rxChannels.filter { id -> id != cfg.channel && snapshot.legacy?.channels?.any { it.id == id && it.enabled } == true }
                            .map { RxSource(it, false) }.toSet()
                    } else {
                        val allowed = snapshot.memberships.filter { it.mayMultiRx }.map { it.tenant.id }.toSet()
                        cfg.tenantRx.filter { key ->
                            key.tenantId in allowed && (key.tenantId != cfg.tenantId || key.channel != cfg.channel) &&
                                snapshot.catalogs[key.tenantId]?.channels?.any { it.id == key.channel && it.enabled } == true
                        }.map { RxSource(it.channel, false, it.tenantId) }.toSet()
                    }
                    val legacyWanted = wanted.filter { it.tenantId == null }.map { it.channel }.toSet()
                    val tenantWanted = wanted.mapNotNull { source -> source.tenantId?.let { TenantChannel(it, source.channel) } }.toSet()
                    run.desired.value = wanted
                    run.update { it.copy(enabled = enabled, connected = it.connected.intersect(legacyWanted),
                        issues = it.issues.filterKeys { id -> id in legacyWanted }, listeners = it.listeners.filterKeys { id -> id in legacyWanted },
                        tenantConnected = it.tenantConnected.intersect(tenantWanted),
                        tenantIssues = it.tenantIssues.filterKeys { id -> id in tenantWanted }, tenantListeners = it.tenantListeners.filterKeys { id -> id in tenantWanted }) }
                    fun settings(source: RxSource) = cfg.copy(channel = source.channel, tenantId = source.tenantId)
                    fun identity(source: RxSource) = settings(source).endpoint().copy(receiveOnly = source.tenantId != null)
                    for ((source, monitor) in monitors.toMap()) {
                        if (source !in wanted || monitor.endpoint != identity(source)) {
                            monitor.job.cancelAndJoin()
                            monitors.remove(source)
                        }
                    }
                    if (!enabled) {
                        run.lock.withLock {
                            if (run.queue.busy) player.stop()
                            run.queue.clear()
                            run.publish()
                        }
                    }
                    for (source in wanted) if (source !in monitors) {
                        monitors[source] = Monitor(identity(source), launch { monitor(run, settings(source)) })
                    }
                }
            }
        }
    }

    fun stop() {
        val run = running.getAndUpdate { null } ?: return
        run.job?.cancel()
        _state.value = MultiRxState()
        _rxMeter.value = null
        // Persist partial messages on explicit disconnect; never touch a new run's state.
        scope.launch { run.lock.withLock { run.queue.clear() } }
    }

    suspend fun primaryFloor(channel: Int, floor: Floor, tenantId: String? = null): Boolean {
        val run = running.value ?: return false
        if (!state.value.enabled) return false
        run.floor(RxSource(channel, true, tenantId), floor)
        return true
    }
    suspend fun primaryAudio(channel: Int, pcm: ByteArray, tenantId: String? = null): Boolean {
        val run = running.value ?: return false
        if (!state.value.enabled) return false
        run.audio(RxSource(channel, true, tenantId), pcm)
        return true
    }
    suspend fun finishPrimary(channel: Int, tenantId: String? = null) { running.value?.end(RxSource(channel, true, tenantId)) }

    suspend fun pauseForTalk() {
        val run = running.value ?: return
        if (state.value.enabled) run.lock.withLock {
            if (running.value === run) { run.queue.interruptPlayback(); player.stop() }
        }
    }

    private suspend fun playback(run: Run) {
        while (currentCoroutineContext().isActive) {
            run.lock.withLock {
                if (running.value === run && state.value.enabled && !run.dnd && run.canPlay() &&
                    run.queue.current != null && player.prepare()) {
                    run.queue.next()?.let {
                        val before=player.playbackCheckpoint()
                        player.play(it.pcm)
                        run.queue.notePlayback(before,player.playbackCheckpoint())
                        _rxMeter.value = RadioAudioSample(it.pcm)
                    }
                    run.publish()
                }
            }
            delay(40)
        }
    }

    private suspend fun monitor(run: Run, cfg: AppSettings) {
        val id = cfg.channel
        val source = RxSource(id, false, cfg.tenantId)
        val connection = KtorPttConnection()
        val backoff = ReconnectPolicy()
        var lastSession:String?=null
        try {
            while (currentCoroutineContext().isActive && source in run.desired.value) {
                val version = directory.retry.value
                val endpoint = directory.endpoint(cfg, receiveOnly = cfg.tenantId != null)
                val heard = MutableStateFlow(0L)
                try {
                    coroutineScope {
                        val events = launch(start = CoroutineStart.UNDISPATCHED) {
                            connection.events.collect { event ->
                                heard.update { it + 1 }
                                when (event) {
                                    is ConnectionEvent.Connected -> {
                                        backoff.reset()
                                        run.connected(source)
                                    }
                                    is ConnectionEvent.Disconnected -> {
                                        run.disconnected(source)
                                        run.end(source)
                                    }
                                    is ConnectionEvent.Control -> when (val message = event.message) {
                                        is Floor -> {
                                            val muted = cfg.ignoreSameName && !message.isSelf && message.holderName?.trim()?.equals(cfg.displayName.trim(), ignoreCase = true) == true
                                            run.floor(source, if (muted) message.copy(holderId = null, holderName = null) else message)
                                        }
                                        is Welcome -> { lastSession=message.clientId;run.names(source, message.listeners.orEmpty()) }
                                        is com.github.devapro.pttdroid.network.protocol.Peers -> message.listeners?.let { names -> run.names(source, names) }
                                        else -> Unit
                                    }
                                    is ConnectionEvent.Audio -> run.audio(source, event.pcm)
                                }
                            }
                        }
                        val watchdog = launch {
                            var previous = heard.value
                            var silent = 0
                            while (isActive) {
                                delay(5_000)
                                val current = heard.value
                                silent = if (previous == current) silent + 1 else 0
                                previous = current
                                if (silent >= 3) { connection.disconnect(); break }
                                connection.send(Ping)
                            }
                        }
                        try { connection.connect(endpoint) }
                        finally { events.cancel(); watchdog.cancel() }
                    }
                } catch (e: ChannelAccessException) {
                    if (e.code == "channel_pin_invalid") directory.reject(id, endpoint.channelPin, cfg.tenantId)
                    run.disconnected(source, ChannelAccessIssue(id, e.code, version, cfg.tenantId))
                    run.end(source)
                    when (e.code) {
                        "channel_disabled" -> withTimeoutOrNull(30_000) { directory.awaitRetry(version) }
                        "channel_pin_rate_limited" -> { delay(60_000); if (directory.retry.value == version) directory.awaitRetry(version) }
                        else -> directory.awaitRetry(version)
                    }
                    continue
                } finally {
                    withContext(NonCancellable) {
                        run.disconnected(source)
                        run.end(source)
                    }
                }
                delay(backoff.nextDelayMs())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PttLog.w(e) { "RX monitor failed on channel $id" }
        } finally {
            // Outer monitor exit is a deliberate removal/stop, not an ordinary network retry.
            val session=lastSession
            val tenant=cfg.tenantId
            if(tenant!=null && session!=null && delivery!=null && tenant in delivery.groupEnabled.value) {
                withContext(NonCancellable) {
                    try { delivery.withdrawPrimary(tenant,session) }
                    catch(e:Exception) { PttLog.w(e) { "Could not persist Multi-RX departure" } }
                }
            }
            connection.shutdown()
        }
    }

    private fun archive(record: RxArchive) {
        scope.launch {
            val pcm = ByteArray(record.frames.sumOf { it.size })
            var offset = 0
            for (frame in record.frames) { frame.copyInto(pcm, offset); offset += frame.size }
            val id = record.deliveryId?.let { "rx-$it" } ?: "rx-${record.startedAt}-${Random.nextInt(0x7FFFFFFF).toString(36)}"
            val speaker = record.speaker
            // Keep the existing on-disk schema readable by the pre-Multi-RX rollback build.
            val label = (speaker.tenantName?.let { "$it · " }.orEmpty()) + "CH " + speaker.channel.toString().padStart(2, '0') +
                (if (speaker.channelName.isBlank()) "" else " – " + speaker.channelName) +
                (speaker.sender?.let { " · $it" } ?: "")
            val verified=record.deliveryId!=null && !record.unheard && record.playbackEnd?.let { player.awaitPlayback(it) }==true
            val item = VoiceRecord(id, if(record.deliveryId!=null) "$id-live.wav" else "$id.wav", record.startedAt, clock.nowMs(),
                pcm.size * 1000L / 32_000L, pcm.size.toLong(), label, speaker.tenantId, speaker.channel.takeIf { speaker.tenantId != null }, unheard = if(record.deliveryId!=null)!verified else record.unheard,liveDeliveryId=record.deliveryId,livePlaybackVerified=verified)
            if (!history.addRecord(item, Wav.toWav(pcm))) PttLog.w { "Could not archive RX message $id" }
        }
    }
}
