package com.github.devapro.pttdroid

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import com.github.devapro.pttdroid.ui.UpdateControls
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val REPO = "maicardi/ptt-client-android"
private const val MAX_APK = 200L * 1024 * 1024
private const val APK_NAME = "Walkie-Talkie.apk"
private val allowedHosts = setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
internal data class AndroidRelease(val code: Long, val name: String, val sha: String, val size: Long, val tag: String)

/** Only the dedicated, published universal release channel is accepted. */
internal fun parseAndroidRelease(json: String, installed: Long, packageName: String): AndroidRelease? = runCatching {
    val release = Json.parseToJsonElement(json).jsonObject
    if (release["draft"]?.jsonPrimitive?.booleanOrNull == true ||
        release["prerelease"]?.jsonPrimitive?.booleanOrNull == true) return null
    val tag = release.getValue("tag_name").jsonPrimitive.content
    val manifest = Json.parseToJsonElement(release.getValue("body").jsonPrimitive.content).jsonObject
    val code = manifest.getValue("versionCode").jsonPrimitive.long
    val size = manifest.getValue("size").jsonPrimitive.long
    val sha = manifest.getValue("sha256").jsonPrimitive.content
    if (manifest.getValue("packageName").jsonPrimitive.content != packageName || tag != "walkie-talkie-update-$code" ||
        code <= installed || code !in 1..2100000000L || size !in 1..MAX_APK || !sha.matches(Regex("[0-9a-f]{64}"))) return null
    if (release.getValue("assets").jsonArray.count { element ->
        val asset = element.jsonObject
        asset["name"]?.jsonPrimitive?.content == APK_NAME && asset["size"]?.jsonPrimitive?.longOrNull == size
    } != 1) return null
    AndroidRelease(code, manifest.getValue("versionName").jsonPrimitive.content.take(64), sha, size, tag)
}.getOrNull()

private object AndroidUpdater {
    private fun connect(url: String): HttpURLConnection {
        var next = URL(url)
        repeat(5) {
            require(next.protocol == "https" && next.host in allowedHosts && next.port in setOf(-1, 443) && next.userInfo == null)
            val conn = next.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("Cache-Control", "no-cache")
            conn.connectTimeout = 12_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", "Walkie-Talkie-Android-Updater")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            try {
                val status = conn.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    next = URL(next, requireNotNull(conn.getHeaderField("Location")))
                    conn.disconnect()
                } else {
                    if (status != 200) throw java.io.IOException("HTTP $status")
                    return conn
                }
            } catch (e: Exception) {
                conn.disconnect()
                throw e
            }
        }
        error("Too many redirects")
    }

    @Suppress("DEPRECATION")
    private fun code(info: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signatures(info: PackageInfo): Set<String> {
        val values = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        return values.orEmpty().map { signature -> sha256(signature.toByteArray()) }.toSet()
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }

    @Suppress("DEPRECATION")
    suspend fun check(context: Context, controls: UpdateControls): AndroidRelease? = withContext(Dispatchers.IO) {
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        controls.installed.value = "${installed.versionName} (${code(installed)})"
        val conn = connect("https://api.github.com/repos/$REPO/releases/latest")
        try {
            val raw = conn.inputStream.use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    require(out.size() + count <= 256 * 1024)
                    out.write(buffer, 0, count)
                }
                out.toString("UTF-8")
            }
            val candidate = parseAndroidRelease(raw, 0, context.packageName) ?: error("Invalid Android release metadata")
            controls.available.value = "${candidate.name} (${candidate.code})"
            candidate.takeIf { it.code > code(installed) }
        } finally { conn.disconnect() }
    }

    @Suppress("DEPRECATION")
    suspend fun download(context: Context, release: AndroidRelease): File = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, "updates").apply { mkdirs() }
        val tmp = File.createTempFile("update-", ".apk", folder)
        val apk = File(folder, APK_NAME)
        try {
            val conn = connect("https://github.com/$REPO/releases/download/${release.tag}/$APK_NAME")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            try {
                conn.inputStream.use { input -> tmp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= release.size)
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                } }
            } finally { conn.disconnect() }
            require(total == release.size && digest.digest().hex() == release.sha)
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val installed = pm.getPackageInfo(context.packageName, flags)
            val candidate = requireNotNull(pm.getPackageArchiveInfo(tmp.absolutePath, flags))
            require(candidate.packageName == context.packageName && code(candidate) == release.code && code(candidate) > code(installed))
            val currentSigners = signatures(installed)
            require(currentSigners.isNotEmpty() && signatures(candidate) == currentSigners)
            if (apk.exists()) check(apk.delete())
            check(tmp.renameTo(apk))
            apk
        } finally { tmp.delete() }
    }

    fun install(context: Context, apk: File) {
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
}

/** Foreground-only check, no credentials sent and no silent install. Never interrupt child mode or radio activity. */
@Composable
internal fun AndroidUpdatePrompt(activity: ComponentActivity, controls: UpdateControls, childMode: Boolean, radioBusy: Boolean) {
    if (BuildConfig.DEBUG || BuildConfig.EXPERIMENTAL_ANDROID6) return
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<AndroidRelease?>(null) }
    var dismissed by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var file by remember { mutableStateOf<File?>(null) }
    LaunchedEffect(childMode) {
        if (childMode) return@LaunchedEffect
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            controls.request.collectLatest { request ->
                if (request != 0) dismissed = false
                while (true) {
                    controls.status.value = "checking"
                    controls.detail.value = ""
                    try {
                        val found = AndroidUpdater.check(activity, controls)
                        if (found != null && found.code != release?.code) { dismissed = false; file = null }
                        if (!downloading && file == null) release = found
                        controls.status.value = if (found == null) "current" else "available"
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        controls.status.value = "error"
                        controls.detail.value = e.javaClass.simpleName + ": " + e.message.orEmpty().take(180)
                        android.util.Log.w("WalkieUpdate", "Update check failed", e)
                    }
                    delay(300_000)
                }
            }
        }
    }
    val candidate = release ?: return
    if (childMode || radioBusy || dismissed) return
    AlertDialog(
        onDismissRequest = { if (!downloading) dismissed = true },
        title = { Text(stringResource(R.string.update_available)) },
        text = { Text(when {
            downloading -> stringResource(R.string.update_downloading)
            failed -> stringResource(R.string.update_failed)
            file != null -> stringResource(R.string.update_ready)
            else -> stringResource(R.string.update_message, candidate.name, candidate.code)
        }) },
        confirmButton = {
            TextButton(enabled = !downloading, onClick = {
                failed = false
                val downloaded = file
                if (downloaded != null && downloaded.isFile) {
                    try { AndroidUpdater.install(activity, downloaded) } catch (_: Exception) { failed = true }
                } else {
                    downloading = true
                    scope.launch {
                        try { file = AndroidUpdater.download(activity, candidate) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { failed = true }
                        finally { downloading = false }
                    }
                }
            }) { Text(stringResource(if (file != null) R.string.update_install else R.string.update_download)) }
        },
        dismissButton = { TextButton(enabled = !downloading, onClick = { dismissed = true }) { Text(stringResource(R.string.update_later)) } }
    )
}
