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
        assertEquals(650, PkSaveEngine.NATIONAL_DEX_NAMES.size)
        assertEquals("Deoxys", PkSaveEngine.getSpeciesName(386))
        assertEquals("Turtwig", PkSaveEngine.getSpeciesName(387))
        assertEquals("Arceus", PkSaveEngine.getSpeciesName(493))
        assertEquals("Victini", PkSaveEngine.getSpeciesName(494))
        assertEquals("Genesect", PkSaveEngine.getSpeciesName(649))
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

            // Gen 4 debe seleccionar ranura B cuando su contador es mayor
            if (gen.generationNumber == 4) {
                assertEquals(0x40000, PkNdsSaveEngine.getActiveSlotBase(save, gen))
            }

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
}
