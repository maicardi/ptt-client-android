package com.github.devapro.pttdroid.network

import android.os.Build

internal actual fun readLocalDeviceDescription(): DeviceDescription =
    DeviceDescription("Android", Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty())
