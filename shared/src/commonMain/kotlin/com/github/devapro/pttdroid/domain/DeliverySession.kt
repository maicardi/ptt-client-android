package com.github.devapro.pttdroid.domain

import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.history.VoiceRecord

/** Optional managed-relay delivery service; legacy/custom relays remain unchanged. */
interface DeliverySession {
    suspend fun sync(settings: AppSettings): List<VoiceRecord>
}
