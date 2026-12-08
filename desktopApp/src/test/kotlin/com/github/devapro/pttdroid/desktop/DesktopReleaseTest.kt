package com.github.devapro.pttdroid.desktop

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DesktopReleaseTest {
    private fun release(build: Long = 1000100, version: String = "1.0.3.$build",
        tag: String = "walkie-talkie-desktop-$build", pkg: String = "walkietalkie",
        architecture: String = "amd64", size: Long = 1234L, hash: String = "a".repeat(64),
        signature: Boolean = true, draft: Boolean = false): JsonElement = buildJsonObject {
        put("tag_name", tag)
        put("draft", draft)
        put("body", buildJsonObject {
            put("version", version); put("build", build); put("packageName", pkg)
            put("architecture", architecture); put("size", size); put("sha256", hash)
        }.toString())
        putJsonArray("assets") {
            add(buildJsonObject { put("name", "Walkie-Talkie.deb"); put("size", size) })
            if (signature) add(buildJsonObject { put("name", "Walkie-Talkie.deb.sig"); put("size", 512) })
        }
    }

    @Test fun dedicatedDesktopRelease() {
        assertEquals("1.0.3.1000100", parseDesktopRelease(release())?.version)
        assertNull(parseDesktopRelease(release(tag = "walkie-talkie-update-1000100")))
        assertNull(parseDesktopRelease(release(version = "1.0.3.1000101")))
        assertNull(parseDesktopRelease(release(pkg = "other")))
        assertNull(parseDesktopRelease(release(architecture = "arm64")))
        assertNull(parseDesktopRelease(release(draft = true)))
    }

    @Test fun malformedOrUnsignedMetadataRejected() {
        assertNull(parseDesktopRelease(release(signature = false)))
        assertNull(parseDesktopRelease(release(hash = "invalid")))
        assertNull(parseDesktopRelease(release(size = 513L * 1024 * 1024)))
        assertNull(parseDesktopRelease(release(size = 0)))
        assertNull(parseDesktopRelease(Json.parseToJsonElement("{}")))
    }
}
