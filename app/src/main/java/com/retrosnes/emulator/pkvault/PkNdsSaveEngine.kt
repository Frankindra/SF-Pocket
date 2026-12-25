package com.retrosnes.emulator.pkvault

import kotlin.random.Random

/**
 * PkNdsSaveEngine: Motor binario para partidas Nintendo DS de 512 KB (524,288 bytes)
 * de Pokémon Generación 4 (Diamante/Perla, Platino, HeartGold/SoulSilver)
 * y Generación 5 (Blanco/Negro, Blanco 2/Negro 2).
 *
 * Incluye:
 *  - CRC-16-CCITT estándar (poly = 0x1021, init = 0xFFFF, sin XOR final)
 *  - Detección automática de variante y selección de ranura activa A/B
 *  - Cifrado/descifrado LCG + permutación de 24 órdenes para bloques PK4 / PK5 (136 bytes)
 *  - Codificación de texto propietario Gen 4 y UTF-16LE Gen 5 (terminador 0xFFFF)
 *  - Lectura/escritura sin pérdida y recálculo automático de CRC-16 de cajas y bloque maestro
 */
object PkNdsSaveEngine {

    const val NDS_SAVE_SIZE = 524_288 // 512 KB
    const val PK_SIZE = 136
    const val SLOTS_PER_BOX = 30
    const val GEN4_STORAGE_MAGIC = 0x20060623L
    private const val GEN4_SLOT_B_OFFSET = 0x40000
    private const val GEN5_BW_SLOT_B_OFFSET = 0x24000
    private const val GEN5_B2W2_SLOT_B_OFFSET = 0x26000

    // Offsets y tamaños oficiales de bloque Storage / Checksum Info
    private const val DP_GENERAL_SIZE = 0xC100
    private const val DP_STORAGE_REL = 0x0C100
    private const val DP_STORAGE_SIZE = 0x121E0
    private const val DP_BOX_NAMES_REL = 0x11EE4

    private const val PT_GENERAL_SIZE = 0xCF2C
    private const val PT_STORAGE_REL = 0x0CF2C
    private const val PT_STORAGE_SIZE = 0x121E4
    private const val PT_BOX_NAMES_REL = 0x11EE4

    private const val HGSS_GENERAL_SIZE = 0xF628
    private const val HGSS_STORAGE_REL = 0x0F700
    private const val HGSS_STORAGE_SIZE = 0x12310
    private const val HGSS_BOX_NAMES_REL = 0x12000

    private const val BW_INFO_OFFSET = 0x23F00
    private const val BW_INFO_LEN = 0x8C
    private const val BW_MASTER_CRC_OFFSET = 0x23F9A

    private const val B2W2_INFO_OFFSET = 0x25F00
    private const val B2W2_INFO_LEN = 0x94
    private const val B2W2_MASTER_CRC_OFFSET = 0x25FA2

    private const val GEN5_BOXES_START = 0x00400
    private const val BOX_STRIDE_1000 = 0x1000
    private const val GEN5_BOX_DATA_LEN = 0xFF0
    private const val GEN5_BOX_CRC_REL = 0xFF2

    // 24 permutaciones oficiales de bloques (0=A, 1=B, 2=C, 3=D)
    val BLOCK_ORDERS: Array<IntArray> = arrayOf(
        intArrayOf(0, 1, 2, 3), intArrayOf(0, 1, 3, 2), intArrayOf(0, 2, 1, 3), intArrayOf(0, 3, 1, 2),
        intArrayOf(0, 2, 3, 1), intArrayOf(0, 3, 2, 1), intArrayOf(1, 0, 2, 3), intArrayOf(1, 0, 3, 2),
        intArrayOf(2, 0, 1, 3), intArrayOf(3, 0, 1, 2), intArrayOf(2, 0, 3, 1), intArrayOf(3, 0, 2, 1),
        intArrayOf(1, 2, 0, 3), intArrayOf(1, 3, 0, 2), intArrayOf(2, 1, 0, 3), intArrayOf(3, 1, 0, 2),
        intArrayOf(2, 3, 0, 1), intArrayOf(3, 2, 0, 1), intArrayOf(1, 2, 3, 0), intArrayOf(1, 3, 2, 0),
        intArrayOf(2, 1, 3, 0), intArrayOf(3, 1, 2, 0), intArrayOf(2, 3, 1, 0), intArrayOf(3, 2, 1, 0)
    )

    // Tabla de caracteres propietarios Gen 4 (DP/Pt/HGSS)
    private val GEN4_CHAR_TO_CODE: Map<Char, Int> = buildMap {
        put(' ', 0x01DE)
        for (i in 0..9) put(('0' + i), 0x0121 + i)
        for (i in 0..25) put(('A' + i), 0x012B + i)
        for (i in 0..25) put(('a' + i), 0x0145 + i)
        put('!', 0x01AB)
        put('?', 0x01AC)
        put(',', 0x01AD)
        put('.', 0x01AE)
        put('-', 0x01B2)
        put('\'', 0x01B4)
        put('(', 0x01B8)
        put(')', 0x01B9)
        put('/', 0x01B1)
    }

    private val GEN4_CODE_TO_CHAR: Map<Int, Char> = buildMap {
        for ((ch, code) in GEN4_CHAR_TO_CODE) put(code, ch)
        put(0x0000, ' ')
    }

    // -----------------------------------------------------------------------------------------
    // 1. CRC-16-CCITT (poly = 0x1021, init = 0xFFFF, MSB-first, sin XOR final)
    // -----------------------------------------------------------------------------------------

