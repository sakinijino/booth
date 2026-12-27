package com.sakinijino.booth

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class AndroidReleaseTest {
    private val sha = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val release = AndroidRelease("2.10.3", 3, sha)
    private fun json() = JSONObject("""{
        "tag_name":"v2.10.3","draft":false,"prerelease":false,
        "assets":[{"name":"Booth-macOS-arm64.dmg"},
            {"name":"Booth-Android.apk","state":"uploaded","size":3,"digest":"$sha"},
            {"name":"SHA256SUMS.txt"}]
    }""")

    @Test fun selectsOnlyTheStableAndroidAssetAndUsesWorkflowVersionOrder() {
        val parsed = AndroidRelease.parse(json())
        assertEquals(release, parsed)
        assertEquals(2_010_003L, parsed.code)
        assertTrue(parsed.code > release.copy(version = "2.9.999").code)
        assertTrue(parsed.code < release.copy(version = "3.0.0").code)
    }

    @Test fun ignoresUnpublishedBuildsAndInvalidVersionTags() {
        for (tag in listOf("2.0.4", "v2.0", "v2.0.3-rc1", "v2.00.1", "v2.1000.0", "v2100.0.1")) {
            assertThrows(IllegalArgumentException::class.java) { AndroidRelease.parse(json().put("tag_name", tag)) }
        }
        for (flag in listOf("prerelease", "draft")) {
            assertThrows(IllegalArgumentException::class.java) { AndroidRelease.parse(json().put(flag, true)) }
        }
    }

    @Test fun refusesIncompleteAmbiguousOrUnverifiableAssets() {
        for ((field, value) in listOf("state" to "open", "digest" to "", "size" to 0, "size" to 100_000_001)) {
            val obj = json()
            obj.getJSONArray("assets").getJSONObject(1).put(field, value)
            assertThrows(IllegalArgumentException::class.java) { AndroidRelease.parse(obj) }
        }
        val obj = json()
        val assets = obj.getJSONArray("assets")
        assets.put(assets.getJSONObject(1))
        assertThrows(IllegalArgumentException::class.java) { AndroidRelease.parse(obj) }
        assets.remove(3)
        assets.remove(1)
        assertThrows(NoSuchElementException::class.java) { AndroidRelease.parse(obj) }
    }

    @Test fun verifiesSizeAndShaBeforeAcceptingTheDownload() {
        val out = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        release.copyVerified("abc".byteInputStream(), out) { progress.add(it) }
        assertEquals("abc", out.toString())
        assertEquals(100, progress.last())
        for (bad in listOf("ab", "abc!", "abc".reversed())) {
            assertThrows(IllegalArgumentException::class.java) {
                release.copyVerified(bad.byteInputStream(), ByteArrayOutputStream()) {}
            }
        }
    }

    @Test fun automaticChecksWaitADayAndRecoverFromClockChanges() {
        val day = TimeUnit.DAYS.toMillis(1)
        assertTrue(checkDue(day, 0))
        assertFalse(checkDue(day * 2 - 1, day))
        assertTrue(checkDue(day * 2, day))
        assertTrue(checkDue(day, day + 1))
    }
}
