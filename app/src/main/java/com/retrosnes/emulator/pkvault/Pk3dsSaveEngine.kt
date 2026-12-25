package com.retrosnes.emulator.pkvault

import android.content.Context
import com.retrosnes.emulator.core.AzaharRfEngine
import java.io.File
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
 *  - SAV7USUM: 0x6CE00 (445,952 B), 32 cajas, BoxData id=14 @0x05200, len=0x36600
 *  - Gen 6 checksum: CRC-16-CCITT (poly 0x1021, init 0xFFFF, sin XOR final)
 *  - Gen 7 checksum: CRC-16-Invert (IBM/ARC reflected poly 0xA001, init 0xFFFF, ~chk)
 *  - PK6 / PK7 almacenado: 232 bytes (4 bloques x 56 bytes en 0x08..0xE7)
 */
object Pk3dsSaveEngine {

    const val SIZE_XY = 0x65600    // 415,232
    const val SIZE_ORAS = 0x76000  // 483,328
    const val SIZE_SM = 0x6BE00    // 441,856
    const val SIZE_USUM = 0x6CE00  // 445,952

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

    private fun blockChecksumOffset(layout: Layout3ds, blockId: Int): Int {
        return layout.blockMetaOffset + 0x14 + (blockId * 8) + 6
    }

    fun hasBeefMagic(bytes: ByteArray): Boolean {
        val bo = bytes.size - 0x200
        if (bo < 0 || bo + 0x14 > bytes.size) return false
        val magic = readLE32(bytes, bo + BEEF_MAGIC_OFFSET_FROM_BO)
        return magic == BEEF_MAGIC_LE || magic == BEEF_MAGIC_BE
    }

    fun stampBeefMagic(bytes: ByteArray) {
        val bo = bytes.size - 0x200
        if (bo >= 0 && bo + 0x14 <= bytes.size) {
            writeLE32(bytes, bo + BEEF_MAGIC_OFFSET_FROM_BO, BEEF_MAGIC_LE)
        }
    }

    fun detect3dsGeneration(bytes: ByteArray): PkSaveEngine.SaveGeneration {
        val layout = when (bytes.size) {
            SIZE_XY -> LAYOUT_XY
            SIZE_ORAS -> LAYOUT_ORAS
            SIZE_SM -> LAYOUT_SM
            SIZE_USUM -> LAYOUT_USUM
            else -> return PkSaveEngine.SaveGeneration.UNKNOWN
        }
        // Accept if BEEF magic matches OR if BoxData checksum validates
        if (hasBeefMagic(bytes) || verifyBoxChecksum(bytes, layout.gen)) {
            return layout.gen
        }
        return PkSaveEngine.SaveGeneration.UNKNOWN
    }

