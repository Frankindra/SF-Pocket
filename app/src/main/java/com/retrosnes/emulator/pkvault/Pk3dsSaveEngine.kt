package com.retrosnes.emulator.pkvault

import android.content.Context
import android.util.Log
import com.retrosnes.emulator.core.AzaharRfEngine
import java.io.File
import java.math.BigInteger
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * Pk3dsSaveEngine: Motor binario para partidas Nintendo 3DS ("main")
 * de Pokémon Generación 6 (X/Y, Omega Ruby/Alpha Sapphire)
 * y Generación 7 (Sun/Moon, Ultra Sun/Ultra Moon).
 *
 * Referencias verificadas contra PKHeX:
 *  - SAV6XY:   0x65600 (415,232 B), 31 cajas, BoxData id=53 @0x22600, len=0x34AD0
 *  - SAV6AO:   0x76000 (483,328 B), 31 cajas, BoxData id=56 @0x33000, len=0x34AD0
 *  - SAV7SM:   0x6BE00 (441,856 B), 32 cajas, BoxData id=14 @0x04E00, len=0x36600
 *  - SAV7USUM: 0x6CC00 (445,440 B), 32 cajas, BoxData id=14 @0x05200, len=0x36600
 *  - Gen 6 checksum: CRC-16-CCITT (poly 0x1021, init 0xFFFF, sin XOR final)
 *  - Gen 7 checksum: CRC-16-Invert (IBM/ARC reflected poly 0xA001, init 0xFFFF, ~chk)
 *  - PK6 / PK7 almacenado: 232 bytes (4 bloques x 56 bytes en 0x08..0xE7)
 */
object Pk3dsSaveEngine {

    const val SIZE_XY = 0x65600    // 415,232
    const val SIZE_ORAS = 0x76000  // 483,328
    const val SIZE_SM = 0x6BE00    // 441,856
    const val SIZE_USUM = 0x6CC00  // 445,440

    const val PK_STORED_SIZE = 232
    const val SLOTS_PER_BOX = 30
    private const val BLOCK_SIZE = 56
    private const val BEEF_MAGIC_OFFSET_FROM_BO = 0x10
    private const val BEEF_MAGIC_LE = 0x42454546L // "FEEB" / "BEEF" in LE u32
    private const val BEEF_MAGIC_BE = 0x46454542L

    // Known 3DS Pokémon Title IDs (lower 32 bits of 00040000xxxxxxxx)
    val POKEMON_TITLE_IDS: Map<String, Pair<String, PkSaveEngine.SaveGeneration>> = mapOf(
        "00055d00" to ("Pokémon X" to PkSaveEngine.SaveGeneration.GEN6_XY),
        "00055e00" to ("Pokémon Y" to PkSaveEngine.SaveGeneration.GEN6_XY),
        "0011c400" to ("Pokémon Omega Ruby" to PkSaveEngine.SaveGeneration.GEN6_ORAS),
        "0011c500" to ("Pokémon Alpha Sapphire" to PkSaveEngine.SaveGeneration.GEN6_ORAS),
        "00164800" to ("Pokémon Sun" to PkSaveEngine.SaveGeneration.GEN7_SM),
        "00175e00" to ("Pokémon Moon" to PkSaveEngine.SaveGeneration.GEN7_SM),
        "001b5000" to ("Pokémon Ultra Sun" to PkSaveEngine.SaveGeneration.GEN7_USUM),
        "001b5100" to ("Pokémon Ultra Moon" to PkSaveEngine.SaveGeneration.GEN7_USUM)
    )

    data class Discovered3dsSave(
        val titleIdLow: String,
        val displayTitle: String,
        val generation: PkSaveEngine.SaveGeneration,
        val saveFile: File
    )

    private data class Layout3ds(
        val gen: PkSaveEngine.SaveGeneration,
        val fileSize: Int,
        val boxCount: Int,
        val isGen7: Boolean,
        val boxLayoutId: Int,
        val boxLayoutOffset: Int,
        val boxLayoutLen: Int,
        val boxNameStride: Int,
        val currentBoxRel: Int,
        val myStatusId: Int,
        val myStatusOffset: Int,
        val myStatusLen: Int,
        val otNameRel: Int,
        val boxDataId: Int,
        val boxDataOffset: Int,
        val boxDataLen: Int
    ) {
        val blockMetaOffset: Int get() = fileSize - 0x200
    }

    private val LAYOUT_XY = Layout3ds(
        gen = PkSaveEngine.SaveGeneration.GEN6_XY,
        fileSize = SIZE_XY,
        boxCount = 31,
        isGen7 = false,
        boxLayoutId = 12,
        boxLayoutOffset = 0x04400,
        boxLayoutLen = 0x00440,
        boxNameStride = 0x22,
        currentBoxRel = 0x43F,
        myStatusId = 17,
        myStatusOffset = 0x14000,
        myStatusLen = 0x00170,
        otNameRel = 0x48,
        boxDataId = 53,
        boxDataOffset = 0x22600,
        boxDataLen = 0x34AD0
    )

    private val LAYOUT_ORAS = Layout3ds(
        gen = PkSaveEngine.SaveGeneration.GEN6_ORAS,
        fileSize = SIZE_ORAS,
        boxCount = 31,
        isGen7 = false,
        boxLayoutId = 12,
        boxLayoutOffset = 0x04400,
        boxLayoutLen = 0x00440,
        boxNameStride = 0x22,
        currentBoxRel = 0x43F,
        myStatusId = 17,
        myStatusOffset = 0x14000,
        myStatusLen = 0x00170,
        otNameRel = 0x48,
        boxDataId = 56,
        boxDataOffset = 0x33000,
        boxDataLen = 0x34AD0
    )

    private val LAYOUT_SM = Layout3ds(
        gen = PkSaveEngine.SaveGeneration.GEN7_SM,
        fileSize = SIZE_SM,
        boxCount = 32,
        isGen7 = true,
        boxLayoutId = 13,
        boxLayoutOffset = 0x04800,
        boxLayoutLen = 0x005E6,
        boxNameStride = 0x22,
        currentBoxRel = 0x5E3,
        myStatusId = 3,
        myStatusOffset = 0x01200,
        myStatusLen = 0x000C0,
        otNameRel = 0x38,
        boxDataId = 14,
        boxDataOffset = 0x04E00,
        boxDataLen = 0x36600
    )

    private val LAYOUT_USUM = Layout3ds(
        gen = PkSaveEngine.SaveGeneration.GEN7_USUM,
        fileSize = SIZE_USUM,
        boxCount = 32,
        isGen7 = true,
        boxLayoutId = 13,
        boxLayoutOffset = 0x04C00,
        boxLayoutLen = 0x005E6,
        boxNameStride = 0x22,
        currentBoxRel = 0x5E3,
        myStatusId = 3,
        myStatusOffset = 0x01400,
        myStatusLen = 0x000C0,
        otNameRel = 0x38,
        boxDataId = 14,
        boxDataOffset = 0x05200,
        boxDataLen = 0x36600
    )

    private fun layoutFor(gen: PkSaveEngine.SaveGeneration): Layout3ds? = when (gen) {
        PkSaveEngine.SaveGeneration.GEN6_XY -> LAYOUT_XY
        PkSaveEngine.SaveGeneration.GEN6_ORAS -> LAYOUT_ORAS
        PkSaveEngine.SaveGeneration.GEN7_SM -> LAYOUT_SM
        PkSaveEngine.SaveGeneration.GEN7_USUM -> LAYOUT_USUM
        else -> null
    }

    // Standard CRC-16/IBM reflected table (poly 0xA001) used by Gen 7 Checksums.CRC16Invert
    private val CRC16_REFLECTED_TABLE = IntArray(256).apply {
        for (i in 0 until 256) {
            var c = i
            for (b in 0 until 8) {
                c = if ((c and 1) != 0) (c ushr 1) xor 0xA001 else (c ushr 1)
            }
            this[i] = c and 0xFFFF
        }
    }

    /**
     * Gen 6 block checksum: CRC-16-CCITT (poly 0x1021, init 0xFFFF, non-reflected, no final XOR).
     */
    fun crc16Ccitt(data: ByteArray, offset: Int, length: Int): Int {
        return PkNdsSaveEngine.crc16Ccitt(data, offset, length)
    }

