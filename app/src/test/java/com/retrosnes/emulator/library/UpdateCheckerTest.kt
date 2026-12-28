package com.retrosnes.emulator.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun isRemoteNewerComparesSemanticVersions() {
        assertTrue(UpdateChecker.isRemoteNewer("v0.0.8", "0.0.7"))
        assertTrue(UpdateChecker.isRemoteNewer("v0.0.8-alpha", "0.0.7"))
        assertTrue(UpdateChecker.isRemoteNewer("0.1.0", "0.0.9"))
        assertFalse(UpdateChecker.isRemoteNewer("v0.0.7", "0.0.7"))
        assertFalse(UpdateChecker.isRemoteNewer("v0.0.6", "0.0.7"))
    }

    @Test
    fun selectApkDownloadUrlPicksMatchingAbiSplit() {
        val assets = listOf(
            "checksums.txt" to "https://example.com/checksums.txt",
            "SF-Pocket-v0.0.8-alpha-arm32.apk" to "https://example.com/arm32.apk",
            "SF-Pocket-v0.0.8-alpha-arm64.apk" to "https://example.com/arm64.apk"
        )
        assertEquals("https://example.com/arm64.apk", UpdateChecker.selectApkDownloadUrl(assets, is64Bit = true))
        assertEquals("https://example.com/arm32.apk", UpdateChecker.selectApkDownloadUrl(assets, is64Bit = false))
    }

    @Test
    fun selectApkDownloadUrlSupportsUniversalAndAvoidsWrongAbi() {
        val universal = listOf("SF-Pocket-v0.0.7-alpha.apk" to "https://example.com/universal.apk")
        assertEquals("https://example.com/universal.apk", UpdateChecker.selectApkDownloadUrl(universal, is64Bit = true))
        assertEquals("https://example.com/universal.apk", UpdateChecker.selectApkDownloadUrl(universal, is64Bit = false))

        val arm64Only = listOf("SF-Pocket-v0.0.8-arm64.apk" to "https://example.com/arm64.apk")
        assertEquals("https://example.com/arm64.apk", UpdateChecker.selectApkDownloadUrl(arm64Only, is64Bit = true))
        assertNull(UpdateChecker.selectApkDownloadUrl(arm64Only, is64Bit = false))

        val arm32Only = listOf("SF-Pocket-v0.0.8-armeabi-v7a.apk" to "https://example.com/arm32.apk")
        assertEquals("https://example.com/arm32.apk", UpdateChecker.selectApkDownloadUrl(arm32Only, is64Bit = false))
        assertNull(UpdateChecker.selectApkDownloadUrl(arm32Only, is64Bit = true))
    }
}
