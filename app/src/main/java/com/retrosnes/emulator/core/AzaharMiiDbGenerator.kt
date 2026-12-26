package com.retrosnes.emulator.core

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Clean-room generator for the Nintendo 3DS Mii database (`CFL_DB.dat`) used by
 * titles such as Super Mario Maker for 3DS and Mario Kart 7 when checking for a
 * valid personal Mii in shared ExtData `00048000/F000000B`.
 *
 * Verified against Azahar RF's `ArchiveFactory_ExtSaveData::GetCorrectedPath`
 * (forces `high = 0x00048000` for `ExtSaveDataType::Shared`), `Open` (uppercase
 * `{:08X}/{:08X}/user/`), and `Mii::ChecksummedMiiData::CalculateChecksum()`
 * (CRC-16/XMODEM, poly 0x1021, init 0x0000, big-endian).
 */
object AzaharMiiDbGenerator {
    const val MII_DATA_SIZE = 92
    const val CHECKSUMMED_MII_SIZE = 96
    const val CFOG_SECTION_SIZE = 0xC820 // 51,232 bytes
    const val CFL_DB_SIZE = 0x4BD20 // 310,560 bytes
    const val SLOT0_OFFSET = 0x0008
    const val CFHE_OFFSET = 0x23F8 // SLOT0_OFFSET + 100 * MII_DATA_SIZE
    const val DB_CRC_OFFSET = 0xC81E // CFOG_SECTION_SIZE - 2
    const val CFRA_OFFSET = 0xC820
    const val CFRA_CONST_OFFSET = 0xE4AC
    const val CFRA_CRC_OFFSET = 0xE4BE
    const val MAX_NAME_LEN = 10

    private val DEFAULT_SYSTEM_ID = byteArrayOf(0x53, 0x46, 0x45, 0x4D, 0x55, 0x00, 0x01, 0x01)
    private val DEFAULT_MAC = byteArrayOf(0x02, 0x53, 0x46, 0x45, 0x4D, 0x55)

    /**
     * Exact formula matching Azahar's `CFG::Module::Interface::GetTransferableId` (salt = 0):
     * SHA-256(consoleId_LE8 || 0x00000000)[24..31].
     */
    fun computeSystemIdFromConsoleId(consoleId: Long): ByteArray {
        val input = ByteArray(12)
        for (i in 0 until 8) {
            input[i] = ((consoleId ushr (i * 8)) and 0xFFL).toByte()
        }
        // input[8..11] remain 0x00 (salt = 0x00000000)
        val digest = MessageDigest.getInstance("SHA-256").digest(input)
        return digest.copyOfRange(24, 32)
    }

    /**
     * Parses a colon-separated MAC address (`XX:XX:XX:XX:XX:XX`) into 6 bytes,
     * falling back to a deterministic locally administered MAC if invalid/blank.
     */
    fun parseMacAddress(macString: String?): ByteArray {
        if (macString.isNullOrBlank()) return DEFAULT_MAC.copyOf()
        val parts = macString.trim().split(':', '-')
        if (parts.size != 6) return DEFAULT_MAC.copyOf()
        val parsed = ByteArray(6)
        for (i in 0 until 6) {
            val v = parts[i].toIntOrNull(16) ?: return DEFAULT_MAC.copyOf()
            if (v !in 0..255) return DEFAULT_MAC.copyOf()
            parsed[i] = v.toByte()
        }
        return parsed
    }

    data class MiiProfile(
        val name: String = "SF-EMU",
        val isFemale: Boolean = false,
        val favoriteColor: Int = 5 // 0..11 (5 = Blue)
    )

    val COLOR_LABELS_EN = listOf(
        "Red", "Orange", "Yellow", "Lime Green", "Green", "Blue",
        "Sky Blue", "Pink", "Purple", "Brown", "White", "Black"
    )

    val COLOR_LABELS_ES = listOf(
        "Rojo", "Naranja", "Amarillo", "Verde lima", "Verde", "Azul",
        "Celeste", "Rosa", "Morado", "Café", "Blanco", "Negro"
    )

    private val CRC16_TABLE: IntArray = IntArray(256) { i ->
        var crc = i shl 8
        for (bit in 0 until 8) {
            crc = if ((crc and 0x8000) != 0) {
                ((crc shl 1) xor 0x1021) and 0xFFFF
            } else {
                (crc shl 1) and 0xFFFF
            }
        }
        crc
    }

    /**
     * Computes CRC-16/XMODEM (poly 0x1021, init 0x0000).
     */
    fun crc16Xmodem(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0
        val end = offset + length
        for (i in offset until end) {
            val idx = ((crc ushr 8) xor (data[i].toInt() and 0xFF)) and 0xFF
            crc = ((crc shl 8) and 0xFFFF) xor CRC16_TABLE[idx]
        }
        return crc and 0xFFFF
    }

