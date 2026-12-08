package com.github.devapro.pttdroid.desktop

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import com.github.devapro.pttdroid.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import com.github.devapro.pttdroid.ui.UpdateControls
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.util.Base64
import java.util.Properties

private fun updateLog(message: String) {
    System.err.println("[WalkieUpdate] ${java.time.Instant.now()} $message")
}

private fun updateError(error: Exception): String = when (error) {
    // Never print a signed redirect URL, HTTP body or request headers.
    is java.io.IOException -> error.javaClass.simpleName
    else -> error.javaClass.simpleName + ": " + error.message.orEmpty().replace(Regex("https?://\\S+"), "<URL>").take(180)
}

private const val REPO = "maicardi/ptt-client-android"
private const val PACKAGE = "walkietalkie"
private const val DEB = "Walkie-Talkie.deb"
private const val LIMIT = 512L * 1024 * 1024
private val hosts = setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
internal data class DesktopRelease(val tag: String, val version: String, val build: Long, val size: Long, val hash: String)
private data class DesktopInstall(val launcher: File, val version: String, val certificate: java.security.cert.Certificate)
private data class Downloaded(val dir: File, val deb: File, val sig: File)

internal fun parseDesktopRelease(element: JsonElement): DesktopRelease? = runCatching {
    val r = element.jsonObject
    if (r["draft"]?.jsonPrimitive?.booleanOrNull != false) return null
    val tag = r.getValue("tag_name").jsonPrimitive.content
    val b = Json.parseToJsonElement(r.getValue("body").jsonPrimitive.content).jsonObject
    val version = b.getValue("version").jsonPrimitive.content
    val build = b.getValue("build").jsonPrimitive.long
    val size = b.getValue("size").jsonPrimitive.long
    val hash = b.getValue("sha256").jsonPrimitive.content
    if (tag != "walkie-talkie-desktop-$build" || build !in 1..2100000000L ||
        b.getValue("packageName").jsonPrimitive.content != PACKAGE ||
        b.getValue("architecture").jsonPrimitive.content != "amd64" ||
        !version.matches(Regex("[0-9]+(\\.[0-9]+){3}")) || version.substringAfterLast('.') != build.toString() ||
        size !in 1..LIMIT || !hash.matches(Regex("[0-9a-f]{64}"))) return null
    val assets = r.getValue("assets").jsonArray.map { it.jsonObject }
    if (assets.count { it["name"]?.jsonPrimitive?.content == DEB && it["size"]?.jsonPrimitive?.longOrNull == size } != 1 ||
        assets.count { it["name"]?.jsonPrimitive?.content == "$DEB.sig" && (it["size"]?.jsonPrimitive?.longOrNull ?: 0) in 128..1024 } != 1) return null
    DesktopRelease(tag, version, build, size, hash)
}.getOrNull()

private object DesktopUpdater {
    private fun command(vararg args: String): String? {
        val p = ProcessBuilder(*args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }.trim()
        val result = p.waitFor()
        if (result != 0 && args.getOrNull(1) != "--compare-versions") {
            updateLog("Command ${File(args[0]).name} ${args.getOrNull(1).orEmpty()} exited with code $result")
        }
        return out.takeIf { result == 0 }
    }
    private fun newer(candidate: String, current: String): Boolean =
        command("/usr/bin/dpkg", "--compare-versions", candidate, "gt", current) != null

