package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.PttLog
import com.github.devapro.pttdroid.audio.AudioConfig
import com.github.devapro.pttdroid.audio.EnhancingVoicePlayer
import com.github.devapro.pttdroid.audio.VoxActivity
import com.github.devapro.pttdroid.audio.VoxPreRoll
import com.github.devapro.pttdroid.audio.FeedbackGuard
import com.github.devapro.pttdroid.audio.PcmLevel
import com.github.devapro.pttdroid.audio.TxAudioProcessor
import kotlin.math.log10
import com.github.devapro.pttdroid.audio.VoicePlayerContract
import com.github.devapro.pttdroid.audio.VoiceRecorderContract
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.data.settings.AudioOutput
import com.github.devapro.pttdroid.history.BackgroundRecordCapture
import com.github.devapro.pttdroid.history.HistoryPlayback
import com.github.devapro.pttdroid.history.VoiceRecord
import com.github.devapro.pttdroid.network.ConnectionEvent
import com.github.devapro.pttdroid.network.ChannelDirectoryClient
import com.github.devapro.pttdroid.network.ChannelAccessException
import com.github.devapro.pttdroid.network.ChannelAccessIssue
import com.github.devapro.pttdroid.network.PttConnection
import com.github.devapro.pttdroid.network.protocol.ErrorCodes
import com.github.devapro.pttdroid.network.protocol.Floor
import com.github.devapro.pttdroid.network.protocol.Peers
import com.github.devapro.pttdroid.network.protocol.Ping
import com.github.devapro.pttdroid.network.protocol.Pong
import com.github.devapro.pttdroid.network.protocol.ProtocolError
import com.github.devapro.pttdroid.network.protocol.TalkRelease
import com.github.devapro.pttdroid.network.protocol.TalkRequest
import com.github.devapro.pttdroid.network.protocol.Welcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/**
 * Owns the PTT session: the socket, the recorder and the player.
 *
 * This used to live in `MainActivity.onStart`/`onStop`, which meant backgrounding the app tore
 * down a transmission in flight. Ownership sits here — application-scoped, driven by the
 * foreground service — so the Activity, the floating overlay and the widget are all just
 * observers of [state] and callers of these methods.
 */
