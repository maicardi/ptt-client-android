package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.PttLog
import com.github.devapro.pttdroid.audio.VoicePlayerContract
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
)

/** Extra receive-only sockets, independent of the primary TX session. No extra microphone. */
class MultiRxCoordinator(
    private val directory: ChannelDirectoryClient,
    private val player: VoicePlayerContract,
    private val history: HistoryStore,
    private val clock: UtcClock,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(MultiRxState())
    val state = _state.asStateFlow()
    private val running = MutableStateFlow<Run?>(null)
    private data class Monitor(val endpoint: PttEndpoint, val job: Job)

    private inner class Run(
        val canPlay: () -> Boolean,
        val onIncoming: () -> Unit,
    ) {
        val lock = Mutex()
        val queue = RxQueue(clock::nowMs, ::archive)
        val desired = MutableStateFlow<Set<Int>>(emptySet())
        var job: Job? = null
        fun publish() {
            if (running.value !== this) return
            _state.update { it.copy(current = queue.current, waiting = queue.waiting, busy = queue.busy) }
        }
        fun update(block: (MultiRxState) -> MultiRxState) {
            if (running.value === this) _state.update(block)
        }
        suspend fun end(source: RxSource) = lock.withLock {
            queue.finish(source); publish()
        }
        suspend fun floor(source: RxSource, floor: Floor) = lock.withLock {
            if (running.value !== this || !state.value.enabled ||
                (!source.primary && source.channel !in desired.value)) return@withLock
            if (floor.isSelf || floor.holderId == null) queue.finish(source)
            else {
                onIncoming()
                queue.begin(source, floor.holderId, speaker(source.channel, floor.holderName))
            }
            publish()
        }
        suspend fun audio(source: RxSource, pcm: ByteArray) = lock.withLock {
            if (running.value !== this || !state.value.enabled ||
                (!source.primary && source.channel !in desired.value)) return@withLock
            onIncoming()
            queue.audio(source, speaker(source.channel, null), pcm)
            publish()
        }
        fun speaker(id: Int, sender: String?) = RxSpeaker(
            id, directory.catalog.value?.channels?.firstOrNull { it.id == id }?.name.orEmpty(), sender,
        )
    }

    fun start(changes: Flow<AppSettings>, canPlay: () -> Boolean, onIncoming: () -> Unit) {
        if (running.value != null) return
        val run = Run(canPlay, onIncoming)
        if (!running.compareAndSet(null, run)) return
        run.job = scope.launch {
            coroutineScope {
                launch { playback(run) }
                val monitors = mutableMapOf<Int, Monitor>()
                combine(changes, directory.catalog) { cfg, catalog -> cfg to catalog }.collect { (cfg, catalog) ->
                    val enabled = !cfg.childMode && cfg.multiRxEnabled && cfg.rxChannels.isNotEmpty() && directory.supported(cfg)
                    val wanted = if (enabled && catalog != null) cfg.rxChannels.filter { id ->
                        id != cfg.channel && catalog.channels.any { it.id == id && it.enabled }
                    }.toSet() else emptySet()
                    run.desired.value = wanted
                    run.update { it.copy(enabled = enabled, connected = it.connected.intersect(wanted),
                        issues = it.issues.filterKeys { id -> id in wanted }, listeners = it.listeners.filterKeys { id -> id in wanted }) }
                    for ((id, monitor) in monitors.toMap()) {
                        if (id !in wanted || monitor.endpoint != cfg.copy(channel = id).endpoint()) {
                            monitor.job.cancelAndJoin()
                            monitors.remove(id)
                        }
                    }
                    if (!enabled) {
                        run.lock.withLock {
                            if (run.queue.busy) player.stop()
                            run.queue.clear()
                            run.publish()
                        }
                    }
                    for (id in wanted) if (id !in monitors) {
                        val channelSettings = cfg.copy(channel = id)
                        monitors[id] = Monitor(channelSettings.endpoint(), launch { monitor(run, channelSettings) })
                    }
                }
            }
        }
    }

    fun stop() {
        val run = running.getAndUpdate { null } ?: return
        run.job?.cancel()
        _state.value = MultiRxState()
        // Persist partial messages on explicit disconnect; never touch a new run's state.
        scope.launch { run.lock.withLock { run.queue.clear() } }
    }

    suspend fun primaryFloor(channel: Int, floor: Floor): Boolean {
        val run = running.value ?: return false
        if (!state.value.enabled) return false
        run.floor(RxSource(channel, true), floor)
        return true
    }
    suspend fun primaryAudio(channel: Int, pcm: ByteArray): Boolean {
        val run = running.value ?: return false
        if (!state.value.enabled) return false
        run.audio(RxSource(channel, true), pcm)
        return true
    }
    suspend fun finishPrimary(channel: Int) { running.value?.end(RxSource(channel, true)) }

    suspend fun pauseForTalk() {
        val run = running.value ?: return
        if (state.value.enabled) run.lock.withLock {
            if (running.value === run) player.stop()
        }
    }

    private suspend fun playback(run: Run) {
        while (currentCoroutineContext().isActive) {
            run.lock.withLock {
                if (running.value === run && state.value.enabled && run.canPlay() &&
                    run.queue.current != null && player.prepare()) {
                    run.queue.next()?.let { player.play(it.pcm) }
                    run.publish()
                }
            }
            delay(40)
        }
    }

    private suspend fun monitor(run: Run, cfg: AppSettings) {
        val id = cfg.channel
        val source = RxSource(id, false)
        val connection = KtorPttConnection()
        val backoff = ReconnectPolicy()
        try {
            while (currentCoroutineContext().isActive && id in run.desired.value) {
                val version = directory.retry.value
                val endpoint = directory.endpoint(cfg)
                val heard = MutableStateFlow(0L)
                try {
                    coroutineScope {
                        val events = launch(start = CoroutineStart.UNDISPATCHED) {
                            connection.events.collect { event ->
                                heard.update { it + 1 }
                                when (event) {
                                    is ConnectionEvent.Connected -> {
                                        backoff.reset()
                                        run.update { it.copy(connected = it.connected + id, issues = it.issues - id) }
                                    }
                                    is ConnectionEvent.Disconnected -> {
                                        run.update { it.copy(connected = it.connected - id, listeners = it.listeners - id) }
                                        run.end(source)
                                    }
                                    is ConnectionEvent.Control -> when (val message = event.message) {
                                        is Floor -> {
                                            val muted = cfg.ignoreSameName && !message.isSelf && message.holderName?.trim()?.equals(cfg.displayName.trim(), ignoreCase = true) == true
                                            run.floor(source, if (muted) message.copy(holderId = null, holderName = null) else message)
                                        }
                                        is Welcome -> run.update { it.copy(listeners = it.listeners + (id to message.listeners.orEmpty())) }
                                        is com.github.devapro.pttdroid.network.protocol.Peers -> message.listeners?.let { names -> run.update { it.copy(listeners = it.listeners + (id to names)) } }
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
                    if (e.code == "channel_pin_invalid") directory.reject(id, endpoint.channelPin)
                    run.update { it.copy(connected = it.connected - id,
                        issues = it.issues + (id to ChannelAccessIssue(id, e.code, version))) }
                    run.end(source)
                    when (e.code) {
                        "channel_disabled" -> withTimeoutOrNull(30_000) { directory.awaitRetry(version) }
                        "channel_pin_rate_limited" -> { delay(60_000); if (directory.retry.value == version) directory.awaitRetry(version) }
                        else -> directory.awaitRetry(version)
                    }
                    continue
                } finally {
                    withContext(NonCancellable) {
                        run.update { it.copy(connected = it.connected - id) }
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
            connection.shutdown()
        }
    }

    private fun archive(record: RxArchive) {
        scope.launch {
            val pcm = ByteArray(record.frames.sumOf { it.size })
            var offset = 0
            for (frame in record.frames) { frame.copyInto(pcm, offset); offset += frame.size }
            val id = "rx-${record.startedAt}-${Random.nextInt(0x7FFFFFFF).toString(36)}"
            val speaker = record.speaker
            // Keep the existing on-disk schema readable by the pre-Multi-RX rollback build.
            val label = "CH " + speaker.channel.toString().padStart(2, '0') +
                (if (speaker.channelName.isBlank()) "" else " – " + speaker.channelName) +
                (speaker.sender?.let { " · $it" } ?: "")
            val item = VoiceRecord(id, "$id.wav", record.startedAt, clock.nowMs(),
                pcm.size * 1000L / 32_000L, pcm.size.toLong(), label)
            if (!history.addRecord(item, Wav.toWav(pcm))) PttLog.w { "Could not archive RX message $id" }
        }
    }
}