    fun installed(): DesktopInstall {
        updateLog("Checking installed package: $PACKAGE; OS=${System.getProperty("os.name")}; arch=${System.getProperty("os.arch")}")
        require(System.getProperty("os.name").startsWith("Linux", true) && System.getProperty("user.name") != "root") { "Requires Linux and a non-root session" }
        require(command("/usr/bin/dpkg", "--print-architecture") == "amd64") { "Unsupported architecture" }
        val version = requireNotNull(command("/usr/bin/dpkg-query", "-W", "-f=\${Version}", PACKAGE)) { "DEB not installed" }
        updateLog("Installed Debian version: $version")
        updateLog("Tools: pkexec=${File("/usr/bin/pkexec").canExecute()}, openssl=${File("/usr/bin/openssl").canExecute()}")
        val launchers = command("/usr/bin/dpkg-query", "-L", PACKAGE).orEmpty().lineSequence()
            .filter { it.startsWith("/opt/") && it.contains("/bin/") }
            .map(::File).filter { it.isFile && it.canExecute() && it.name.equals("WalkieTalkie", true) }.toList()
        val launcher = launchers.firstOrNull() ?: error("Installed WalkieTalkie launcher not found")
        updateLog("Launcher: ${launcher.path}")
        val props = Properties()
        requireNotNull(DesktopUpdater::class.java.getResourceAsStream("/desktop-update.properties")) { "Release certificate missing from this build" }.use { props.load(it) }
        val bytes = Base64.getDecoder().decode(props.getProperty("certificate"))
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream())
        require(cert.publicKey.algorithm == "RSA") { "Invalid release certificate" }
        updateLog("Embedded RSA release certificate loaded")
        return DesktopInstall(launcher, version, cert)
    }

    private fun connect(url: String): HttpURLConnection {
        var next = URL(url)
        repeat(5) {
            require(next.protocol == "https" && next.host in hosts && next.port in setOf(-1, 443) && next.userInfo == null)
            val conn = next.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("Cache-Control", "no-cache")
            conn.connectTimeout = 12_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", "Walkie-Talkie-Desktop-Updater")
            try {
                val status = conn.responseCode
                updateLog("HTTPS ${next.host}: HTTP $status")
                when (status) {
                    in setOf(301, 302, 303, 307, 308) -> {
                        next = URL(next, requireNotNull(conn.getHeaderField("Location")))
                        conn.disconnect()
                    }
                    200 -> return conn
                    else -> error("HTTP $status")
                }
            } catch (e: Exception) { conn.disconnect(); throw e }
        }
        error("Too many redirects")
    }
    private fun read(url: String, limit: Int): ByteArray {
        val conn = connect(url)
        try {
            return conn.inputStream.use { input ->
                val data = input.readNBytes(limit + 1)
                require(data.size <= limit)
                data
            }
        } finally { conn.disconnect() }
    }

    fun check(installed: DesktopInstall, controls: UpdateControls): DesktopRelease? {
        updateLog("Fetching GitHub releases for $REPO")
        val json = read("https://api.github.com/repos/$REPO/releases?per_page=100", 4 * 1024 * 1024)
        val rows = Json.parseToJsonElement(json.toString(Charsets.UTF_8)).jsonArray
        val candidates = rows.mapNotNull(::parseDesktopRelease)
        updateLog("Release feed: ${rows.size} entries, ${candidates.size} valid Linux DEB candidates")
        rows.forEach { row ->
            val tag = (row as? JsonObject)?.get("tag_name")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            if (tag.matches(Regex("walkie-talkie-desktop-[0-9]{1,10}")) && parseDesktopRelease(row) == null) {
                updateLog("Rejected Desktop release $tag: invalid metadata, package, architecture, size or signature asset")
            }
        }
        val latest = candidates.maxByOrNull { it.build } ?: error("No valid Desktop release found")
        controls.available.value = latest.version
        val available = newer(latest.version, installed.version)
        updateLog("Installed=${installed.version}; available=${latest.version}; updateRequired=$available")
        return latest.takeIf { available }
    }

    fun download(installed: DesktopInstall, release: DesktopRelease): Downloaded {
        val dir = Files.createTempDirectory("walkietalkie-update-").toFile()
        val deb = File(dir, DEB)
        val sig = File(dir, "$DEB.sig")
        try {
            updateLog("Downloading ${release.version}: ${release.size} bytes")
            val url = "https://github.com/$REPO/releases/download/${release.tag}"
            sig.writeBytes(read("$url/$DEB.sig", 1024))
            updateLog("Detached signature downloaded (${sig.length()} bytes)")
            val hash = MessageDigest.getInstance("SHA-256")
            val verifier = Signature.getInstance("SHA256withRSA").apply { initVerify(installed.certificate) }
            val conn = connect("$url/$DEB")
            var total = 0L
            var nextProgress = 10L
            try {
                conn.inputStream.use { input -> deb.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= release.size)
                        hash.update(buffer, 0, n)
                        verifier.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                        val percent = total * 100 / release.size
                        if (percent >= nextProgress) {
                            updateLog("Download $percent% ($total/${release.size} bytes)")
                            nextProgress = (percent / 10 + 1) * 10
                        }
                    }
                } }
            } finally { conn.disconnect() }
            require(total == release.size && hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == release.hash) { "DEB size or SHA-256 mismatch" }
            updateLog("SHA-256 and size verified")
            require(verifier.verify(sig.readBytes())) { "DEB RSA signature mismatch" }
            updateLog("RSA signature verified")
            require(command("/usr/bin/dpkg-deb", "-f", deb.path, "Package") == PACKAGE)
            require(command("/usr/bin/dpkg-deb", "-f", deb.path, "Architecture") == "amd64")
            require(command("/usr/bin/dpkg-deb", "-f", deb.path, "Version") == release.version && newer(release.version, installed.version))
            updateLog("DEB package name, architecture and version verified")
            return Downloaded(dir, deb, sig)
        } catch (e: Exception) { dir.deleteRecursively(); throw e }
    }

    // Only the fixed script is elevated. It copies into a root-owned directory, then verifies
    // the actual bytes that dpkg will consume against the pinned key and installed package.
    // Arguments are positional, never interpolated into shell commands.
    private val installScript = """
        set -eu
        umask 077
        work=§(/usr/bin/mktemp -d /tmp/walkietalkie-root.XXXXXXXX)
        trap '/usr/bin/rm -rf -- "§work"' EXIT
        /usr/bin/cp -- "§1" "§work/update.deb"
        /usr/bin/cp -- "§2" "§work/update.sig"
        printf '%s' "§3" | /usr/bin/base64 -d > "§work/pub.der"
        /usr/bin/openssl pkey -pubin -inform DER -in "§work/pub.der" -out "§work/pub.pem"
        /usr/bin/openssl dgst -sha256 -verify "§work/pub.pem" -signature "§work/update.sig" "§work/update.deb"
        test "§(/usr/bin/dpkg-deb -f "§work/update.deb" Package)" = walkietalkie
        test "§(/usr/bin/dpkg-deb -f "§work/update.deb" Architecture)" = "§(/usr/bin/dpkg --print-architecture)"
        version=§(/usr/bin/dpkg-deb -f "§work/update.deb" Version)
        current=§(/usr/bin/dpkg-query -W -f='§{Version}' walkietalkie)
        test "§version" = "§4"
        /usr/bin/dpkg --compare-versions "§version" gt "§current"
        /usr/bin/dpkg -i "§work/update.deb"
    """.trimIndent().replace('§', '$')

    fun install(installed: DesktopInstall, files: Downloaded, release: DesktopRelease): Boolean {
        require(File("/usr/bin/pkexec").canExecute() && File("/usr/bin/openssl").canExecute()) { "pkexec or openssl missing" }
        val key = Base64.getEncoder().encodeToString(installed.certificate.publicKey.encoded)
        updateLog("Requesting Polkit authorization for ${release.version}")
        val process = ProcessBuilder("/usr/bin/pkexec", "/bin/sh", "-c", installScript, "walkietalkie-update",
            files.deb.absolutePath, files.sig.absolutePath, key, release.version)
            .redirectErrorStream(true).start()
        process.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { line -> updateLog("Installer: " + line.replace(Regex("https?://\\S+"), "<URL>").take(500)) }
        }
        val result = process.waitFor()
        updateLog("Installer exit code: $result")
        return result == 0
    }

    fun restart(installed: DesktopInstall) {
        // This helper runs with the existing user's UID. Wait for the old JVM to exit before
        // opening the new launcher, so DataStore and radio sessions are not duplicated.
        val script = "while /bin/kill -0 \"\$1\" 2>/dev/null; do /bin/sleep 1; done; exec \"\$2\""
        updateLog("Installation successful; scheduling restart as current user")
        ProcessBuilder("/bin/sh", "-c", script, "walkietalkie-restart",
            ProcessHandle.current().pid().toString(), installed.launcher.absolutePath)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    }
}

