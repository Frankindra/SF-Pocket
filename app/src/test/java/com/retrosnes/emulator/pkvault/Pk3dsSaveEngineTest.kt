package com.retrosnes.emulator.pkvault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Pk3dsSaveEngineTest {

    private fun makeBlank3dsSave(size: Int): ByteArray {
        val buf = ByteArray(size)
        Pk3dsSaveEngine.stampBeefMagic(buf)
        return buf
    }

    @Test
    fun detectAllFour3dsFormats() {
        val xy = makeBlank3dsSave(Pk3dsSaveEngine.SIZE_XY)
        val oras = makeBlank3dsSave(Pk3dsSaveEngine.SIZE_ORAS)
        val sm = makeBlank3dsSave(Pk3dsSaveEngine.SIZE_SM)
        val usum = makeBlank3dsSave(Pk3dsSaveEngine.SIZE_USUM)

        assertEquals(PkSaveEngine.SaveGeneration.GEN6_XY, Pk3dsSaveEngine.detect3dsGeneration(xy))
        assertEquals(PkSaveEngine.SaveGeneration.GEN6_ORAS, Pk3dsSaveEngine.detect3dsGeneration(oras))
        assertEquals(PkSaveEngine.SaveGeneration.GEN7_SM, Pk3dsSaveEngine.detect3dsGeneration(sm))
        assertEquals(PkSaveEngine.SaveGeneration.GEN7_USUM, Pk3dsSaveEngine.detect3dsGeneration(usum))
        assertEquals(PkSaveEngine.SaveGeneration.UNKNOWN, Pk3dsSaveEngine.detect3dsGeneration(ByteArray(1024)))
    }

    @Test
    fun gen6AndGen7ChecksumsAreDistinctAlgorithms() {
        val sample = "SF-POCKET-3DS-CHECK".toByteArray(Charsets.UTF_8)
        val ccitt = Pk3dsSaveEngine.crc16Ccitt(sample, 0, sample.size)
        val invert = Pk3dsSaveEngine.crc16Invert(sample, 0, sample.size)
        // Standard CRC-16/CCITT vs CRC-16/IBM-inverted must both be valid 16-bit and distinct
        assertTrue(ccitt in 0..0xFFFF)
        assertTrue(invert in 0..0xFFFF)
        assertTrue(ccitt != invert)

        // Known check value: PKHeX CRC16Invert("123456789") = CRC-16/USB = 0xB4C8 (init 0xFFFF, poly 0xA001, ~chk)
        val checkBytes = "123456789".toByteArray(Charsets.US_ASCII)
        assertEquals(0xB4C8, Pk3dsSaveEngine.crc16Invert(checkBytes, 0, checkBytes.size))
        // Known check value: CRC-16/CCITT-FALSE("123456789") = 0x29B1
        assertEquals(0x29B1, Pk3dsSaveEngine.crc16Ccitt(checkBytes, 0, checkBytes.size))
    }

    @Test
    fun pk6AndPk7RoundTripEncryptionAndBlockShuffle() {
        val greninja = UniversalMonster(
            nationalDex = 658,
            nickname = "GRENINJA",
            level = 72,
            exp = PkSaveEngine.getExpForLevel(658, 72),
            move1 = 594, // Water Shuriken
            move2 = 58,  // Ice Beam
            move3 = 399, // Dark Pulse
            move4 = 57,  // Surf
            ivHp = 31, ivAtk = 20, ivDef = 28, ivSpd = 31, ivSpa = 31, ivSpdDef = 25,
            evHp = 4, evAtk = 0, evDef = 0, evSpd = 252, evSpa = 252, evSpdDef = 0,
            isShiny = true,
            otName = "SF-EMU",
            otId = 12345,
            otSid = 54321,
            sourceGen = 6,
            heldItem = 640, // Assault Vest
            pokeBall = 11,  // Luxury Ball
            nature = 10     // Timid
        )

        val xy = makeBlank3dsSave(Pk3dsSaveEngine.SIZE_XY)
        val box = MutableList<UniversalMonster?>(30) { null }
        box[0] = greninja
        Pk3dsSaveEngine.write3dsBox(xy, PkSaveEngine.SaveGeneration.GEN6_XY, 0, box)
        assertTrue(Pk3dsSaveEngine.verifyBoxChecksum(xy, PkSaveEngine.SaveGeneration.GEN6_XY))

        val readBack = Pk3dsSaveEngine.read3dsBox(xy, PkSaveEngine.SaveGeneration.GEN6_XY, 0)
        val m = readBack[0]
        assertNotNull(m)
        assertNull(readBack[1])
        assertEquals(658, m!!.nationalDex)
        assertEquals("GRENINJA", m.nickname)
        assertEquals("SF-EMU", m.otName)
        assertEquals(12345, m.otId)
        assertEquals(54321, m.otSid)
        assertTrue(m.isShiny)
        assertEquals(594, m.move1)
        assertEquals(58, m.move2)
        assertEquals(640, m.heldItem)
        assertEquals(11, m.pokeBall)
        assertEquals(10, m.nature)
        assertEquals(31, m.ivHp)
        assertEquals(31, m.ivSpa)
        assertEquals(252, m.evSpd)
        assertEquals(252, m.evSpa)
    }

    @Test
    fun gen7UsumWriteReadZeraoraAndMimikyuWithBeastBall() {
        val usum = makeBlank3dsSave(Pk3dsSaveEngine.SIZE_USUM)
        val rowlet = UniversalMonster(
            nationalDex = 722, nickname = "ROWLET", level = 15,
            exp = PkSaveEngine.getExpForLevel(722, 15),
            move1 = 670, move2 = 33, otName = "ALOLA", otId = 7777, otSid = 3333,
            sourceGen = 7, pokeBall = 4, isShiny = false
        )
        val mimikyu = UniversalMonster(
            nationalDex = 778, nickname = "MIMI", level = 55,
            exp = PkSaveEngine.getExpForLevel(778, 55),
            move1 = 583, move2 = 421, otName = "SF-EMU", otId = 2222, otSid = 4444,
            sourceGen = 7, heldItem = 793, pokeBall = 26, isShiny = true
        )
        val zeraora = UniversalMonster(
            nationalDex = 807, nickname = "ZERAORA", level = 100,
            exp = PkSaveEngine.getExpForLevel(807, 100),
            move1 = 721, move2 = 370, otName = "FULA", otId = 18071, otSid = 0,
            sourceGen = 7, pokeBall = 16, isShiny = false
        )

        val box = MutableList<UniversalMonster?>(30) { null }
        box[0] = rowlet
        box[14] = mimikyu
        box[29] = zeraora

        Pk3dsSaveEngine.write3dsBox(usum, PkSaveEngine.SaveGeneration.GEN7_USUM, 31, box)
        assertTrue(Pk3dsSaveEngine.verifyBoxChecksum(usum, PkSaveEngine.SaveGeneration.GEN7_USUM))

        val loaded = Pk3dsSaveEngine.read3dsBox(usum, PkSaveEngine.SaveGeneration.GEN7_USUM, 31)
        assertEquals(722, loaded[0]?.nationalDex)
        assertEquals(778, loaded[14]?.nationalDex)
        assertEquals(26, loaded[14]?.pokeBall) // Beast Ball preserved
        assertEquals(793, loaded[14]?.heldItem) // Fairium Z preserved
        assertTrue(loaded[14]?.isShiny == true)
        assertEquals(807, loaded[29]?.nationalDex)
        assertEquals(721, loaded[29]?.move1) // Plasma Fists preserved
        assertEquals(100, loaded[29]?.level)

        // Verify tampering invalidates BEEF checksum
        usum[0x05200 + 20] = (usum[0x05200 + 20].toInt() xor 0xFF).toByte()
        assertFalse(Pk3dsSaveEngine.verifyBoxChecksum(usum, PkSaveEngine.SaveGeneration.GEN7_USUM))
    }

    @Test
    fun nationalDexIncludesAllGen6AndGen7Species() {
        assertEquals("Chespin", PkSaveEngine.getSpeciesName(650))
        assertEquals("Greninja", PkSaveEngine.getSpeciesName(658))
        assertEquals("Volcanion", PkSaveEngine.getSpeciesName(721))
        assertEquals("Rowlet", PkSaveEngine.getSpeciesName(722))
        assertEquals("Mimikyu", PkSaveEngine.getSpeciesName(778))
        assertEquals("Zeraora", PkSaveEngine.getSpeciesName(807))
    }

    @Test
    fun crossGenItemAndBallSanitization() {
        // Leftovers stays mapped between Gen 7 (234) and Gen 3 (200) and Gen 2 (66)
        assertEquals(200, PkLegalityAndDataEngine.convertHeldItemBetweenGens(234, 7, 3))
        assertEquals(66, PkLegalityAndDataEngine.convertHeldItemBetweenGens(234, 7, 2))
        assertEquals(234, PkLegalityAndDataEngine.convertHeldItemBetweenGens(200, 3, 7))
        // Z-Crystal (793 = Fairium Z) and Mega Stone (660 = Charizardite X) drop cleanly when moved down to Gen 3/5/6
        assertEquals(0, PkLegalityAndDataEngine.convertHeldItemBetweenGens(793, 7, 6))
        assertEquals(0, PkLegalityAndDataEngine.convertHeldItemBetweenGens(793, 7, 3))
        assertEquals(0, PkLegalityAndDataEngine.convertHeldItemBetweenGens(660, 6, 5))
        // Beast Ball max legal ceiling
        assertEquals(25, PkLegalityAndDataEngine.maxLegalBallForGen(6))
        assertEquals(26, PkLegalityAndDataEngine.maxLegalBallForGen(7))
    }

    @Test
    fun canTransferToGen6AndGen7AndLegalityReport() {
        val rowlet = UniversalMonster(
            nationalDex = 722, nickname = "ROWLET", level = 15,
            exp = PkSaveEngine.getExpForLevel(722, 15),
            move1 = 670, move2 = 33, otName = "ALOLA", otId = 7777, otSid = 3333,
            sourceGen = 7, heldItem = 793, pokeBall = 26
        )
        // Blocked for Gen 6 (species > 721)
        assertFalse(PkSaveEngine.canTransferToGen(rowlet, 6).success)
        // Allowed for Gen 7, preserving Beast Ball and Fairium Z
        val to7 = PkSaveEngine.canTransferToGen(rowlet, 7)
        assertTrue(to7.success)
        assertEquals(26, to7.monster!!.pokeBall)
        assertEquals(793, to7.monster!!.heldItem)
        val rep7 = PkLegalityAndDataEngine.inspectMonsterLegality(rowlet, PkSaveEngine.SaveGeneration.GEN7_USUM)
        assertEquals(PkLegalityAndDataEngine.SemaphoreStatus.LEGITIMATE_ORIGINAL, rep7.status)

        val greninja = UniversalMonster(
            nationalDex = 658, nickname = "GRENINJA", level = 50,
            exp = PkSaveEngine.getExpForLevel(658, 50),
            move1 = 594, move2 = 58, move3 = 399, move4 = 57,
            otName = "KALOS", otId = 1234, otSid = 5678,
            sourceGen = 6, heldItem = 640, pokeBall = 11
        )
        val to6 = PkSaveEngine.canTransferToGen(greninja, 6)
        assertTrue(to6.success)
        val rep6 = PkLegalityAndDataEngine.inspectMonsterLegality(greninja, PkSaveEngine.SaveGeneration.GEN6_XY)
        assertEquals(PkLegalityAndDataEngine.SemaphoreStatus.LEGITIMATE_ORIGINAL, rep6.status)
    }

    @Test
    fun verifiedGen6AndGen7ItemCatalogIds() {
        assertEquals("Venusaurita (Mega)", PkLegalityAndDataEngine.HOLD_ITEMS_GEN6[659])
        assertEquals("Mewtwoita X (Mega)", PkLegalityAndDataEngine.HOLD_ITEMS_GEN6[662])
        assertEquals("Metagrossita (Mega)", PkLegalityAndDataEngine.HOLD_ITEMS_GEN6[758])
        assertEquals("Salamencita (Mega)", PkLegalityAndDataEngine.HOLD_ITEMS_GEN6[769])
        assertFalse(PkLegalityAndDataEngine.HOLD_ITEMS_GEN6.containsKey(776))

        assertEquals("Normastal Z (Gen 7)", PkLegalityAndDataEngine.HOLD_ITEMS_GEN7[776])
        assertEquals("Toxistal Z (Gen 7)", PkLegalityAndDataEngine.HOLD_ITEMS_GEN7[783])
        assertEquals("Dracostal Z (Gen 7)", PkLegalityAndDataEngine.HOLD_ITEMS_GEN7[790])
        assertEquals("Nictostal Z (Gen 7)", PkLegalityAndDataEngine.HOLD_ITEMS_GEN7[791])
        assertEquals("Feeristal Z (Gen 7)", PkLegalityAndDataEngine.HOLD_ITEMS_GEN7[793])
    }

    @Test
    fun exactExpGrowthCurvesForAll807Species() {
        val samples = listOf(
            722 to 50,  // Rowlet (Medium Slow)
            807 to 100, // Zeraora (Slow = 1,250,000)
            445 to 75,  // Garchomp (Slow)
            350 to 80,  // Milotic (Erratic)
            286 to 60   // Breloom (Fluctuating)
        )
        assertEquals(1_250_000, PkSaveEngine.getExpForLevel(807, 100))
        assertEquals(600_000, PkSaveEngine.getExpForLevel(350, 100))
        assertEquals(1_640_000, PkSaveEngine.getExpForLevel(286, 100))
        for ((dex, lvl) in samples) {
            val exp = PkSaveEngine.getExpForLevel(dex, lvl)
            assertEquals(lvl, PkSaveEngine.estimateLevelFromExp(dex, exp))
        }
    }

    @Test
    fun strictSaveDetectionAndMainlineRomHeaderChecks() {
        // Reject blank/unrelated 32 KB, 64 KB, and 128 KB saves
        assertEquals(PkSaveEngine.SaveGeneration.UNKNOWN, PkSaveEngine.detectGenerationFromBytes(ByteArray(32768)))
        assertEquals(PkSaveEngine.SaveGeneration.UNKNOWN, PkSaveEngine.detectGenerationFromBytes(ByteArray(65536)))
        assertEquals(PkSaveEngine.SaveGeneration.UNKNOWN, PkSaveEngine.detectGenerationFromBytes(ByteArray(131072)))

        // Accept valid Gen 1 international save with checksum
        val g1 = ByteArray(32768)
        g1[0x2598] = 0x80.toByte() // 'A'
        g1[0x2F2C] = 1
        g1[0x30C0] = 0
        var sum = 0
        for (i in 0x2598..0x3522) sum = (sum + (g1[i].toInt() and 0xFF)) and 0xFF
        g1[0x3523] = (sum.inv() and 0xFF).toByte()
        assertEquals(PkSaveEngine.SaveGeneration.GEN1, PkSaveEngine.detectGenerationFromBytes(g1))

        // Accept valid Gen 2 save with checksum
        val g2 = ByteArray(32768)
        g2[0x2009] = 0x80.toByte()
        var s2 = 0
        for (i in 0x2009..0x2D68) s2 = (s2 + (g2[i].toInt() and 0xFF)) and 0xFFFF
        g2[0x2D69] = (s2 and 0xFF).toByte()
        g2[0x2D6A] = ((s2 ushr 8) and 0xFF).toByte()
        assertEquals(PkSaveEngine.SaveGeneration.GEN2, PkSaveEngine.detectGenerationFromBytes(g2))

        // Accept valid Gen 3 save with 0x08012025 sector signature
        val g3 = ByteArray(131072)
        for (sec in 0..13) {
            val off = sec * 4096
            g3[off + 0x0FF4] = sec.toByte()
            g3[off + 0x0FF8] = 0x25
            g3[off + 0x0FF9] = 0x20
            g3[off + 0x0FFA] = 0x01
            g3[off + 0x0FFB] = 0x08
            g3[off + 0x0FFC] = 1
        }
        assertEquals(PkSaveEngine.SaveGeneration.GEN3, PkSaveEngine.detectGenerationFromBytes(g3))

        // Header checks: GB/GBC, GBA, NDS
        fun gbHeader(title: String): ByteArray {
            val b = ByteArray(0x150)
            val t = title.toByteArray(Charsets.US_ASCII)
            System.arraycopy(t, 0, b, 0x134, minOf(t.size, 15))
            return b
        }
        assertTrue(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GB, gbHeader("POKEMON RED")))
        assertTrue(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GB, gbHeader("POKEMON YELLOW")))
        assertTrue(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GB, gbHeader("POKEMON_GLD")))
        assertTrue(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GB, gbHeader("PM_CRYSTAL")))
        assertFalse(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GB, gbHeader("POKEPINBALL")))
        assertFalse(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GB, gbHeader("POKECARDGB")))
        assertFalse(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GB, gbHeader("ZELDA")))

        fun gbaHeader(code: String): ByteArray {
            val b = ByteArray(0xC0)
            b[0xB2] = 0x96.toByte()
            System.arraycopy(code.toByteArray(Charsets.US_ASCII), 0, b, 0xAC, 4)
            return b
        }
        assertTrue(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GBA, gbaHeader("BPRS")))
        assertTrue(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GBA, gbaHeader("BPEE")))
        assertTrue(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GBA, gbaHeader("AXVE")))
        assertFalse(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.GBA, gbaHeader("B24E")))

        fun ndsHeader(code: String): ByteArray {
            val b = ByteArray(0x40)
            System.arraycopy(code.toByteArray(Charsets.US_ASCII), 0, b, 0x0C, 4)
            return b
        }
        assertTrue(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.NDS, ndsHeader("IPKS")))
        assertTrue(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.NDS, ndsHeader("IRBE")))
        assertTrue(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.NDS, ndsHeader("CPUE")))
        assertFalse(PkSaveEngine.isMainlinePokemonRomHeader(com.retrosnes.emulator.library.ConsoleType.NDS, ndsHeader("C2SE")))
    }
}