    fun verifyBoxChecksum(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Boolean {
        val layout = layoutFor(gen) ?: return false
        if (bytes.size != layout.fileSize) return false
        val chkOff = blockChecksumOffset(layout, layout.boxDataId)
        if (chkOff + 2 > bytes.size) return false
        val stored = readLE16(bytes, chkOff)
        val computed = computeBlockChecksum(layout, bytes, layout.boxDataOffset, layout.boxDataLen)
        return stored == computed
    }

    fun updateBoxChecksum(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration) {
        val layout = layoutFor(gen) ?: return
        if (bytes.size != layout.fileSize) return
        val chkOff = blockChecksumOffset(layout, layout.boxDataId)
        if (chkOff + 2 > bytes.size) return
        val computed = computeBlockChecksum(layout, bytes, layout.boxDataOffset, layout.boxDataLen)
        writeLE16(bytes, chkOff, computed)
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
        // Unshuffle 4 x 56-byte blocks
        val sv = (((ec ushr 13) and 31L) % 24L).toInt()
        val order = PkNdsSaveEngine.BLOCK_ORDERS[sv]
        val unshuffled = out.copyOf()
        for (slotIdx in 0..3) {
            val logicalBlock = order[slotIdx]
            System.arraycopy(
                out,
                0x08 + (slotIdx * BLOCK_SIZE),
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

        // Shuffle 4 x 56-byte blocks
        val sv = (((ec ushr 13) and 31L) % 24L).toInt()
        val order = PkNdsSaveEngine.BLOCK_ORDERS[sv]
        val shuffled = out.copyOf()
        for (slotIdx in 0..3) {
            val logicalBlock = order[slotIdx]
            System.arraycopy(
                out,
                0x08 + (logicalBlock * BLOCK_SIZE),
                shuffled,
                0x08 + (slotIdx * BLOCK_SIZE),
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
        val form = (decrypted[0x1D].toInt() ushr 3) and 0x1F

        val evHp = decrypted[0x1E].toInt() and 0xFF
        val evAtk = decrypted[0x1F].toInt() and 0xFF
        val evDef = decrypted[0x20].toInt() and 0xFF
        val evSpd = decrypted[0x21].toInt() and 0xFF
        val evSpa = decrypted[0x22].toInt() and 0xFF
        val evSpdDef = decrypted[0x23].toInt() and 0xFF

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
        val ball = (decrypted[0xDC].toInt() and 0xFF).coerceIn(1, 26)
        val metLevel = (decrypted[0xDD].toInt() and 0x7F).coerceIn(1, 100)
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
            evSpdDef = evSpdDef
        )
    }

    fun buildPk3ds(monster: UniversalMonster, gen: PkSaveEngine.SaveGeneration): ByteArray {
        val targetGen = gen.generationNumber.coerceIn(6, 7)
        val maxSpecies = if (targetGen >= 7) 807 else 721
        val maxBall = PkLegalityAndDataEngine.maxLegalBallForGen(targetGen)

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

        val targetItem = PkLegalityAndDataEngine.convertHeldItemBetweenGens(monster.heldItem, monster.sourceGen, targetGen)
        val exp = if (monster.exp > 0) monster.exp else PkSaveEngine.getExpForLevel(species, monster.level)

        writeLE16(raw, 0x08, species)
        writeLE16(raw, 0x0A, targetItem.coerceAtLeast(0))
        writeLE16(raw, 0x0C, tid)
        writeLE16(raw, 0x0E, sid)
        writeLE32(raw, 0x10, exp.toLong() and 0xFFFFFFFFL)
        if (monster.abilityId > 0) raw[0x14] = (monster.abilityId and 0xFF).toByte()
        if ((raw[0x15].toInt() and 0xFF) == 0) raw[0x15] = 1
        writeLE32(raw, 0x18, pid.toLong() and 0xFFFFFFFFL)
        raw[0x1C] = nature.toByte()
        val formByte = (raw[0x1D].toInt() and 0x07) or ((monster.formId and 0x1F) shl 3)
        raw[0x1D] = formByte.toByte()

        raw[0x1E] = monster.evHp.coerceIn(0, 252).toByte()
        raw[0x1F] = monster.evAtk.coerceIn(0, 252).toByte()
        raw[0x20] = monster.evDef.coerceIn(0, 252).toByte()
        raw[0x21] = monster.evSpd.coerceIn(0, 252).toByte()
        raw[0x22] = monster.evSpa.coerceIn(0, 252).toByte()
        raw[0x23] = monster.evSpdDef.coerceIn(0, 252).toByte()

        val nick = monster.nickname.ifBlank { PkSaveEngine.getSpeciesName(species) }.take(12)
        encodeUtf16Le(raw, 0x40, 24, nick)

        val maxMove = if (targetGen >= 7) 728 else 621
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

        raw[0xDC] = monster.pokeBall.coerceIn(1, maxBall).toByte()
        if ((raw[0xDD].toInt() and 0x7F) == 0) {
            raw[0xDD] = monster.level.coerceIn(1, 100).toByte()
        }
        if (raw[0xDF].toInt() == 0) {
            raw[0xDF] = when (gen) {
                PkSaveEngine.SaveGeneration.GEN6_XY -> 24
                PkSaveEngine.SaveGeneration.GEN6_ORAS -> 27
                PkSaveEngine.SaveGeneration.GEN7_SM -> 30
                PkSaveEngine.SaveGeneration.GEN7_USUM -> 32
                else -> 24
            }.toByte()
        }
        if (raw[0xE3].toInt() == 0) raw[0xE3] = 2 // English default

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
                val dec = buildPk3ds(mon, gen)
                val enc = encryptPk3ds(dec)
                System.arraycopy(enc, 0, bytes, slotOff, PK_STORED_SIZE)
            }
        }
        stampBeefMagic(bytes)
        updateBoxChecksum(bytes, gen)
    }

    /**
     * Auto-discovers 3DS Pokémon "main" saves inside Azahar RF's virtual SDMC directory.
     */
    fun discover3dsPokemonSaves(context: Context): List<Discovered3dsSave> {
        val root = File(
            AzaharRfEngine.getUserDir(context),
            "sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000/title/00040000"
        )
        if (!root.isDirectory) return emptyList()
        val found = mutableListOf<Discovered3dsSave>()
        for ((tidLow, meta) in POKEMON_TITLE_IDS) {
            val saveFile = File(root, "$tidLow/data/00000001/main")
            if (saveFile.isFile && saveFile.length() > 0L) {
                found.add(Discovered3dsSave(tidLow, meta.first, meta.second, saveFile))
            }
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
