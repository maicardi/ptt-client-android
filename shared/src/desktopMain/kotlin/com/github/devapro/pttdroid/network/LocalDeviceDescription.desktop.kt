package com.github.devapro.pttdroid.network

import java.io.File

private fun dmiValue(name: String): String = runCatching {
    File("/sys/class/dmi/id/$name").bufferedReader().use { reader ->
        reader.readLine().orEmpty().trim().take(96)
    }
}.getOrDefault("").takeUnless {
    it.lowercase() in setOf("to be filled by o.e.m.", "default string", "system product name", "system manufacturer", "not specified", "unknown", "none", "n/a")
}.orEmpty()

internal actual fun readLocalDeviceDescription(): DeviceDescription {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    val platform = when {
        "linux" in os -> "Linux"
        "windows" in os -> "Windows"
        "mac" in os -> "macOS"
        else -> "Desktop"
    }
    return if (platform == "Linux") DeviceDescription(platform, dmiValue("sys_vendor"),
        dmiValue("product_name").ifBlank { System.getProperty("os.arch").orEmpty() })
    else DeviceDescription(platform, model = System.getProperty("os.arch").orEmpty())
}
