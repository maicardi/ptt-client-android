package com.github.devapro.pttdroid.network

/** Display hints only, never a serial number, hostname or hardware identifier. */
internal expect fun readLocalDeviceDescription(): DeviceDescription

fun localDeviceDescription(): DeviceDescription {
    val result = readLocalDeviceDescription()
    fun clean(value: String) = value.filterNot { it.isISOControl() }.trim().take(96)
    return result.copy(manufacturer = clean(result.manufacturer), model = clean(result.model))
}