    fun sanitizeName(raw: String): String {
        val cleaned = raw.trim().filter { it >= ' ' && it != '\u007F' }.take(MAX_NAME_LEN)
        return cleaned.ifEmpty { "SF-EMU" }
    }

    /**
     * Builds a valid 92-byte 3DS `MiiData` record (v3 format) for `CFL_DB.dat` slots.
     */
    fun buildMiiData(
        profile: MiiProfile,
        consoleId: Long = 0L,
        macAddress: String? = null
    ): ByteArray {
        val out = ByteArray(MII_DATA_SIZE)
        val safeName = sanitizeName(profile.name)
        val color = profile.favoriteColor.coerceIn(0, 11)

        // 0x00: version = 3 (3DS/Wii U format)
        out[0x00] = 0x03
        // 0x01: allow_copying=0, profanity_flag=0, region_lock=0, char_set=0 (matches 3DS personal Mii)
        out[0x01] = 0x00
        // 0x02: page_index=0, slot_index=0
        out[0x02] = 0x00
        // 0x03: console_identity = 0x30 (3DS platform)
        out[0x03] = 0x30

        // 0x04..0x0B: console-bound system_id (GenHashConsoleUnique(0))
        val systemId = if (consoleId != 0L) computeSystemIdFromConsoleId(consoleId) else DEFAULT_SYSTEM_ID
        System.arraycopy(systemId, 0, out, 0x04, 8)

        // 0x0C..0x0F: verified 3DS mii_id (BE u32: bit 31 = Normal, bit 28 = 3DS platform)
        out[0x0C] = 0x98.toByte()
        out[0x0D] = 0x39
        out[0x0E] = 0x1E
        out[0x0F] = 0xE4.toByte()

        // 0x10..0x15: creator console MAC address (6 bytes)
        val mac = parseMacAddress(macAddress)
        System.arraycopy(mac, 0, out, 0x10, 6)

        // 0x16..0x17: padding = 0

        // 0x18..0x19: mii_details (LE u16):
        //   bit 0: sex (0=male, 1=female)
        //   bits 1..4: birthday month (1 = Jan)
        //   bits 5..9: birthday day (1)
        //   bits 10..13: favorite color (0..11)
        //   bit 14: favorite (0)
        val sexBit = if (profile.isFemale) 1 else 0
        val birthMonth = 1
        val birthDay = 1
        val details = sexBit or
            (birthMonth shl 1) or
            (birthDay shl 5) or
            (color shl 10)
        out[0x18] = (details and 0xFF).toByte()
        out[0x19] = ((details ushr 8) and 0xFF).toByte()

        // 0x1A..0x2D: mii_name (UTF-16LE, up to 10 chars)
        writeUtf16Le(out, 0x1A, safeName, MAX_NAME_LEN)

        // 0x2E: height (0..127), 0x2F: width (0..127)
        out[0x2E] = 0x40
        out[0x2F] = 0x40

        // 0x30..0x47: verified 3DS facial feature bytes from Azahar's MiiSelector::GetStandardMiiResult
        out[0x30] = 0x00
        out[0x31] = 0x00
        out[0x32] = 0x21
        out[0x33] = 0x01
        // Eyes (0x34..0x37): verified in-bounds 3DS eye bitfields
        out[0x34] = 0x02
        out[0x35] = 0x68
        out[0x36] = 0x44
        out[0x37] = 0x18
        // Eyebrows (0x38..0x3B)
        out[0x38] = 0x26
        out[0x39] = 0x34
        out[0x3A] = 0x46
        out[0x3B] = 0x14
        // Nose (0x3C..0x3D)
        out[0x3C] = 0x81.toByte()
        out[0x3D] = 0x12
        // Mouth (0x3E..0x41)
        out[0x3E] = 0x17
        out[0x3F] = 0x68
        out[0x40] = 0x0D
        out[0x41] = 0x00
        // Mustache / beard (0x42..0x43)
        out[0x42] = 0x00
        out[0x43] = 0x29
        // Glasses (0x44..0x45)
        out[0x44] = 0x00
        out[0x45] = 0x52
        // Mole (0x46..0x47)
        out[0x46] = 0x48
        out[0x47] = 0x50

        // 0x48..0x5B: author_name (UTF-16LE, up to 10 chars)
        writeUtf16Le(out, 0x48, "SF-EMU", MAX_NAME_LEN)
        return out
    }