    fun crc16Ccitt(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0xFFFF
        val end = (offset + length).coerceAtMost(data.size)
        for (i in offset.coerceAtLeast(0) until end) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            for (bit in 0 until 8) {
                crc = if ((crc and 0x8000) != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc and 0xFFFF
    }

    // -----------------------------------------------------------------------------------------
    // 2. DETECCIÓN DE VARIANTE Y RANURA ACTIVA A / B
    // -----------------------------------------------------------------------------------------

    private data class Gen4Layout(
        val gen: PkSaveEngine.SaveGeneration,
        val storageRel: Int,
        val storageSize: Int,
        val footerSize: Int,
        val counterRelInFooter: Int,
        val sizeRelInFooter: Int,
        val magicRelInFooter: Int,
        val crcRelInFooter: Int,
        val boxNamesRel: Int,
        val isPacked: Boolean
    )

    private val LAYOUT_DP = Gen4Layout(
        gen = PkSaveEngine.SaveGeneration.GEN4_DP,
        storageRel = DP_STORAGE_REL,
        storageSize = DP_STORAGE_SIZE,
        footerSize = 0x14,
        counterRelInFooter = 0x04,
        sizeRelInFooter = 0x08,
        magicRelInFooter = 0x0C,
        crcRelInFooter = 0x12,
        boxNamesRel = DP_BOX_NAMES_REL,
        isPacked = true
    )

    private val LAYOUT_PT = Gen4Layout(
        gen = PkSaveEngine.SaveGeneration.GEN4_PT,
        storageRel = PT_STORAGE_REL,
        storageSize = PT_STORAGE_SIZE,
        footerSize = 0x14,
        counterRelInFooter = 0x04,
        sizeRelInFooter = 0x08,
        magicRelInFooter = 0x0C,
        crcRelInFooter = 0x12,
        boxNamesRel = PT_BOX_NAMES_REL,
        isPacked = true
    )

    private val LAYOUT_HGSS = Gen4Layout(
        gen = PkSaveEngine.SaveGeneration.GEN4_HGSS,
        storageRel = HGSS_STORAGE_REL,
        storageSize = HGSS_STORAGE_SIZE,
        footerSize = 0x10,
        counterRelInFooter = 0x00,
        sizeRelInFooter = 0x04,
        magicRelInFooter = 0x08,
        crcRelInFooter = 0x0E,
        boxNamesRel = HGSS_BOX_NAMES_REL,
        isPacked = false
    )

    private fun layoutForGen4(gen: PkSaveEngine.SaveGeneration): Gen4Layout? = when (gen) {
        PkSaveEngine.SaveGeneration.GEN4_DP -> LAYOUT_DP
        PkSaveEngine.SaveGeneration.GEN4_PT -> LAYOUT_PT
        PkSaveEngine.SaveGeneration.GEN4_HGSS -> LAYOUT_HGSS
        else -> null
    }

    private fun isValidGen4Slot(bytes: ByteArray, base: Int, layout: Gen4Layout): Boolean {
        val storageStart = base + layout.storageRel
        if (storageStart < 0 || storageStart + layout.storageSize > bytes.size) return false
        val footerStart = storageStart + layout.storageSize - layout.footerSize
        val sizeField = readLE32(bytes, footerStart + layout.sizeRelInFooter)
        val magicField = readLE32(bytes, footerStart + layout.magicRelInFooter)
        if (sizeField != layout.storageSize.toLong() || magicField != GEN4_STORAGE_MAGIC) return false
        val expectedCrc = readLE16(bytes, footerStart + layout.crcRelInFooter)
        val computedCrc = crc16Ccitt(bytes, storageStart, layout.storageSize - layout.footerSize)
        return expectedCrc == computedCrc
    }

    private fun isValidGen5Slot(
        bytes: ByteArray,
        base: Int,
        infoOffset: Int,
        infoLen: Int,
        masterCrcOffset: Int
    ): Boolean {
        val infoStart = base + infoOffset
        val crcPos = base + masterCrcOffset
        if (infoStart < 0 || crcPos + 2 > bytes.size || infoStart + infoLen > bytes.size) return false
        val stored = readLE16(bytes, crcPos)
        val computed = crc16Ccitt(bytes, infoStart, infoLen)
        return stored == computed
    }

    private fun isValidGen5BoxMirrors(
        bytes: ByteArray,
        base: Int,
        infoOffset: Int
    ): Boolean {
        var nonZeroBoxes = 0
        var matchedBoxes = 0
        for (box in 0 until 24) {
            val boxBase = base + GEN5_BOXES_START + box * BOX_STRIDE_1000
            val crcPos = boxBase + GEN5_BOX_CRC_REL
            val mirrorPos = base + infoOffset + (1 + box) * 2
            if (crcPos + 2 > bytes.size || mirrorPos + 2 > bytes.size) return false
            val stored = readLE16(bytes, crcPos)
            val mirror = readLE16(bytes, mirrorPos)
            if (stored == 0 && mirror == 0) continue
            val computed = crc16Ccitt(bytes, boxBase, GEN5_BOX_DATA_LEN)
            if (stored == computed && mirror == computed) {
                matchedBoxes++
                var hasNonZero = false
                for (i in 0 until 32) {
                    if (bytes[boxBase + i].toInt() != 0) { hasNonZero = true; break }
                }
                if (hasNonZero) nonZeroBoxes++
            }
        }
        return matchedBoxes >= 20 && nonZeroBoxes >= 1
    }

    fun detectNdsGeneration(bytes: ByteArray): PkSaveEngine.SaveGeneration {
        if (bytes.size < NDS_SAVE_SIZE) return PkSaveEngine.SaveGeneration.UNKNOWN

        // 1. Check Gen 4 (DP, Pt, HGSS) in Slot A (0x0) or Slot B (0x40000)
        for (layout in listOf(LAYOUT_HGSS, LAYOUT_PT, LAYOUT_DP)) {
            if (isValidGen4Slot(bytes, 0, layout) || isValidGen4Slot(bytes, GEN4_SLOT_B_OFFSET, layout)) {
                return layout.gen
            }
        }

        // 2. Check Gen 5 (B2W2 Slot B = 0x26000, BW Slot B = 0x24000) by master CRC-16
        if (isValidGen5Slot(bytes, 0, B2W2_INFO_OFFSET, B2W2_INFO_LEN, B2W2_MASTER_CRC_OFFSET) ||
            isValidGen5Slot(bytes, GEN5_B2W2_SLOT_B_OFFSET, B2W2_INFO_OFFSET, B2W2_INFO_LEN, B2W2_MASTER_CRC_OFFSET)
        ) {
            return PkSaveEngine.SaveGeneration.GEN5_B2W2
        }

        if (isValidGen5Slot(bytes, 0, BW_INFO_OFFSET, BW_INFO_LEN, BW_MASTER_CRC_OFFSET) ||
            isValidGen5Slot(bytes, GEN5_BW_SLOT_B_OFFSET, BW_INFO_OFFSET, BW_INFO_LEN, BW_MASTER_CRC_OFFSET)
        ) {
            return PkSaveEngine.SaveGeneration.GEN5_BW
        }

        // 3. Fallback for Gen 5 saves with valid box CRC mirrors
        if (isValidGen5BoxMirrors(bytes, 0, B2W2_INFO_OFFSET) ||
            isValidGen5BoxMirrors(bytes, GEN5_B2W2_SLOT_B_OFFSET, B2W2_INFO_OFFSET)
        ) {
            return PkSaveEngine.SaveGeneration.GEN5_B2W2
        }

        if (isValidGen5BoxMirrors(bytes, 0, BW_INFO_OFFSET) ||
            isValidGen5BoxMirrors(bytes, GEN5_BW_SLOT_B_OFFSET, BW_INFO_OFFSET)
        ) {
            return PkSaveEngine.SaveGeneration.GEN5_BW
        }

        return PkSaveEngine.SaveGeneration.UNKNOWN
    }

    fun getActiveSlotBase(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val layout = layoutForGen4(gen)
        if (layout != null) {
            val validA = isValidGen4Slot(bytes, 0, layout)
            val validB = isValidGen4Slot(bytes, GEN4_SLOT_B_OFFSET, layout)
            if (validA && validB) {
                val footerA = layout.storageRel + layout.storageSize - layout.footerSize
                val footerB = GEN4_SLOT_B_OFFSET + footerA
                val cntA = readLE32(bytes, footerA + layout.counterRelInFooter)
                val cntB = readLE32(bytes, footerB + layout.counterRelInFooter)
                return if (cntB > cntA) GEN4_SLOT_B_OFFSET else 0
            }
            return if (validB) GEN4_SLOT_B_OFFSET else 0
        }

        val (infoOffset, infoLen, masterCrcOffset, slotB) = when (gen) {
            PkSaveEngine.SaveGeneration.GEN5_BW -> listOf(BW_INFO_OFFSET, BW_INFO_LEN, BW_MASTER_CRC_OFFSET, GEN5_BW_SLOT_B_OFFSET)
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> listOf(B2W2_INFO_OFFSET, B2W2_INFO_LEN, B2W2_MASTER_CRC_OFFSET, GEN5_B2W2_SLOT_B_OFFSET)
            else -> return 0
        }
        val validA = isValidGen5Slot(bytes, 0, infoOffset, infoLen, masterCrcOffset) ||
            isValidGen5BoxMirrors(bytes, 0, infoOffset)
        val validB = isValidGen5Slot(bytes, slotB, infoOffset, infoLen, masterCrcOffset) ||
            isValidGen5BoxMirrors(bytes, slotB, infoOffset)
        if (validA && validB) {
            // In Gen 5, save counter resides at offset 0x00000 / slotB + 0x00000 in block 0?
            // Actually block 0x23F8C (BW) / 0x25F94 (B2W2) holds the global save counter.
            val cntOff = if (gen == PkSaveEngine.SaveGeneration.GEN5_BW) 0x23F8C else 0x25F94
            val cntA = readLE32(bytes, cntOff)
            val cntB = readLE32(bytes, slotB + cntOff)
            return if (cntB > cntA) slotB else 0
        }
        return if (!validA && validB) slotB else 0
    }

    fun getActiveBoxIndex(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val base = getActiveSlotBase(bytes, gen)
        val layout = layoutForGen4(gen)
        if (layout != null) {
            return if (layout.isPacked) {
                val off = base + layout.storageRel
                if (off < bytes.size) (bytes[off].toInt() and 0xFF).coerceIn(0, 17) else 0
            } else {
                val off = base + layout.storageRel + 0x122D0
                if (off < bytes.size) (bytes[off].toInt() and 0xFF).coerceIn(0, 17) else 0
            }
        }
        return if (base < bytes.size) (bytes[base].toInt() and 0xFF).coerceIn(0, 23) else 0
    }

    fun getBoxName(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration, boxIndex: Int): String {
        val base = getActiveSlotBase(bytes, gen)
        val layout = layoutForGen4(gen)
        if (layout != null) {
            val idx = boxIndex.coerceIn(0, 17)
            val off = base + layout.storageRel + layout.boxNamesRel + (idx * 40)
            return if (off + 40 <= bytes.size) decodeGen4String(bytes, off, 20) else ""
        }
        val idx = boxIndex.coerceIn(0, 23)
        val off = base + 0x00004 + (idx * 40)
        return if (off + 40 <= bytes.size) decodeGen5String(bytes, off, 20) else ""
    }

    fun getPlayerName(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): String {
        val base = getActiveSlotBase(bytes, gen)
        val name = when (gen) {
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS -> {
                val off = base + 0x64
                if (off + 16 <= bytes.size) decodeGen4String(bytes, off, 8) else ""
            }
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> {
                val off = base + 0x19404
                if (off + 16 <= bytes.size) decodeGen5String(bytes, off, 8) else ""
            }
            else -> ""
        }
        return name.ifBlank { "TRAINER" }
    }

    fun getPlayerId(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val base = getActiveSlotBase(bytes, gen)
        return when (gen) {
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS -> {
                val off = base + 0x74
                if (off + 2 <= bytes.size) readLE16(bytes, off) else 0
            }
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> {
                val off = base + 0x19414
                if (off + 2 <= bytes.size) readLE16(bytes, off) else 0
            }
            else -> 0
        }
    }

    fun getPlayerSid(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val base = getActiveSlotBase(bytes, gen)
        return when (gen) {
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS -> {
                val off = base + 0x76
                if (off + 2 <= bytes.size) readLE16(bytes, off) else 0
            }
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> {
                val off = base + 0x19416
                if (off + 2 <= bytes.size) readLE16(bytes, off) else 0
            }
            else -> 0
        }
    }

    fun getPlayerGender(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Int {
        val base = getActiveSlotBase(bytes, gen)
        return when (gen) {
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS -> {
                val off = base + 0x7C
                if (off < bytes.size) bytes[off].toInt() and 0x01 else 0
            }
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> {
                val off = base + 0x19421
                if (off < bytes.size) bytes[off].toInt() and 0x01 else 0
            }
            else -> 0
        }
    }

    fun updatePlayerName(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration, newName: String): Boolean {
        val clean = newName.trim().take(7)
        if (clean.isEmpty()) return false
        val base = getActiveSlotBase(bytes, gen)
        return when (gen) {
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS -> {
                val generalSize = when (gen) {
                    PkSaveEngine.SaveGeneration.GEN4_DP -> DP_GENERAL_SIZE
                    PkSaveEngine.SaveGeneration.GEN4_PT -> PT_GENERAL_SIZE
                    else -> HGSS_GENERAL_SIZE
                }
                val footerSize = if (gen == PkSaveEngine.SaveGeneration.GEN4_HGSS) 0x10 else 0x14
                val crcRel = if (gen == PkSaveEngine.SaveGeneration.GEN4_HGSS) 0x0E else 0x12
                val footerStart = base + generalSize - footerSize
                if (footerStart < 0 || footerStart + footerSize > bytes.size) return false
                val magic = readLE32(bytes, footerStart + (if (gen == PkSaveEngine.SaveGeneration.GEN4_HGSS) 0x08 else 0x0C))
                if (magic != GEN4_STORAGE_MAGIC) return false
                val enc = encodeGen4String(clean, 8)
                System.arraycopy(enc, 0, bytes, base + 0x64, enc.size)
                val newCrc = crc16Ccitt(bytes, base, generalSize - footerSize)
                writeLE16(bytes, footerStart + crcRel, newCrc)
                true
            }
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> {
                val trainerBase = base + 0x19400
                val trainerLen = 0xB0
                val trainerCrcOff = trainerBase + trainerLen + 0x02
                val (infoOff, infoLen, masterCrcOff, blockMirrorIdx) = if (gen == PkSaveEngine.SaveGeneration.GEN5_BW) {
                    listOf(BW_INFO_OFFSET, BW_INFO_LEN, BW_MASTER_CRC_OFFSET, 27)
                } else {
                    listOf(B2W2_INFO_OFFSET, B2W2_INFO_LEN, B2W2_MASTER_CRC_OFFSET, 27)
                }
                if (trainerCrcOff + 2 > bytes.size || base + masterCrcOff + 2 > bytes.size) return false
                val enc = encodeGen5String(clean, 8)
                System.arraycopy(enc, 0, bytes, trainerBase + 0x04, enc.size)
                val newTrainerCrc = crc16Ccitt(bytes, trainerBase, trainerLen)
                writeLE16(bytes, trainerCrcOff, newTrainerCrc)
                val mirrorOff = base + infoOff + (blockMirrorIdx * 2)
                if (mirrorOff + 2 <= base + infoOff + infoLen) {
                    writeLE16(bytes, mirrorOff, newTrainerCrc)
                }
                val newMaster = crc16Ccitt(bytes, base + infoOff, infoLen)
                writeLE16(bytes, base + masterCrcOff, newMaster)
                true
            }
            else -> false
        }
    }

    // -----------------------------------------------------------------------------------------
    // 3. CRIPTOGRAFÍA PK4 / PK5 (136 BYTES)
    // -----------------------------------------------------------------------------------------

    private fun lcgNext(seed: Long): Long = (seed * 0x41C64E6DL + 0x6073L) and 0xFFFFFFFFL

    private fun xorCryptoWords(buf: ByteArray, seedInit: Int) {
        var seed = seedInit.toLong() and 0xFFFFFFFFL
        for (off in 0x08 until PK_SIZE step 2) {
            seed = lcgNext(seed)
            val key = ((seed ushr 16) and 0xFFFFL).toInt()
            val word = readLE16(buf, off) xor key
            writeLE16(buf, off, word)
        }
    }

    private fun computePkChecksum(decrypted: ByteArray): Int {
        var sum = 0
        for (off in 0x08 until PK_SIZE step 2) {
            sum = (sum + readLE16(decrypted, off)) and 0xFFFF
        }
        return sum
    }

    fun decryptPk(encrypted: ByteArray): ByteArray {
        require(encrypted.size == PK_SIZE) { "PK4/PK5 requiere 136 bytes (recibidos: ${encrypted.size})" }
        val work = encrypted.copyOf()
        val pid = readLE32(work, 0)
        val checksum = readLE16(work, 6)
        xorCryptoWords(work, checksum)

        val shift = ((pid ushr 13) and 0x1FL).toInt() % 24
        val order = BLOCK_ORDERS[shift]
        val canonical = work.copyOf()
        for (logicalBlock in 0 until 4) {
            val srcSlot = order[logicalBlock]
            System.arraycopy(work, 8 + srcSlot * 32, canonical, 8 + logicalBlock * 32, 32)
        }
        return canonical
    }

    fun encryptPk(decrypted: ByteArray): ByteArray {
        require(decrypted.size == PK_SIZE) { "PK4/PK5 requiere 136 bytes (recibidos: ${decrypted.size})" }
        val work = decrypted.copyOf()
        val pid = readLE32(work, 0)
        val checksum = computePkChecksum(work)
        writeLE16(work, 6, checksum)

        val shift = ((pid ushr 13) and 0x1FL).toInt() % 24
        val order = BLOCK_ORDERS[shift]
        val shuffled = work.copyOf()
        for (logicalBlock in 0 until 4) {
            val dstSlot = order[logicalBlock]
            System.arraycopy(work, 8 + logicalBlock * 32, shuffled, 8 + dstSlot * 32, 32)
        }
        xorCryptoWords(shuffled, checksum)
        return shuffled
    }

    // -----------------------------------------------------------------------------------------
    // 4. CODIFICACIÓN DE TEXTO GEN 4 / GEN 5
    // -----------------------------------------------------------------------------------------

    fun decodeGen4String(data: ByteArray, offset: Int, maxChars: Int): String {
        val sb = StringBuilder()
        for (i in 0 until maxChars) {
            val pos = offset + i * 2
            if (pos + 2 > data.size) break
            val code = readLE16(data, pos)
            if (code == 0xFFFF || code == 0x0000) break
            sb.append(GEN4_CODE_TO_CHAR[code] ?: '?')
        }
        return sb.toString().trim()
    }

    fun encodeGen4String(text: String, maxChars: Int): ByteArray {
        val out = ByteArray(maxChars * 2)
        // Llenar con 0xFFFF como terminador/padding seguro
        for (i in 0 until maxChars) writeLE16(out, i * 2, 0xFFFF)
        val trimmed = text.take((maxChars - 1).coerceAtLeast(0))
        for (i in trimmed.indices) {
            val code = GEN4_CHAR_TO_CODE[trimmed[i]] ?: 0x01DE
            writeLE16(out, i * 2, code)
        }
        if (trimmed.length < maxChars) writeLE16(out, trimmed.length * 2, 0xFFFF)
        return out
    }

    fun decodeGen5String(data: ByteArray, offset: Int, maxChars: Int): String {
        val sb = StringBuilder()
        for (i in 0 until maxChars) {
            val pos = offset + i * 2
            if (pos + 2 > data.size) break
            val code = readLE16(data, pos)
            if (code == 0xFFFF || code == 0x0000) break
            sb.append(code.toChar())
        }
        return sb.toString().trim()
    }

    fun encodeGen5String(text: String, maxChars: Int): ByteArray {
        val out = ByteArray(maxChars * 2)
        for (i in 0 until maxChars) writeLE16(out, i * 2, 0xFFFF)
        val trimmed = text.take((maxChars - 1).coerceAtLeast(0))
        for (i in trimmed.indices) {
            writeLE16(out, i * 2, trimmed[i].code and 0xFFFF)
        }
        if (trimmed.length < maxChars) writeLE16(out, trimmed.length * 2, 0xFFFF)
        return out
    }

    // -----------------------------------------------------------------------------------------
    // 5. CONVERSIÓN PK4/PK5 <-> UniversalMonster
    // -----------------------------------------------------------------------------------------

    private fun isEmptyPk(raw: ByteArray, offset: Int): Boolean {
        val pid = readLE32(raw, offset)
        val chk = readLE16(raw, offset + 6)
        if (pid == 0L && chk == 0) {
            var nonZero = false
            for (i in 8 until PK_SIZE) {
                if (raw[offset + i].toInt() != 0) {
                    nonZero = true
                    break
                }
            }
            return !nonZero
        }
        return false
    }

    fun decodePkToMonster(
        encrypted: ByteArray,
        gen: PkSaveEngine.SaveGeneration,
        boxIndex: Int,
        slotIndex: Int
    ): UniversalMonster? {
        val dec = decryptPk(encrypted)
        val storedChk = readLE16(dec, 0x06)
        if (storedChk != computePkChecksum(dec)) return null
        val species = readLE16(dec, 0x08)
        val maxDex = gen.maxNationalDex.coerceAtLeast(493)
        if (species !in 1..maxDex) return null

        val pid = readLE32(dec, 0x00)
        val heldItem = readLE16(dec, 0x0A)
        val tid = readLE16(dec, 0x0C)
        val sid = readLE16(dec, 0x0E)
        val exp = readLE32(dec, 0x10).toInt().coerceAtLeast(0)
        val ability = dec[0x15].toInt() and 0xFF
        val evHp = dec[0x18].toInt() and 0xFF
        val evAtk = dec[0x19].toInt() and 0xFF
        val evDef = dec[0x1A].toInt() and 0xFF
        val evSpd = dec[0x1B].toInt() and 0xFF
        val evSpa = dec[0x1C].toInt() and 0xFF
        val evSpdDef = dec[0x1D].toInt() and 0xFF

        val move1 = readLE16(dec, 0x28)
        val move2 = readLE16(dec, 0x2A)
        val move3 = readLE16(dec, 0x2C)
        val move4 = readLE16(dec, 0x2E)

        val iv32 = readLE32(dec, 0x38)
        val ivHp = (iv32 and 0x1FL).toInt()
        val ivAtk = ((iv32 ushr 5) and 0x1FL).toInt()
        val ivDef = ((iv32 ushr 10) and 0x1FL).toInt()
        val ivSpd = ((iv32 ushr 15) and 0x1FL).toInt()
        val ivSpa = ((iv32 ushr 20) and 0x1FL).toInt()
        val ivSpdDef = ((iv32 ushr 25) and 0x1FL).toInt()

        val formByte = dec[0x40].toInt() and 0xFF
        val formId = (formByte ushr 3) and 0x1F
        val rawGender = (formByte ushr 1) and 0x03
        val gender = PkLegalityAndDataEngine.sanitizeGenderForSpecies(species, rawGender)
        val language = dec[0x17].toInt() and 0xFF
        val originGame = dec[0x5F].toInt() and 0xFF
        val metYrRaw = dec[0x7B].toInt() and 0xFF
        val metYear = if (metYrRaw > 0) 2000 + metYrRaw else 0
        val metMonth = dec[0x7C].toInt() and 0xFF
        val metDay = dec[0x7D].toInt() and 0xFF
        val metLocation = readLE16(dec, 0x7E)
        val pokerus = dec[0x82].toInt() and 0xFF
        val otGender = ((dec[0x84].toInt() and 0xFF) ushr 7) and 0x01

        val isGen5 = gen.generationNumber >= 5
        val nature = if (isGen5) {
            (dec[0x41].toInt() and 0xFF).takeIf { it in 0..24 } ?: ((pid % 25L).toInt())
        } else {
            (pid % 25L).toInt()
        }

        val nickname = if (isGen5) decodeGen5String(dec, 0x48, 11) else decodeGen4String(dec, 0x48, 11)
        val otName = if (isGen5) decodeGen5String(dec, 0x68, 8) else decodeGen4String(dec, 0x68, 8)
        val ballRaw = dec[0x83].toInt() and 0xFF
        val hgssBallRaw = if (gen == PkSaveEngine.SaveGeneration.GEN4_HGSS && dec.size > 0x86) dec[0x86].toInt() and 0xFF else 0
        val ball = when {
            gen == PkSaveEngine.SaveGeneration.GEN4_HGSS && hgssBallRaw in 17..24 -> hgssBallRaw
            ballRaw in 1..25 -> ballRaw
            else -> 4
        }

        val pidLo = (pid and 0xFFFFL).toInt()
        val pidHi = ((pid ushr 16) and 0xFFFFL).toInt()
        val isShiny = (tid xor sid xor pidLo xor pidHi) < 8
        val level = estimateLevelFromExp(species, exp)

        return UniversalMonster(
            vaultBox = boxIndex,
            vaultSlot = slotIndex,
            nationalDex = species,
            nickname = nickname.ifBlank { PkSaveEngine.getSpeciesName(species).uppercase() },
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
            otName = otName.ifBlank { "TRAINER" },
            otId = tid,
            otSid = sid,
            abilityId = ability,
            formId = formId,
            sourceGen = gen.generationNumber,
            rawNdsBytes = dec.copyOf(),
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

    fun encodeMonsterToEncryptedPk(mon: UniversalMonster, targetGen: PkSaveEngine.SaveGeneration): ByteArray {
        val isGen5 = targetGen.generationNumber >= 5
        val dec = if (mon.rawNdsBytes != null && mon.rawNdsBytes!!.size == PK_SIZE && !mon.isEdited && mon.sourceGen == targetGen.generationNumber) {
            mon.rawNdsBytes!!.copyOf()
        } else {
            val base = if (mon.rawNdsBytes != null && mon.rawNdsBytes!!.size == PK_SIZE) {
                mon.rawNdsBytes!!.copyOf()
            } else {
                ByteArray(PK_SIZE)
            }

            val targetGenNum = targetGen.generationNumber.coerceIn(4, 5)
            val maxMove = targetGen.maxMoveId.takeIf { it > 0 } ?: if (isGen5) 559 else 467
            val maxItem = targetGen.maxItemId.takeIf { it > 0 } ?: if (isGen5) 638 else 536
            val tid = mon.otId and 0xFFFF
            val sid = mon.otSid and 0xFFFF
            val targetNature = mon.effectiveNature.coerceIn(0, 24)
            var pid = readLE32(base, 0x00)
            if (pid == 0L) {
                pid = generatePid(tid, sid, targetNature, mon.isShiny)
            } else {
                val pidLo = (pid and 0xFFFFL).toInt()
                val pidHi = ((pid ushr 16) and 0xFFFFL).toInt()
                val currentlyShiny = (tid xor sid xor pidLo xor pidHi) < 8
                val natureMismatch = !isGen5 && ((pid % 25L).toInt() != targetNature)
                if (currentlyShiny != mon.isShiny || natureMismatch) {
                    pid = generatePid(tid, sid, targetNature, mon.isShiny)
                }
            }
            val species = mon.nationalDex.coerceIn(1, targetGen.maxNationalDex.coerceAtLeast(493))
            val safeAbility = PkSaveEngine.sanitizeAbilityForGeneration(mon.abilityId, targetGen)
            val safeForm = PkSaveEngine.sanitizeFormForGeneration(species, mon.formId, targetGen)

            writeLE32(base, 0x00, pid)
            writeLE16(base, 0x04, 0) // sanity flags
            writeLE16(base, 0x08, species)
            val safeItem = PkLegalityAndDataEngine.mapOrSanitizeItemForSaveGen(mon.heldItem, mon.sourceGen, targetGen)
            writeLE16(base, 0x0A, safeItem and 0xFFFF)
            writeLE16(base, 0x0C, tid)
            writeLE16(base, 0x0E, sid)
            val safeLevel = mon.level.coerceIn(1, 100)
            val minExp = PkSaveEngine.getExpForLevel(species, safeLevel)
            val maxExp = if (safeLevel >= 100) minExp else (PkSaveEngine.getExpForLevel(species, safeLevel + 1) - 1).coerceAtLeast(minExp)
            val expToWrite = if (mon.exp in minExp..maxExp) mon.exp else minExp
            writeLE32(base, 0x10, expToWrite.toLong() and 0xFFFFFFFFL)
            if ((base[0x14].toInt() and 0xFF) == 0) base[0x14] = 70 // base friendship
            base[0x15] = (safeAbility and 0xFF).toByte()
            if (mon.language > 0) {
                base[0x17] = mon.language.toByte()
            } else if ((base[0x17].toInt() and 0xFF) == 0) {
                base[0x17] = PkLegalityAndDataEngine.defaultLanguageForLocale().toByte()
            }

            val evs = intArrayOf(
                mon.evHp.coerceIn(0, 255),
                mon.evAtk.coerceIn(0, 255),
                mon.evDef.coerceIn(0, 255),
                mon.evSpd.coerceIn(0, 255),
                mon.evSpa.coerceIn(0, 255),
                mon.evSpdDef.coerceIn(0, 255)
            )
            var evSum = evs.sum()
            if (evSum > 510) {
                val scale = 510.0 / evSum.toDouble()
                for (i in evs.indices) evs[i] = (evs[i] * scale).toInt().coerceIn(0, 255)
                evSum = evs.sum()
                var idx = 0
                while (evSum > 510 && idx < evs.size) {
                    val cut = minOf(evs[idx], evSum - 510)
                    evs[idx] -= cut
                    evSum -= cut
                    idx++
                }
            }
            for (i in 0..5) base[0x18 + i] = evs[i].toByte()

            val moves = intArrayOf(
                if (mon.move1 in 1..maxMove) mon.move1 else 33,
                if (mon.move2 in 1..maxMove) mon.move2 else 0,
                if (mon.move3 in 1..maxMove) mon.move3 else 0,
                if (mon.move4 in 1..maxMove) mon.move4 else 0
            )
            for (i in 0..3) {
                writeLE16(base, 0x28 + i * 2, moves[i])
                if (moves[i] > 0) {
                    if ((base[0x30 + i].toInt() and 0xFF) == 0) {
                        base[0x30 + i] = PkLegalityAndDataEngine.getMoveInfo(moves[i]).pp.coerceIn(5, 40).toByte()
                    }
                } else {
                    base[0x30 + i] = 0
                }
            }

            val oldIv32 = readLE32(base, 0x38)
            val preservedFlags = oldIv32 and 0xC0000000L
            val iv32 = preservedFlags or
                (mon.ivHp.coerceIn(0, 31).toLong()) or
                (mon.ivAtk.coerceIn(0, 31).toLong() shl 5) or
                (mon.ivDef.coerceIn(0, 31).toLong() shl 10) or
                (mon.ivSpd.coerceIn(0, 31).toLong() shl 15) or
                (mon.ivSpa.coerceIn(0, 31).toLong() shl 20) or
                (mon.ivSpdDef.coerceIn(0, 31).toLong() shl 25)
            writeLE32(base, 0x38, iv32)

            val safeGender = PkLegalityAndDataEngine.sanitizeGenderForSpecies(species, mon.gender)
            val fatefulBit = base[0x40].toInt() and 0x01
            base[0x40] = (fatefulBit or ((safeGender and 0x03) shl 1) or ((safeForm and 0x1F) shl 3)).toByte()
            if (isGen5) {
                base[0x41] = targetNature.toByte()
            }

            val nickBytes = if (isGen5) {
                encodeGen5String(mon.displayName.take(10), 11)
            } else {
                encodeGen4String(mon.displayName.take(10), 11)
            }
            System.arraycopy(nickBytes, 0, base, 0x48, nickBytes.size)

            if (mon.originGame > 0) {
                base[0x5F] = mon.originGame.toByte()
            } else if ((base[0x5F].toInt() and 0xFF) == 0) {
                base[0x5F] = when (targetGen) {
                    PkSaveEngine.SaveGeneration.GEN4_DP -> 10
                    PkSaveEngine.SaveGeneration.GEN4_PT -> 12
                    PkSaveEngine.SaveGeneration.GEN4_HGSS -> 7
                    PkSaveEngine.SaveGeneration.GEN5_BW -> 21
                    PkSaveEngine.SaveGeneration.GEN5_B2W2 -> 23
                    else -> 10
                }.toByte()
            }

            // Coherent MetDate (0x7B..0x7D) — never write 0-0-2000!
            if (mon.metYear in 2000..2099 && mon.metMonth in 1..12 && mon.metDay in 1..31) {
                base[0x7B] = (mon.metYear - 2000).toByte()
                base[0x7C] = mon.metMonth.toByte()
                base[0x7D] = mon.metDay.toByte()
            } else if ((base[0x7B].toInt() and 0xFF) == 0 || (base[0x7C].toInt() and 0xFF) == 0 || (base[0x7D].toInt() and 0xFF) == 0) {
                val cal = java.util.Calendar.getInstance()
                base[0x7B] = (cal.get(java.util.Calendar.YEAR) - 2000).coerceIn(1, 99).toByte()
                base[0x7C] = (cal.get(java.util.Calendar.MONTH) + 1).coerceIn(1, 12).toByte()
                base[0x7D] = cal.get(java.util.Calendar.DAY_OF_MONTH).coerceIn(1, 31).toByte()
            }

            // Coherent MetLocation (0x7E..0x7F)
            if (mon.metLocation > 0) {
                writeLE16(base, 0x7E, mon.metLocation)
            } else if (readLE16(base, 0x7E) == 0) {
                val defaultLoc = when (targetGen) {
                    PkSaveEngine.SaveGeneration.GEN4_DP,
                    PkSaveEngine.SaveGeneration.GEN4_PT -> 16   // Route 201 (Sinnoh)
                    PkSaveEngine.SaveGeneration.GEN4_HGSS -> 149 // Route 29 (Johto)
                    PkSaveEngine.SaveGeneration.GEN5_BW,
                    PkSaveEngine.SaveGeneration.GEN5_B2W2 -> 14  // Route 1 (Unova)
                    else -> 16
                }
                writeLE16(base, 0x7E, defaultLoc)
            }

            // Preserve Pokérus (0x82)
            base[0x82] = (mon.pokerus and 0xFF).toByte()

            val otBytes = if (isGen5) {
                encodeGen5String(mon.otName.ifBlank { "SF-EMU" }.take(7), 8)
            } else {
                encodeGen4String(mon.otName.ifBlank { "SF-EMU" }.take(7), 8)
            }
            System.arraycopy(otBytes, 0, base, 0x68, otBytes.size)

            when (targetGen) {
                PkSaveEngine.SaveGeneration.GEN4_HGSS -> {
                    if (mon.pokeBall in 17..24) {
                        base[0x83] = 4.toByte()
                        base[0x86] = mon.pokeBall.toByte()
                    } else {
                        base[0x83] = mon.pokeBall.coerceIn(1, 16).toByte()
                        base[0x86] = 0
                    }
                }
                PkSaveEngine.SaveGeneration.GEN4_DP,
                PkSaveEngine.SaveGeneration.GEN4_PT -> {
                    base[0x83] = mon.pokeBall.coerceIn(1, 16).toByte()
                }
                else -> {
                    base[0x83] = mon.pokeBall.coerceIn(1, 25).toByte()
                }
            }
            val metLvl = if ((base[0x84].toInt() and 0x7F) == 0) safeLevel else (base[0x84].toInt() and 0x7F)
            base[0x84] = ((metLvl and 0x7F) or ((mon.otGender and 0x01) shl 7)).toByte()
            base
        }
        return encryptPk(dec)
    }

    private fun generatePid(tid: Int, sid: Int, desiredNature: Int, shiny: Boolean): Long {
        if (shiny) {
            var attempts = 0
            while (attempts < 2000) {
                val lo = Random.nextInt(0, 0x10000)
                val hi = (tid xor sid xor lo) and 0xFFFF
                val pid = ((hi.toLong() shl 16) or lo.toLong()) and 0xFFFFFFFFL
                if ((pid % 25L).toInt() == desiredNature) return pid
                attempts++
            }
            val lo = Random.nextInt(0, 0x10000)
            val hi = (tid xor sid xor lo) and 0xFFFF
            return ((hi.toLong() shl 16) or lo.toLong()) and 0xFFFFFFFFL
        }
        var pid: Long
        var attempts = 0
        do {
            val lo = Random.nextInt(0, 0x10000)
            val hi = Random.nextInt(0, 0x10000)
            pid = ((hi.toLong() shl 16) or lo.toLong()) and 0xFFFFFFFFL
            val isS = (tid xor sid xor lo xor hi) < 8
            if (!isS && ((pid % 25L).toInt() == desiredNature || attempts > 500)) {
                break
            }
            attempts++
        } while (true)
        return pid
    }

    private fun estimateLevelFromExp(natDex: Int, exp: Int): Int {
        if (exp <= 0) return 1
        var best = 1
        for (lvl in 1..100) {
            if (exp >= PkSaveEngine.getExpForLevel(natDex, lvl)) best = lvl else break
        }
        return best
    }

    // -----------------------------------------------------------------------------------------
    // 6. LECTURA / ESCRITURA DE CAJAS Y RECÁLCULO DE CHECKSUMS
    // -----------------------------------------------------------------------------------------

    private fun getBoxSlotOffset(base: Int, gen: PkSaveEngine.SaveGeneration, boxIndex: Int, slotIndex: Int): Int {
        val layout = layoutForGen4(gen)
        if (layout != null) {
            val storageStart = base + layout.storageRel
            return if (layout.isPacked) {
                storageStart + 4 + (boxIndex * SLOTS_PER_BOX + slotIndex) * PK_SIZE
            } else {
                storageStart + (boxIndex * BOX_STRIDE_1000) + slotIndex * PK_SIZE
            }
        }
        return base + GEN5_BOXES_START + (boxIndex * BOX_STRIDE_1000) + slotIndex * PK_SIZE
    }

    fun readNdsBox(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration, boxIndex: Int): List<UniversalMonster?> {
        val clampedBox = boxIndex.coerceIn(0, (gen.maxBoxes - 1).coerceAtLeast(0))
        val base = getActiveSlotBase(bytes, gen)
        val result = MutableList<UniversalMonster?>(SLOTS_PER_BOX) { null }
        val buf = ByteArray(PK_SIZE)

        for (slot in 0 until SLOTS_PER_BOX) {
            val off = getBoxSlotOffset(base, gen, clampedBox, slot)
            if (off < 0 || off + PK_SIZE > bytes.size) continue
            if (isEmptyPk(bytes, off)) continue
            System.arraycopy(bytes, off, buf, 0, PK_SIZE)
            result[slot] = runCatching { decodePkToMonster(buf, gen, clampedBox, slot) }.getOrNull()
        }
        return result
    }

    /**
     * Surgical single-slot write for NDS PK4/PK5 boxes.
     * Leaves the other 29 slots in the box completely untouched bit-for-bit.
     */
    fun writeNdsSlot(
        bytes: ByteArray,
        gen: PkSaveEngine.SaveGeneration,
        boxIndex: Int,
        slotIndex: Int,
        monster: UniversalMonster?
    ): Boolean {
        if (slotIndex !in 0 until SLOTS_PER_BOX) return false
        val clampedBox = boxIndex.coerceIn(0, (gen.maxBoxes - 1).coerceAtLeast(0))
        val base = getActiveSlotBase(bytes, gen)
        val off = getBoxSlotOffset(base, gen, clampedBox, slotIndex)
        if (off < 0 || off + PK_SIZE > bytes.size) return false
        if (monster == null) {
            bytes.fill(0, off, off + PK_SIZE)
        } else {
            val enc = encodeMonsterToEncryptedPk(monster, gen)
            System.arraycopy(enc, 0, bytes, off, PK_SIZE)
        }
        recalculateChecksumsForBox(bytes, base, gen, clampedBox)
        return true
    }

    fun verifyNdsSaveIntegrity(bytes: ByteArray, gen: PkSaveEngine.SaveGeneration): Boolean {
        if (bytes.size < NDS_SAVE_SIZE) return false
        val base = getActiveSlotBase(bytes, gen)
        val layout = layoutForGen4(gen)
        if (layout != null) {
            return isValidGen4Slot(bytes, base, layout)
        }
        return when (gen) {
            PkSaveEngine.SaveGeneration.GEN5_BW ->
                isValidGen5Slot(bytes, base, BW_INFO_OFFSET, BW_INFO_LEN, BW_MASTER_CRC_OFFSET)
            PkSaveEngine.SaveGeneration.GEN5_B2W2 ->
                isValidGen5Slot(bytes, base, B2W2_INFO_OFFSET, B2W2_INFO_LEN, B2W2_MASTER_CRC_OFFSET)
            else -> false
        }
    }

    fun writeNdsBox(
        bytes: ByteArray,
        gen: PkSaveEngine.SaveGeneration,
        boxIndex: Int,
        monsters: List<UniversalMonster?>
    ): Boolean {
        val clampedBox = boxIndex.coerceIn(0, (gen.maxBoxes - 1).coerceAtLeast(0))
        val base = getActiveSlotBase(bytes, gen)
        val zeroBuf = ByteArray(PK_SIZE)

        for (slot in 0 until SLOTS_PER_BOX) {
            val off = getBoxSlotOffset(base, gen, clampedBox, slot)
            if (off < 0 || off + PK_SIZE > bytes.size) return false
            val mon = monsters.getOrNull(slot)
            if (mon == null) {
                System.arraycopy(zeroBuf, 0, bytes, off, PK_SIZE)
            } else {
                val enc = encodeMonsterToEncryptedPk(mon, gen)
                System.arraycopy(enc, 0, bytes, off, PK_SIZE)
            }
        }

        recalculateChecksumsForBox(bytes, base, gen, clampedBox)
        return true
    }

    fun recalculateChecksumsForBox(
        bytes: ByteArray,
        base: Int,
        gen: PkSaveEngine.SaveGeneration,
        boxIndex: Int
    ) {
        val layout = layoutForGen4(gen)
        if (layout != null) {
            val storageStart = base + layout.storageRel
            val footerStart = storageStart + layout.storageSize - layout.footerSize
            val dataLen = layout.storageSize - layout.footerSize
            val crc = crc16Ccitt(bytes, storageStart, dataLen)
            writeLE32(bytes, footerStart + layout.sizeRelInFooter, layout.storageSize.toLong())
            writeLE32(bytes, footerStart + layout.magicRelInFooter, GEN4_STORAGE_MAGIC)
            writeLE16(bytes, footerStart + layout.crcRelInFooter, crc)
            return
        }

        val (infoOffset, infoLen, masterCrcOffset) = when (gen) {
            PkSaveEngine.SaveGeneration.GEN5_BW -> Triple(BW_INFO_OFFSET, BW_INFO_LEN, BW_MASTER_CRC_OFFSET)
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> Triple(B2W2_INFO_OFFSET, B2W2_INFO_LEN, B2W2_MASTER_CRC_OFFSET)
            else -> return
        }

        val boxBase = base + GEN5_BOXES_START + (boxIndex * BOX_STRIDE_1000)
        val boxCrc = crc16Ccitt(bytes, boxBase, GEN5_BOX_DATA_LEN)
        writeLE16(bytes, boxBase + GEN5_BOX_CRC_REL, boxCrc)
        // Espejo del CRC de la caja dentro del Checksum Info Block
        writeLE16(bytes, base + infoOffset + (1 + boxIndex) * 2, boxCrc)

        val masterCrc = crc16Ccitt(bytes, base + infoOffset, infoLen)
        writeLE16(bytes, base + masterCrcOffset, masterCrc)
    }

    /**
     * Inicializa un buffer sintético de 512 KB válido con pies/CRC-16 correctos para pruebas unitarias.
     */
    fun createBlankNdsSave(gen: PkSaveEngine.SaveGeneration, slotACounter: Long = 1L, slotBCounter: Long = 0L): ByteArray {
        val bytes = ByteArray(NDS_SAVE_SIZE)
        val layout = layoutForGen4(gen)
        if (layout != null) {
            fun initSlot(base: Int, counter: Long) {
                val storageStart = base + layout.storageRel
                val footerStart = storageStart + layout.storageSize - layout.footerSize
                writeLE32(bytes, footerStart + layout.counterRelInFooter, counter)
                writeLE32(bytes, footerStart + layout.sizeRelInFooter, layout.storageSize.toLong())
                writeLE32(bytes, footerStart + layout.magicRelInFooter, GEN4_STORAGE_MAGIC)
                val crc = crc16Ccitt(bytes, storageStart, layout.storageSize - layout.footerSize)
                writeLE16(bytes, footerStart + layout.crcRelInFooter, crc)
            }
            if (slotACounter > 0L) initSlot(0, slotACounter)
            if (slotBCounter > 0L) initSlot(GEN4_SLOT_B_OFFSET, slotBCounter)
            return bytes
        }

        val (infoOffset, infoLen, masterCrcOffset, slotB) = when (gen) {
            PkSaveEngine.SaveGeneration.GEN5_BW -> listOf(BW_INFO_OFFSET, BW_INFO_LEN, BW_MASTER_CRC_OFFSET, GEN5_BW_SLOT_B_OFFSET)
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> listOf(B2W2_INFO_OFFSET, B2W2_INFO_LEN, B2W2_MASTER_CRC_OFFSET, GEN5_B2W2_SLOT_B_OFFSET)
            else -> return bytes
        }
        val cntOff = if (gen == PkSaveEngine.SaveGeneration.GEN5_BW) 0x23F8C else 0x25F94
        fun initGen5Slot(base: Int, counter: Long) {
            for (box in 0 until 24) {
                val boxBase = base + GEN5_BOXES_START + box * BOX_STRIDE_1000
                val boxCrc = crc16Ccitt(bytes, boxBase, GEN5_BOX_DATA_LEN)
                writeLE16(bytes, boxBase + GEN5_BOX_CRC_REL, boxCrc)
                writeLE16(bytes, base + infoOffset + (1 + box) * 2, boxCrc)
            }
            writeLE32(bytes, base + cntOff, counter)
            val masterCrc = crc16Ccitt(bytes, base + infoOffset, infoLen)
            writeLE16(bytes, base + masterCrcOffset, masterCrc)
        }
        if (slotACounter > 0L) initGen5Slot(0, slotACounter)
        if (slotBCounter > 0L) initGen5Slot(slotB, slotBCounter)
        return bytes
    }

    private fun readLE16(data: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 2 > data.size) return 0
        return (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readLE32(data: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > data.size) return 0L
        val b0 = data[offset].toLong() and 0xFFL
        val b1 = data[offset + 1].toLong() and 0xFFL
        val b2 = data[offset + 2].toLong() and 0xFFL
        val b3 = data[offset + 3].toLong() and 0xFFL
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun writeLE16(data: ByteArray, offset: Int, value: Int) {
        if (offset < 0 || offset + 2 > data.size) return
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeLE32(data: ByteArray, offset: Int, value: Long) {
        if (offset < 0 || offset + 4 > data.size) return
        data[offset] = (value and 0xFFL).toByte()
        data[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        data[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        data[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }
}