class PttController(
    private val connection: PttConnection,
    private val recorder: VoiceRecorderContract,
    private val player: VoicePlayerContract,
    /**
     * Reads the current settings. A supplier rather than the repository itself, so the domain
     * layer stays free of DataStore (and therefore of an Android Context) and is unit-testable.
     */
    private val settingsProvider: suspend () -> AppSettings,
    private val channelPersister: suspend (Int) -> Unit,
    private val scope: CoroutineScope,
    private val reconnectPolicy: ReconnectPolicy = ReconnectPolicy(),
    private val keepalivePolicy: KeepalivePolicy = KeepalivePolicy(),
    /** Saves what arrives while the app is backgrounded. See `history/BackgroundRecordCapture`. */
    private val historyCapture: BackgroundRecordCapture,
    /** Replays saved records through [player]. See `history/HistoryPlayback`. */
    private val historyPlayback: HistoryPlayback,
    private val settingsChanges: Flow<AppSettings>? = null,
    private val foregroundProvider: ForegroundProvider = ForegroundProvider { true },
    private val channelDirectory: ChannelDirectoryClient? = null,
    private val multiRx: MultiRxCoordinator? = null,
    private val enforceInviteActivation: Boolean = false,
    private val deliverySession: DeliverySession? = null,
    private val alertOutput: RadioAlertOutput = SilentRadioAlertOutput,
    private val latestReplay:LatestRadioReplay=LatestRadioReplay(),
    private val phoneMediaFactory:PhoneMediaFactory?=null,
    private val phoneCallLog:PhoneCallLog?=null,
) {
    private val alertLock=Mutex()
    private val seenAlerts=LinkedHashSet<String>()
    private val _radioNotice=MutableStateFlow<RadioAlertNotice?>(null)
    val radioNotice=_radioNotice.asStateFlow()
    private val _callResult=MutableStateFlow<Int?>(null)
    val callResult=_callResult.asStateFlow()
    val vibrationAvailable get()=alertOutput.vibrationAvailable
    private var noticeJob:Job?=null
    private var toneJob:Job?=null
    private val _toneFailure=MutableStateFlow(false)
    val toneFailure=_toneFailure.asStateFlow()
    val quickReplayAvailable=latestReplay.latest.combine(historyPlayback.latestReceived){cached,stored->cached!=null||stored!=null}
    private fun playTone(tone:Int,volume:Int) {
        toneJob?.cancel()
        _toneFailure.value=false
        toneJob=scope.launch {
            try {
                // The VOX loop observes toneJob and closes its listening microphone first.
                if(voxCapturing.value) {
                    if(withTimeoutOrNull(500) { while(voxCapturing.value)delay(20);true }!=true)return@launch
                }
                alertOutput.tone(tone,volume)
            }
            catch(e:CancellationException){throw e}
            catch(e:Exception){_toneFailure.value=true;PttLog.w(e) { "Call tone playback failed" }}
        }
    }
    fun replayLastReceived() {
        if(historyPlayback.playingId.value==HistoryPlayback.QUICK_REPLAY_ID){stopHistoryPlayback();return}
        fun busy():Boolean {
            val s=_state.value
            return phoneBusy() || s.phoneMode || s.automaticDnd || s.isTransmitting || s.isRequestingFloor || s.isRecordingDirect || s.isReceiving ||
                historyPlayback.isPlaying || multiRx?.state?.value?.busy==true || microphoneTestOwner.value!=null
        }
        if(busy())return
        scope.launch {
            val cached=latestReplay.latest.value
            val stored=historyPlayback.latestRecord()
            val matching=cached?.id?.let { historyPlayback.matchingReceived(it) }
            if(busy())return@launch
            toneJob?.cancel()
            automaticHistoryId=null
            // Prefer a complete canonical record when available; the live cache may be
            // newer than the disk index, and exists even for foreground legacy audio.
            if(cached!=null && (stored==null || cached.endedAt>=(stored.receivedAtMs ?: stored.endedAtMs))) {
                if(matching?.delivery!=null)historyPlayback.play(matching,verifyCompletion=true)
                else historyPlayback.playCached(cached.pcm)
            } else if(stored!=null)historyPlayback.play(stored,verifyCompletion=true)
        }
    }
    private var lastAlertHolder:String?=null
    fun previewVibration(pattern:Int) { alertOutput.vibrate(pattern) }
    fun previewCallTone(tone:Int,volume:Int) {
        val s=_state.value
        if(phoneBusy()||s.isTransmitting||s.isRequestingFloor||s.isRecordingDirect||s.isReceiving||s.automaticDnd||historyPlayback.isPlaying||multiRx?.state?.value?.busy==true)return
        playTone(tone,volume)
    }
    fun callSelected() {
        val target=_state.value.directTarget ?: return
        scope.launch {
            _callResult.value=null
            if(deliverySession?.sendCall(target,settingsProvider().radioAlerts.tone)!=true) _callResult.value=-2
        }
    }
    fun clearCallResult(){_callResult.value=null}
    private fun radioAlert(id:String?,sender:String?,call:Boolean=false,tone:Int=0) {
        scope.launch {
            val cfg=effectiveAudio(settingsProvider())
            if(phoneBusy())return@launch
            val prefs=cfg.radioAlerts
            val show=alertLock.withLock {
                if(id!=null && !seenAlerts.add(id)) false
                else {while(seenAlerts.size>1024)seenAlerts.remove(seenAlerts.first());true}
            }
            if(!show)return@launch
            if(prefs.shouldVibrate(call,foregroundProvider.isForeground(),cfg.doNotDisturb)) alertOutput.vibrate(prefs.pattern)
            if(prefs.visual){
                noticeJob?.cancel();_radioNotice.value=RadioAlertNotice(sender.orEmpty(),call)
                noticeJob=scope.launch { delay(if(call) 5000 else 2500);_radioNotice.value=null }
            }
            if(!phoneBusy() && call && (!cfg.doNotDisturb||prefs.toneInDnd) && !_state.value.automaticDnd &&
                !_state.value.isTransmitting && !_state.value.isRequestingFloor && !_state.value.isRecordingDirect && !_state.value.isReceiving && !historyPlayback.isPlaying && multiRx?.state?.value?.busy!=true) {
                playTone(tone,prefs.toneVolume)
            }
        }
    }
    private val _state = MutableStateFlow(PttState())
    val phoneEntries=phoneCallLog?.entries ?: kotlinx.coroutines.flow.flowOf(emptyList<PhoneCallEntry>())
    fun clearPhoneLog(tenant:String){scope.launch{phoneCallLog?.clear(tenant)}}
    val phoneTenants=deliverySession?.phoneTenants ?: MutableStateFlow<Set<String>>(emptySet()).asStateFlow()
    private fun phoneBusy()=_state.value.phone.busy
    private fun phoneCanStart():Boolean {
        val s=_state.value
        return phoneMediaFactory!=null && !player.callActivity.value && !s.isTransmitting && !s.isRequestingFloor && !s.isRecordingDirect && directCaptureJob?.isCompleted!=false && (s.phone.phase==PhonePhase.RINGING || !audioSettings.value.doNotDisturb)
    }
    private val phoneController by lazy { PhoneCallController(scope,phoneMediaFactory,{deliverySession?.sendPhone(it)==true},::phoneCanStart,
        prepare={
            if(_state.value.isTransmitting || _state.value.isRequestingFloor || _state.value.isRecordingDirect)false else {
                toneJob?.cancel();cancelMicrophoneTest();stopHistoryPlayback();interruptDirectRx();multiRx?.pauseForTalk()
                voxJob?.cancelAndJoin();voxJob=null
                captureMutex.withLock { recorder.release() }
                player.interruptPriority();player.setCallBlocked(true);player.release();livePlaybackReady=false
                true
            }
        },restored={
            player.setCallBlocked(false)
            if(sessionJob?.isActive==true){val cfg=settingsProvider();player.setOutput(cfg.audioOutput);player.setPreferredVolume(cfg.playbackVolume);livePlaybackReady=player.prepare();if(cfg.voxEnabled && !callDnd(cfg) && voxJob?.isActive!=true)voxJob=scope.launch{runVox()}}
        },onState={phone ->
            _state.update { it.copy(phone=phone) }
            if(phone.phase in setOf(PhonePhase.RINGING,PhonePhase.DIALING)){toneJob?.cancel();cancelMicrophoneTest();stopHistoryPlayback()}
        },ring={val cfg=settingsProvider().radioAlerts;alertOutput.vibrate(cfg.pattern);alertOutput.tone(cfg.tone,cfg.toneVolume.coerceAtLeast(70))},onEnded={state,reason->phoneCallLog?.append(state,reason)}) }
    fun selectPhone(target:DirectTarget?) {
        val s=_state.value
        if(phoneBusy() || s.isTransmitting || s.isRequestingFloor || s.isRecordingDirect)return
        if(target!=null && (target.tenantId !in phoneTenants.value || target !in directContacts.value[target.tenantId].orEmpty()))return
        _state.update { it.copy(phoneMode=true,phoneTarget=target,directTarget=null) }
    }
    val phoneDiagnostics get()=phoneController.diagnostics
    fun dialPhone(){val t=_state.value.phoneTarget ?: return;if(t.tenantId in phoneTenants.value)phoneController.dial(t)}
    fun acceptPhone(id:String)=phoneController.accept(id)
    fun endPhone(id:String)=phoneController.end(id)
    fun togglePhoneMute()=phoneController.toggleMute()
    fun togglePhoneSpeaker()=phoneController.toggleSpeaker()
    fun clearPhoneResult()=phoneController.clear()
    val state: StateFlow<PttState> = _state.asStateFlow()
    val audioDiagnostics get() = connection.audioDiagnostics
    val deviceVolume get()=player.deviceVolume
    val automaticVolumeAvailable get()=player.automaticVolumeAvailable
    private fun callDnd(settings:AppSettings)=settings.autoCallDnd && !phoneBusy() && player.callActivity.value
    private fun effectiveAudio(settings:AppSettings)=settings.copy(doNotDisturb=settings.doNotDisturb||phoneBusy()||callDnd(settings))
    private val _txMeter = MutableStateFlow<RadioAudioSample?>(null)
    val txMeter = _txMeter.asStateFlow()
    private val _rxMeter = MutableStateFlow<RadioAudioSample?>(null)
    val rxMeter = _rxMeter.asStateFlow()
    val playbackMeter = historyPlayback.meter

    private var deliveryJob: Job? = null
    private var directLiveJob:Job?=null
    private val directRxLock=Mutex()
    private var directRxKey:Pair<String,String>?=null
    private var directRxStart:com.github.devapro.pttdroid.audio.PlaybackCheckpoint?=null
    private var directRxFrames=0
    private var directCaptureJob: Job? = null
    private var directCaptureStop:CompletableDeferred<Unit>?=null
    private val directVoxActive = MutableStateFlow(false)
    private val directVoxHeld = MutableStateFlow(false)
    private val reliableLiveId=MutableStateFlow<String?>(null)
    private val reliableOnAir=MutableStateFlow(false)
    private data class ReliableVoxGrant(val tenant:String,val channel:Int,val id:String,val created:Long,val encoding:String)
    private val reliableVoxGrant=MutableStateFlow<ReliableVoxGrant?>(null)
    private val lastGroupAdmission=MutableStateFlow<com.github.devapro.pttdroid.network.TenantChannel?>(null)
    private var groupCapabilityJob: Job? = null
    val manualBacklog=deliverySession?.manualBacklog ?: MutableStateFlow<List<VoiceRecord>>(emptyList()).asStateFlow()
    val outgoingPending=deliverySession?.outgoingPending ?: MutableStateFlow<List<PendingVoiceSummary>>(emptyList()).asStateFlow()
    val directContacts = deliverySession?.directContacts ?: MutableStateFlow<Map<String,List<DirectTarget>>>(emptyMap()).asStateFlow()
    val directPresence=deliverySession?.directPresence ?: MutableStateFlow<Map<DirectTarget,DirectPresence>>(emptyMap()).asStateFlow()
    private var presenceJob:Job?=null
    suspend fun refreshDirectPresence() { deliverySession?.refreshDirectPresence(settingsProvider()) }
    suspend fun refreshOutgoingPending() { if(!settingsProvider().childMode) deliverySession?.refreshOutgoingPending() }
    suspend fun resolveInterrupted(id:String,send:Boolean):Boolean {
        if(settingsProvider().childMode) return false
        return try { deliverySession?.resolveInterrupted(id,send)==true }
        catch(e:CancellationException) { throw e }
        catch(_:Exception) { false }
    }
    private var automaticHistoryId: String? = null
    private var sessionJob: Job? = null
    private var eventJob: Job? = null
    private var audioPumpJob: Job? = null
    private var keepaliveJob: Job? = null
    private var playingIdJob: Job? = null
    private var audioSettingsJob: Job? = null
    private var channelCatalogJob: Job? = null
    private val _channelIssue = MutableStateFlow<ChannelAccessIssue?>(null)
    val channelIssue = _channelIssue.asStateFlow()
    private var voxJob: Job? = null
    private val audioSettings = MutableStateFlow(AppSettings())
    // Both paths share a single microphone. A manual press can preempt idle VOX capture.
    private val captureMutex = Mutex()
    private val microphoneTestOwner=MutableStateFlow<Job?>(null)
    private val microphoneTestPlaying=MutableStateFlow(false)
    private fun cancelMicrophoneTest() {
        microphoneTestOwner.value?.cancel()
        if(microphoneTestPlaying.compareAndSet(true,false)) player.stop()
    }

    /** Local-only three-second diagnostic. Never acquires a floor, creates history, or uploads. */
    suspend fun testMicrophone(settings:AppSettings,onLevel:(Float)->Unit,onReplay:()->Unit):Boolean {
        val owner=currentCoroutineContext()[Job] ?: return false
        fun busy():Boolean { val s=_state.value;return s.isTransmitting || s.isRequestingFloor || s.isRecordingDirect || s.isReceiving || historyPlayback.isPlaying || multiRx?.state?.value?.busy==true }
        if(phoneBusy() || _state.value.automaticDnd || settingsProvider().childMode || busy() || !microphoneTestOwner.compareAndSet(null,owner)) return false
        val samples=ArrayList<ByteArray>(75)
        try {
            captureMutex.withLock {
                if(busy()) return false
                val tx=TxAudioProcessor(settings.txGainDb,settings.txAgcEnabled)
                while(recorder.frames.tryReceive().isSuccess) Unit
                recorder.setMicrophoneSource(settings.microphoneSource)
                recorder.setEchoCancellation(false)
                try {
                    recorder.start()
                    withTimeoutOrNull(4500) {
                        while(samples.size<75) {
                            val raw=recorder.frames.receiveCatching().getOrNull() ?: break
                            if(raw.size!=AudioConfig.FRAME_BYTES) continue
                            val frame=tx.process(raw)
                            samples.add(frame.copyOf())
                            onLevel((20*log10(PcmLevel.rms(frame).coerceAtLeast(0.001))).toFloat().coerceIn(-60f,0f))
                        }
                    }
                } finally { recorder.stop();while(recorder.frames.tryReceive().isSuccess) Unit }
            }
            currentCoroutineContext().ensureActive()
            if(samples.isEmpty() || busy() || !player.prepare()) return false
            onReplay()
            microphoneTestPlaying.value=true
            for(frame in samples) {
                currentCoroutineContext().ensureActive()
                if(busy()) return false
                val enhanced=player as? EnhancingVoicePlayer
                if(enhanced!=null) enhanced.playUnprocessed(frame) else player.play(frame)
                delay(40)
            }
            // Give the native output tail a chance to drain without waking VOX.
            withTimeoutOrNull(2000) { while(player.hasPendingPlayback()) delay(40) }
            return true
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { PttLog.w(e) { "Local microphone test failed" };return false }
        finally {
            if(microphoneTestPlaying.compareAndSet(true,false)) player.stop()
            microphoneTestOwner.compareAndSet(owner,null)
            onLevel(-60f)
        }
    }
    private val voxCapturing = MutableStateFlow(false)
    private val voxOwnsFloor = MutableStateFlow(false)
    private val voxManualHold = MutableStateFlow(false)
    private val _micDb = MutableStateFlow(-60f)
    val micDb = _micDb.asStateFlow()
    private val _micPeakDb = MutableStateFlow(-60f)
    val micPeakDb = _micPeakDb.asStateFlow()
    private var peakWindowStarted = TimeSource.Monotonic.markNow()
    private var peakWindowMax = -60f

    // Called for every captured PCM frame, before any Compose state conflation.
    private fun updateMicLevel(pcm: ByteArray) {
        val level = (20 * log10(PcmLevel.rms(pcm).coerceAtLeast(0.001))).toFloat().coerceIn(-60f, 0f)
        _micDb.value = level
        if (peakWindowStarted.elapsedNow().inWholeMilliseconds >= 1500) {
            _micPeakDb.value = peakWindowMax
            peakWindowStarted = TimeSource.Monotonic.markNow()
            peakWindowMax = level
        } else peakWindowMax = maxOf(peakWindowMax, level)
    }

    private fun resetMicLevel() {
        _micDb.value = -60f
        _micPeakDb.value = -60f
        peakWindowMax = -60f
        peakWindowStarted = TimeSource.Monotonic.markNow()
    }
    private val _feedbackBlocked = MutableStateFlow(false)
    val feedbackBlocked = _feedbackBlocked.asStateFlow()
    private val thresholdOverride = MutableStateFlow<Int?>(null)
    fun previewVoxSensitivity(value: Int?) { thresholdOverride.value = value?.coerceIn(0, 100) }
    private val lastLocalTx = MutableStateFlow<kotlin.time.TimeMark?>(null)
    private val feedbackAt = MutableStateFlow<kotlin.time.TimeMark?>(null)
    private val lastLivePlayback = MutableStateFlow<kotlin.time.TimeMark?>(null)

    init {
        // The one thing the controller takes *from* its collaborators' state: playback reports
        // its own id, and PttState — the single source the UI mirrors — carries it. Held as a
        // job because it is otherwise an endless child of the scope: `shutdown` must end it, or
        // the scope outlives the controller by a collect that can never return.
        playingIdJob = scope.launch {
            historyPlayback.playingId.collect { id ->
                _state.update { if (it.historyPlayingId != id) it.copy(historyPlayingId = id) else it }
            }
        }
    }

    /**
     * Frames received from the relay, counted rather than timed.
     *
     * The keepalive only needs to know whether *anything* arrived since it last looked, and a
     * counter answers that without a clock — which keeps the watchdog on virtual time in tests
     * and off the platform's wall clock everywhere else. A [MutableStateFlow] because the
     * writer is the event collector and the reader is the keepalive coroutine.
     */
    private val inboundFrames = MutableStateFlow(0L)

    /** Our own client id, so we can tell our own floor grants from someone else's. */
    private var clientId: String? = null
    private var livePlaybackReady=false

    private val explicitReconnectLock=Mutex()
    /** User reconnect bypasses a stalled handshake/backoff without tearing down the outbox or microphone. */
    fun connectExplicitly() {
        scope.launch(start=CoroutineStart.UNDISPATCHED) {
            explicitReconnectLock.withLock {
                if(_state.value.isConnected) return@withLock
                val previous=sessionJob
                if(previous?.isActive==true) {
                    previous.cancelAndJoin()
                    if(sessionJob!==previous) return@withLock
                    reconnectPolicy.reset()
                    _channelIssue.value=null
                    sessionJob=scope.launch { runSessionLoop() }
                } else start()
            }
        }
    }

    fun start() {
        if (sessionJob?.isActive == true) return
        if (settingsChanges != null) multiRx?.start(settingsChanges.combine(player.callActivity){cfg,call->cfg.copy(doNotDisturb=cfg.doNotDisturb||(cfg.autoCallDnd&&call))}.combine(_state.map{it.phone.busy}.distinctUntilChanged()){cfg,busy->cfg.copy(doNotDisturb=cfg.doNotDisturb||busy)},
            canPlay = { !phoneBusy() && !_state.value.automaticDnd && !_state.value.isTransmitting && !_state.value.isRequestingFloor && !_state.value.isRecordingDirect && !_state.value.isReceivingDirect && !historyPlayback.isPlaying },
            onIncoming = {
                toneJob?.cancel()
                cancelMicrophoneTest()
                if (voxOwnsFloor.value && !voxManualHold.value && (reliableVoxGrant.value==null || reliableOnAir.value)) releaseTalk()
                stopHistoryPlayback()
            },
            onAlert = { id,sender -> radioAlert(id,sender) },
        )
        // Android reuses this process-scoped controller after service destruction.
        if (playingIdJob?.isActive != true) playingIdJob = scope.launch {
            historyPlayback.playingId.collect { id ->
                _state.update { if (it.historyPlayingId != id) it.copy(historyPlayingId = id) else it }
            }
        }
        if (eventJob?.isActive != true) eventJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { observeEvents() }
        _channelIssue.value = null
        reconnectPolicy.reset()
        groupCapabilityJob?.cancel()
        directLiveJob?.cancel()
        deliveryJob?.cancel()
        channelCatalogJob?.cancel()
        audioSettingsJob?.cancel()
        sessionJob = scope.launch { runSessionLoop() }
        groupCapabilityJob=deliverySession?.let { service -> scope.launch {
            service.groupEnabled.collect { enabled ->
                val admitted=lastGroupAdmission.value
                _state.update { it.copy(offlineGroupReady=audioSettings.value.offlineGroupRecordingEnabled && admitted!=null && admitted.tenantId in enabled && admitted.tenantId==it.tenantId && admitted.channel==it.channel) }
            }
        } }
        presenceJob?.cancel()
        presenceJob=deliverySession?.let { scope.launch {
            while(isActive) {
                try { refreshDirectPresence() } catch(e:CancellationException) { currentCoroutineContext().ensureActive() } catch(_:Exception) { /* retry */ }
                delay(20_000)
            }
        } }
        directLiveJob=deliverySession?.let { service->scope.launch { service.runDirectLive(::receiveDirectLive) } }
        deliveryJob = deliverySession?.let { service -> scope.launch {
            while(isActive) {
                try {
                    val ready=service.sync(settingsProvider())
                    for(record in service.drainIncomingAlerts()) radioAlert(record.delivery?.messageId ?: record.id,record.senderName)
                    val settings=settingsProvider()
                    val current=_state.value
                    if(!phoneBusy() && !player.hasPendingPlayback() && microphoneTestOwner.value==null && settings.tenantId!=null && !effectiveAudio(settings).doNotDisturb && !current.isTransmitting &&
                        !current.isRequestingFloor && !current.isRecordingDirect && !current.isReceivingDirect && !current.isFloorHeldByOther && !historyPlayback.isPlaying &&
                        multiRx?.state?.value?.busy!=true) {
                        ready.firstOrNull()?.let { record ->
                            automaticHistoryId=record.id
                            historyPlayback.play(record,onlyIfUnheard=true)
                        }
                    }
                } catch(e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    PttLog.w { "Delivery sync timed out; retrying" }
                }
                catch(e: Exception) { PttLog.w { "Delivery sync retry: ${e::class.simpleName}" } }
                delay(5_000)
            }
        } }
        channelCatalogJob = channelDirectory?.let { directory -> scope.launch {
            while (isActive) {
                try { directory.refresh(settingsProvider()) }
                catch (e: CancellationException) { if (!isActive) throw e }
                catch (_: Exception) { /* keep last valid catalog, server still enforces admission */ }
                delay(30_000)
            }
        } }
        audioSettingsJob = settingsChanges?.let { changes ->
            scope.launch {
                changes.combine(player.callActivity){cfg,_->cfg}.combine(_state.map{it.phone.busy}.distinctUntilChanged()){cfg,_->cfg}.collect { stored ->
                    val auto=callDnd(stored)
                    val settings=effectiveAudio(stored)
                    val wasAuto=_state.value.automaticDnd
                    _state.update { it.copy(automaticDnd=auto) }
                    audioSettings.value = settings
                    if(auto!=wasAuto) {
                        player.setCallBlocked(auto)
                        if(auto) {
                            toneJob?.cancel()
                            cancelMicrophoneTest()
                            releaseTalk()
                            voxJob?.cancel();voxJob=null
                            recorder.stop()
                            interruptDirectRx()
                            stopHistoryPlayback()
                            player.stop()
                            player.interruptPriority()
                            multiRx?.pauseForTalk()
                        }
                    }
                    val admitted=lastGroupAdmission.value
                    _state.update { it.copy(offlineGroupReady=settings.offlineGroupRecordingEnabled && admitted!=null && admitted.tenantId in deliverySession?.groupEnabled?.value.orEmpty() && admitted.tenantId==it.tenantId && admitted.channel==it.channel) }
                    if(settings.doNotDisturb) interruptDirectRx()
                    if(settings.doNotDisturb && automaticHistoryId!=null && historyPlayback.playingId.value==automaticHistoryId) stopHistoryPlayback()
                    recorder.setEchoCancellation(settings.antiFeedback && settings.echoCancellation &&
                        !manualFloorInUse() && !voxManualHold.value)
                    (player as? EnhancingVoicePlayer)?.configure(settings)
                    if (settings.voxEnabled && !auto && !phoneBusy()) {
                        if (voxJob?.isActive != true) voxJob = scope.launch { runVox() }
                    } else {
                        if (voxOwnsFloor.value) releaseTalk()
                        _feedbackBlocked.value = false
                        voxJob?.cancel()
                        voxJob = null
                    }
                }
            }
        }
    }

    fun stop() = stopInternal(false)

    private fun stopInternal(preserveRx: Boolean) {
        phoneController.stop()
        cancelMicrophoneTest()
        val oldAdmission=lastGroupAdmission.value
        val oldSession=clientId
        if(oldAdmission!=null && oldSession!=null && deliverySession!=null &&
            (oldAdmission.tenantId in deliverySession.groupEnabled.value || reliableLiveId.value!=null)) {
            scope.launch(start=CoroutineStart.UNDISPATCHED) {
                try { deliverySession.withdrawPrimary(oldAdmission.tenantId,oldSession) }
                catch(e:CancellationException) { throw e }
                catch(e:Exception) { PttLog.w(e) { "Could not persist voluntary group departure" } }
            }
        }
        clientId=null
        directVoxActive.value=false
        directVoxHeld.value=false
        stopDirectCapture()
        lastGroupAdmission.value=null
        groupCapabilityJob?.cancel(); groupCapabilityJob=null
        _state.update { it.copy(directTarget=null,offlineGroupReady=false,phoneMode=false,phoneTarget=null) }
        val oldChannel = _state.value.channel
        val oldTenant = _state.value.tenantId
        presenceJob?.cancel();presenceJob=null
        lastAlertHolder=null
        scope.launch(start=CoroutineStart.UNDISPATCHED) { latestReplay.discardAll() }
        toneJob?.cancel();noticeJob?.cancel();_radioNotice.value=null
        deliverySession?.stopDirectLive()
        directLiveJob?.cancel();directLiveJob=null
        deliveryJob?.cancel()
        deliveryJob = null
        sessionJob?.cancel()
        sessionJob = null
        // A stopped session must not consume late Welcome/Floor events or arm a watchdog.
        eventJob?.cancel()
        eventJob = null
        if (preserveRx) scope.launch(start = CoroutineStart.UNDISPATCHED) { multiRx?.finishPrimary(oldChannel, oldTenant) }
        else multiRx?.stop()
        _channelIssue.value = null
        channelCatalogJob?.cancel()
        channelCatalogJob = null
        audioSettingsJob?.cancel()
        audioSettingsJob = null
        voxJob?.cancel()
        voxJob = null
        stopKeepalive()
        stopTransmit()
        // Enter the transport close immediately so an old asynchronous stop is less
        // likely to close the socket opened by a subsequent explicit Connect.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { connection.disconnect() }
        historyCapture.onSessionClosed()
        stopHistoryPlayback()
        if (!preserveRx) { player.release();player.setCallBlocked(false);_state.update { it.copy(automaticDnd=false) } }
        _state.update {
            it.copy(
                status = ConnectionStatus.Disconnected,
                voxListening = false,
                isTransmitting = false,
                isRequestingFloor = false,
                isFloorHeldByOther = false,
                floorHolderName = null,
                isDirectOnAir=false,isReceivingDirect=false,directSenderName=null,
                peers = 0,
            )
        }
    }

    /** Reconnects onto [channel], persisting it first. */
    fun setChannel(channel: Int) {
        if(phoneBusy())return
        scope.launch {
            val cfg = settingsProvider()
            if (cfg.childMode) return@launch
            val clamped = if (cfg.tenantId != null) channel.coerceIn(1,20) else AppSettings.clampChannel(channel)
            channelPersister(clamped)
            if (multiRx?.state?.value?.enabled == true) {
                stopInternal(true)
                _state.update { it.copy(channel = clamped) }
                reconnectPolicy.reset()
                start()
            } else {
                _state.update { it.copy(channel = clamped) }
                restart()
            }
        }
    }

    /** Tenant changes close the primary session but keep the independent RX queue alive. */
    fun switchTenant() {
        stopInternal(multiRx?.state?.value?.enabled == true)
        reconnectPolicy.reset()
        start()
    }

    fun restart() {
        stop()
        reconnectPolicy.reset()
        start()
    }

    /**
     * Points playback at the loudspeaker or the handset receiver.
     *
     * Persistence is the reducer's job, not this class's — the same split [setChannel] does not
     * make, because a channel change has to be written *before* the reconnect that reads it
     * back, where this one only has to reach the speaker.
     */
    fun setAudioOutput(output: AudioOutput) {
        if(!phoneBusy())player.setOutput(output)
    }

    /** Linear 0..1 gain, applied at once so a slider is audible while it is still moving. */
    fun setPlaybackVolume(volume: Float) {
        player.setVolume(AppSettings.clampVolume(volume))
    }
    fun commitPlaybackVolume(volume:Float){player.commitVolume(AppSettings.clampVolume(volume))}

    /**
     * Asks for the floor. Audio does NOT start here — we wait for the server's `floor` message
     * confirming it is ours, so two people pressing at once cannot both transmit.
     */
    fun requestTalk() {
        if(phoneBusy() || _state.value.phoneMode)return
        toneJob?.cancel()
        stopHistoryPlayback()
        if(phoneBusy() || _state.value.automaticDnd)return
        if(microphoneTestOwner.value!=null) return
        if(directCaptureJob?.isCompleted==false) return
        val direct = _state.value.directTarget
        if(direct!=null) {
            if(directVoxActive.value) directVoxHeld.value=true else startDirectCapture(direct)
            return
        }
        val current=_state.value
        if(!current.isConnected && current.offlineGroupReady && audioSettings.value.offlineGroupRecordingEnabled && current.tenantId!=null) {
            startDirectCapture(null,com.github.devapro.pttdroid.network.TenantChannel(current.tenantId,current.channel)); return
        }
        // A manual hold can take over a VOX transmission; release then ends it normally.
        if (voxOwnsFloor.value && (_state.value.isTransmitting || _state.value.isRequestingFloor)) {
            voxManualHold.value = true
            recorder.setEchoCancellation(false)
            _feedbackBlocked.value = false
            return
        }
        requestFloor(automatic = false)
    }

    private fun requestFloor(automatic: Boolean): Boolean {
        if(phoneBusy() || _state.value.phoneMode)return false
        if(directCaptureJob?.isCompleted==false) return false
        while (true) {
            val current = _state.value
            if (current.directTarget!=null || current.isRecordingDirect || !current.isConnected || !current.canTalk || current.isTransmitting || current.isRequestingFloor) return false
            if (_state.compareAndSet(current, current.copy(isRequestingFloor = true))) break
        }
        voxOwnsFloor.value = automatic
        voxManualHold.value = false
        if(automaticHistoryId!=null && historyPlayback.isPlaying) stopHistoryPlayback()
        scope.launch {
            // The send reports whether the frame reached the wire. A null session used to fail
            // silently here, leaving `isRequestingFloor` set with no request outstanding — the
            // UI sat waiting and retries were blocked until the next disconnect or a gesture
            // release. Roll the optimistic flag back on failure instead.
            if (!automatic && multiRx?.state?.value?.enabled == true) {
                stopHistoryPlayback()
                multiRx.pauseForTalk()
            }
            if (!_state.value.isRequestingFloor) return@launch
            if (!connection.send(TalkRequest)) {
                stopTransmit()
                _state.update { it.copy(isRequestingFloor = false, isTransmitting = false) }
            }
        }
        return true
    }

    fun releaseTalk() {
        if(directVoxActive.compareAndSet(true,false)) { directVoxHeld.value=false; return }
        if(reliableVoxGrant.value!=null) {
            // The VOX loop owns the microphone and the final durable flush.
            voxOwnsFloor.value=false
            voxManualHold.value=false
            return
        }
        if(reliableLiveId.value!=null) {
            stopDirectCapture()
            return
        }
        if(_state.value.isRecordingDirect) { stopDirectCapture(); return }
        val current = _state.value
        if (!current.isTransmitting && !current.isRequestingFloor) return
        if (current.isTransmitting) lastLocalTx.value = TimeSource.Monotonic.markNow()
        stopTransmit()
        _state.update { it.copy(isTransmitting = false, isRequestingFloor = false) }
        scope.launch { connection.send(TalkRelease) }
    }

    fun toggleTalk() {
        if (_state.value.isTransmitting || _state.value.isRequestingFloor || _state.value.isRecordingDirect) releaseTalk() else requestTalk()
    }

    /** Select a cached, authorized contact, without changing the group tuning. */
    fun selectDirect(target: DirectTarget?) {
        while(true) {
            val current=_state.value
            if(phoneBusy() || current.isTransmitting || current.isRequestingFloor || current.isRecordingDirect) return
            if(target!=null && target !in directContacts.value[target.tenantId].orEmpty()) return
            if(_state.compareAndSet(current,current.copy(directTarget=target,phoneMode=false,phoneTarget=null))) {
                if(current.directTarget!=target) clearCallResult()
                return
            }
        }
    }

    private fun startDirectCapture(target: DirectTarget?, group: com.github.devapro.pttdroid.network.TenantChannel? = null) {
        if(_state.value.automaticDnd)return
        val service=deliverySession ?: return
        if(directCaptureJob?.isCompleted==false) return
        while(true) {
            val current=_state.value
            if((target==null && (group==null || current.isConnected || !current.offlineGroupReady || current.tenantId!=group.tenantId || current.channel!=group.channel)) || current.directTarget!=target || current.isRecordingDirect || current.isTransmitting ||
                current.isRequestingFloor || current.isReceivingDirect || current.isFloorHeldByOther || multiRx?.state?.value?.busy==true) return
            if(_state.compareAndSet(current,current.copy(isRecordingDirect=true))) break
        }
        stopHistoryPlayback()
        val stop=CompletableDeferred<Unit>()
        directCaptureStop=stop
        val job=scope.launch(start=CoroutineStart.LAZY) {
            var draft:LocalVoiceDraft?=null
            var complete=true
            try {
                captureMutex.withLock {
                    if(stop.isCompleted || !_state.value.isRecordingDirect)return@withLock
                    val local=withContext(NonCancellable) { if(target!=null)service.beginDirect(target) else service.beginGroup(requireNotNull(group).tenantId,group.channel) }
                    draft=local
                    if(stop.isCompleted)return@withLock
                    complete=captureReliableFrames(local,stop) { _,frame ->
                        _state.update { it.copy(isDirectOnAir=local.isLive) }
                        updateMicLevel(frame);_txMeter.value=RadioAudioSample(frame)
                    }
                }
            } catch(e:CancellationException){complete=false;throw e}
            catch(e:Exception){
                complete=false;PttLog.w(e) { "Local direct recording failed" }
                _state.update { it.copy(lastError="Local recording failed") }
            } finally {
                withContext(NonCancellable) {
                    finalizeReliableDraft(draft,complete)
                    resetMicLevel();_txMeter.value=null
                    _state.update { it.copy(isRecordingDirect=false,isDirectOnAir=false) }
                }
            }
        }
        directCaptureJob=job
        job.invokeOnCompletion { _state.update { it.copy(isRecordingDirect=false,isDirectOnAir=false) } }
        job.start()
    }

    private fun stopDirectCapture() {
        directCaptureStop?.complete(Unit) ?: directCaptureJob?.cancel()
    }

    /** Normal button release is a signal, not cancellation of a disk write or channel receive. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun captureReliableFrames(draft:LocalVoiceDraft,stop:CompletableDeferred<Unit>,
        startBip:Boolean=false,onPersisted:(ByteArray,ByteArray)->Unit):Boolean {
        while(recorder.frames.tryReceive().isSuccess) Unit
        val cfg=settingsProvider()
        val tx=TxAudioProcessor(cfg.txGainDb,cfg.txAgcEnabled)
        recorder.setMicrophoneSource(cfg.microphoneSource)
        recorder.setEchoCancellation(false)
        resetMicLevel()
        var storageOk=true
        var complete=true
        suspend fun persist(frame:ByteArray):Boolean {
            if(frame.size!=AudioConfig.FRAME_BYTES){complete=false;return false}
            val packet=withContext(NonCancellable){draft.appendForLive(frame)}
            if(packet==null){storageOk=false;complete=false;return false}
            onPersisted(packet,frame)
            return true
        }
        try {
            recorder.start()
            if(startBip && recorder.captureError==null)for(frame in AudioConfig.broadcastStartBipFrames())if(!persist(frame))break
            while(storageOk && !stop.isCompleted && recorder.captureError==null) {
                val raw=select<ByteArray?> {
                    stop.onAwait { null }
                    recorder.frames.onReceiveCatching { result ->
                        if(result.isClosed)complete=false
                        result.getOrNull()
                    }
                    onTimeout(200) { null }
                }
                if(raw!=null && !persist(tx.process(raw)))break
                if(!complete)break
            }
        } catch(e:CancellationException){complete=false;throw e}
        catch(e:Exception){complete=false;storageOk=false;throw e}
        finally {
            withContext(NonCancellable) {
                val tail=recorder.stopAndDrain()
                // Persist all already captured samples, including those queued at PTT release.
                if(storageOk)for(raw in tail)if(!persist(tx.process(raw)))break
                if(recorder.captureError!=null)complete=false
                if(!complete) _state.update { it.copy(lastError=recorder.captureError ?: "Recording incomplete; saved for recovery") }
            }
        }
        return complete
    }

    private suspend fun finalizeReliableDraft(draft:LocalVoiceDraft?,complete:Boolean) {
        if(draft==null)return
        try {
            if(complete)draft.finish() else draft.interrupt()
        } catch(e:Exception) {
            runCatching { draft.interrupt() }
            PttLog.w(e) { "Local recording finalization failed" }
            _state.update { it.copy(lastError="Local recording could not be finalized") }
        }
    }

    private fun groupPreview(id:String,encoding:String)=BestEffortLiveSender(scope,
        canSend={reliableLiveId.value==id && reliableOnAir.value},
        send={ packet -> if(encoding=="opus")connection.sendOpusPacket(packet) else connection.sendAudio(packet) },
        onLost={
            if(reliableLiveId.value==id && reliableOnAir.compareAndSet(true,false)) {
                dropReliableRelay()
                scope.launch { connection.disconnect() }
            }
        })

    /** Group RX/TX, manual replay and DND take precedence; the canonical inbox recovers
     * every preview frame not presented through the shared speaker. */
    private suspend fun interruptDirectRx() = directRxLock.withLock {
        if(directRxKey!=null) {
            directRxKey=null
            if(_state.value.isReceivingDirect) player.stop()
            _state.update { it.copy(isReceivingDirect=false,directSenderName=null) }
        }
    }

    private suspend fun receiveDirectLive(event:DirectLiveEvent):Boolean {
        event.phoneSignal?.let {phoneController.event(it);return true}
        return directRxLock.withLock {
        val key=event.tenant to event.id
        val source=LatestRadioReplay.Source(event.tenant,null,true)
        fun allowed():Boolean {
            val s=_state.value
            return !phoneBusy() && microphoneTestOwner.value==null && directLiveJob?.isActive==true && !audioSettings.value.doNotDisturb && !s.isTransmitting && !s.isRequestingFloor &&
                !s.isRecordingDirect && !s.isFloorHeldByOther && !historyPlayback.isPlaying &&
                multiRx?.state?.value?.busy!=true
        }
        when(event.type) {
            "call_alert" -> { radioAlert(event.id,event.senderName,true,event.tone);true }
            "call_result" -> { _callResult.value=event.recipients;true }
            "begin" -> {
                toneJob?.cancel()
                stopHistoryPlayback()
                latestReplay.begin(source,event.id,event.id)
                radioAlert(event.id,event.senderName)
                if(directRxKey!=null || !allowed() || !player.prepare()) return@withLock false
                directRxKey=key
                directRxStart=player.playbackCheckpoint()
                directRxFrames=0
                _state.update { it.copy(isReceivingDirect=true,directSenderName=event.senderName) }
                true
            }
            "frame" -> {
                event.pcm?.let { latestReplay.frame(source,it) }
                if(directRxKey!=key) return@withLock false
                if(!allowed()) {
                    directRxKey=null
                    if(_state.value.isReceivingDirect && !_state.value.isFloorHeldByOther && multiRx?.state?.value?.busy!=true) player.stop()
                    _state.update { it.copy(isReceivingDirect=false,directSenderName=null) }
                    return@withLock false
                }
                val pcm=event.pcm ?: return@withLock false
                lastLivePlayback.value=TimeSource.Monotonic.markNow()
                _rxMeter.value=RadioAudioSample(pcm)
                player.play(pcm)
                directRxFrames++
                true
            }
            "end" -> {
                latestReplay.finish(source,complete=event.complete,expectedKey=event.id)
                if(directRxKey!=key){event.verification?.complete(false);return@withLock false}
                val start=directRxStart
                val end=player.playbackCheckpoint()
                val complete=event.complete && start!=null && end!=null && start.epoch==end.epoch && directRxFrames>0 && end.sequence-start.sequence==directRxFrames.toLong() && allowed()
                event.verification?.let { result ->
                    if(complete && end!=null)scope.launch {
                        try {result.complete(player.awaitPlayback(end))} finally {result.complete(false)}
                    } else result.complete(false)
                }
                directRxStart=null
                directRxFrames=0
                directRxKey=null
                _rxMeter.value=null
                _state.update { it.copy(isReceivingDirect=false,directSenderName=null) }
                true
            }
            else -> false
        }
    }
    }

    /**
     * Drops the last error. It is only ever a record of something that already happened, and
     * nothing else clears it until the next successful connect, so without this a refusal from
     * twenty minutes ago keeps presenting itself as a live fault.
     */
    fun clearError() {
        if (_state.value.lastError == null) return
        _state.update { it.copy(lastError = null) }
    }

    /**
     * Replays a stored record through the speaker. Refused while the channel is busy in any
     * direction — live audio always outranks history, and the floor states are what say when.
     */
    fun playNextBacklog() {
        if(_state.value.automaticDnd)return
        if(microphoneTestOwner.value!=null) return
        val current=_state.value
        if(current.isTransmitting || current.isRequestingFloor || current.isRecordingDirect || current.isReceiving ||
            historyPlayback.isPlaying || multiRx?.state?.value?.busy==true) return
        scope.launch {
            val record=historyPlayback.firstUnheard(manualBacklog.value) ?: return@launch
            val now=_state.value
            if(phoneBusy() || now.automaticDnd || now.isTransmitting || now.isRequestingFloor || now.isRecordingDirect || now.isReceiving || historyPlayback.isPlaying || multiRx?.state?.value?.busy==true)return@launch
            automaticHistoryId=null
            historyPlayback.play(record,onlyIfUnheard=true)
        }
    }

    fun playHistory(record: VoiceRecord) {
        if(_state.value.automaticDnd)return
        if(microphoneTestOwner.value!=null) return
        val current = _state.value
        if (phoneBusy() || current.isTransmitting || current.isRequestingFloor || current.isRecordingDirect || current.isReceivingDirect || current.isFloorHeldByOther || multiRx?.state?.value?.busy == true) return
        automaticHistoryId = null
        historyPlayback.play(record)
    }

    fun stopHistoryPlayback() {
        automaticHistoryId = null
        if (historyPlayback.isPlaying) historyPlayback.stop()
    }

    // --- internals ------------------------------------------------------------------------

    private suspend fun runSessionLoop() {
        while (currentCoroutineContext().isActive) {
            val settings = settingsProvider()
            currentCoroutineContext().ensureActive()
            if (enforceInviteActivation && settings.requiresInvite) {
                _state.update { it.copy(status = ConnectionStatus.Disconnected, lastError = null) }
                delay(1_000)
                continue
            }
            audioSettings.value = effectiveAudio(settings)
            // The stored route and level, re-applied on every connect. The player remembers
            // them across its own prepare()/release(), but it is constructed with the defaults
            // and never sees DataStore itself, so this is where a restored preference reaches
            // it — before `welcome` can prepare the track, let alone before any audio arrives.
            (player as? EnhancingVoicePlayer)?.configure(settings)
            if(!phoneBusy())player.setOutput(settings.audioOutput)
            player.setPreferredVolume(AppSettings.clampVolume(settings.playbackVolume))
            _state.update {
                it.copy(status = ConnectionStatus.Connecting, channel = settings.channel, tenantId = settings.tenantId, listeners = emptyList(), peers = 0)
            }
            // A missing secure credential must not produce unauthenticated WebSocket retries.
            val endpoint = channelDirectory?.endpoint(settings) ?: settings.endpoint()
            if (enforceInviteActivation && settings.tenantId != null && endpoint.accessToken.isBlank()) {
                _state.update { it.copy(status = ConnectionStatus.Disconnected, lastError = null) }
                _channelIssue.value = ChannelAccessIssue(settings.channel, "unauthorized", tenantId = settings.tenantId)
                delay(2_000)
                continue
            }
            PttLog.i { "Connecting to ${settings.displayUrl()} channel ${settings.channel}" }

            // Suspends until the socket closes, then falls through to backoff.
            val retryVersion = channelDirectory?.retry?.value ?: 0L
            currentCoroutineContext().ensureActive()
            try {
                connection.connect(endpoint)
            } catch (denied: ChannelAccessException) {
                lastGroupAdmission.value=null
                _state.update { it.copy(offlineGroupReady=false) }
                val directory = channelDirectory ?: return
                if (denied.code == "channel_pin_invalid") directory.reject(settings.channel, endpoint.channelPin, settings.tenantId)
                _state.update { it.copy(status = ConnectionStatus.Disconnected, isTransmitting = false, isRequestingFloor = false) }
                _channelIssue.value = ChannelAccessIssue(settings.channel, denied.code, retryVersion, settings.tenantId)
                // No repeated guesses. Disabled channels may be re-enabled by the administrator.
                if (denied.code == "unauthorized") {
                    // Revoked memberships must not be retried forever. Selecting an authorized
                    // tenant or explicit reconnect creates a new session.
                    return
                } else if (denied.code == "channel_disabled") {
                    withTimeoutOrNull(30_000) { directory.awaitRetry(retryVersion) }
                } else if (denied.code == "channel_pin_rate_limited") {
                    delay(60_000)
                    if (directory.retry.value == retryVersion) directory.awaitRetry(retryVersion)
                } else directory.awaitRetry(retryVersion)
                _channelIssue.value = null
                continue
            } catch (e: CancellationException) {
                // A cancelled socket need not mean the enclosing radio session was stopped.
                currentCoroutineContext().ensureActive()
                PttLog.w(e) { "Transport cancelled; reconnecting" }
                livePlaybackReady = false
                stopKeepalive()
                stopTransmit()
                latestReplay.finish(LatestRadioReplay.Source(_state.value.tenantId,_state.value.channel),complete=false)
                historyCapture.onSessionClosed()
            }

            currentCoroutineContext().ensureActive()
            val delayMs = reconnectPolicy.nextDelayMs()
            PttLog.i { "Disconnected; retrying in $delayMs ms (attempt ${reconnectPolicy.attempts})" }
            _state.update {
                it.copy(status = ConnectionStatus.Disconnected, isTransmitting = false)
            }
            delay(delayMs)
        }
    }

    private suspend fun observeEvents() {
        connection.events.collect { event ->
            when (event) {
                is ConnectionEvent.Connected -> {
                    reconnectPolicy.reset()
                    startKeepalive()
                    _state.update { it.copy(status = ConnectionStatus.Connected, lastError = null) }
                }

                is ConnectionEvent.Disconnected -> {
                    livePlaybackReady=false
                    stopKeepalive()
                    stopTransmit()
                    multiRx?.finishPrimary(_state.value.channel, _state.value.tenantId)
                    latestReplay.finish(LatestRadioReplay.Source(_state.value.tenantId,_state.value.channel),complete=false)
                    if (multiRx?.state?.value?.enabled != true && !_state.value.isReceivingDirect) player.release()
                    historyCapture.onSessionClosed()
                    stopHistoryPlayback()
                    _state.update {
                        it.copy(
                            status = ConnectionStatus.Disconnected,
                            isTransmitting = false,
                            isRequestingFloor = false,
                            isFloorHeldByOther = false,
                            floorHolderName = null,
                            lastError = event.reason,
                        )
                    }
                }

                is ConnectionEvent.Audio -> {
                    toneJob?.cancel()
                    cancelMicrophoneTest()
                    interruptDirectRx()
                    markInbound()
                    lastLivePlayback.value = TimeSource.Monotonic.markNow()
                    // Even malformed/out-of-order audio must never be echoed by automatic TX.
                    if (voxOwnsFloor.value && !voxManualHold.value && (reliableVoxGrant.value==null || reliableOnAir.value)) releaseTalk()
                    // Live audio owns the speaker: a history replay standing in the way is
                    // silenced rather than ducked, and the rest of the transmission is heard.
                    stopHistoryPlayback()
                    if (multiRx?.primaryAudio(_state.value.channel, event.pcm, _state.value.tenantId) != true) {
                        val audible=!phoneBusy() && !_state.value.automaticDnd && !audioSettings.value.doNotDisturb && !_state.value.isRecordingDirect && !_state.value.isTransmitting
                        latestReplay.frame(LatestRadioReplay.Source(_state.value.tenantId,_state.value.channel),event.pcm)
                        val before=if(audible && livePlaybackReady)player.playbackCheckpoint() else null
                        if (audible) {
                            player.play(event.pcm)
                            _rxMeter.value = RadioAudioSample(event.pcm)
                        } else _rxMeter.value = null
                        historyCapture.onAudioFrame(event.pcm,audible && livePlaybackReady,before,player.playbackCheckpoint())
                    }
                }

                is ConnectionEvent.Control -> {
                    markInbound()
                    handleControl(event.message)
                }
            }
        }
    }

    /**
     * Records that the relay is still talking to us. Called on every inbound frame, audio
     * included — an increment on a `MutableStateFlow`, deliberately nothing heavier, because
     * this sits on the 25-frames-a-second receive path.
     */
    private fun markInbound() {
        inboundFrames.update { it + 1 }
    }

    private fun startKeepalive() {
        keepaliveJob?.cancel()
        keepaliveJob = scope.launch { runKeepalive() }
    }

    private fun stopKeepalive() {
        keepaliveJob?.cancel()
        keepaliveJob = null
    }

    /**
     * Watches for a socket that has gone quiet, probing before it gives up on one.
     *
     * Silence alone is not a fault — an idle channel is silent — so the run is what counts: one
     * quiet interval earns a [Ping], and only a run of [KeepalivePolicy.maxSilentIntervals] with
     * nothing coming back at all is taken as a dead link. Anything inbound resets it, so a
     * channel with traffic on it is never probed.
     */
    private suspend fun runKeepalive() {
        var lastSeen = inboundFrames.value
        var silentIntervals = 0
        while (true) {
            delay(keepalivePolicy.intervalMs)

            val seen = inboundFrames.value
            if (seen != lastSeen) {
                lastSeen = seen
                silentIntervals = 0
                continue
            }

            silentIntervals++
            if (silentIntervals >= keepalivePolicy.maxSilentIntervals) {
                PttLog.w {
                    "Nothing from the relay in ${keepalivePolicy.timeoutMs} ms — reconnecting"
                }
                onKeepaliveTimeout()
                return
            }
            connection.send(Ping)
        }
    }

    /**
     * Gives up on the current socket and dials again.
     *
     * [restart] cancels this very coroutine on its way through [stop]; that is safe because
     * everything left to run here is non-suspending, and the jobs it starts belong to [scope]
     * rather than to the cancelled caller. The error survives the restart — [stop] does not
     * clear it — and the next successful connect does clear it, so the banner lasts exactly as
     * long as the problem does.
     */
    private fun onKeepaliveTimeout() {
        _state.update { it.copy(lastError = RELAY_SILENT) }
        if(phoneBusy() || reliableLiveId.value!=null || _state.value.isRecordingDirect || _state.value.offlineGroupReady) {
            scope.launch { connection.disconnect() }
            return
        }
        if (multiRx?.state?.value?.enabled == true) {
            stopInternal(true)
            reconnectPolicy.reset()
            start()
        } else restart()
    }

    private suspend fun handleControl(message: com.github.devapro.pttdroid.network.protocol.ServerMessage) {
        when (message) {
            is Welcome -> {
                _channelIssue.value = null
                clientId = message.clientId
                val tenant=_state.value.tenantId
                lastGroupAdmission.value=tenant?.let { com.github.devapro.pttdroid.network.TenantChannel(it,message.channel) }
                val playbackReady = !phoneBusy() && player.prepare()
                livePlaybackReady=playbackReady
                if (!playbackReady && !phoneBusy()) {
                    PttLog.e { "Playback device setup failed on welcome; audio will not be heard" }
                }
                _state.update {
                    it.copy(
                        status = ConnectionStatus.Connected,
                        channel = message.channel,
                        offlineGroupReady = audioSettings.value.offlineGroupRecordingEnabled && tenant!=null && tenant in deliverySession?.groupEnabled?.value.orEmpty(),
                        peers = message.peers,
                        listeners = message.listeners.orEmpty(),
                        protocolVersion = message.protocolVersion,
                        nextEncoding = message.nextEncoding ?: if (message.protocolVersion == 1) "pcm16le" else null,
                        activeEncoding = null,
                        lastError = if (playbackReady || phoneBusy()) it.lastError else PLAYBACK_UNAVAILABLE,
                    )
                }
                PttLog.i { "Joined channel ${message.channel} as ${message.clientId} (${message.peers} peers)" }
            }

            is Floor -> handleFloor(message)

            is Peers -> _state.update { it.copy(peers = message.count, nextEncoding = message.nextEncoding ?: it.nextEncoding, listeners = message.listeners ?: it.listeners) }

            // Nothing to do with the contents: the keepalive has already counted the frame,
            // and that it arrived at all was the entire point of asking.
            Pong -> Unit

            is ProtocolError -> {
                PttLog.w { "Protocol error ${message.code}: ${message.message}" }
                if (message.code == ErrorCodes.FLOOR_BUSY ||
                    message.code == ErrorCodes.NOT_FLOOR_HOLDER
                ) {
                    // Either code is the server stating authoritatively that the floor is not
                    // ours: FLOOR_BUSY answers a request we never got, NOT_FLOOR_HOLDER arrives
                    // when we send audio it believes we do not hold the floor — a contradiction
                    // with our own transmitting state, and the server is the arbiter. Make sure
                    // we are not left half-transmitting or stranded on a pending request.
                    stopTransmit()
                    _state.update { it.copy(isRequestingFloor = false, isTransmitting = false) }
                }
                // A relay older than the keepalive answers `ping` with malformed_message. The
                // answer still proves the link is alive, which is what the probe wanted, and
                // "Unparseable control message" is not something a user can act on — so it
                // stays in the log above rather than going on a banner.
                if (message.code != ErrorCodes.MALFORMED_MESSAGE) {
                    _state.update { it.copy(lastError = message.message) }
                }
            }
        }
    }

    private suspend fun handleFloor(floor: Floor) {
        _state.update { it.copy(activeEncoding = floor.encoding.takeIf { floor.holderId != null }, nextEncoding = if (floor.holderId == null && it.protocolVersion == 2 && it.nextEncoding != null) floor.encoding else it.nextEncoding) }
        val heldByUs = floor.isSelf
        val heldBySomeone = floor.holderId != null
        if(heldBySomeone) { toneJob?.cancel();cancelMicrophoneTest();interruptDirectRx() }

        // The capture reads the same messages the state machine does — it is a second observer of
        // the floor, not a participant in granting it.
        val cfg = audioSettings.value
        val muted = !heldByUs && floor.holderId != null && cfg.ignoreSameName && floor.holderName?.trim()?.equals(cfg.displayName.trim(), ignoreCase = true) == true
        val audioFloor = if (muted) floor.copy(holderId = null, holderName = null) else floor
        val queuedRx = multiRx?.primaryFloor(_state.value.channel, audioFloor, _state.value.tenantId) == true
        if (!queuedRx) {
            val holder=audioFloor.holderId.takeUnless { heldByUs }
            val key=audioFloor.deliveryId ?: holder
            val source=LatestRadioReplay.Source(_state.value.tenantId,_state.value.channel)
            if(holder!=null && key!=null)latestReplay.begin(source,key,audioFloor.deliveryId)
            else latestReplay.finish(source)
            if(holder!=null && key!=lastAlertHolder)radioAlert(audioFloor.deliveryId,audioFloor.holderName)
            lastAlertHolder=key.takeIf { holder!=null }
            val cue = historyCapture.onFloor(audioFloor.holderId, audioFloor.holderName, heldByUs, _state.value.tenantId,
                _state.value.channel.takeIf { _state.value.tenantId != null }, deferred = phoneBusy() || cfg.doNotDisturb || _state.value.isRecordingDirect,
                deliveryId=audioFloor.deliveryId,deliveryStartedAtMs=audioFloor.deliveryStartedAtMs)
            if (cue && !phoneBusy() && !_state.value.automaticDnd && !_state.value.isTransmitting && !_state.value.isRequestingFloor && !_state.value.isRecordingDirect && player.prepare()) {
                stopHistoryPlayback()
                AudioConfig.broadcastStartBipFrames().forEach { player.play(it) }
            }
        } else historyCapture.onSessionClosed()

        if(heldByUs && (phoneBusy() || _state.value.phoneMode || _state.value.automaticDnd)){connection.send(TalkRelease);return}
        if (heldByUs && _state.value.isRequestingFloor) {
            // Taking the floor is also "answering" for the history's purposes: messages the user
            // replies to within the window leave the list — they were handled, not missed.
            if (!queuedRx && !cfg.doNotDisturb && _state.value.tenantId == null) historyCapture.onAnsweredBySelf()
            stopHistoryPlayback()
            // Accept only the outstanding request. A repeated or late grant after release must
            // not reopen the microphone or start another broadcast.
            _state.update {
                it.copy(
                    isTransmitting = true,
                    isRequestingFloor = false,
                    isFloorHeldByOther = false,
                    floorHolderName = floor.holderName,
                )
            }
            // VOX already owns an open microphone and sends its buffered audio at wire pace.
            if (!voxOwnsFloor.value) startTransmit(floor)
            else {
                val tenant=_state.value.tenantId
                val id=floor.deliveryId
                val created=floor.deliveryStartedAtMs
                if(deliverySession!=null && tenant!=null && id!=null && created!=null && floor.encoding in setOf("pcm16le","opus")) {
                    reliableVoxGrant.value=ReliableVoxGrant(tenant,_state.value.channel,id,created,floor.encoding)
                    reliableLiveId.value=id
                    reliableOnAir.value=true
                }
            }
        } else if (!heldByUs) {
            if (heldBySomeone) stopHistoryPlayback()
            stopTransmit()
            _state.update {
                it.copy(
                    isTransmitting = false,
                    isRequestingFloor = false,
                    isFloorHeldByOther = heldBySomeone,
                    floorHolderName = floor.holderName,
                )
            }
        }
    }

    private fun startTransmit(floor: Floor) {
        val tenant=_state.value.tenantId
        val id=floor.deliveryId
        val created=floor.deliveryStartedAtMs
        if(deliverySession!=null && tenant!=null && id!=null && created!=null && floor.encoding in setOf("pcm16le","opus")) {
            startReliableLiveCapture(tenant,_state.value.channel,id,created,floor.encoding)
            return
        }
        if (audioPumpJob?.isActive == true) return
        audioPumpJob = scope.launch {
            val broadcastStartBipEnabled = settingsProvider().broadcastStartBipEnabled
            if (!isActive) return@launch

            // The bip is a courtesy tone, not part of the floor grant: the server has already
            // handed us the floor by the time this runs, so a failed bip frame must not return
            // before recorder.start() below — doing that used to strand the transmission with the
            // floor granted and the microphone never opened, leaving every listener hearing
            // silence with no error anywhere. A dropped frame or two of tone is a much smaller
            // problem than a talker who cannot be heard at all, so a failure here only stops
            // sending the tone; it never cancels the real audio loop. Cancellation is different —
            // that still exits immediately, same as everywhere else in this method.
            if (broadcastStartBipEnabled) {
                for (bipFrame in AudioConfig.broadcastStartBipFrames()) {
                    if (!isActive) return@launch
                    if (!connection.sendAudio(bipFrame)) break
                }
            }
            if (!isActive) return@launch
            captureMutex.withLock {
                if (!isActive || !_state.value.isTransmitting) return@withLock
                val cfg=settingsProvider()
                val tx=TxAudioProcessor(cfg.txGainDb,cfg.txAgcEnabled)
                recorder.setMicrophoneSource(cfg.microphoneSource)
                recorder.setEchoCancellation(false)
                resetMicLevel()
                recorder.start()
                for (raw in recorder.frames) {
                    val chunk=tx.process(raw)
                    updateMicLevel(chunk)
                    // Manual PTT is authoritative: no tonal gate, attenuation, muting
                    // or feedback-triggered floor release for the entire transmission.
                    if (!isActive || !connection.sendAudio(chunk)) break
                    _txMeter.value = RadioAudioSample(chunk)
                }
            }
        }
    }

    /** The live transport is disposable; the recording is not. Never retarget it on reconnect. */
    private fun dropReliableRelay() {
        reliableOnAir.value=false
        _state.update { it.copy(isTransmitting=false,isRequestingFloor=false,isRecordingDirect=true) }
    }

    private fun startReliableLiveCapture(tenant:String, channel:Int, id:String, created:Long,encoding:String) {
        val service=deliverySession ?: return
        if(directCaptureJob?.isCompleted==false)return
        reliableLiveId.value=id
        reliableOnAir.value=true
        val stop=CompletableDeferred<Unit>()
        directCaptureStop=stop
        val job=scope.launch(start=CoroutineStart.LAZY) {
            var draft:LocalVoiceDraft?=null
            var preview:BestEffortLiveSender?=null
            var complete=true
            try {
                captureMutex.withLock {
                    if(stop.isCompleted)return@withLock
                    val local=withContext(NonCancellable){service.beginLiveGroupEncoded(tenant,channel,id,created,encoding)}
                    draft=local
                    if(stop.isCompleted)return@withLock
                    val sender=groupPreview(id,encoding)
                    preview=sender
                    complete=captureReliableFrames(local,stop,settingsProvider().broadcastStartBipEnabled) { packet,frame ->
                        sender.offer(packet)
                        updateMicLevel(frame);_txMeter.value=RadioAudioSample(frame)
                    }
                }
            } catch(e:CancellationException){complete=false;throw e}
            catch(e:Exception) {
                complete=false
                PttLog.w(e) { "Reliable group recording failed" }
                _state.update { it.copy(lastError="Local group recording failed") }
            } finally {
                withContext(NonCancellable) {
                    // Local finalization must not depend on the relay accepting another frame.
                    finalizeReliableDraft(draft,complete)
                    preview?.finish()
                    if(reliableOnAir.compareAndSet(true,false))withTimeoutOrNull(1000){connection.send(TalkRelease)}
                    lastLocalTx.value=TimeSource.Monotonic.markNow()
                    resetMicLevel();_txMeter.value=null
                    reliableLiveId.value=null
                    _state.update { it.copy(isTransmitting=false,isRequestingFloor=false,isRecordingDirect=false) }
                }
            }
        }
        directCaptureJob=job
        job.invokeOnCompletion {
            if(reliableLiveId.compareAndSet(id,null)) {
                reliableOnAir.value=false
                _state.update { it.copy(isTransmitting=false,isRequestingFloor=false,isRecordingDirect=false) }
            }
        }
        job.start()
    }

    private fun stopTransmit() {
        if(reliableLiveId.value!=null) {
            dropReliableRelay()
            return
        }
        _txMeter.value = null
        audioPumpJob?.cancel()
        audioPumpJob = null
        if (_state.value.isTransmitting) lastLocalTx.value = TimeSource.Monotonic.markNow()
        resetMicLevel()
        voxOwnsFloor.value = false
        voxManualHold.value = false
        // The VOX loop closes its own microphone in finally, before another path can open it.
        if (!voxCapturing.value && !_state.value.isRecordingDirect) recorder.stop()
    }

    private fun markFeedback() {
        feedbackAt.value = TimeSource.Monotonic.markNow()
        _feedbackBlocked.value = true
        PttLog.w { "Acoustic feedback detected; releasing talk floor" }
    }

    private fun voxAllowed(): Boolean {
        if(toneJob?.isActive==true)return false
        if(phoneBusy() || _state.value.phoneMode || _state.value.automaticDnd)return false
        if(microphoneTestOwner.value!=null) return false
        val s = _state.value
        val cfg = audioSettings.value
        if(reliableVoxGrant.value!=null) {
            // A granted burst can finish locally; no offline VOX trigger is allowed.
            return voxOwnsFloor.value && cfg.voxEnabled && (voxManualHold.value || cfg.voxBackground || foregroundProvider.isForeground())
        }
        if(s.directTarget!=null || s.isRecordingDirect || s.isReceivingDirect) return false
        // A manually held VOX floor must not be stopped by any acoustic gate.
        if (voxOwnsFloor.value && voxManualHold.value) return s.canTalk
        val blocked = cfg.antiFeedback && (feedbackAt.value?.elapsedNow()?.inWholeMilliseconds?.let { it < cfg.feedbackHoldMs } ?: false)
        _feedbackBlocked.value = blocked
        val remoteTail = cfg.antiFeedback && (lastLocalTx.value?.elapsedNow()?.inWholeMilliseconds?.let { it < cfg.feedbackHoldMs } ?: false)
        return cfg.voxEnabled && s.isConnected && s.canTalk && !blocked && !remoteTail &&
            (voxManualHold.value || multiRx?.state?.value?.busy != true) &&
            (cfg.voxBackground || foregroundProvider.isForeground()) &&
            !historyPlayback.isPlaying && s.historyPlayingId == null &&
            !((player as? EnhancingVoicePlayer)?.recentlyPlaying() ?: false) &&
            (lastLivePlayback.value?.elapsedNow()?.inWholeMilliseconds?.let { it >= 1500 } ?: true)
    }

    private fun manualFloorInUse(): Boolean =
        !voxOwnsFloor.value && (_state.value.isTransmitting || _state.value.isRequestingFloor || _state.value.isRecordingDirect)

    private suspend fun runVox() {
        while (kotlinx.coroutines.currentCoroutineContext().isActive && audioSettings.value.voxEnabled) {
            if (voxAllowed() && !manualFloorInUse()) {
                captureMutex.withLock {
                    if (voxAllowed() && !manualFloorInUse()) captureVox()
                }
            } else {
                val target = _state.value.directTarget
                if (target != null && directVoxAllowed(target, false)) captureMutex.withLock {
                    if (directVoxAllowed(target, false)) captureDirectVox(target)
                }
            }
            // Avoid repeatedly reopening a failed microphone or a channel that is still busy.
            delay(100)
        }
    }

    // Direct VOX owns the same microphone mutex as manual PTT, but never requests a group floor.
    private fun directVoxAllowed(target: DirectTarget, recording: Boolean): Boolean {
        if(toneJob?.isActive==true)return false
        val s = _state.value
        val cfg = audioSettings.value
        if (phoneBusy() || s.phoneMode || s.automaticDnd || microphoneTestOwner.value != null || deliverySession == null ||
            s.directTarget != target || target !in directContacts.value[target.tenantId].orEmpty() ||
            directCaptureJob?.isCompleted == false || !cfg.voxEnabled ||
            (!cfg.voxBackground && !foregroundProvider.isForeground() && !directVoxHeld.value) ||
            s.isTransmitting || s.isRequestingFloor || s.isReceivingDirect || s.isFloorHeldByOther ||
            multiRx?.state?.value?.busy == true || historyPlayback.isPlaying || s.historyPlayingId != null ||
            s.isRecordingDirect != recording || (recording && !directVoxActive.value)) return false
        val blocked = cfg.antiFeedback && (feedbackAt.value?.elapsedNow()?.inWholeMilliseconds?.let { it < cfg.feedbackHoldMs } ?: false)
        _feedbackBlocked.value = blocked
        return !blocked && !((player as? EnhancingVoicePlayer)?.recentlyPlaying() ?: false) &&
            (lastLivePlayback.value?.elapsedNow()?.inWholeMilliseconds?.let { it >= 1500 } ?: true) &&
            (recording || !cfg.antiFeedback || (lastLocalTx.value?.elapsedNow()?.inWholeMilliseconds?.let { it >= cfg.feedbackHoldMs } ?: true))
    }

    private suspend fun captureDirectVox(target: DirectTarget) {
        val service = deliverySession ?: return
        val detector = VoxActivity()
        val guard = FeedbackGuard(confirmFrames = 8)
        val buffer = VoxPreRoll()
        var draft: LocalVoiceDraft? = null
        var ownsRecording = false
        var captureComplete=true
        voxCapturing.value = true
        try {
            while(recorder.frames.tryReceive().isSuccess) Unit
            val initial = audioSettings.value
            val tx = TxAudioProcessor(initial.txGainDb, initial.txAgcEnabled)
            recorder.setMicrophoneSource(initial.microphoneSource)
            recorder.setEchoCancellation(initial.antiFeedback && initial.echoCancellation)
            resetMicLevel()
            recorder.start()
            while(currentCoroutineContext().isActive && recorder.captureError==null && directVoxAllowed(target, ownsRecording)) {
                val raw = withTimeoutOrNull(200) { recorder.frames.receiveCatching().getOrNull() } ?: break
                if (!directVoxAllowed(target, ownsRecording)) break
                if (raw.size != AudioConfig.FRAME_BYTES) continue
                val frame = tx.process(raw)
                _state.update { it.copy(voxListening = true) }
                updateMicLevel(frame)
                val cfg = audioSettings.value
                val finding = if (cfg.antiFeedback && !directVoxHeld.value) guard.inspect(frame) else null
                if (finding?.confirmed == true) { markFeedback(); break }
                val rejected = finding != null && (finding.tonal || (cfg.speechGate && !finding.speechLike))
                val speech = detector.observe(if (rejected) ByteArray(frame.size) else frame,
                    thresholdOverride.value ?: cfg.voxSensitivity, ownsRecording)
                val safe = if (rejected) ByteArray(frame.size) else if (finding != null) guard.suppress(frame, finding) else frame
                if (!ownsRecording) {
                    buffer.remember(safe)
                    if (!speech) continue
                    // Claim the recording atomically; a concurrent manual press or target change wins.
                    val before = _state.value
                    if (!directVoxAllowed(target,false) || before.directTarget != target ||
                        before.isRecordingDirect || before.isReceiving || before.isTransmitting || before.isRequestingFloor ||
                        !_state.compareAndSet(before,before.copy(isRecordingDirect=true))) break
                    ownsRecording = true
                    directVoxHeld.value = false
                    directVoxActive.value = true
                    withContext(NonCancellable) { draft = service.beginDirect(target) }
                    currentCoroutineContext().ensureActive()
                    if (!directVoxAllowed(target,true)) break
                    // Flush the bounded pre-roll to preserve the first syllable.
                    var accepted = true
                    while (directVoxAllowed(target,true)) {
                        val buffered = buffer.next() ?: break
                        if (withContext(NonCancellable){draft?.append(buffered)} != true) { accepted=false;captureComplete=false; break }
                    }
                    if (!accepted) {
                        _state.update { it.copy(lastError="Recording limit or storage capacity reached") }
                        break
                    }
                } else {
                    if (withContext(NonCancellable){draft?.append(safe)} != true) {
                        captureComplete=false
                        _state.update { it.copy(lastError="Recording limit or storage capacity reached") }
                        break
                    }
                }
                _state.update { it.copy(isDirectOnAir=draft?.isLive==true) }
                _txMeter.value = RadioAudioSample(safe)
                if (!directVoxHeld.value && detector.quietMs >= cfg.voxHangMs) break
            }
        } catch(e: CancellationException) { captureComplete=false;throw e }
        catch(e: Exception) {
            captureComplete=false
            PttLog.w(e) { "Direct VOX recording failed" }
            _state.update { it.copy(lastError="Local recording failed") }
        } finally {
            withContext(NonCancellable) {
                runCatching { recorder.stop() }
                if(recorder.captureError!=null)captureComplete=false
                if(!captureComplete && ownsRecording)_state.update { it.copy(lastError=recorder.captureError ?: "Recording incomplete; saved for recovery") }
                finalizeReliableDraft(draft,captureComplete)
                if (ownsRecording) {
                    directVoxActive.value=false
                    directVoxHeld.value=false
                    lastLocalTx.value=TimeSource.Monotonic.markNow()
                    _txMeter.value=null
                    _state.update { it.copy(isRecordingDirect=false,isDirectOnAir=false) }
                }
                while(recorder.frames.tryReceive().isSuccess) Unit
                voxCapturing.value=false
                resetMicLevel()
                _state.update { it.copy(voxListening=false) }
            }
        }
    }

    private suspend fun captureVox() {
        val detector = VoxActivity()
        val guard = FeedbackGuard(confirmFrames = 8)
        val buffer = VoxPreRoll()
        var requestedAt: kotlin.time.TimeMark? = null
        var sentBip = false
        var draft:LocalVoiceDraft?=null
        var preview:BestEffortLiveSender?=null
        var captureComplete=true
        suspend fun emit(frame:ByteArray):Boolean {
            val grant=reliableVoxGrant.value
            if(grant==null) return connection.sendAudio(frame)
            if(draft==null) draft=withContext(NonCancellable) {
                requireNotNull(deliverySession).beginLiveGroupEncoded(grant.tenant,grant.channel,grant.id,grant.created,grant.encoding)
            }
            val packet=withContext(NonCancellable){draft?.appendForLive(frame)}
            if(packet==null) {
                captureComplete=false
                _state.update { it.copy(lastError="Recording limit or storage capacity reached") }
                return false
            }
            if(preview==null)preview=groupPreview(grant.id,grant.encoding)
            preview?.offer(packet)
            return true
        }
        voxCapturing.value = true
        try {
            // Discard any tail left by the previous capture session.
            while (recorder.frames.tryReceive().isSuccess) Unit
            val initial=audioSettings.value
            val tx=TxAudioProcessor(initial.txGainDb,initial.txAgcEnabled)
            recorder.setMicrophoneSource(initial.microphoneSource)
            recorder.setEchoCancellation(initial.antiFeedback && initial.echoCancellation)
            resetMicLevel()
            recorder.start()
            while (kotlinx.coroutines.currentCoroutineContext().isActive && recorder.captureError==null && voxAllowed() && !manualFloorInUse()) {
                if (requestedAt != null && !voxOwnsFloor.value) break
                val raw = withTimeoutOrNull(200) { recorder.frames.receiveCatching().getOrNull() }
                // A receive, history playback, disconnect or manual request may have raced the read.
                if (!voxAllowed() || manualFloorInUse()) break
                if (requestedAt != null && !voxOwnsFloor.value) break
                if (raw == null) break
                if (raw.size != AudioConfig.FRAME_BYTES) continue
                val frame=tx.process(raw)
                _state.update { if (it.voxListening) it else it.copy(voxListening = true) }
                val cfg = audioSettings.value
                val transmitting = voxOwnsFloor.value && (_state.value.isTransmitting || reliableVoxGrant.value!=null)
                updateMicLevel(frame)
                val finding = if (cfg.antiFeedback && !voxManualHold.value) guard.inspect(frame) else null
                // Reject narrow-band tones immediately at the gate; a sustained tone triggers a hold.
                if (finding?.confirmed == true && !voxManualHold.value) {
                    markFeedback()
                    break
                }
                val rejected = finding != null && (finding.tonal || (cfg.speechGate && !finding.speechLike))
                val speech = detector.observe(if (rejected && !voxManualHold.value) ByteArray(frame.size) else frame,
                    thresholdOverride.value ?: cfg.voxSensitivity, transmitting)
                val safeFrame = if (finding != null) guard.suppress(frame, finding) else frame

                if (requestedAt == null) {
                    buffer.remember(if (rejected) ByteArray(frame.size) else safeFrame)
                    if (speech && requestFloor(automatic = true)) {
                        requestedAt = TimeSource.Monotonic.markNow()
                    }
                    continue
                }

                if (!voxOwnsFloor.value || (!transmitting && !_state.value.isRequestingFloor)) break
                if (!transmitting) {
                    if (requestedAt.elapsedNow().inWholeMilliseconds >= 1200 || !buffer.queue(safeFrame)) break
                    continue
                }
                if (!sentBip) {
                    sentBip = true
                    if (cfg.broadcastStartBipEnabled) {
                        for (bip in AudioConfig.broadcastStartBipFrames()) {
                            if (!voxAllowed() || !voxOwnsFloor.value || (!_state.value.isTransmitting && reliableVoxGrant.value==null)) break
                            if (!emit(bip)) break
                        }
                    }
                }
                if (!buffer.queue(safeFrame)) break
                val outgoing = buffer.next() ?: continue
                if (!voxAllowed() || !voxOwnsFloor.value || (!_state.value.isTransmitting && reliableVoxGrant.value==null)) break
                if (!emit(outgoing)) break
                _txMeter.value = RadioAudioSample(outgoing)
                // Allow the buffered end of the sentence to reach the receiver before release.
                if (!voxManualHold.value && detector.quietMs >= cfg.voxHangMs + buffer.delayMs) break
            }
            if (requestedAt != null && voxOwnsFloor.value) releaseTalk()
        } catch (e: CancellationException) {
            captureComplete=false
            throw e
        } catch (e: Exception) {
            captureComplete=false
            if (requestedAt != null && voxOwnsFloor.value) releaseTalk()
            PttLog.w(e) { "VOX capture failed; microphone will be retried" }
            delay(1000)
        } finally {
            runCatching { recorder.stop() }
                .onFailure { PttLog.w(it) { "Could not stop VOX capture" } }
            if(reliableVoxGrant.value!=null) withContext(NonCancellable) {
                if(recorder.captureError!=null)captureComplete=false
                if(captureComplete && draft!=null)while(true){val tail=buffer.next()?:break;if(!emit(tail))break}
                finalizeReliableDraft(draft,captureComplete)
                preview?.finish()
                if(reliableOnAir.compareAndSet(true,false)) withTimeoutOrNull(1000) { connection.send(TalkRelease) }
                reliableVoxGrant.value=null
                reliableLiveId.value=null
                voxOwnsFloor.value=false
                voxManualHold.value=false
                lastLocalTx.value=TimeSource.Monotonic.markNow()
                _txMeter.value=null
                _state.update { it.copy(isTransmitting=false,isRequestingFloor=false,isRecordingDirect=false) }
            }
            while (recorder.frames.tryReceive().isSuccess) Unit
            voxCapturing.value = false
            resetMicLevel()
            _state.update { if (it.voxListening) it.copy(voxListening = false) else it }
        }
    }

    private companion object {
        /**
         * Shown when the keepalive gives up. Plain words on purpose: the banner carries
         * transport strings verbatim, and the ones the stack produces for this
         * ("sent ping but didn't receive pong within 15000ms") describe the mechanism rather
         * than the situation.
         */
        const val RELAY_SILENT = "The relay stopped responding"

        /**
         * Shown when `player.prepare()` fails on `welcome`. Plain, user-actionable words on
         * purpose: this used to be entirely invisible — the socket connected, the UI showed a
         * normal "connected" state, and the user just heard nothing, with no distinction anywhere
         * between "the channel is quiet" and "playback is broken on this device". A banner is the
         * only signal that tells them the difference and that it is worth trying another device or
         * restarting rather than waiting for someone to talk.
         */
        const val PLAYBACK_UNAVAILABLE = "Audio playback is unavailable on this device"
    }

    /** Releases every native resource. Call from the owning service's `onDestroy`. */
    fun shutdown() {
        stop()
        stopKeepalive()
        eventJob?.cancel()
        eventJob = null
        playingIdJob?.cancel()
        playingIdJob = null
        // The Disconnected event may never come again, so close an in-flight record here too.
        historyCapture.onSessionClosed()
        stopHistoryPlayback()
        recorder.release()
        player.release()
    }
}