    /**
     * Builds a valid 96-byte 3DS `ChecksummedMiiData` record (92-byte MiiData + 2 zero pad + BE CRC-16).
     */
    fun buildChecksummedMiiData(
        profile: MiiProfile,
        consoleId: Long = 0L,
        macAddress: String? = null
    ): ByteArray {
        val out = ByteArray(CHECKSUMMED_MII_SIZE)
        val mii = buildMiiData(profile, consoleId, macAddress)
        System.arraycopy(mii, 0, out, 0, MII_DATA_SIZE)
        // 0x5C..0x5D: 2 zero padding bytes between 92-byte MiiData and CRC-16
        // 0x5E..0x5F: big-endian CRC-16/XMODEM over bytes 0x00..0x5D (94 bytes)
        val crc = crc16Xmodem(out, 0, CHECKSUMMED_MII_SIZE - 2)
        out[0x5E] = ((crc ushr 8) and 0xFF).toByte()
        out[0x5F] = (crc and 0xFF).toByte()
        return out
    }

    /**
     * Builds a complete 310,560-byte (`0x4BD20`) `CFL_DB.dat` database matching the
     * Nintendo 3DS Shared ExtData `00048000/F000000B` layout:
     * - `"CFOG"` magic at `0x0000..0x0003`, header version `0x00000100` (LE) at `0x0004..0x0007`
     * - Personal 92-byte console-bound `MiiData` at slot 0 (`0x0008..0x0063`), slots 1..99 zeroed
     * - `"CFHE"` hidden header at `0x23F8..0x23FB` with `mTail = -1, mHead = -1` (`0xFF` x 4)
     * - Trailing big-endian CRC-16/XMODEM over `0x0000..0xC81D` at `0xC81E..0xC81F`
     * - `"CFRA"` invitations header at `0xC820..0xC823`, count 0, empty arrays
     * - Constant `0x01` at `0xE4AC`, big-endian CRC-16/XMODEM over `0xC820..0xE4BD` at `0xE4BE..0xE4BF`
     * - Secondary Mii array (`3000 * 0x54 = 0x3D860` bytes) zeroed at `0xE4C0..0x4BD1F`
     */
    fun buildCflDbBytes(
        profile: MiiProfile,
        consoleId: Long = 0L,
        macAddress: String? = null
    ): ByteArray {
        val db = ByteArray(CFL_DB_SIZE)
        // Magic: "CFOG"
        db[0] = 'C'.code.toByte()
        db[1] = 'F'.code.toByte()
        db[2] = 'O'.code.toByte()
        db[3] = 'G'.code.toByte()
        // Header version: 0x00000100 (little-endian)
        db[4] = 0x00
        db[5] = 0x01
        db[6] = 0x00
        db[7] = 0x00

        val miiData = buildMiiData(profile, consoleId, macAddress)
        System.arraycopy(miiData, 0, db, SLOT0_OFFSET, MII_DATA_SIZE)

        // Hidden header "CFHE" + empty linked list (mTail = -1, mHead = -1)
        db[CFHE_OFFSET] = 'C'.code.toByte()
        db[CFHE_OFFSET + 1] = 'F'.code.toByte()
        db[CFHE_OFFSET + 2] = 'H'.code.toByte()
        db[CFHE_OFFSET + 3] = 'E'.code.toByte()
        db[CFHE_OFFSET + 4] = 0xFF.toByte()
        db[CFHE_OFFSET + 5] = 0xFF.toByte()
        db[CFHE_OFFSET + 6] = 0xFF.toByte()
        db[CFHE_OFFSET + 7] = 0xFF.toByte()

        // CFOG section CRC-16/XMODEM (big-endian) over 0x0000..0xC81D
        val dbCrc = crc16Xmodem(db, 0, DB_CRC_OFFSET)
        db[DB_CRC_OFFSET] = ((dbCrc ushr 8) and 0xFF).toByte()
        db[DB_CRC_OFFSET + 1] = (dbCrc and 0xFF).toByte()

        // CFRA invitations section magic at 0xC820..0xC823
        db[CFRA_OFFSET] = 'C'.code.toByte()
        db[CFRA_OFFSET + 1] = 'F'.code.toByte()
        db[CFRA_OFFSET + 2] = 'R'.code.toByte()
        db[CFRA_OFFSET + 3] = 'A'.code.toByte()

        // Constant block byte at 0xE4AC (0x01 followed by zeros)
        db[CFRA_CONST_OFFSET] = 0x01

        // CFRA section CRC-16/XMODEM (big-endian) over 0xC820..0xE4BD
        val cfraCrc = crc16Xmodem(db, CFRA_OFFSET, CFRA_CRC_OFFSET - CFRA_OFFSET)
        db[CFRA_CRC_OFFSET] = ((cfraCrc ushr 8) and 0xFF).toByte()
        db[CFRA_CRC_OFFSET + 1] = (cfraCrc and 0xFF).toByte()
        return db
    }

