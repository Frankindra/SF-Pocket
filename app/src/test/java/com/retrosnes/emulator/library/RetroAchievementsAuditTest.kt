package com.retrosnes.emulator.library

import com.retrosnes.emulator.library.ConsoleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetroAchievementsAuditTest {

    @Test
    fun zeldaLinkToThePastIsScopedPerConsole() {
        val gbaId = RetroAchievementsManager.matchPopularGameId("The Legend of Zelda - A Link to the Past", ConsoleType.GBA)
        val snesId = RetroAchievementsManager.matchPopularGameId("The Legend of Zelda - A Link to the Past", ConsoleType.SNES)
        assertEquals(770L, gbaId)
        assertEquals(236L, snesId)
    }

    @Test
    fun crossPlatformTitlesNeverCollide() {
        val ndsMario = RetroAchievementsManager.matchPopularGameId("Super Mario 64 DS", ConsoleType.NDS)
        val n64Mario = RetroAchievementsManager.matchPopularGameId("Super Mario 64", ConsoleType.N64)
        val ndsChrono = RetroAchievementsManager.matchPopularGameId("Chrono Trigger", ConsoleType.NDS)
        val snesChrono = RetroAchievementsManager.matchPopularGameId("Chrono Trigger", ConsoleType.SNES)
        assertEquals(598L, ndsMario)
        assertEquals(10052L, n64Mario)
        assertEquals(592L, ndsChrono)
        assertEquals(238L, snesChrono)
    }

    @Test
    fun consoleIdsMatchRetroAchievementsStandard() {
        assertEquals(3, RetroAchievementsManager.getRaConsoleId(ConsoleType.SNES))
        assertEquals(7, RetroAchievementsManager.getRaConsoleId(ConsoleType.NES))
        assertEquals(4, RetroAchievementsManager.getRaConsoleId(ConsoleType.GB))
        assertEquals(6, RetroAchievementsManager.getRaConsoleId(ConsoleType.GB, title = "Pokemon Crystal.gbc"))
        assertEquals(5, RetroAchievementsManager.getRaConsoleId(ConsoleType.GBA))
        assertEquals(1, RetroAchievementsManager.getRaConsoleId(ConsoleType.GENESIS))
        assertEquals(12, RetroAchievementsManager.getRaConsoleId(ConsoleType.PSX))
        assertEquals(2, RetroAchievementsManager.getRaConsoleId(ConsoleType.N64))
        assertEquals(18, RetroAchievementsManager.getRaConsoleId(ConsoleType.NDS))
        assertEquals(41, RetroAchievementsManager.getRaConsoleId(ConsoleType.PSP))
        assertEquals(62, RetroAchievementsManager.getRaConsoleId(ConsoleType.N3DS))
    }

    @Test
    fun achievementEvaluatorGuardIsFalseWhenEmpty() {
        AchievementEvaluator.stopSession()
        assertFalse(AchievementEvaluator.hasActiveAchievements())
    }

    @Test
    fun updateCheckerComparesSemverCorrectly() {
        assertTrue(UpdateChecker.isRemoteNewer("v0.0.6", "0.0.5"))
        assertTrue(UpdateChecker.isRemoteNewer("v0.1.0", "0.0.9"))
        assertTrue(UpdateChecker.isRemoteNewer("v1.0.0-alpha", "0.9.9"))
        assertFalse(UpdateChecker.isRemoteNewer("v0.0.5", "0.0.5"))
        assertFalse(UpdateChecker.isRemoteNewer("v0.0.4", "0.0.5"))
    }

    @Test
    fun discSectorHasherReadsSyntheticPspAndPsxIsos() {
        val sectorSize = 2048
        fun writeDirRecord(buf: ByteArray, offset: Int, name: String, lba: Int, size: Int, isDir: Boolean): Int {
            val nameBytes = name.toByteArray(Charsets.US_ASCII)
            val recLen = 33 + nameBytes.size + (if (nameBytes.size % 2 == 0) 1 else 0)
            buf[offset] = recLen.toByte()
            val bb = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bb.putInt(offset + 2, lba)
            bb.putInt(offset + 10, size)
            buf[offset + 25] = if (isDir) 0x02 else 0x00
            buf[offset + 32] = nameBytes.size.toByte()
            System.arraycopy(nameBytes, 0, buf, offset + 33, nameBytes.size)
            return recLen
        }

        // Synthetic PSP ISO: sector 16 PVD -> sector 17 root -> 18 PSP_GAME -> 19 SYSDIR, 20 PARAM.SFO, 21 EBOOT.BIN
        val pspIso = ByteArray(22 * sectorSize)
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(pspIso, 16 * sectorSize + 1)
        val pspRootBb = java.nio.ByteBuffer.wrap(pspIso).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        pspRootBb.putInt(16 * sectorSize + 156 + 2, 17)
        pspRootBb.putInt(16 * sectorSize + 156 + 10, sectorSize)
        writeDirRecord(pspIso, 17 * sectorSize, "PSP_GAME", 18, sectorSize, true)
        var off = 18 * sectorSize
        val sfoData = "PSF_TEST_SFO".toByteArray(Charsets.US_ASCII)
        val ebootData = "ELF_TEST_EBOOT".toByteArray(Charsets.US_ASCII)
        off += writeDirRecord(pspIso, off, "PARAM.SFO;1", 20, sfoData.size, false)
        writeDirRecord(pspIso, off, "SYSDIR", 19, sectorSize, true)
        writeDirRecord(pspIso, 19 * sectorSize, "EBOOT.BIN;1", 21, ebootData.size, false)
        sfoData.copyInto(pspIso, 20 * sectorSize)
        ebootData.copyInto(pspIso, 21 * sectorSize)
        val pspFile = java.io.File.createTempFile("test_psp_", ".iso").apply { writeBytes(pspIso); deleteOnExit() }
        val expectedPspMd5 = java.security.MessageDigest.getInstance("MD5").let { md ->
            md.update(sfoData); md.update(ebootData); md.digest().joinToString("") { "%02x".format(it) }
        }
        val actualPspMd5 = java.io.FileInputStream(pspFile).channel.use { RetroAchievementsManager.hashPspChannel(it) }
        assertEquals(expectedPspMd5, actualPspMd5)

        // Synthetic PSX ISO: sector 16 PVD -> sector 17 root -> 18 SYSTEM.CNF, 19 SLUS_000.01
        val psxIso = ByteArray(20 * sectorSize)
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(psxIso, 16 * sectorSize + 1)
        val psxRootBb = java.nio.ByteBuffer.wrap(psxIso).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        psxRootBb.putInt(16 * sectorSize + 156 + 2, 17)
        psxRootBb.putInt(16 * sectorSize + 156 + 10, sectorSize)
        val cnfData = "BOOT = cdrom:\\SLUS_000.01;1\r\n".toByteArray(Charsets.US_ASCII)
        val exeData = "PS-X EXE TEST".toByteArray(Charsets.US_ASCII)
        var psxOff = 17 * sectorSize
        psxOff += writeDirRecord(psxIso, psxOff, "SYSTEM.CNF;1", 18, cnfData.size, false)
        writeDirRecord(psxIso, psxOff, "SLUS_000.01;1", 19, exeData.size, false)
        cnfData.copyInto(psxIso, 18 * sectorSize)
        exeData.copyInto(psxIso, 19 * sectorSize)
        val psxFile = java.io.File.createTempFile("test_psx_", ".iso").apply { writeBytes(psxIso); deleteOnExit() }
        val expectedPsxMd5 = java.security.MessageDigest.getInstance("MD5").let { md ->
            md.update("SLUS_000.01".toByteArray(Charsets.US_ASCII)); md.update(exeData); md.digest().joinToString("") { "%02x".format(it) }
        }
        val actualPsxMd5 = java.io.FileInputStream(psxFile).channel.use { RetroAchievementsManager.hashPsxChannel(it) }
        assertEquals(expectedPsxMd5, actualPsxMd5)
    }
}