    /**
     * Gen 7 block checksum: CRC-16-Invert (IBM reflected poly 0xA001, init 0xFFFF, bitwise NOT).
     */
    fun crc16Invert(data: ByteArray, offset: Int, length: Int): Int {
        var chk = 0xFFFF
        val end = (offset + length).coerceAtMost(data.size)
        for (i in offset.coerceAtLeast(0) until end) {
            val b = data[i].toInt() and 0xFF
            chk = CRC16_REFLECTED_TABLE[(b xor chk) and 0xFF] xor (chk ushr 8)
        }
        return (chk xor 0xFFFF) and 0xFFFF
    }

    private fun computeBlockChecksum(layout: Layout3ds, data: ByteArray, offset: Int, length: Int): Int {
        return if (layout.isGen7) crc16Invert(data, offset, length) else crc16Ccitt(data, offset, length)
    }

    private fun blockChecksumOffset(bytes: ByteArray, layout: Layout3ds, blockId: Int, blockLen: Int): Int {
        // Scan the 0x200-byte footer for a BlockInfo entry matching (length u32 LE, id u16 LE, checksum u16 LE)
        val start = layout.blockMetaOffset.coerceAtLeast(0)
        val end = bytes.size - 8
        var off = start
        while (off <= end) {
            val lenField = readLE32(bytes, off)
            val idField = readLE16(bytes, off + 4)
            if (lenField == blockLen.toLong() && idField == blockId) {
                return off + 6
            }
            off += 4
        }
        // Fallback for blank synthetic saves used in unit tests
        return layout.blockMetaOffset + 0x14 + (blockId * 8) + 6
    }

    fun hasBeefMagic(bytes: ByteArray): Boolean {
        val bo = bytes.size - 0x200
        if (bo < 0 || bo + 0x14 > bytes.size) return false
        val magic = readLE32(bytes, bo + BEEF_MAGIC_OFFSET_FROM_BO)
        if (magic == BEEF_MAGIC_LE || magic == BEEF_MAGIC_BE) return true
        // Scan full 0x200 footer block (4-byte aligned) for BEEF signature across all SAV6/SAV7 variants
        var off = bo
        while (off + 4 <= bytes.size) {
            val w = readLE32(bytes, off)
            if (w == BEEF_MAGIC_LE || w == BEEF_MAGIC_BE) return true
            off += 4
        }
        return false
    }

    fun stampBeefMagic(bytes: ByteArray) {
        if (hasBeefMagic(bytes)) return
        val bo = bytes.size - 0x200
        if (bo >= 0 && bo + 0x14 <= bytes.size) {
            writeLE32(bytes, bo + BEEF_MAGIC_OFFSET_FROM_BO, BEEF_MAGIC_LE)
        }
    }

    fun detect3dsGeneration(bytes: ByteArray, saveFile: File? = null): PkSaveEngine.SaveGeneration {
        val layout = when (bytes.size) {
            SIZE_XY -> LAYOUT_XY
            SIZE_ORAS -> LAYOUT_ORAS
            SIZE_SM -> LAYOUT_SM
            SIZE_USUM -> LAYOUT_USUM
            else -> return PkSaveEngine.SaveGeneration.UNKNOWN
        }
        // Accept if BEEF magic matches OR if BoxData checksum validates
        val beef = hasBeefMagic(bytes)
        val boxChk = verifyBoxChecksum(bytes, layout.gen)
        runCatching {
            Log.i("Pk3dsSaveEngine", "detect3ds: size=${bytes.size} gen=${layout.gen} beef=$beef boxChk=$boxChk player='${getPlayerName(bytes, layout.gen)}'")
        }
        if (beef || boxChk) {
            return layout.gen
        }
        // Fallback: if the save is non-blank and resides inside a known Pokémon Title ID folder matching this size
        if (saveFile != null) {
            val pathLower = saveFile.absolutePath.replace('\\', '/').lowercase()
            val tidMatch = POKEMON_TITLE_IDS.entries.firstOrNull { (tidLow, meta) ->
                meta.second == layout.gen && pathLower.contains("/$tidLow/")
            }
            val hasData = hasNonZeroBytesInSample(bytes, layout)
            if (tidMatch != null && hasData) {
                return layout.gen
            }
            // Real 3DS "main" saves of exact 415,232 / 483,328 / 441,856 / 445,952 bytes with data in MyStatus/BoxData are unambiguous
            if (saveFile.name.equals("main", ignoreCase = true) && hasData) {
                return layout.gen
            }
        }
        return PkSaveEngine.SaveGeneration.UNKNOWN
    }

    private fun hasNonZeroBytesInSample(bytes: ByteArray, layout: Layout3ds): Boolean {
        val statusEnd = (layout.myStatusOffset + layout.myStatusLen).coerceAtMost(bytes.size)
        for (i in layout.myStatusOffset.coerceAtLeast(0) until statusEnd) {
            if (bytes[i].toInt() != 0) return true
        }
        val boxSampleEnd = (layout.boxDataOffset + 0x1000).coerceAtMost(bytes.size)
        for (i in layout.boxDataOffset.coerceAtLeast(0) until boxSampleEnd) {
            if (bytes[i].toInt() != 0) return true
        }
        for (i in bytes.indices step 64) {
            if (bytes[i].toInt() != 0) return true
        }
        return false
    }

