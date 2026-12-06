package com.github.devapro.pttdroid.network

import com.github.devapro.pttdroid.data.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Linux Secret Service; no fallback to storing a PIN in plaintext. */
internal actual object ChannelPinVault {
    private fun command(action: String, channel: Int, input: String? = null): Pair<Boolean,String> {
        val args = mutableListOf("secret-tool", action)
        if (action == "store") args += "--label=Walkie Talkie channel $channel"
        args += listOf("application", "walkie-talkie-family", "relay", "ptt.0lim.it", "channel", channel.toString())
        return runCatching {
            val p = ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            try {
                p.outputStream.use { if (input != null) it.write(input.encodeToByteArray()) }
                if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroyForcibly(); return false to "" }
                (p.exitValue() == 0) to p.inputStream.bufferedReader().use { it.readText().trim() }
            } finally { if (p.isAlive) p.destroyForcibly() }
        }.getOrDefault(false to "")
    }
    actual suspend fun read(channel: Int, repository: SettingsRepository): String? = withContext(Dispatchers.IO) {
        if (repository.readChannelPinBlob(channel) != "secret-service") return@withContext null
        val (ok, pin) = command("lookup", channel)
        pin.takeIf { ok && it.length == 4 && it.all { c -> c in '0'..'9' } }
    }
    actual suspend fun store(channel: Int, pin: String, repository: SettingsRepository): Boolean = withContext(Dispatchers.IO) {
        val ok = command("store", channel, pin).first
        repository.writeChannelPinBlob(channel, if (ok) "secret-service" else null)
        ok
    }
    actual suspend fun remove(channel: Int, repository: SettingsRepository) = withContext(Dispatchers.IO) {
        if (repository.readChannelPinBlob(channel) == "secret-service") command("clear", channel)
        repository.writeChannelPinBlob(channel, null)
    }
}
