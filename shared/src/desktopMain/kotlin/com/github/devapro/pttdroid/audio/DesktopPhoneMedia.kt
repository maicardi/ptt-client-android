@file:OptIn(io.ktor.utils.io.ExperimentalKtorApi::class)
package com.github.devapro.pttdroid.audio

import com.github.devapro.pttdroid.domain.PhoneMedia
import com.github.devapro.pttdroid.domain.PhoneMediaFactory
import com.github.devapro.pttdroid.domain.PhoneSignal
import io.ktor.client.webrtc.JvmWebRtc
import io.ktor.client.webrtc.WebRtcClient

internal class DesktopPhoneMediaFactory:PhoneMediaFactory {
    override suspend fun open(config:PhoneSignal):PhoneMedia =
        KtorPhoneMedia.open(config,DesktopPhoneRoute){WebRtcClient(JvmWebRtc)}
}
