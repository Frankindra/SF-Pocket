package com.retrosnes.emulator.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalSaveMirrorTest {

    @Test
    fun shouldCopyWhenDestinationMissingOrEmpty() {
        assertTrue(
            CartridgeManager.shouldCopyToDestination(
                srcLen = 1024L,
                srcModifiedMs = 10_000L,
                dstExists = false,
                dstLen = 0L,
                dstModifiedMs = 0L
            )
        )
        assertTrue(
            CartridgeManager.shouldCopyToDestination(
                srcLen = 1024L,
                srcModifiedMs = 10_000L,
                dstExists = true,
                dstLen = 0L,
                dstModifiedMs = 20_000L
            )
        )
    }

    @Test
    fun shouldSkipEmptySourceOrOlderSource() {
        assertFalse(
            CartridgeManager.shouldCopyToDestination(
                srcLen = 0L,
                srcModifiedMs = 50_000L,
                dstExists = false,
                dstLen = 0L,
                dstModifiedMs = 0L
            )
        )
        assertFalse(
            CartridgeManager.shouldCopyToDestination(
                srcLen = 1024L,
                srcModifiedMs = 10_000L,
                dstExists = true,
                dstLen = 1024L,
                dstModifiedMs = 20_000L
            )
        )
    }

    @Test
    fun shouldCopyWhenNewerOrSizeChangedAtSameTime() {
        assertTrue(
            CartridgeManager.shouldCopyToDestination(
                srcLen = 2048L,
                srcModifiedMs = 25_000L,
                dstExists = true,
                dstLen = 2048L,
                dstModifiedMs = 20_000L
            )
        )
        assertTrue(
            CartridgeManager.shouldCopyToDestination(
                srcLen = 2048L,
                srcModifiedMs = 20_000L,
                dstExists = true,
                dstLen = 1024L,
                dstModifiedMs = 20_000L
            )
        )
    }

    @Test
    fun is3dsSaveCandidateExcludesExtdataAndTempFiles() {
        assertTrue(
            CartridgeManager.is3dsSaveCandidate(
                "/000000/000000/title/00040000/001b5100/data/00000001/main",
                "main"
            )
        )
        assertFalse(
            CartridgeManager.is3dsSaveCandidate(
                "/000000/000000/extdata/00000000/00001b51/user/cache",
                "cache"
            )
        )
        assertFalse(
            CartridgeManager.is3dsSaveCandidate(
                "/000000/000000/title/00040000/001b5100/data/00000001/main.bak",
                "main.bak"
            )
        )
    }

    @Test
    fun ignoredScanDirsSkipsNonRomFoldersButKeepsConsoles() {
        assertTrue("saves" in CartridgeManager.IGNORED_SCAN_DIRS)
        assertTrue("states" in CartridgeManager.IGNORED_SCAN_DIRS)
        assertTrue("bios" in CartridgeManager.IGNORED_SCAN_DIRS)
        assertTrue("shaders" in CartridgeManager.IGNORED_SCAN_DIRS)
        assertTrue("covers" in CartridgeManager.IGNORED_SCAN_DIRS)
        assertFalse("n3ds" in CartridgeManager.IGNORED_SCAN_DIRS)
        assertFalse("nds" in CartridgeManager.IGNORED_SCAN_DIRS)
        assertFalse("psp" in CartridgeManager.IGNORED_SCAN_DIRS)
        assertFalse("gba" in CartridgeManager.IGNORED_SCAN_DIRS)
        assertFalse("snes" in CartridgeManager.IGNORED_SCAN_DIRS)
    }

    @Test
    fun computeTitleCrcMatchesScannerUnsignedHash() {
        val title = "Super Mario 64"
        val expected = title.hashCode().toLong() and 0xFFFFFFFFL
        org.junit.Assert.assertEquals(expected, CartridgeManager.computeTitleCrc(title))
        org.junit.Assert.assertTrue(CartridgeManager.computeTitleCrc("NegativeHashTest_123456") >= 0L)
    }
}
