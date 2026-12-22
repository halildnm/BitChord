package com.music.bitchord

import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.AppUpdateNotifier
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateNotifierTest {

    @Test
    fun fourPartForkVersionBeatsEarlierBaseAndPrereleaseBuilds() {
        assertTrue(AppUpdateChecker.isNewer("1.11.1.3", "1.11.1"))
        assertTrue(AppUpdateChecker.isNewer("1.11.1.3", "1.11.1-taste.1"))
        assertTrue(AppUpdateChecker.isNewer("1.11.1.3", "1.11.1-taste.2"))
        assertTrue(AppUpdateChecker.isNewer("1.11.1.4", "1.11.1.3"))
        assertTrue(AppUpdateChecker.isNewer("1.12.0", "1.11.1.3"))

        assertFalse(AppUpdateChecker.isNewer("1.11.1.3", "1.11.1.3"))
        assertFalse(AppUpdateChecker.isNewer("1.11.1.2", "1.11.1.3"))
        assertFalse(AppUpdateChecker.isNewer("1.11.1", "1.11.1.3"))
    }

    @Test
    fun cachedApkRetentionKeepsNewerPreDownloadedAndPartialFilesOnly() {
        assertEquals("1.11.1.4", AppUpdateChecker.versionFromApkFileName("bitchord-1.11.1.4.apk"))
        assertNull(AppUpdateChecker.versionFromApkFileName("bitchord-1.11.1.4.apk.part"))
        assertNull(AppUpdateChecker.versionFromApkFileName("random.tmp"))

        assertTrue(AppUpdateChecker.shouldKeepCachedUpdateFile("bitchord-1.11.1.4.apk", "1.11.1.3"))
        assertTrue(AppUpdateChecker.shouldKeepCachedUpdateFile("bitchord-1.11.1.4.apk.part", "1.11.1.3"))
        assertFalse(AppUpdateChecker.shouldKeepCachedUpdateFile("bitchord-1.11.1.3.apk", "1.11.1.3"))
        assertFalse(AppUpdateChecker.shouldKeepCachedUpdateFile("bitchord-1.11.1.apk", "1.11.1.3"))
        assertFalse(AppUpdateChecker.shouldKeepCachedUpdateFile("stale.tmp", "1.11.1.3"))
    }

    @Test
    fun notificationDeduplicationUpgradesOnceToReadyAndNeverSpams() {
        assertTrue(AppUpdateNotifier.shouldPostNotification("1.11.1.4", false, null, null))
        assertFalse(AppUpdateNotifier.shouldPostNotification("1.11.1.4", false, "1.11.1.4", null))
        // Once Wi-Fi pre-download finishes, upgrade the notification once to "ready".
        assertTrue(AppUpdateNotifier.shouldPostNotification("1.11.1.4", true, "1.11.1.4", null))
        assertFalse(AppUpdateNotifier.shouldPostNotification("1.11.1.4", true, "1.11.1.4", "1.11.1.4"))
        assertFalse(AppUpdateNotifier.shouldPostNotification("1.11.1.4", false, "1.11.1.4", "1.11.1.4"))
        // A newer release notifies again cleanly.
        assertTrue(AppUpdateNotifier.shouldPostNotification("1.11.1.5", false, "1.11.1.4", "1.11.1.4"))
        assertTrue(AppUpdateNotifier.shouldPostNotification("1.11.1.5", true, "1.11.1.4", "1.11.1.4"))
    }

    @Test
    fun releaseAssetSelectorMatchesCustomWorkflowFourPartFilenames() {
        val release = Json.parseToJsonElement(
            """
            {"assets":[
              {"name":"BitChord-v1.11.1.3.apk","browser_download_url":"https://x/universal","state":"uploaded","size":90},
              {"name":"BitChord-v1.11.1.3_arm64-v8a.apk","browser_download_url":"https://x/arm64","state":"uploaded","size":50}
            ]}
            """.trimIndent(),
        ).jsonObject

        val arm64 = AppUpdateChecker.selectUpdateApk(release, listOf("arm64-v8a", "armeabi-v7a"), "BitChord-")
        assertEquals("BitChord-v1.11.1.3_arm64-v8a.apk", arm64?.name)

        val fallback = AppUpdateChecker.selectUpdateApk(release, listOf("x86_64"), "BitChord-")
        assertEquals("BitChord-v1.11.1.3.apk", fallback?.name)
    }
}