    fun getCflDbFile(userDir: File): File =
        File(
            userDir,
            "nand/data/00000000000000000000000000000000/extdata/00048000/F000000B/user/CFL_DB.dat"
        )

    fun getCflOldDbFile(userDir: File): File =
        File(
            userDir,
            "nand/data/00000000000000000000000000000000/extdata/00048000/F000000B/user/CFL_OldDB.dat"
        )

    fun getLegacyCflDbFile(userDir: File): File =
        File(
            userDir,
            "nand/data/00000000000000000000000000000000/extdata/00000000/F000000B/user/CFL_DB.dat"
        )

    private fun isExistingDbValid(file: File, consoleId: Long): Boolean {
        if (!file.isFile || file.length() != CFL_DB_SIZE.toLong()) return false
        return runCatching {
            val bytes = file.readBytes()
            val hasCfog = bytes[0] == 'C'.code.toByte() && bytes[1] == 'F'.code.toByte() &&
                bytes[2] == 'O'.code.toByte() && bytes[3] == 'G'.code.toByte()
            val hasVersion = bytes[4] == 0x00.toByte() && bytes[5] == 0x01.toByte() &&
                bytes[6] == 0x00.toByte() && bytes[7] == 0x00.toByte()
            val hasCfhe = bytes[CFHE_OFFSET] == 'C'.code.toByte() &&
                bytes[CFHE_OFFSET + 1] == 'F'.code.toByte() &&
                bytes[CFHE_OFFSET + 2] == 'H'.code.toByte() &&
                bytes[CFHE_OFFSET + 3] == 'E'.code.toByte()
            val hasCfra = bytes[CFRA_OFFSET] == 'C'.code.toByte() &&
                bytes[CFRA_OFFSET + 1] == 'F'.code.toByte() &&
                bytes[CFRA_OFFSET + 2] == 'R'.code.toByte() &&
                bytes[CFRA_OFFSET + 3] == 'A'.code.toByte()
            val has3dsMiiId = (bytes[SLOT0_OFFSET + 0x0C].toInt() and 0x90) == 0x90
            val hasValidEyes = bytes[SLOT0_OFFSET + 0x35] == 0x68.toByte()
            if (!hasCfog || !hasVersion || !hasCfhe || !hasCfra || !has3dsMiiId || !hasValidEyes) return@runCatching false
            if (consoleId != 0L) {
                val expectedSysId = computeSystemIdFromConsoleId(consoleId)
                for (i in 0 until 8) {
                    if (bytes[SLOT0_OFFSET + 0x04 + i] != expectedSysId[i]) return@runCatching false
                }
            }
            true
        }.getOrDefault(false)
    }

    fun ensureDefaultMiiDatabase(
        userDir: File,
        profile: MiiProfile = MiiProfile(),
        consoleId: Long = 0L,
        macAddress: String? = null,
        overwrite: Boolean = false
    ): Boolean {
        return try {
            // Remove any stale lowercase directory (`f000000b`) strictly case-sensitively
            // so case-insensitive filesystems (Windows unit tests) never touch `F000000B`.
            val sharedExtRoot = File(
                userDir,
                "nand/data/00000000000000000000000000000000/extdata/00048000"
            )
            sharedExtRoot.listFiles()?.forEach { child ->
                if (child.name == "f000000b") {
                    runCatching { child.deleteRecursively() }
                }
            }

            val primaryFile = getCflDbFile(userDir)
            val oldDbFile = getCflOldDbFile(userDir)
            val legacyFile = getLegacyCflDbFile(userDir)
            if (!overwrite && isExistingDbValid(primaryFile, consoleId) &&
                oldDbFile.isFile && oldDbFile.length() == CFL_DB_SIZE.toLong()
            ) {
                return true
            }
            val bytes = buildCflDbBytes(profile, consoleId, macAddress)
            for (target in listOf(primaryFile, oldDbFile, legacyFile)) {
                target.parentFile?.mkdirs()
                FileOutputStream(target).use { it.write(bytes) }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun writeUtf16Le(dest: ByteArray, offset: Int, text: String, maxChars: Int) {
        val len = minOf(text.length, maxChars)
        for (i in 0 until len) {
            val ch = text[i].code
            dest[offset + i * 2] = (ch and 0xFF).toByte()
            dest[offset + i * 2 + 1] = ((ch ushr 8) and 0xFF).toByte()
        }
    }
}
