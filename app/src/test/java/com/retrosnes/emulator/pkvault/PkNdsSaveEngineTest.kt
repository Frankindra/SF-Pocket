package com.retrosnes.emulator.pkvault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PkNdsSaveEngineTest {

    @Test
    fun crc16Ccitt_matchesStandardVector() {
        val data = "123456789".toByteArray(Charsets.US_ASCII)
        val crc = PkNdsSaveEngine.crc16Ccitt(data)
        assertEquals(0x29B1, crc)
    }

    @Test
    fun nationalDexNames_coversAll649Species() {
        assertEquals(808, PkSaveEngine.NATIONAL_DEX_NAMES.size)
        assertEquals("Deoxys", PkSaveEngine.getSpeciesName(386))
        assertEquals("Turtwig", PkSaveEngine.getSpeciesName(387))
        assertEquals("Arceus", PkSaveEngine.getSpeciesName(493))
        assertEquals("Victini", PkSaveEngine.getSpeciesName(494))
        assertEquals("Genesect", PkSaveEngine.getSpeciesName(649))
        assertEquals("Greninja", PkSaveEngine.getSpeciesName(658))
        assertEquals("Zeraora", PkSaveEngine.getSpeciesName(807))
    }

    @Test
    fun gen4AndGen5Strings_roundtrip() {
        val gen4Encoded = PkNdsSaveEngine.encodeGen4String("Garchomp", 11)
        assertEquals("Garchomp", PkNdsSaveEngine.decodeGen4String(gen4Encoded, 0, 11))

        val gen5Encoded = PkNdsSaveEngine.encodeGen5String("Victini", 11)
        assertEquals("Victini", PkNdsSaveEngine.decodeGen5String(gen5Encoded, 0, 11))
    }

    @Test
    fun pk4AndPk5_cryptoAndShuffle_roundtripAllFields() {
        val original = UniversalMonster(
            nationalDex = 445, // Garchomp
            nickname = "CHOMP",
            level = 78,
            exp = PkSaveEngine.getExpForLevel(445, 78),
            move1 = 89,  // Terremoto
            move2 = 200, // Enfado
            move3 = 14,  // Danza Espada
            move4 = 444, // Roca Afilada (Gen 4)
            ivHp = 31, ivAtk = 31, ivDef = 30, ivSpd = 31, ivSpa = 12, ivSpdDef = 28,
            evHp = 4, evAtk = 252, evDef = 0, evSpd = 252, evSpa = 0, evSpdDef = 0,
            isShiny = true,
            otName = "PANCH",
            otId = 42424,
            otSid = 13579,
            abilityId = 8,
            formId = 0,
            heldItem = 200,
            pokeBall = 2,
            nature = 13,
            sourceGen = 4
        )

        val encPk4 = PkNdsSaveEngine.encodeMonsterToEncryptedPk(original, PkSaveEngine.SaveGeneration.GEN4_PT)
        assertEquals(PkNdsSaveEngine.PK_SIZE, encPk4.size)
        val decPk4 = PkNdsSaveEngine.decodePkToMonster(encPk4, PkSaveEngine.SaveGeneration.GEN4_PT, 0, 0)
        assertNotNull(decPk4)
        decPk4!!
        assertEquals(445, decPk4.nationalDex)
        assertEquals("CHOMP", decPk4.nickname)
        assertEquals(78, decPk4.level)
        assertEquals(89, decPk4.move1)
        assertEquals(444, decPk4.move4)
        assertEquals(31, decPk4.ivHp)
        assertEquals(30, decPk4.ivDef)
        assertEquals(252, decPk4.evAtk)
        assertEquals(252, decPk4.evSpd)
        assertTrue(decPk4.isShiny)
        assertEquals("PANCH", decPk4.otName)
        assertEquals(42424, decPk4.otId)
        assertEquals(13579, decPk4.otSid)
        assertEquals(8, decPk4.abilityId)

        // Gen 5 roundtrip with Unova species
        val unova = original.copy(
            nationalDex = 494, // Victini
            nickname = "VICTINI",
            move4 = 545, // Gen 5 move
            isShiny = false,
            rawNdsBytes = null,
            sourceGen = 5
        )
        val encPk5 = PkNdsSaveEngine.encodeMonsterToEncryptedPk(unova, PkSaveEngine.SaveGeneration.GEN5_B2W2)
        val decPk5 = PkNdsSaveEngine.decodePkToMonster(encPk5, PkSaveEngine.SaveGeneration.GEN5_B2W2, 3, 5)
        assertNotNull(decPk5)
        decPk5!!
        assertEquals(494, decPk5.nationalDex)
        assertEquals("VICTINI", decPk5.nickname)
        assertEquals(545, decPk5.move4)
        assertEquals(13, decPk5.nature)
        assertFalse(decPk5.isShiny)
    }

    @Test
    fun allFiveNdsVariants_detectWriteRecalculateAndReread() {
        val variants = listOf(
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS,
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2
        )

        for (gen in variants) {
            val save = PkNdsSaveEngine.createBlankNdsSave(gen, slotACounter = 2L, slotBCounter = 5L)
            assertEquals("Failed detect for ${gen.name}", gen, PkNdsSaveEngine.detectNdsGeneration(save))

            // Gen 4 uses 0x40000 Slot B; Gen 5 BW uses 0x24000; Gen 5 B2W2 uses 0x26000
            val expectedBase = when (gen) {
                PkSaveEngine.SaveGeneration.GEN5_BW -> 0x24000
                PkSaveEngine.SaveGeneration.GEN5_B2W2 -> 0x26000
                else -> 0x40000
            }
            assertEquals("Wrong active slot base for ${gen.name}", expectedBase, PkNdsSaveEngine.getActiveSlotBase(save, gen))

            val boxIdx = if (gen.generationNumber == 5) 23 else 17
            val slotIdx = 14
            val dex = if (gen.generationNumber == 5) 649 else 493
            val mon = UniversalMonster(
                nationalDex = dex,
                nickname = if (gen.generationNumber == 5) "GENE" else "ARCEUS",
                level = 100,
                exp = PkSaveEngine.getExpForLevel(dex, 100),
                move1 = 89,
                move2 = 94,
                ivHp = 31, ivAtk = 31, ivDef = 31, ivSpd = 31, ivSpa = 31, ivSpdDef = 31,
                otName = "TEST",
                otId = 1234,
                otSid = 5678,
                sourceGen = gen.generationNumber
            )

            val boxList = MutableList<UniversalMonster?>(30) { null }
            boxList[slotIdx] = mon
            assertTrue("Write failed for ${gen.name}", PkNdsSaveEngine.writeNdsBox(save, gen, boxIdx, boxList))

            // El archivo debe seguir siendo detectable (CRC-16 válido tras escritura)
            assertEquals("CRC invalid after write for ${gen.name}", gen, PkNdsSaveEngine.detectNdsGeneration(save))

            val readBack = PkNdsSaveEngine.readNdsBox(save, gen, boxIdx)
            assertNull(readBack[0])
            val restored = readBack[slotIdx]
            assertNotNull("Readback null for ${gen.name}", restored)
            assertEquals(dex, restored!!.nationalDex)
            assertEquals(100, restored.level)
            assertEquals(89, restored.move1)
            assertEquals("TEST", restored.otName)
        }
    }

    @Test
    fun crossGenMigration_andDowngradeBlock() {
        val gen3Mon = UniversalMonster(
            nationalDex = 384, // Rayquaza
            nickname = "RAYQUAZA",
            level = 70,
            exp = PkSaveEngine.getExpForLevel(384, 70),
            move1 = 89,
            move2 = 58,
            sourceGen = 3
        )
        val toGen4 = PkSaveEngine.canTransferToGen(gen3Mon, 4)
        assertTrue(toGen4.success)
        assertNotNull(toGen4.monster)

        val toGen5 = PkSaveEngine.canTransferToGen(toGen4.monster!!, 5)
        assertTrue(toGen5.success)
        assertNotNull(toGen5.monster)

        // Victini (#494) NO puede bajar a Gen 4 ni Gen 3
        val victini = UniversalMonster(
            nationalDex = 494,
            nickname = "VICTINI",
            level = 15,
            exp = PkSaveEngine.getExpForLevel(494, 15),
            move1 = 545,
            sourceGen = 5
        )
        val downgradeToGen4 = PkSaveEngine.canTransferToGen(victini, 4)
        assertFalse(downgradeToGen4.success)

        val downgradeToGen3 = PkSaveEngine.canTransferToGen(victini, 3)
        assertFalse(downgradeToGen3.success)

        val legalityReport = PkLegalityAndDataEngine.inspectMonsterLegality(
            victini,
            PkSaveEngine.SaveGeneration.GEN4_PT
        )
        assertTrue(legalityReport.transferWarnings.isNotEmpty())
        assertEquals(PkLegalityAndDataEngine.SemaphoreStatus.WARNING, legalityReport.status)
    }

    @Test
    fun nitroFsLookup_findsNestedNarcPath() {
        // Minimal FNT with root dir (0xF000) -> subdir "a" (0xF001) -> file "0" (id 42)
        val out = java.io.ByteArrayOutputStream()
        fun writeLe16(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        fun writeLe32(v: Int) { writeLe16(v and 0xFFFF); writeLe16((v ushr 16) and 0xFFFF) }

        // Main table: 2 entries (16 bytes total)
        writeLe32(16); writeLe16(0); writeLe16(2)   // root 0xF000 subtable at 16
        writeLe32(21); writeLe16(42); writeLe16(0xF000) // dir 0xF001 subtable at 21, firstFileId=42
        // Subtable for root: subdir "a" -> 0xF001, terminator 0x00 (5 bytes)
        out.write(0x81); out.write('a'.code); writeLe16(0xF001); out.write(0x00)
        // Subtable for "a": file "0" (id 42), terminator 0x00 (3 bytes)
        out.write(0x01); out.write('0'.code); out.write(0x00)

        val fnt = out.toByteArray()
        assertEquals(42, findNitroFsFileId(fnt, "a/0"))
        assertNull(findNitroFsFileId(fnt, "a/9"))
    }

    @Test
    fun crossGenDowngrade_sanitizesMovesItemsBallsAndRawBytes() {
        // Gen 5 -> Gen 4: bloquea Snivy (#495)
        val snivy = UniversalMonster(
            nationalDex = 495, nickname = "SNIVY", level = 10,
            exp = PkSaveEngine.getExpForLevel(495, 10), move1 = 33, sourceGen = 5
        )
        assertFalse(PkSaveEngine.canTransferToGen(snivy, 4).success)

        // Gen 5 -> Gen 4: Pikachu con Voltiocambio (#521), Ensueño Ball (25), Mineral Evol. (538)
        val pikaG5 = UniversalMonster(
            nationalDex = 25, nickname = "PIKA", level = 50,
            exp = PkSaveEngine.getExpForLevel(25, 50),
            move1 = 521, move2 = 85, move3 = 98, move4 = 85,
            heldItem = 538, pokeBall = 25, sourceGen = 5,
            rawNdsBytes = ByteArray(136) { 1 }
        )
        val toG4 = PkSaveEngine.canTransferToGen(pikaG5, 4)
        assertTrue(toG4.success)
        val m4 = toG4.monster!!
        assertEquals(85, m4.move1)
        assertEquals(98, m4.move2)
        assertEquals(0, m4.move3)
        assertEquals(0, m4.move4)
        assertEquals(0, m4.heldItem)
        assertEquals(4, m4.pokeBall)
        assertNull(m4.rawNdsBytes)

        // Gen 5 -> Gen 4 mantiene objeto compartido (Restos = 234)
        val pikaLeftovers = pikaG5.copy(heldItem = 234)
        assertEquals(234, PkSaveEngine.canTransferToGen(pikaLeftovers, 4).monster!!.heldItem)

        // Gen 5 / Gen 4 -> Gen 3: bloquea Lucario (#448)
        val lucario = UniversalMonster(
            nationalDex = 448, nickname = "LUCARIO", level = 40,
            exp = PkSaveEngine.getExpForLevel(448, 40), move1 = 396, sourceGen = 4
        )
        assertFalse(PkSaveEngine.canTransferToGen(lucario, 3).success)

        // Gen 4 -> Gen 3: mapea Restos 234->200, limpia Ocaso Ball 13->4, quita movimientos >354 y rawNdsBytes
        val pikaG4 = UniversalMonster(
            nationalDex = 25, nickname = "PIKA", level = 50,
            exp = PkSaveEngine.getExpForLevel(25, 50),
            move1 = 422, move2 = 85, move3 = 521, move4 = 98,
            heldItem = 234, pokeBall = 13, sourceGen = 4,
            rawNdsBytes = ByteArray(136) { 2 }
        )
        val toG3 = PkSaveEngine.canTransferToGen(pikaG4, 3)
        assertTrue(toG3.success)
        val m3 = toG3.monster!!
        assertEquals(85, m3.move1)
        assertEquals(98, m3.move2)
        assertEquals(0, m3.move3)
        assertEquals(0, m3.move4)
        assertEquals(200, m3.heldItem)
        assertEquals(4, m3.pokeBall)
        assertNull(m3.rawNdsBytes)

        // Gen 3 -> Gen 2: mapea Restos 200->66, normaliza Malla Ball 6->4, limpia mov >251
        val pikaG3 = m3.copy(move1 = 344, move2 = 85, heldItem = 200, pokeBall = 6, sourceGen = 3)
        val toG2 = PkSaveEngine.canTransferToGen(pikaG3, 2)
        assertTrue(toG2.success)
        val m2 = toG2.monster!!
        assertEquals(85, m2.move1)
        assertEquals(0, m2.move2)
        assertEquals(66, m2.heldItem)
        assertEquals(4, m2.pokeBall)

        // Gen 3 -> Gen 1: retira objeto, Poké Ball 4, limpia mov >165
        val toG1 = PkSaveEngine.canTransferToGen(pikaG3, 1)
        assertTrue(toG1.success)
        val m1 = toG1.monster!!
        assertEquals(85, m1.move1)
        assertEquals(0, m1.heldItem)
        assertEquals(4, m1.pokeBall)
    }

    @Test
    fun autoFixMonster_fixesEvsMinEvoLevelBallItemAndRawBytes() {
        val illegal = UniversalMonster(
            nationalDex = 635, // Hydreigon (min evo lvl 64)
            nickname = "HYDREIGON",
            level = 5,
            exp = 100,
            move1 = 521,
            move2 = 0,
            move3 = 0,
            move4 = 0,
            evHp = 252, evAtk = 252, evDef = 252, evSpd = 0, evSpa = 0, evSpdDef = 0,
            heldItem = 538, // Gen 5 Eviolite
            pokeBall = 25,  // Gen 5 Dream Ball
            sourceGen = 5,
            rawNdsBytes = ByteArray(136) { 9 }
        )
        PkLegalityAndDataEngine.autoFixMonsterToLegal(illegal, targetGen = 5)
        assertEquals(64, illegal.level)
        val evSum = illegal.evHp + illegal.evAtk + illegal.evDef + illegal.evSpd + illegal.evSpa + illegal.evSpdDef
        assertTrue("Expected EV sum <= 510, got $evSum", evSum <= 510)
        assertTrue(illegal.move1 in 1..559)
        assertNull(illegal.rawNdsBytes)

        // Also sanitize downward to Gen 4 -> Dream Ball becomes 4, Eviolite removed, moves <= 467
        illegal.pokeBall = 25
        illegal.heldItem = 538
        illegal.move1 = 521
        PkLegalityAndDataEngine.autoFixMonsterToLegal(illegal, targetGen = 4)
        assertEquals(4, illegal.pokeBall)
        assertEquals(0, illegal.heldItem)
        assertTrue(illegal.move1 in 1..467)
    }

    @Test
    fun gen5NarcCalibration_detectsOddMaleSlotBase5() {
        // Build a synthetic NARC with 1320 entries where base=5 holds RGCN on:
        // #1 male (7) only, #521 male/female (1047, 1048), #592 male/female (1189, 1190)
        val numFiles = 1320
        val populated = setOf(7, 1047, 1048, 1189, 1190)
        val fakeNcgr = ByteArray(0x30).also {
            it[0] = 'R'.code.toByte(); it[1] = 'G'.code.toByte()
            it[2] = 'C'.code.toByte(); it[3] = 'N'.code.toByte()
        }
        val btafOff = 0x10
        val btafSize = 12 + numFiles * 8
        val btnfOff = btafOff + btafSize
        val btnfSize = 8
        val gmifOff = btnfOff + btnfSize
        val dataBase = gmifOff + 8

        val out = java.io.ByteArrayOutputStream()
        fun writeLe16(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        fun writeLe32(v: Int) { writeLe16(v and 0xFFFF); writeLe16((v ushr 16) and 0xFFFF) }

        // Header (16 bytes)
        out.write("NARC".toByteArray(Charsets.US_ASCII))
        writeLe16(0xFFFE); writeLe16(0x0100); writeLe32(0); writeLe16(0x10); writeLe16(3)
        // BTAF
        out.write("BTAF".toByteArray(Charsets.US_ASCII)); writeLe32(btafSize); writeLe32(numFiles)
        var cursor = 0
        val gmifData = java.io.ByteArrayOutputStream()
        for (i in 0 until numFiles) {
            if (i in populated) {
                writeLe32(cursor); cursor += fakeNcgr.size; writeLe32(cursor)
                gmifData.write(fakeNcgr)
            } else {
                writeLe32(cursor); writeLe32(cursor)
            }
        }
        // BTNF
        out.write("BTNF".toByteArray(Charsets.US_ASCII)); writeLe32(btnfSize)
        // GMIF
        out.write("GMIF".toByteArray(Charsets.US_ASCII)); writeLe32(8 + gmifData.size())
        out.write(gmifData.toByteArray())

        val narc = out.toByteArray()
        assertEquals(5, calibrateGen5NarcBaseOffset(narc, btafOff, numFiles, dataBase))
    }
}
