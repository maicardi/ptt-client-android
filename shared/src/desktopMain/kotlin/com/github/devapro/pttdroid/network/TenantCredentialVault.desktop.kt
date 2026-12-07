package com.github.devapro.pttdroid.network

import com.github.devapro.pttdroid.data.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Linux Secret Service only: never fall back to a cleartext credential in DataStore. */
internal actual object TenantCredentialVault {
    private val lock = Mutex()
    private fun command(action: String, purpose: String, value: String? = null): Pair<Boolean,String> {
        val args = mutableListOf("secret-tool", action)
        if (action == "store") args += "--label=Walkie Talkie tenant credential"
        args += listOf("application", "walkie-talkie", "relay", "ptt.0lim.it", "purpose", if (purpose == "device") "tenant-device-v1" else "tenant-$purpose")
        return runCatching {
            val p = ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            try {
                p.outputStream.use { if (value != null) it.write(value.encodeToByteArray()) }
                if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroyForcibly(); return false to "" }
                (p.exitValue() == 0) to p.inputStream.bufferedReader().use { it.readText().trim() }
            } finally { if (p.isAlive) p.destroyForcibly() }
        }.getOrDefault(false to "")
    }
    actual suspend fun read(repository: SettingsRepository, purpose: String): String? = withContext(Dispatchers.IO) {
        lock.withLock { command("lookup", purpose).let { (ok, value) -> value.takeIf { ok && it.isNotBlank() } } }
    }
    actual suspend fun store(repository: SettingsRepository, value: String, purpose: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock { command("store", purpose, value).first }
    }
    actual suspend fun remove(repository: SettingsRepository, purpose: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (command("lookup", purpose).first) check(command("clear", purpose).first) { "Unable to clear Secret Service credential" }
            Unit
        }
    }
}