@Composable
internal fun DesktopUpdatePrompt(repository: SettingsRepository, controls: UpdateControls, childMode: Boolean, busy: Boolean, exit: () -> Unit) {
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf<DesktopInstall?>(null) }
    var release by remember { mutableStateOf<DesktopRelease?>(null) }
    var files by remember { mutableStateOf<Downloaded?>(null) }
    var running by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val italian = java.util.Locale.getDefault().language == "it"
    fun tr(it: String, en: String) = if (italian) it else en
    LaunchedEffect(childMode) {
        if (childMode || repository.settings.first().childMode) {
            updateLog("Update checks disabled in child mode")
            return@LaunchedEffect
        }
        controls.request.collectLatest { request ->
            if (request != 0) { dismissed = false; updateLog("Manual update check requested") }
            while (true) {
                updateLog("Starting update check")
                controls.status.value = "checking"
                controls.detail.value = ""
                try {
                    val result = withContext(Dispatchers.IO) {
                        val local = DesktopUpdater.installed()
                        controls.installed.value = local.version
                        local to DesktopUpdater.check(local, controls)
                    }
                    installed = result.first
                    val found = result.second
                    if (found != null && found.build != release?.build) dismissed = false
                    if (!running && files == null) release = found
                    controls.status.value = if (found == null) "current" else "available"
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    controls.status.value = "error"
                    controls.detail.value = e.javaClass.simpleName + ": " + e.message.orEmpty().take(180)
                    updateLog("Check failed: " + updateError(e))
                }
                updateLog("Next automatic check in 5 minutes")
                delay(300_000)
            }
        }
    }
    val local = installed ?: return
    val candidate = release ?: return
    LaunchedEffect(candidate.build, childMode, dismissed, busy, installing) {
        updateLog(when {
            childMode -> "Update prompt suppressed: child mode"
            dismissed -> "Update prompt dismissed"
            busy && !installing -> "Update prompt deferred: radio busy"
            else -> "Showing update prompt for ${candidate.version}"
        })
    }
    if (childMode || dismissed || (busy && !installing)) return
    AlertDialog(
        onDismissRequest = { if (!running) {
            files?.dir?.deleteRecursively()
            files = null
            dismissed = true
        } },
        title = { Text(tr("Aggiornamento Walkie Talkie", "Walkie Talkie update")) },
        text = { Text(when {
            installing -> tr("Autenticazione amministratore e installazione in corso…", "Administrator authentication and installation…")
            running -> tr("Download e verifica della firma…", "Downloading and verifying signature…")
            failed -> tr("Aggiornamento non riuscito o annullato. Riprova.", "Update failed or was cancelled. Retry.")
            files != null -> tr("Pacchetto verificato. Installa con autorizzazione amministratore e riavvia.", "Package verified. Install with administrator authorization and restart.")
            else -> tr("Disponibile la versione ${candidate.version}.", "Version ${candidate.version} is available.")
        }) },
        confirmButton = {
            TextButton(enabled = !running && !busy, onClick = {
                val verified = files
                failed = false
                running = true
                installing = verified != null
                scope.launch {
                    try {
                        if (repository.settings.first().childMode) return@launch
                        if (verified == null) {
                            files = withContext(Dispatchers.IO) { DesktopUpdater.download(local, candidate) }
                        } else {
                            val success = withContext(Dispatchers.IO) { DesktopUpdater.install(local, verified, candidate) }
                            if (!success) { failed = true; return@launch }
                            verified.dir.deleteRecursively()
                            files = null
                            DesktopUpdater.restart(local)
                            exit()
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { failed = true; updateLog("Update failed: " + updateError(e)) }
                    finally { running = false; installing = false }
                }
            }) { Text(if (files == null) tr("Scarica", "Download") else tr("Installa e riavvia", "Install and restart")) }
        },
        dismissButton = { TextButton(enabled = !running, onClick = {
            files?.dir?.deleteRecursively()
            files = null
            dismissed = true
        }) { Text(tr("Più tardi", "Later")) } }
    )
}
