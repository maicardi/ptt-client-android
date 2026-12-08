package com.github.devapro.pttdroid

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AndroidReleaseTest {
    private val pkg = "com.github.maicardi.walkietalkie.family"
    private val digest = "a".repeat(64)
    private fun release(code: Long = 1000100, packageName: String = pkg,
        tag: String = "walkie-talkie-update-$code", sha: String = digest,
        size: Long = 1234, assetSize: Long = size, draft: Boolean = false, prerelease: Boolean = false,
        assetName: String = "Walkie-Talkie.apk"): String {
        val body = buildJsonObject {
            put("versionCode", code); put("versionName", "1.0"); put("packageName", packageName)
            put("sha256", sha); put("size", size)
        }
        return buildJsonObject {
            put("tag_name", tag); put("draft", draft); put("prerelease", prerelease)
            put("body", body.toString())
            putJsonArray("assets") { add(buildJsonObject { put("name", assetName); put("size", assetSize) }) }
        }.toString()
    }

    @Test fun onlyNewerDedicatedUniversalReleaseAccepted() {
        val parsed = parseAndroidRelease(release(), 1000099, pkg)
        assertEquals(1000100L, parsed?.code)
        assertEquals(digest, parsed?.sha)
        assertNull(parseAndroidRelease(release(), 1000100, pkg))
        assertNull(parseAndroidRelease(release(), 1000101, pkg))
        assertNull(parseAndroidRelease(release(tag = "v1.0"), 1, pkg))
        assertNull(parseAndroidRelease(release(packageName = "another.package"), 1, pkg))
        assertNull(parseAndroidRelease(release(draft = true), 1, pkg))
        assertNull(parseAndroidRelease(release(prerelease = true), 1, pkg))
    }

    @Test fun rejectsMalformedOrOversizedManifestAndWrongAsset() {
        assertNull(parseAndroidRelease("not json", 1, pkg))
        assertNull(parseAndroidRelease("{}", 1, pkg))
        assertNull(parseAndroidRelease(release(sha = "invalid"), 1, pkg))
        assertNull(parseAndroidRelease(release(size = 0), 1, pkg))
        assertNull(parseAndroidRelease(release(size = 201L * 1024 * 1024), 1, pkg))
        assertNull(parseAndroidRelease(release(assetSize = 1235), 1, pkg))
        assertNull(parseAndroidRelease(release(assetName = "private.tar.gz.gpg"), 1, pkg))
    }
}
