package com.retrosnes.emulator.core

import org.citra.citra_emu.applets.MiiSelector
import org.citra.citra_emu.applets.SoftwareKeyboard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Azahar3dsFeaturesTest {

    @Test
    fun softwareKeyboardButtonIndicesMatchCitraSpec() {
        // Single (0): OK = 0, no cancel button
        assertEquals(0, SoftwareKeyboard.okButtonIndex(0))
        assertFalse(SoftwareKeyboard.hasCancelButton(0))
        assertEquals(0, SoftwareKeyboard.cancelButtonIndex(0))

        // Dual (1): Cancel = 0, OK = 1 (used by Zelda: Majora's Mask 3D)
        assertEquals(1, SoftwareKeyboard.okButtonIndex(1))
        assertTrue(SoftwareKeyboard.hasCancelButton(1))
        assertEquals(0, SoftwareKeyboard.cancelButtonIndex(1))

        // Triple (2): Cancel = 0, Middle = 1, OK = 2
        assertEquals(2, SoftwareKeyboard.okButtonIndex(2))
        assertTrue(SoftwareKeyboard.hasCancelButton(2))
        assertEquals(0, SoftwareKeyboard.cancelButtonIndex(2))
    }

    @Test
    fun crc16XmodemMatchesStandardTestVector() {
        val sample = "123456789".toByteArray(Charsets.US_ASCII)
        assertEquals(0x31C3, AzaharMiiDbGenerator.crc16Xmodem(sample))
    }

    @Test
    fun miiRecordHasValidHeaderNameAndChecksum() {
        val profile = AzaharMiiDbGenerator.MiiProfile(
            name = "Link3DS",
            isFemale = false,
            favoriteColor = 4
        )
        val record = AzaharMiiDbGenerator.buildChecksummedMiiData(profile)
        assertEquals(AzaharMiiDbGenerator.CHECKSUMMED_MII_SIZE, record.size)
        // Version 3 (3DS/Wii U format)
        assertEquals(0x03.toByte(), record[0x00])
        // Bit 31 (Normal) and bit 28 (3DS platform) set => valid 3DS Mii ID (0x98xxxxxx)
        assertEquals(0x90, record[0x0C].toInt() and 0x90)
        // Verify eye_scale (bits 9..12 of LE u16 at 0x34..0x35) and eye_rotation (bits 0..4 of 0x36) are in-bounds (<= 7)
        val eyeU16 = (record[0x34].toInt() and 0xFF) or ((record[0x35].toInt() and 0xFF) shl 8)
        val eyeScale = (eyeU16 ushr 9) and 0xF
        val eyeRotation = record[0x36].toInt() and 0x1F
        assertTrue("eyeScale=$eyeScale out of bounds", eyeScale <= 7)
        assertTrue("eyeRotation=$eyeRotation out of bounds", eyeRotation <= 7)
        // UTF-16LE name check at 0x1A
        val decodedName = String(record, 0x1A, 14, Charsets.UTF_16LE)
        assertEquals("Link3DS", decodedName)
        // Trailing big-endian CRC-16 over bytes 0..93
        val expectedCrc = AzaharMiiDbGenerator.crc16Xmodem(record, 0, 94)
        val actualCrc = ((record[94].toInt() and 0xFF) shl 8) or (record[95].toInt() and 0xFF)
        assertEquals(expectedCrc, actualCrc)
    }

    @Test
    fun cflDbHasExactSizeMagicSlot0AndValidFileChecksum() {
        val profile = AzaharMiiDbGenerator.MiiProfile(
            name = "SF-EMU",
            isFemale = true,
            favoriteColor = 5
        )
        val cid = 0x0123456789ABCDEFL
        val mac = "AA:BB:CC:DD:EE:FF"
        val db = AzaharMiiDbGenerator.buildCflDbBytes(profile, consoleId = cid, macAddress = mac)
        assertEquals(0x4BD20, db.size)
        assertEquals(AzaharMiiDbGenerator.CFL_DB_SIZE, db.size)
        assertEquals("CFOG", String(db, 0, 4, Charsets.US_ASCII))
        // Header version 0x00000100 (little-endian)
        assertEquals(0x00.toByte(), db[4])
        assertEquals(0x01.toByte(), db[5])
        assertEquals(0x00.toByte(), db[6])
        assertEquals(0x00.toByte(), db[7])

        // Verify exact uppercase Shared ExtData path expected by Azahar RF GetCorrectedPath + Open
        val pathNormalized = AzaharMiiDbGenerator.getCflDbFile(File("azahar_rf")).path.replace('\\', '/')
        assertTrue(pathNormalized.endsWith("extdata/00048000/F000000B/user/CFL_DB.dat"))

        // Slot 0 matches exact 92-byte MiiData (stride 92 used by Frontend::LoadMiis)
        val mii = AzaharMiiDbGenerator.buildMiiData(profile, consoleId = cid, macAddress = mac)
        assertEquals(AzaharMiiDbGenerator.MII_DATA_SIZE, mii.size)
        for (i in mii.indices) {
            assertEquals("Mismatch at slot0+$i", mii[i], db[AzaharMiiDbGenerator.SLOT0_OFFSET + i])
        }
        // System ID at 0x000C..0x0013 matches SHA-256(consoleId_LE8 || 0x00000000)[24..31]
        val expectedSysId = AzaharMiiDbGenerator.computeSystemIdFromConsoleId(cid)
        for (i in 0 until 8) {
            assertEquals(expectedSysId[i], db[AzaharMiiDbGenerator.SLOT0_OFFSET + 0x04 + i])
        }
        // MAC at 0x0018..0x001D matches parsed MAC
        val expectedMac = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte())
        for (i in 0 until 6) {
            assertEquals(expectedMac[i], db[AzaharMiiDbGenerator.SLOT0_OFFSET + 0x10 + i])
        }
        // Slot 1 (offset 0x0064..0x00BF) must be zeroed
        val slot1Offset = AzaharMiiDbGenerator.SLOT0_OFFSET + AzaharMiiDbGenerator.MII_DATA_SIZE
        for (i in 0 until AzaharMiiDbGenerator.MII_DATA_SIZE) {
            assertEquals(0.toByte(), db[slot1Offset + i])
        }

        // Hidden header "CFHE" + mHead=-1, mTail=-1 at 0x23F8..0x23FF
        assertEquals("CFHE", String(db, AzaharMiiDbGenerator.CFHE_OFFSET, 4, Charsets.US_ASCII))
        for (i in 4 until 8) {
            assertEquals(0xFF.toByte(), db[AzaharMiiDbGenerator.CFHE_OFFSET + i])
        }

        // CFOG section big-endian CRC-16 at 0xC81E..0xC81F
        val expectedDbCrc = AzaharMiiDbGenerator.crc16Xmodem(db, 0, AzaharMiiDbGenerator.DB_CRC_OFFSET)
        val actualDbCrc = ((db[AzaharMiiDbGenerator.DB_CRC_OFFSET].toInt() and 0xFF) shl 8) or
            (db[AzaharMiiDbGenerator.DB_CRC_OFFSET + 1].toInt() and 0xFF)
        assertEquals(expectedDbCrc, actualDbCrc)

        // CFRA invitations section at 0xC820..0xC823, constant 0x01 at 0xE4AC, CRC-16 at 0xE4BE..0xE4BF
        assertEquals("CFRA", String(db, AzaharMiiDbGenerator.CFRA_OFFSET, 4, Charsets.US_ASCII))
        assertEquals(0x01.toByte(), db[AzaharMiiDbGenerator.CFRA_CONST_OFFSET])
        val expectedCfraCrc = AzaharMiiDbGenerator.crc16Xmodem(
            db,
            AzaharMiiDbGenerator.CFRA_OFFSET,
            AzaharMiiDbGenerator.CFRA_CRC_OFFSET - AzaharMiiDbGenerator.CFRA_OFFSET
        )
        val actualCfraCrc = ((db[AzaharMiiDbGenerator.CFRA_CRC_OFFSET].toInt() and 0xFF) shl 8) or
            (db[AzaharMiiDbGenerator.CFRA_CRC_OFFSET + 1].toInt() and 0xFF)
        assertEquals(expectedCfraCrc, actualCfraCrc)
    }

    @Test
    fun systemIdAndMacHelpersMatchAzaharSpec() {
        val cid = 0x1122334455667788L
        val expectedInput = byteArrayOf(
            0x88.toByte(), 0x77, 0x66, 0x55, 0x44, 0x33, 0x22, 0x11,
            0x00, 0x00, 0x00, 0x00
        )
        val expectedDigest = java.security.MessageDigest.getInstance("SHA-256").digest(expectedInput)
        val actual = AzaharMiiDbGenerator.computeSystemIdFromConsoleId(cid)
        assertEquals(8, actual.size)
        for (i in 0 until 8) {
            assertEquals(expectedDigest[24 + i], actual[i])
        }
        val mac = AzaharMiiDbGenerator.parseMacAddress("12:34:56:78:9A:BC")
        assertEquals(6, mac.size)
        assertEquals(0x12.toByte(), mac[0])
        assertEquals(0xBC.toByte(), mac[5])
    }

    @Test
    fun ensureDefaultMiiDatabaseUpgradesStaleConsoleIdOrMissingCfhe() {
        val tempRoot = kotlin.io.path.createTempDirectory("sf_mii_upgrade_").toFile()
        try {
            val file = AzaharMiiDbGenerator.getCflDbFile(tempRoot)
            file.parentFile?.mkdirs()
            // Write an old-style CFL_DB with wrong consoleId and no CFHE
            file.writeBytes(ByteArray(AzaharMiiDbGenerator.CFL_DB_SIZE))

            val cid = 0x0011223344556677L
            val ok = AzaharMiiDbGenerator.ensureDefaultMiiDatabase(
                tempRoot,
                AzaharMiiDbGenerator.MiiProfile("Hero", false, 5),
                consoleId = cid,
                macAddress = "02:11:22:33:44:55",
                overwrite = false
            )
            assertTrue(ok)
            val bytes = file.readBytes()
            assertEquals("CFHE", String(bytes, AzaharMiiDbGenerator.CFHE_OFFSET, 4, Charsets.US_ASCII))
            assertEquals(0x90, bytes[AzaharMiiDbGenerator.SLOT0_OFFSET + 0x0C].toInt() and 0x90)
            val expectedSysId = AzaharMiiDbGenerator.computeSystemIdFromConsoleId(cid)
            for (i in 0 until 8) {
                assertEquals(expectedSysId[i], bytes[AzaharMiiDbGenerator.SLOT0_OFFSET + 0x04 + i])
            }

            // Also ensure an existing DB with old Wii-style 0x80 mii_id is upgraded to 3DS 0x98
            bytes[AzaharMiiDbGenerator.SLOT0_OFFSET + 0x0C] = 0x80.toByte()
            file.writeBytes(bytes)
            val okUpgrade = AzaharMiiDbGenerator.ensureDefaultMiiDatabase(
                tempRoot,
                AzaharMiiDbGenerator.MiiProfile("Hero", false, 5),
                consoleId = cid,
                macAddress = "02:11:22:33:44:55",
                overwrite = false
            )
            assertTrue(okUpgrade)
            val upgraded = file.readBytes()
            assertEquals(0x98.toByte(), upgraded[AzaharMiiDbGenerator.SLOT0_OFFSET + 0x0C])
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun miiSelectorPrefersPersonalMiiOverGuestStandardMii() {
        val cfgTwo = MiiSelector.MiiSelectorConfig().apply {
            miiNames = arrayOf("Standard Mii", "SF-EMU")
        }
        val resTwo = MiiSelector.execute(cfgTwo)
        assertEquals(0L, resTwo.returnCode)
        assertEquals(1, resTwo.index)

        val cfgOne = MiiSelector.MiiSelectorConfig().apply {
            miiNames = arrayOf("Standard Mii")
        }
        val resOne = MiiSelector.execute(cfgOne)
        assertEquals(0L, resOne.returnCode)
        assertEquals(0, resOne.index)
    }

    @Test
    fun ensureDefaultMiiDatabaseCreatesAndRespectsOverwriteFlag() {
        val tempRoot = createTempDir(prefix = "sf_mii_test_")
        try {
            val ok = AzaharMiiDbGenerator.ensureDefaultMiiDatabase(
                tempRoot,
                AzaharMiiDbGenerator.MiiProfile("Hero", false, 5)
            )
            assertTrue(ok)
            val file = AzaharMiiDbGenerator.getCflDbFile(tempRoot)
            val oldDbFile = AzaharMiiDbGenerator.getCflOldDbFile(tempRoot)
            val legacyFile = AzaharMiiDbGenerator.getLegacyCflDbFile(tempRoot)
            assertTrue(file.isFile)
            assertEquals(AzaharMiiDbGenerator.CFL_DB_SIZE.toLong(), file.length())
            assertTrue(oldDbFile.isFile)
            assertEquals(AzaharMiiDbGenerator.CFL_DB_SIZE.toLong(), oldDbFile.length())
            assertTrue(legacyFile.isFile)
            assertEquals(AzaharMiiDbGenerator.CFL_DB_SIZE.toLong(), legacyFile.length())

            // Overwrite with new profile
            val ok2 = AzaharMiiDbGenerator.ensureDefaultMiiDatabase(
                tempRoot,
                AzaharMiiDbGenerator.MiiProfile("Zelda", true, 7),
                overwrite = true
            )
            assertTrue(ok2)
            val bytes = file.readBytes()
            val slot0Name = String(bytes, AzaharMiiDbGenerator.SLOT0_OFFSET + 0x1A, 10, Charsets.UTF_16LE)
            assertEquals("Zelda", slot0Name)
        } finally {
            File(tempRoot.absolutePath).deleteRecursively()
        }
    }

    @Test
    fun purgeShaderCacheDirClearsVulkanAndShadersSubdirs() {
        val tempRoot = kotlin.io.path.createTempDirectory("sf_shader_purge_").toFile()
        try {
            val shadersDir = File(tempRoot, "shaders").apply { mkdirs() }
            val vkDir = File(tempRoot, "gpu/vk_file_redirect").apply { mkdirs() }
            val sdmcDir = File(tempRoot, "sdmc").apply { mkdirs() }
            File(shadersDir, "vulkan.vkpip").writeBytes(byteArrayOf(1, 2, 3))
            File(vkDir, "pipeline.bin").writeBytes(byteArrayOf(4, 5))
            val saveFile = File(sdmcDir, "main").apply { writeBytes(byteArrayOf(9, 9)) }

            val deleted = AzaharRfEngine.purgeShaderCacheDir(tempRoot)
            assertEquals(2, deleted)
            assertTrue(shadersDir.isDirectory && (shadersDir.listFiles()?.isEmpty() == true))
            assertTrue(vkDir.isDirectory && (vkDir.listFiles()?.isEmpty() == true))
            assertTrue(saveFile.isFile && saveFile.length() == 2L)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