    fun verifyBoxChecksum(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Boolean {
        val layout = layoutFor(gen) ?: return false
        if (bytes.size != layout.fileSize) return false
        val chkOff = blockChecksumOffset(bytes, layout, layout.boxDataId, layout.boxDataLen)
        if (chkOff + 2 > bytes.size) return false
        val stored = readLE16(bytes, chkOff)
        val computed = computeBlockChecksum(layout, bytes, layout.boxDataOffset, layout.boxDataLen)
        return stored == computed
    }

    fun updateBoxChecksum(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration) {
        finalize3dsChecksums(bytes, gen)
    }

    /**
     * Recalculates Block 14 (BoxData) CRC-16, stamps BEEF if missing, and for Gen 7 (SM / USUM)
     * clears MemeCrypto signature in Block 36, refreshes Block 36 CRC-16, and re-signs the BEEF
     * checksum table with MemeCrypto V1 (SHA-256 + SHA-1 + AES-ECB + RSA).
     */
    fun finalize3dsChecksums(
        bytes: ByteArray,
        gen: PkSaveEngine.SaveGeneration,
        updateMyStatus: Boolean = false
    ) {
        val layout = layoutFor(gen) ?: return
        if (bytes.size != layout.fileSize) return
        stampBeefMagic(bytes)

        if (updateMyStatus) {
            val statusChkOff = blockChecksumOffset(bytes, layout, layout.myStatusId, layout.myStatusLen)
            if (statusChkOff + 2 <= bytes.size) {
                val computed = computeBlockChecksum(layout, bytes, layout.myStatusOffset, layout.myStatusLen)
                writeLE16(bytes, statusChkOff, computed)
            }
        }

        val boxChkOff = blockChecksumOffset(bytes, layout, layout.boxDataId, layout.boxDataLen)
        if (boxChkOff + 2 <= bytes.size) {
            val computed = computeBlockChecksum(layout, bytes, layout.boxDataOffset, layout.boxDataLen)
            writeLE16(bytes, boxChkOff, computed)
        }

        if (layout.isGen7) {
            val memeBlockOff = if (layout.fileSize == SIZE_USUM) 0x6C000 else 0x6BA00
            val memeBlockLen = 0x200
            val memeSigOff = memeBlockOff + 0x100
            // 1. Zero signature region inside Block 36 (matches PKHeX ClearMemeCrypto)
            for (i in memeSigOff until (memeSigOff + 0x80).coerceAtMost(bytes.size)) {
                bytes[i] = 0
            }
            // 2. Recompute Block 36 CRC-16-Invert while signature is zeroed
            val memeChkOff = blockChecksumOffset(bytes, layout, 36, memeBlockLen)
            if (memeChkOff + 2 <= bytes.size) {
                val memeChk = computeBlockChecksum(layout, bytes, memeBlockOff, memeBlockLen)
                writeLE16(bytes, memeChkOff, memeChk)
            }
            // 3. Re-sign the BEEF checksum table into Block 36 + 0x100 (matches PKHeX GetFinalData)
            MemeCrypto.signGen7InPlace(bytes)
        }
    }

    /**
     * Verifies both the BoxData CRC-16 checksum and (for Gen 7 SM/USUM) the MemeCrypto signature.
     */
    fun verify3dsSaveIntegrity(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Boolean {
        val layout = layoutFor(gen) ?: return false
        if (bytes.size != layout.fileSize) return false
        if (!verifyBoxChecksum(bytes, gen)) return false
        if (layout.isGen7 && !MemeCrypto.verifyGen7InPlace(bytes)) return false
        return true
    }

    /**
     * Pure-Kotlin port of PKHeX's MemeCrypto V1 (MemeKeyIndex.PokedexAndSaveFile) for Gen 7 3DS saves.
     */
    object MemeCrypto {
        private const val SIG_OFFSET_IN_BLOCK = 0x100
        private const val SIG_REGION_LEN = 0x80
        private const val RSA_SIG_LEN = 0x60
        private const val CHUNK = 0x10

        private val DER_3: ByteArray = byteArrayOf(
            0x30.toByte(), 0x7C.toByte(), 0x30.toByte(), 0x0D.toByte(), 0x06.toByte(), 0x09.toByte(), 0x2A.toByte(), 0x86.toByte(),
            0x48.toByte(), 0x86.toByte(), 0xF7.toByte(), 0x0D.toByte(), 0x01.toByte(), 0x01.toByte(), 0x01.toByte(), 0x05.toByte(),
            0x00.toByte(), 0x03.toByte(), 0x6B.toByte(), 0x00.toByte(), 0x30.toByte(), 0x68.toByte(), 0x02.toByte(), 0x61.toByte(),
            0x00.toByte(), 0xB6.toByte(), 0x1E.toByte(), 0x19.toByte(), 0x20.toByte(), 0x91.toByte(), 0xF9.toByte(), 0x0A.toByte(),
            0x8F.toByte(), 0x76.toByte(), 0xA6.toByte(), 0xEA.toByte(), 0xAA.toByte(), 0x9A.toByte(), 0x3C.toByte(), 0xE5.toByte(),
            0x8C.toByte(), 0x86.toByte(), 0x3F.toByte(), 0x39.toByte(), 0xAE.toByte(), 0x25.toByte(), 0x3F.toByte(), 0x03.toByte(),
            0x78.toByte(), 0x16.toByte(), 0xF5.toByte(), 0x97.toByte(), 0x58.toByte(), 0x54.toByte(), 0xE0.toByte(), 0x7A.toByte(),
            0x9A.toByte(), 0x45.toByte(), 0x66.toByte(), 0x01.toByte(), 0xE7.toByte(), 0xC9.toByte(), 0x4C.toByte(), 0x29.toByte(),
            0x75.toByte(), 0x9F.toByte(), 0xE1.toByte(), 0x55.toByte(), 0xC0.toByte(), 0x64.toByte(), 0xED.toByte(), 0xDF.toByte(),
            0xA1.toByte(), 0x11.toByte(), 0x44.toByte(), 0x3F.toByte(), 0x81.toByte(), 0xEF.toByte(), 0x1A.toByte(), 0x42.toByte(),
            0x8C.toByte(), 0xF6.toByte(), 0xCD.toByte(), 0x32.toByte(), 0xF9.toByte(), 0xDA.toByte(), 0xC9.toByte(), 0xD4.toByte(),
            0x8E.toByte(), 0x94.toByte(), 0xCF.toByte(), 0xB3.toByte(), 0xF6.toByte(), 0x90.toByte(), 0x12.toByte(), 0x0E.toByte(),
            0x8E.toByte(), 0x6B.toByte(), 0x91.toByte(), 0x11.toByte(), 0xAD.toByte(), 0xDA.toByte(), 0xF1.toByte(), 0x1E.toByte(),
            0x7C.toByte(), 0x96.toByte(), 0x20.toByte(), 0x8C.toByte(), 0x37.toByte(), 0xC0.toByte(), 0x14.toByte(), 0x3F.toByte(),
            0xF2.toByte(), 0xBF.toByte(), 0x3D.toByte(), 0x7E.toByte(), 0x83.toByte(), 0x11.toByte(), 0x41.toByte(), 0xA9.toByte(),
            0x73.toByte(), 0x02.toByte(), 0x03.toByte(), 0x01.toByte(), 0x00.toByte(), 0x01.toByte()
        )

        private val D_3: ByteArray = byteArrayOf(
            0x00.toByte(), 0x77.toByte(), 0x54.toByte(), 0x55.toByte(), 0x66.toByte(), 0x8F.toByte(), 0xFF.toByte(), 0x3C.toByte(),
            0xBA.toByte(), 0x30.toByte(), 0x26.toByte(), 0xC2.toByte(), 0xD0.toByte(), 0xB2.toByte(), 0x6B.toByte(), 0x80.toByte(),
            0x85.toByte(), 0x89.toByte(), 0x59.toByte(), 0x58.toByte(), 0x34.toByte(), 0x11.toByte(), 0x57.toByte(), 0xAE.toByte(),
            0xB0.toByte(), 0x3B.toByte(), 0x6B.toByte(), 0x04.toByte(), 0x95.toByte(), 0xEE.toByte(), 0x57.toByte(), 0x80.toByte(),
            0x3E.toByte(), 0x21.toByte(), 0x86.toByte(), 0xEB.toByte(), 0x6C.toByte(), 0xB2.toByte(), 0xEB.toByte(), 0x62.toByte(),
            0xA7.toByte(), 0x1D.toByte(), 0xF1.toByte(), 0x8A.toByte(), 0x3C.toByte(), 0x9C.toByte(), 0x65.toByte(), 0x79.toByte(),
            0x07.toByte(), 0x76.toByte(), 0x70.toByte(), 0x96.toByte(), 0x1B.toByte(), 0x3A.toByte(), 0x61.toByte(), 0x02.toByte(),
            0xDA.toByte(), 0xBE.toByte(), 0x5A.toByte(), 0x19.toByte(), 0x4A.toByte(), 0xB5.toByte(), 0x8C.toByte(), 0x32.toByte(),
            0x50.toByte(), 0xAE.toByte(), 0xD5.toByte(), 0x97.toByte(), 0xFC.toByte(), 0x78.toByte(), 0x97.toByte(), 0x8A.toByte(),
            0x32.toByte(), 0x6D.toByte(), 0xB1.toByte(), 0xD7.toByte(), 0xB2.toByte(), 0x8D.toByte(), 0xCC.toByte(), 0xCB.toByte(),
            0x2A.toByte(), 0x3E.toByte(), 0x01.toByte(), 0x4E.toByte(), 0xDB.toByte(), 0xD3.toByte(), 0x97.toByte(), 0xAD.toByte(),
            0x33.toByte(), 0xB8.toByte(), 0xF2.toByte(), 0x8C.toByte(), 0xD5.toByte(), 0x25.toByte(), 0x05.toByte(), 0x42.toByte(),
            0x51.toByte()
        )

        private val N: BigInteger = BigInteger(1, DER_3.copyOfRange(0x18, 0x18 + 0x61))
        private val E: BigInteger = BigInteger(1, DER_3.copyOfRange(0x7B, 0x7B + 0x03))
        private val D: BigInteger = BigInteger(1, D_3)

        private fun getAesKey(payload: ByteArray): ByteArray {
            val md = MessageDigest.getInstance("SHA-1")
            md.update(DER_3)
            md.update(payload)
            return md.digest().copyOf(CHUNK)
        }

        private fun getSubKey(temp: ByteArray, subkey: ByteArray) {
            var i = 0
            while (i < CHUNK) {
                val b1 = temp[i].toInt() and 0xFF
                val b2 = temp[i + 1].toInt() and 0xFF
                subkey[i] = (((b1 shl 1) + (b2 ushr 7)) and 0xFF).toByte()
                var v2 = (b2 shl 1) and 0xFF
                if (i + 2 < CHUNK) {
                    v2 = (v2 + ((temp[i + 2].toInt() and 0xFF) ushr 7)) and 0xFF
                }
                subkey[i + 1] = v2.toByte()
                i += 2
            }
            if ((temp[0].toInt() and 0x80) != 0) {
                subkey[0x0F] = (subkey[0x0F].toInt() xor 0x87).toByte()
            }
        }

        private fun xorInto(dst: ByteArray, dstOff: Int, src: ByteArray, srcOff: Int, len: Int = CHUNK) {
            for (i in 0 until len) {
                dst[dstOff + i] = ((dst[dstOff + i].toInt() xor src[srcOff + i].toInt()) and 0xFF).toByte()
            }
        }

        private fun aesEcb(mode: Int, key: ByteArray, block: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            cipher.init(mode, SecretKeySpec(key, "AES"))
            return cipher.doFinal(block)
        }

        private fun aesEncrypt(data: ByteArray) {
            val payload = data.copyOfRange(0, data.size - RSA_SIG_LEN)
            val sigOff = data.size - RSA_SIG_LEN
            val key = getAesKey(payload)
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))

            val temp = ByteArray(CHUNK)
            val nextXor = ByteArray(CHUNK)
            val sliceBuf = ByteArray(CHUNK)

            var i = 0
            while (i < RSA_SIG_LEN) {
                xorInto(data, sigOff + i, temp, 0)
                val enc = cipher.doFinal(data, sigOff + i, CHUNK)
                System.arraycopy(enc, 0, data, sigOff + i, CHUNK)
                System.arraycopy(enc, 0, temp, 0, CHUNK)
                i += CHUNK
            }

            xorInto(temp, 0, data, sigOff)
            getSubKey(temp, nextXor)
            i = 0
            while (i < RSA_SIG_LEN) {
                xorInto(data, sigOff + i, nextXor, 0)
                i += CHUNK
            }

            temp.fill(0)
            i = RSA_SIG_LEN - CHUNK
            while (i >= 0) {
                System.arraycopy(data, sigOff + i, sliceBuf, 0, CHUNK)
                val enc = cipher.doFinal(data, sigOff + i, CHUNK)
                xorInto(enc, 0, temp, 0)
                System.arraycopy(enc, 0, data, sigOff + i, CHUNK)
                System.arraycopy(sliceBuf, 0, temp, 0, CHUNK)
                i -= CHUNK
            }
        }

        private fun aesDecrypt(data: ByteArray) {
            val payload = data.copyOfRange(0, data.size - RSA_SIG_LEN)
            val sigOff = data.size - RSA_SIG_LEN
            val key = getAesKey(payload)
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))

