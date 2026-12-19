package com.github.devapro.pttdroid.audio

import kotlinx.coroutines.flow.StateFlow

internal interface PhoneAudioRoute {
    val failed:StateFlow<Boolean>
    fun speaker(value:Boolean)
    fun close()
}
