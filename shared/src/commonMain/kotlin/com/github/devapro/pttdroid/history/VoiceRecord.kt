package com.github.devapro.pttdroid.history

import kotlinx.serialization.Serializable

/**
 * One received transmission recorded while the app was in the background.
 *
 * [fileName] is the name inside the history directory, not a full path — the path is the
 * [HistoryFileStorage] implementation's business, and this object survives being stored in
 * DataStore and restored on another build of the app data dir.
 */
@Serializable
data class VoiceRecord(
    val id: String,
    val fileName: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    /** The talker's display name as the relay reported it, or null if it never did. */
    val senderName: String? = null,
    /** Optional for backwards-compatible decoding of recordings created before tenants. */
    val tenantId: String? = null,
    val channel: Int? = null,
    /** Deferred by DND; cleared only after manual playback completes. */
    val unheard: Boolean = false,
    /** Reliable delivery metadata; absent in legacy recordings. */
    val delivery: VoiceDeliveryMetadata? = null,
    /** Provisional live capture, replaced by canonical deferred audio using the same ID. */
    val liveDeliveryId: String? = null,
    val receipt: VoiceDeliveryReceipt? = null,
    /** Local arrival time for deferred deliveries; absent in previous versions. */
    val receivedAtMs:Long?=null,
    /** Provisional live PCM was fully written and drained on this device. */
    val livePlaybackVerified:Boolean=false,
)

@Serializable
data class VoiceDeliveryMetadata(
    val messageId: String,
    val direction: String,
    val kind: String,
    val destination: String,
    val deviceId: String,
    val sha256: String,
    val slot: String? = null,
    val senderDeviceId: String? = null,
    val otherClassListened: Boolean = false,
    val listenedConfirmed: Boolean = false,
    /** Exact live audio was received and forwarded to the speaker; not an explicit playback ACK. */
    val livePlaybackUnverified: Boolean = false,
)

@Serializable data class VoiceSlotReceipt(val slot:String,val deliveredBy:String?=null,val deliveredAt:Long?=null,val listenedAt:Long?=null)
@Serializable data class VoiceDeliveryReceipt(val expiresAt:Long,val slots:List<VoiceSlotReceipt>)