            val temp = ByteArray(CHUNK)
            val nextXor = ByteArray(CHUNK)
            val sliceBuf = ByteArray(CHUNK)

            var i = RSA_SIG_LEN - CHUNK
            while (i >= 0) {
                xorInto(temp, 0, data, sigOff + i)
                val dec = cipher.doFinal(temp, 0, CHUNK)
                System.arraycopy(dec, 0, temp, 0, CHUNK)
                System.arraycopy(dec, 0, data, sigOff + i, CHUNK)
                i -= CHUNK
            }

            xorInto(temp, 0, data, sigOff + RSA_SIG_LEN - CHUNK)
            getSubKey(temp, nextXor)
            i = 0
            while (i < RSA_SIG_LEN) {
                xorInto(data, sigOff + i, nextXor, 0)
                i += CHUNK
            }

            nextXor.fill(0)
            i = 0
            while (i < RSA_SIG_LEN) {
                System.arraycopy(data, sigOff + i, sliceBuf, 0, CHUNK)
                val dec = cipher.doFinal(data, sigOff + i, CHUNK)
                xorInto(dec, 0, nextXor, 0)
                System.arraycopy(dec, 0, data, sigOff + i, CHUNK)
                System.arraycopy(sliceBuf, 0, nextXor, 0, CHUNK)
                i += CHUNK
            }
        }

        private fun rsaModPow96(input96: ByteArray, exp: BigInteger): ByteArray {
            val m = BigInteger(1, input96)
            val raw = m.modPow(exp, N).toByteArray()
            val out = ByteArray(RSA_SIG_LEN)
            if (raw.size >= RSA_SIG_LEN) {
                System.arraycopy(raw, raw.size - RSA_SIG_LEN, out, 0, RSA_SIG_LEN)
            } else {
                System.arraycopy(raw, 0, out, RSA_SIG_LEN - raw.size, raw.size)
            }
            return out
        }

        fun signGen7InPlace(saveBytes: ByteArray) {
            if (saveBytes.size != SIZE_SM && saveBytes.size != SIZE_USUM) return
            val isUsum = (saveBytes.size == SIZE_USUM)
            val chkTableOff = saveBytes.size - 0x200
            val chkSigLen = if (isUsum) 0x150 else 0x140
            val memeSigOff = (if (isUsum) 0x6C000 else 0x6BA00) + SIG_OFFSET_IN_BLOCK

            val buf = ByteArray(SIG_REGION_LEN)
            val sha256 = MessageDigest.getInstance("SHA-256").apply {
                update(saveBytes, chkTableOff, chkSigLen)
            }.digest()
            System.arraycopy(sha256, 0, buf, 0, sha256.size.coerceAtMost(0x20))

            // SHA-1 over first 0x78 bytes, store first 8 bytes at 0x78..0x7F
            val sha1 = MessageDigest.getInstance("SHA-1").apply {
                update(buf, 0, SIG_REGION_LEN - 8)
            }.digest()
            System.arraycopy(sha1, 0, buf, SIG_REGION_LEN - 8, 8)

            // AES encrypt 0x60-byte tail using SHA-1(DER_3 || payload)[0..15]
            aesEncrypt(buf)

            // Strip sign bit and RSA-private-sign the 0x60-byte tail
            buf[0x20] = (buf[0x20].toInt() and 0x7F).toByte()
            val rsaSig = rsaModPow96(buf.copyOfRange(0x20, SIG_REGION_LEN), D)
            System.arraycopy(rsaSig, 0, buf, 0x20, RSA_SIG_LEN)

            System.arraycopy(buf, 0, saveBytes, memeSigOff, SIG_REGION_LEN)
        }

        fun verifyGen7InPlace(saveBytes: ByteArray): Boolean {
            if (saveBytes.size != SIZE_SM && saveBytes.size != SIZE_USUM) return false
            val isUsum = (saveBytes.size == SIZE_USUM)
            val chkTableOff = saveBytes.size - 0x200
            val chkSigLen = if (isUsum) 0x150 else 0x140
            val memeSigOff = (if (isUsum) 0x6C000 else 0x6BA00) + SIG_OFFSET_IN_BLOCK

            val expectedSha256 = MessageDigest.getInstance("SHA-256").apply {
                update(saveBytes, chkTableOff, chkSigLen)
            }.digest()

            val storedRegion = saveBytes.copyOfRange(memeSigOff, memeSigOff + SIG_REGION_LEN)
            val rsaRecovered = rsaModPow96(storedRegion.copyOfRange(0x20, SIG_REGION_LEN), E)

            for (setSignBit in booleanArrayOf(false, true)) {
                val candidate = storedRegion.copyOf()
                System.arraycopy(rsaRecovered, 0, candidate, 0x20, RSA_SIG_LEN)
                if (setSignBit) {
                    candidate[0x20] = (candidate[0x20].toInt() or 0x80).toByte()
                }
                aesDecrypt(candidate)
                val sha1 = MessageDigest.getInstance("SHA-1").apply {
                    update(candidate, 0, SIG_REGION_LEN - 8)
                }.digest()
                var sha1Ok = true
                for (i in 0 until 8) {
                    if (sha1[i] != candidate[SIG_REGION_LEN - 8 + i]) {
                        sha1Ok = false
                        break
                    }
                }
                if (sha1Ok) {
                    var sha256Ok = true
                    for (i in 0 until 0x20) {
                        if (expectedSha256[i] != candidate[i]) {
                            sha256Ok = false
                            break
                        }
                    }
                    return sha256Ok
                }
            }
            return false
        }
    }

    fun getActiveBoxIndex(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val layout = layoutFor(gen) ?: return 0
        if (bytes.size != layout.fileSize) return 0
        val idx = bytes[layout.boxLayoutOffset + layout.currentBoxRel].toInt() and 0xFF
        return idx.coerceIn(0, layout.boxCount - 1)
    }

    fun getBoxName(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration, boxIndex: Int): String {
        val layout = layoutFor(gen) ?: return "CAJA ${boxIndex + 1}"
        if (bytes.size != layout.fileSize || boxIndex !in 0 until layout.boxCount) {
            return "CAJA ${boxIndex + 1}"
        }
        val off = layout.boxLayoutOffset + (boxIndex * layout.boxNameStride)
        val name = decodeUtf16Le(bytes, off, layout.boxNameStride).trim()
        return name.ifBlank { "CAJA ${boxIndex + 1}" }
    }

    fun getPlayerName(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): String {
        val layout = layoutFor(gen) ?: return "TRAINER"
        if (bytes.size != layout.fileSize) return "TRAINER"
        return decodeUtf16Le(bytes, layout.myStatusOffset + layout.otNameRel, 0x1A).trim()
            .ifBlank { "TRAINER" }
    }

    fun getPlayerId(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val layout = layoutFor(gen) ?: return 0
        if (bytes.size != layout.fileSize) return 0
        return readLE16(bytes, layout.myStatusOffset)
    }

    fun getPlayerSid(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val layout = layoutFor(gen) ?: return 0
        if (bytes.size != layout.fileSize) return 0
        return readLE16(bytes, layout.myStatusOffset + 0x02)
    }

    fun getPlayerVersion(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val layout = layoutFor(gen) ?: return 0
        if (bytes.size != layout.fileSize) return 0
        return bytes[layout.myStatusOffset + 0x04].toInt() and 0xFF
    }

    fun getPlayerGender(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val layout = layoutFor(gen) ?: return 0
        if (bytes.size != layout.fileSize) return 0
        return bytes[layout.myStatusOffset + 0x05].toInt() and 0x01
    }

    fun getPlayerSubRegion(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val layout = layoutFor(gen) ?: return 0
        if (bytes.size != layout.fileSize) return 0
        return bytes[layout.myStatusOffset + (if (layout.isGen7) 0x2E else 0x26)].toInt() and 0xFF
    }

    fun getPlayerCountry(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val layout = layoutFor(gen) ?: return 0
        if (bytes.size != layout.fileSize) return 0
        return bytes[layout.myStatusOffset + (if (layout.isGen7) 0x2F else 0x27)].toInt() and 0xFF
    }

    fun getPlayerConsoleRegion(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val layout = layoutFor(gen) ?: return 0
        if (bytes.size != layout.fileSize) return 0
        return bytes[layout.myStatusOffset + (if (layout.isGen7) 0x34 else 0x2C)].toInt() and 0xFF
    }

    fun getPlayerLanguage(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val layout = layoutFor(gen) ?: return 0
        if (bytes.size != layout.fileSize) return 0
        return bytes[layout.myStatusOffset + (if (layout.isGen7) 0x35 else 0x2D)].toInt() and 0xFF
    }

    fun updatePlayerName(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration, newName: String): Boolean {
        val layout = layoutFor(gen) ?: return false
        if (bytes.size != layout.fileSize) return false
        val clean = newName.trim().take(12)
        if (clean.isEmpty()) return false
        encodeUtf16Le(bytes, layout.myStatusOffset + layout.otNameRel, 0x1A, clean)
        finalize3dsChecksums(bytes, gen, updateMyStatus = true)
        return true
    }

    // -----------------------------------------------------------------------------------------
    // ENCRYPT / DECRYPT & 24-ORDER 56-BYTE BLOCK SHUFFLE (PK6 / PK7)
    // -----------------------------------------------------------------------------------------

    fun decryptPk3ds(encrypted: ByteArray): ByteArray {
        val out = encrypted.copyOf(PK_STORED_SIZE)
        val ec = readLE32(out, 0x00)
        // LCG stream XORs u16 words across 0x08..0xE7
        var seed = ec
        for (off in 0x08 until PK_STORED_SIZE step 2) {
            seed = (seed * 0x41C64E6DL + 0x6073L) and 0xFFFFFFFFL
            val word = readLE16(out, off)
            writeLE16(out, off, word xor ((seed ushr 16).toInt() and 0xFFFF))
        }
        // Unshuffle 4 x 56-byte blocks (matches PKHeX PokeCrypto.Shuffle67)
        val sv = (((ec ushr 13) and 31L) % 24L).toInt()
        val order = PkNdsSaveEngine.BLOCK_ORDERS[sv]
        val unshuffled = out.copyOf()
        for (logicalBlock in 0..3) {
            val srcSlot = order[logicalBlock]
            System.arraycopy(
                out,
                0x08 + (srcSlot * BLOCK_SIZE),
                unshuffled,
                0x08 + (logicalBlock * BLOCK_SIZE),
                BLOCK_SIZE
            )
        }
        return unshuffled
    }

    fun encryptPk3ds(decrypted: ByteArray): ByteArray {
        val out = decrypted.copyOf(PK_STORED_SIZE)
        val ec = readLE32(out, 0x00)
        // Recompute 16-bit word-sum checksum over 0x08..0xE7
        var sum = 0
        for (off in 0x08 until PK_STORED_SIZE step 2) {
            sum = (sum + readLE16(out, off)) and 0xFFFF
        }
        writeLE16(out, 0x06, sum)
        writeLE16(out, 0x04, 0) // Sanity

        // Shuffle 4 x 56-byte blocks (exact inverse of unshuffle; matches PKHeX BlockPositionInvert)
        val sv = (((ec ushr 13) and 31L) % 24L).toInt()
        val order = PkNdsSaveEngine.BLOCK_ORDERS[sv]
        val shuffled = out.copyOf()
        for (logicalBlock in 0..3) {
            val dstSlot = order[logicalBlock]
            System.arraycopy(
                out,
                0x08 + (logicalBlock * BLOCK_SIZE),
                shuffled,
                0x08 + (dstSlot * BLOCK_SIZE),
                BLOCK_SIZE
            )
        }
        // Encrypt with LCG
        var seed = ec
        for (off in 0x08 until PK_STORED_SIZE step 2) {
            seed = (seed * 0x41C64E6DL + 0x6073L) and 0xFFFFFFFFL
            val word = readLE16(shuffled, off)
            writeLE16(shuffled, off, word xor ((seed ushr 16).toInt() and 0xFFFF))
        }
        return shuffled
    }

    fun isValidPk3dsChecksum(decrypted: ByteArray): Boolean {
        if (decrypted.size < PK_STORED_SIZE) return false
        val stored = readLE16(decrypted, 0x06)
        var sum = 0
        for (off in 0x08 until PK_STORED_SIZE step 2) {
            sum = (sum + readLE16(decrypted, off)) and 0xFFFF
        }
        return stored == sum
    }

    fun parsePk3ds(decrypted: ByteArray, gen: PkSaveEngine.SaveGeneration, slot: Int): UniversalMonster? {
        if (decrypted.size < PK_STORED_SIZE) return null
        val species = readLE16(decrypted, 0x08)
        if (species !in 1..807) return null
        if (!isValidPk3dsChecksum(decrypted)) return null

        val heldItem = readLE16(decrypted, 0x0A)
        val tid = readLE16(decrypted, 0x0C)
        val sid = readLE16(decrypted, 0x0E)
        val exp = readLE32(decrypted, 0x10).toInt()
        val ability = decrypted[0x14].toInt() and 0xFF
        val pid = readLE32(decrypted, 0x18).toInt()
        val nature = (decrypted[0x1C].toInt() and 0xFF).let { if (it in 0..24) it else -1 }
        val flagsByte = decrypted[0x1D].toInt() and 0xFF
        val rawGender = (flagsByte ushr 1) and 0x03
        val gender = PkLegalityAndDataEngine.sanitizeGenderForSpecies(species, rawGender)
        val form = (flagsByte ushr 3) and 0x1F

        val evHp = decrypted[0x1E].toInt() and 0xFF
        val evAtk = decrypted[0x1F].toInt() and 0xFF
        val evDef = decrypted[0x20].toInt() and 0xFF
        val evSpd = decrypted[0x21].toInt() and 0xFF
        val evSpa = decrypted[0x22].toInt() and 0xFF
        val evSpdDef = decrypted[0x23].toInt() and 0xFF
        val pokerus = decrypted[0x2B].toInt() and 0xFF

        val nickname = decodeUtf16Le(decrypted, 0x40, 24).trim()
        val move1 = readLE16(decrypted, 0x5A)
        val move2 = readLE16(decrypted, 0x5C)
        val move3 = readLE16(decrypted, 0x5E)
        val move4 = readLE16(decrypted, 0x60)

        val iv32 = readLE32(decrypted, 0x74)
        val ivHp = (iv32 and 0x1FL).toInt()
        val ivAtk = ((iv32 ushr 5) and 0x1FL).toInt()
        val ivDef = ((iv32 ushr 10) and 0x1FL).toInt()
        val ivSpd = ((iv32 ushr 15) and 0x1FL).toInt()
        val ivSpa = ((iv32 ushr 20) and 0x1FL).toInt()
        val ivSpdDef = ((iv32 ushr 25) and 0x1FL).toInt()

        val otName = decodeUtf16Le(decrypted, 0xB0, 24).trim().ifBlank { "TRAINER" }
        val metYrRaw = decrypted[0xD4].toInt() and 0xFF
        val metYear = if (metYrRaw > 0) 2000 + metYrRaw else 0
        val metMonth = decrypted[0xD5].toInt() and 0xFF
        val metDay = decrypted[0xD6].toInt() and 0xFF
        val metLocation = readLE16(decrypted, 0xDA)
        val ball = (decrypted[0xDC].toInt() and 0xFF).coerceIn(1, 26)
        val metByte = decrypted[0xDD].toInt() and 0xFF
        val metLevel = (metByte and 0x7F).coerceIn(1, 100)
        val otGender = (metByte ushr 7) and 0x01
        val originGame = decrypted[0xDF].toInt() and 0xFF
        val language = decrypted[0xE3].toInt() and 0xFF
        val estimatedLevel = PkSaveEngine.estimateLevelFromExp(species, exp).coerceIn(1, 100)
        val level = if (exp > 0) estimatedLevel else metLevel

        val isShiny = ((tid xor sid xor (pid and 0xFFFF) xor ((pid ushr 16) and 0xFFFF)) < 16)

        return UniversalMonster(
            vaultSlot = slot,
            nationalDex = species,
            nickname = nickname.ifBlank { PkSaveEngine.getSpeciesName(species) },
            level = level,
            exp = exp,
            move1 = move1,
            move2 = move2,
            move3 = move3,
            move4 = move4,
            ivHp = ivHp,
            ivAtk = ivAtk,
            ivDef = ivDef,
            ivSpd = ivSpd,
            ivSpa = ivSpa,
            ivSpdDef = ivSpdDef,
            isShiny = isShiny,
            otName = otName,
            otId = tid,
            otSid = sid,
            abilityId = ability,
            formId = form,
            sourceGen = gen.generationNumber,
            raw3dsBytes = decrypted.copyOf(PK_STORED_SIZE),
            heldItem = heldItem,
            pokeBall = ball,
            nature = nature,
            evHp = evHp,
            evAtk = evAtk,
            evDef = evDef,
            evSpd = evSpd,
            evSpa = evSpa,
            evSpdDef = evSpdDef,
            metYear = metYear,
            metMonth = metMonth,
            metDay = metDay,
            gender = gender,
            pokerus = pokerus,
            originGame = originGame,
            language = language,
            otGender = otGender,
            metLocation = metLocation
        )
    }

    fun buildPk3ds(
        monster: UniversalMonster,
        gen: PkSaveEngine.SaveGeneration,
        saveBytes: ByteArray? = null
    ): ByteArray {
        val targetGen = gen.generationNumber.coerceIn(6, 7)
        val maxSpecies = gen.maxNationalDex.coerceAtLeast(if (targetGen >= 7) 802 else 721)
        val maxBall = gen.maxBallId.takeIf { it > 0 } ?: PkLegalityAndDataEngine.maxLegalBallForSaveGen(gen)

        val raw = monster.raw3dsBytes?.takeIf { it.size == PK_STORED_SIZE }?.copyOf()
            ?: ByteArray(PK_STORED_SIZE).also { buf ->
                val ec = (Random.nextLong() and 0xFFFFFFFFL).let { if (it == 0L) 1L else it }
                writeLE32(buf, 0x00, ec)
            }

        val species = monster.nationalDex.coerceIn(1, maxSpecies)
        val tid = monster.otId and 0xFFFF
        val sid = monster.otSid and 0xFFFF
        val nature = monster.effectiveNature.coerceIn(0, 24)
        var pid = readLE32(raw, 0x18).toInt()
        if (pid == 0) {
            pid = (Random.nextInt() and 0x7FFFFFFF).coerceAtLeast(1)
        }
        val curShiny = ((tid xor sid xor (pid and 0xFFFF) xor ((pid ushr 16) and 0xFFFF)) < 16)
        if (monster.isShiny && !curShiny) {
            val high = (pid ushr 16) and 0xFFFF
            val neededLow = (tid xor sid xor high) and 0xFFFF
            pid = (high shl 16) or neededLow
        } else if (!monster.isShiny && curShiny) {
            pid = pid xor 0x00001000
        }

        val targetItem = PkLegalityAndDataEngine.mapOrSanitizeItemForSaveGen(monster.heldItem, monster.sourceGen, gen)
        val safeLevel = monster.level.coerceIn(1, 100)
        val minExp = PkSaveEngine.getExpForLevel(species, safeLevel)
        val maxExp = if (safeLevel >= 100) minExp else (PkSaveEngine.getExpForLevel(species, safeLevel + 1) - 1).coerceAtLeast(minExp)
        val exp = if (monster.exp in minExp..maxExp) monster.exp else minExp

        // Enforce EV cap <= 252 per stat and total <= 510
        val evs = intArrayOf(
            monster.evHp.coerceIn(0, 252),
            monster.evAtk.coerceIn(0, 252),
            monster.evDef.coerceIn(0, 252),
            monster.evSpd.coerceIn(0, 252),
            monster.evSpa.coerceIn(0, 252),
            monster.evSpdDef.coerceIn(0, 252)
        )
        var evSum = evs.sum()
        if (evSum > 510) {
            val scale = 510.0 / evSum.toDouble()
            for (i in evs.indices) evs[i] = (evs[i] * scale).toInt().coerceIn(0, 252)
            evSum = evs.sum()
            var idx = 0
            while (evSum > 510 && idx < evs.size) {
                val cut = minOf(evs[idx], evSum - 510)
                evs[idx] -= cut
                evSum -= cut
                idx++
            }
        }

        val safeAbility = PkSaveEngine.sanitizeAbilityForGeneration(monster.abilityId, gen)
        val safeForm = PkSaveEngine.sanitizeFormForGeneration(species, monster.formId, gen)
        val safeGender = PkLegalityAndDataEngine.sanitizeGenderForSpecies(species, monster.gender)

        writeLE16(raw, 0x08, species)
        writeLE16(raw, 0x0A, targetItem.coerceAtLeast(0))
        writeLE16(raw, 0x0C, tid)
        writeLE16(raw, 0x0E, sid)
        writeLE32(raw, 0x10, exp.toLong() and 0xFFFFFFFFL)
        raw[0x14] = (safeAbility and 0xFF).toByte()
        if ((raw[0x15].toInt() and 0xFF) == 0) raw[0x15] = 1
        writeLE32(raw, 0x18, pid.toLong() and 0xFFFFFFFFL)
        raw[0x1C] = nature.toByte()
        // Preserve fateful encounter bit 0; set species-valid gender (bits 1..2) & safe form (bits 3..7)
        val fatefulBit = raw[0x1D].toInt() and 0x01
        val formByte = fatefulBit or ((safeGender and 0x03) shl 1) or ((safeForm and 0x1F) shl 3)
        raw[0x1D] = formByte.toByte()

        raw[0x1E] = evs[0].toByte()
        raw[0x1F] = evs[1].toByte()
        raw[0x20] = evs[2].toByte()
        raw[0x21] = evs[3].toByte()
        raw[0x22] = evs[4].toByte()
        raw[0x23] = evs[5].toByte()
        raw[0x2B] = (monster.pokerus and 0xFF).toByte()

        val nick = monster.nickname.ifBlank { PkSaveEngine.getSpeciesName(species) }.take(12)
        encodeUtf16Le(raw, 0x40, 24, nick)
        // Mandatory PK6/PK7 nickname terminator (0x58..0x59)
        writeLE16(raw, 0x58, 0)

        val maxMove = gen.maxMoveId.takeIf { it > 0 } ?: if (targetGen >= 7) 728 else 621
        val moves = intArrayOf(
            if (monster.move1 in 1..maxMove) monster.move1 else 33, // Tackle fallback
            if (monster.move2 in 1..maxMove) monster.move2 else 0,
            if (monster.move3 in 1..maxMove) monster.move3 else 0,
            if (monster.move4 in 1..maxMove) monster.move4 else 0
        )
        for (i in 0..3) {
            writeLE16(raw, 0x5A + i * 2, moves[i])
            if (moves[i] > 0 && (raw[0x62 + i].toInt() and 0xFF) == 0) {
                raw[0x62 + i] = PkLegalityAndDataEngine.getMoveInfo(moves[i]).pp.coerceIn(5, 40).toByte()
            } else if (moves[i] == 0) {
                raw[0x62 + i] = 0
            }
        }

        val oldIv32 = readLE32(raw, 0x74)
        val preservedFlags = oldIv32 and 0xC0000000L // isEgg / isNicknamed
        val newIv32 = preservedFlags or
            (monster.ivHp.coerceIn(0, 31).toLong()) or
            (monster.ivAtk.coerceIn(0, 31).toLong() shl 5) or
            (monster.ivDef.coerceIn(0, 31).toLong() shl 10) or
            (monster.ivSpd.coerceIn(0, 31).toLong() shl 15) or
            (monster.ivSpa.coerceIn(0, 31).toLong() shl 20) or
            (monster.ivSpdDef.coerceIn(0, 31).toLong() shl 25)
        writeLE32(raw, 0x74, newIv32)

        val ot = monster.otName.ifBlank { "SF-EMU" }.take(12)
        encodeUtf16Le(raw, 0xB0, 24, ot)
        // Mandatory PK6/PK7 OT terminator (0xC8..0xC9)
        writeLE16(raw, 0xC8, 0)

        // Safe CurrentHandler / HT_Name / Friendship / MetDate / MetLocation / Region metadata
        if ((raw[0xCA].toInt() and 0xFF) == 0) raw[0xCA] = 70
        val sameOtAsSave = saveBytes != null && ot.equals(getPlayerName(saveBytes, gen), ignoreCase = true)
        if (saveBytes != null) {
            val saveOt = getPlayerName(saveBytes, gen)
            if (!sameOtAsSave && saveOt.isNotBlank()) {
                raw[0x93] = 1
                encodeUtf16Le(raw, 0x78, 24, saveOt.take(12))
                writeLE16(raw, 0x90, 0)
                if ((raw[0xA2].toInt() and 0xFF) == 0) raw[0xA2] = 70
            } else {
                raw[0x93] = 0
            }
        } else if ((raw[0x93].toInt() and 0xFF) == 1 && (raw[0xA2].toInt() and 0xFF) == 0) {
            raw[0xA2] = 70
        }

        // Coherent Met Date (never leave 0-0-2000!)
        if (monster.metYear in 2000..2099 && monster.metMonth in 1..12 && monster.metDay in 1..31) {
            raw[0xD4] = (monster.metYear - 2000).toByte()
            raw[0xD5] = monster.metMonth.toByte()
            raw[0xD6] = monster.metDay.toByte()
        } else if ((raw[0xD4].toInt() and 0xFF) == 0 || (raw[0xD5].toInt() and 0xFF) == 0 || (raw[0xD6].toInt() and 0xFF) == 0) {
            val cal = java.util.Calendar.getInstance()
            raw[0xD4] = (cal.get(java.util.Calendar.YEAR) - 2000).coerceIn(1, 99).toByte()
            raw[0xD5] = (cal.get(java.util.Calendar.MONTH) + 1).coerceIn(1, 12).toByte()
            raw[0xD6] = cal.get(java.util.Calendar.DAY_OF_MONTH).coerceIn(1, 31).toByte()
        }

        val defaultMetLoc = if (sameOtAsSave) {
            when (gen) {
                PkSaveEngine.SaveGeneration.GEN6_XY -> 10   // Route 2 (Kalos)
                PkSaveEngine.SaveGeneration.GEN6_ORAS -> 16 // Route 101 (Hoenn)
                PkSaveEngine.SaveGeneration.GEN7_SM -> 6    // Route 1 (Alola)
                PkSaveEngine.SaveGeneration.GEN7_USUM -> 6  // Route 1 (Alola)
                else -> 30001
            }
        } else 30001
        if (monster.metLocation > 0) {
            writeLE16(raw, 0xDA, monster.metLocation)
        } else if (readLE16(raw, 0xDA) == 0) {
            writeLE16(raw, 0xDA, defaultMetLoc)
        }

        val saveConsoleReg = if (saveBytes != null) getPlayerConsoleRegion(saveBytes, gen) else 0
        val saveCountry = if (saveBytes != null) getPlayerCountry(saveBytes, gen) else 0
        val saveSubReg = if (saveBytes != null) getPlayerSubRegion(saveBytes, gen) else 0
        val saveLang = if (saveBytes != null) getPlayerLanguage(saveBytes, gen) else 0
        val saveVer = if (saveBytes != null) getPlayerVersion(saveBytes, gen) else 0
        val saveOtGender = if (saveBytes != null) getPlayerGender(saveBytes, gen) else 0

        if ((raw[0xE0].toInt() and 0xFF) == 0) raw[0xE0] = (if (saveConsoleReg > 0) saveConsoleReg else 1).toByte()
        if ((raw[0xE1].toInt() and 0xFF) == 0) raw[0xE1] = (if (saveCountry > 0) saveCountry else 49).toByte()
        if ((raw[0xE2].toInt() and 0xFF) == 0 && saveSubReg > 0) raw[0xE2] = saveSubReg.toByte()
        if (monster.language > 0) {
            raw[0xE3] = monster.language.toByte()
        } else if ((raw[0xE3].toInt() and 0xFF) == 0) {
            raw[0xE3] = (if (saveLang > 0) saveLang else PkLegalityAndDataEngine.defaultLanguageForLocale()).toByte()
        }

        // Natural OT memory when missing
        if ((raw[0x93].toInt() and 0xFF) == 0 && (raw[0xCD].toInt() and 0xFF) == 0) {
            raw[0xCC] = 1
            raw[0xCD] = 4
            raw[0xCE] = 0
            raw[0xCF] = 1
        }

        raw[0xDC] = monster.pokeBall.coerceIn(1, maxBall).toByte()
        val effectiveOtGender = if (monster.otGender in 0..1) monster.otGender else saveOtGender
        val metLvlVal = if ((raw[0xDD].toInt() and 0x7F) == 0) safeLevel else (raw[0xDD].toInt() and 0x7F)
        raw[0xDD] = ((metLvlVal and 0x7F) or ((effectiveOtGender and 0x01) shl 7)).toByte()

        if (monster.originGame > 0) {
            raw[0xDF] = monster.originGame.toByte()
        } else if (raw[0xDF].toInt() == 0) {
            raw[0xDF] = (if (saveVer > 0) saveVer else when (gen) {
                PkSaveEngine.SaveGeneration.GEN6_XY -> 24
                PkSaveEngine.SaveGeneration.GEN6_ORAS -> 27
                PkSaveEngine.SaveGeneration.GEN7_SM -> 30
                PkSaveEngine.SaveGeneration.GEN7_USUM -> 32
                else -> 24
            }).toByte()
        }

        // Update checksum in decrypted copy
        var sum = 0
        for (off in 0x08 until PK_STORED_SIZE step 2) {
            sum = (sum + readLE16(raw, off)) and 0xFFFF
        }
        writeLE16(raw, 0x06, sum)
        return raw
    }

    fun read3dsBox(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration, boxIndex: Int): List<UniversalMonster?> {
        val layout = layoutFor(gen) ?: return List(SLOTS_PER_BOX) { null }
        if (bytes.size != layout.fileSize || boxIndex !in 0 until layout.boxCount) {
            return List(SLOTS_PER_BOX) { null }
        }
        val result = MutableList<UniversalMonster?>(SLOTS_PER_BOX) { null }
        val boxStart = layout.boxDataOffset + (boxIndex * SLOTS_PER_BOX * PK_STORED_SIZE)
        for (slot in 0 until SLOTS_PER_BOX) {
            val slotOff = boxStart + (slot * PK_STORED_SIZE)
            if (slotOff + PK_STORED_SIZE > bytes.size) break
            val enc = bytes.copyOfRange(slotOff, slotOff + PK_STORED_SIZE)
            val dec = decryptPk3ds(enc)
            val mon = parsePk3ds(dec, gen, slot)
            result[slot] = mon
        }
        return result
    }

    /**
     * Surgical single-slot write for 3DS PK6/PK7 boxes.
     * Leaves the other 29 slots in the box completely untouched bit-for-bit.
     */
    fun write3dsSlot(
        bytes: ByteArray,
        gen: PkSaveEngine.SaveGeneration,
        boxIndex: Int,
        slotIndex: Int,
        monster: UniversalMonster?
    ): Boolean {
        val layout = layoutFor(gen) ?: return false
        if (bytes.size != layout.fileSize || boxIndex !in 0 until layout.boxCount || slotIndex !in 0 until SLOTS_PER_BOX) {
            return false
        }
        val slotOff = layout.boxDataOffset + (boxIndex * SLOTS_PER_BOX * PK_STORED_SIZE) + (slotIndex * PK_STORED_SIZE)
        if (slotOff + PK_STORED_SIZE > bytes.size) return false
        if (monster == null) {
            val empty = encryptPk3ds(ByteArray(PK_STORED_SIZE))
            System.arraycopy(empty, 0, bytes, slotOff, PK_STORED_SIZE)
        } else {
            val dec = if (!monster.isEdited && monster.raw3dsBytes?.size == PK_STORED_SIZE && monster.sourceGen == gen.generationNumber) {
                monster.raw3dsBytes!!.copyOf()
            } else {
                buildPk3ds(monster, gen, bytes)
            }
            val enc = encryptPk3ds(dec)
            System.arraycopy(enc, 0, bytes, slotOff, PK_STORED_SIZE)
        }
        finalize3dsChecksums(bytes, gen)
        return true
    }

    fun write3dsBox(
        bytes: ByteArray,
        gen: PkSaveEngine.SaveGeneration,
        boxIndex: Int,
        monsters: List<UniversalMonster?>
    ) {
        val layout = layoutFor(gen) ?: return
        if (bytes.size != layout.fileSize || boxIndex !in 0 until layout.boxCount) return
        val boxStart = layout.boxDataOffset + (boxIndex * SLOTS_PER_BOX * PK_STORED_SIZE)
        for (slot in 0 until SLOTS_PER_BOX) {
            val slotOff = boxStart + (slot * PK_STORED_SIZE)
            if (slotOff + PK_STORED_SIZE > bytes.size) break
            val mon = monsters.getOrNull(slot)
            if (mon == null) {
                // Empty PK6/PK7 slot is encrypted zeros (EC=0, species=0)
                val empty = encryptPk3ds(ByteArray(PK_STORED_SIZE))
                System.arraycopy(empty, 0, bytes, slotOff, PK_STORED_SIZE)
            } else {
                val dec = if (!mon.isEdited && mon.raw3dsBytes?.size == PK_STORED_SIZE && mon.sourceGen == gen.generationNumber) {
                    mon.raw3dsBytes!!.copyOf()
                } else {
                    buildPk3ds(mon, gen, bytes)
                }
                val enc = encryptPk3ds(dec)
                System.arraycopy(enc, 0, bytes, slotOff, PK_STORED_SIZE)
            }
        }
        finalize3dsChecksums(bytes, gen)
    }

    /**
     * Auto-discovers 3DS Pokémon "main" saves recursively across Azahar RF's SDMC,
     * user directory, app filesDir, and externalFilesDir (case-insensitive TitleIDs & non-zero ID0/ID1 folders).
     */
    fun discover3dsPokemonSaves(context: Context): List<Discovered3dsSave> {
        val app = context.applicationContext
        val userDir = AzaharRfEngine.getUserDir(app)
        val roots = linkedSetOf<String>()
        val rootFiles = mutableListOf<File>()
        fun addRoot(f: File?) {
            if (f != null && f.isDirectory) {
                val canon = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                if (roots.add(canon)) rootFiles.add(f)
            }
        }
        addRoot(File(userDir, "sdmc"))
        addRoot(userDir)
        addRoot(app.filesDir)
        addRoot(app.getExternalFilesDir(null))

        val exactSizes = setOf(SIZE_XY.toLong(), SIZE_ORAS.toLong(), SIZE_SM.toLong(), SIZE_USUM.toLong())
        val skipDirs = setOf("shaders", "gpu", "log", "states", "cache", "covers", "pkvault_sprites", "lib", "code_cache", "shared_prefs", "databases")

        val seenCanonical = HashSet<String>()
        val candidates = mutableListOf<File>()

        fun walk(dir: File, depth: Int) {
            if (depth > 10) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (child.isDirectory) {
                    val dName = child.name.lowercase()
                    if (dName in skipDirs) continue
                    walk(child, depth + 1)
                } else if (child.isFile) {
                    val fNameLower = child.name.lowercase()
                    if (fNameLower.endsWith(".bak") || fNameLower.endsWith(".pkvtmp") || fNameLower.endsWith(".tmp")) continue
                    val len = child.length()
                    if (len <= 0L) continue
                    val pathLower = child.absolutePath.replace('\\', '/').lowercase()
                    val isKnownSize = len in exactSizes
                    val isMainInPokemonTid = child.name.equals("main", ignoreCase = true) &&
                        POKEMON_TITLE_IDS.keys.any { pathLower.contains("/$it/") }
                    if (isKnownSize || isMainInPokemonTid) {
                        val canon = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
                        if (seenCanonical.add(canon)) {
                            candidates.add(child)
                        }
                    }
                }
            }
        }

        for (root in rootFiles) {
            walk(root, 0)
        }

        val found = mutableListOf<Discovered3dsSave>()
        for (file in candidates) {
            val pathLower = file.absolutePath.replace('\\', '/').lowercase()
            val tidEntry = POKEMON_TITLE_IDS.entries.firstOrNull { (tidLow, _) ->
                pathLower.contains("/$tidLow/")
            }
            val len = file.length()
            if (len !in exactSizes) {
                runCatching {
                    Log.w("Pk3dsSaveEngine", "Unexpected 3DS save size=$len for ${file.absolutePath}")
                }
            }
            val gen = if (len in exactSizes) {
                val bytes = runCatching { file.readBytes() }.getOrNull()
                if (bytes != null) detect3dsGeneration(bytes, file) else (tidEntry?.value?.second ?: PkSaveEngine.SaveGeneration.UNKNOWN)
            } else {
                tidEntry?.value?.second ?: PkSaveEngine.SaveGeneration.UNKNOWN
            }
            if (gen == PkSaveEngine.SaveGeneration.UNKNOWN && tidEntry == null) continue
            val finalGen = if (gen != PkSaveEngine.SaveGeneration.UNKNOWN) gen else tidEntry!!.value.second
            val displayTitle = tidEntry?.value?.first ?: when (finalGen) {
                PkSaveEngine.SaveGeneration.GEN6_XY -> "Pokémon X/Y"
                PkSaveEngine.SaveGeneration.GEN6_ORAS -> "Pokémon OR/AS"
                PkSaveEngine.SaveGeneration.GEN7_SM -> "Pokémon Sun/Moon"
                PkSaveEngine.SaveGeneration.GEN7_USUM -> "Pokémon US/UM"
                else -> file.name
            }
            val tidLow = tidEntry?.key ?: ""
            found.add(Discovered3dsSave(tidLow, displayTitle, finalGen, file))
        }

        found.sortByDescending { it.saveFile.lastModified() }
        runCatching {
            Log.i("Pk3dsSaveEngine", "Discovered ${found.size} 3DS save(s): ${found.joinToString { "${it.displayTitle}(${it.saveFile.length()}B)@${it.saveFile.absolutePath}" }}")
        }
        return found
    }

    // --- UTF-16LE string helpers ---
    private fun decodeUtf16Le(bytes: ByteArray, offset: Int, byteLen: Int): String {
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < byteLen && offset + i + 1 < bytes.size) {
            val code = readLE16(bytes, offset + i)
            if (code == 0 || code == 0xFFFF) break
            sb.append(code.toChar())
            i += 2
        }
        return sb.toString()
    }

    private fun encodeUtf16Le(bytes: ByteArray, offset: Int, byteLen: Int, text: String) {
        val end = (offset + byteLen).coerceAtMost(bytes.size)
        for (p in offset until end) bytes[p] = 0
        var i = 0
        for (ch in text) {
            if (offset + i + 1 >= end) break
            writeLE16(bytes, offset + i, ch.code and 0xFFFF)
            i += 2
        }
    }

    private fun readLE16(data: ByteArray, off: Int): Int {
        return (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)
    }

    private fun writeLE16(data: ByteArray, off: Int, value: Int) {
        data[off] = (value and 0xFF).toByte()
        data[off + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun readLE32(data: ByteArray, off: Int): Long {
        return (data[off].toLong() and 0xFFL) or
            ((data[off + 1].toLong() and 0xFFL) shl 8) or
            ((data[off + 2].toLong() and 0xFFL) shl 16) or
            ((data[off + 3].toLong() and 0xFFL) shl 24)
    }

    private fun writeLE32(data: ByteArray, off: Int, value: Long) {
        data[off] = (value and 0xFFL).toByte()
        data[off + 1] = ((value ushr 8) and 0xFFL).toByte()
        data[off + 2] = ((value ushr 16) and 0xFFL).toByte()
        data[off + 3] = ((value ushr 24) and 0xFFL).toByte()
    }
}
