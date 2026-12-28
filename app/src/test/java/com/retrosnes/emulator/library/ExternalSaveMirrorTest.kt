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
}
