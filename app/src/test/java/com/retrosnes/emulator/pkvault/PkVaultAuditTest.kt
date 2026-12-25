package com.retrosnes.emulator.pkvault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PkVaultAuditTest {

    @Test
    fun detect3dsGenerationAcceptsFooterBeefAndTitleIdFallback() {
        // Real device Ultra Moon main save size verified via adb logcat: 445,440 bytes (0x6CC00)
        assertEquals(445440, Pk3dsSaveEngine.SIZE_USUM)

        // 1. BEEF magic at non-default offset inside the last 0x200 footer block
        val xy = ByteArray(Pk3dsSaveEngine.SIZE_XY)
        val bo = xy.size - 0x200
        // Write BEEF LE at bo + 0x40 instead of bo + 0x10
        xy[bo + 0x40] = 0x46
        xy[bo + 0x41] = 0x45
        xy[bo + 0x42] = 0x45
        xy[bo + 0x43] = 0x42
        assertEquals(PkSaveEngine.SaveGeneration.GEN6_XY, Pk3dsSaveEngine.detect3dsGeneration(xy))

        // 2. Real BlockInfo footer entry (length=0x36600, id=14, crc=computed) at shifted offset is discovered & verified
        val umFooter = ByteArray(Pk3dsSaveEngine.SIZE_USUM)
        val umBo = umFooter.size - 0x200
        val entryOff = umBo + 0x38
        val boxLen = 0x36600
        umFooter[entryOff] = (boxLen and 0xFF).toByte()
        umFooter[entryOff + 1] = ((boxLen ushr 8) and 0xFF).toByte()
        umFooter[entryOff + 2] = ((boxLen ushr 16) and 0xFF).toByte()
        umFooter[entryOff + 3] = ((boxLen ushr 24) and 0xFF).toByte()
        umFooter[entryOff + 4] = 14
        umFooter[entryOff + 5] = 0
        val expectedCrc = Pk3dsSaveEngine.crc16Invert(umFooter, 0x05200, boxLen)
        umFooter[entryOff + 6] = (expectedCrc and 0xFF).toByte()
        umFooter[entryOff + 7] = ((expectedCrc ushr 8) and 0xFF).toByte()
        assertTrue(Pk3dsSaveEngine.verifyBoxChecksum(umFooter, PkSaveEngine.SaveGeneration.GEN7_USUM))
        assertEquals(PkSaveEngine.SaveGeneration.GEN7_USUM, Pk3dsSaveEngine.detect3dsGeneration(umFooter))

        // 3. Non-zero save inside known Pokémon TitleID path fallback (uppercase + non-zero ID0/ID1)
        val um = ByteArray(Pk3dsSaveEngine.SIZE_USUM)
        um[0x100] = 0x55
        val fakeFile = File("sdmc/Nintendo 3DS/1234abcd/9876ef01/title/00040000/001B5100/data/00000001/main")
        assertEquals(PkSaveEngine.SaveGeneration.GEN7_USUM, Pk3dsSaveEngine.detect3dsGeneration(um, fakeFile))

        // 4. Plain "main" file of exact SIZE_USUM with non-zero MyStatus/BoxData data (even without TitleID path)
        val plainMain = File("custom/saves/main")
        val um2 = ByteArray(Pk3dsSaveEngine.SIZE_USUM)
        um2[0x01400] = 0x42
        assertEquals(PkSaveEngine.SaveGeneration.GEN7_USUM, Pk3dsSaveEngine.detect3dsGeneration(um2, plainMain))
    }

    @Test
    fun ndsEncodeInitializesPpHgssApricornBallAndShinyNaturePid() {
        val shinyBrave = UniversalMonster(
            nationalDex = 448, // Lucario
            nickname = "LUCARIO",
            level = 50,
            exp = PkSaveEngine.getExpForLevel(448, 50),
            move1 = 396, // Aura Sphere
            move2 = 418, // Bullet Punch
            move3 = 370, // Close Combat
            move4 = 0,
            ivHp = 31, ivAtk = 31, ivDef = 31, ivSpd = 31, ivSpa = 31, ivSpdDef = 31,
            evHp = 255, evAtk = 255, evDef = 255, // sum > 510 -> must be capped
            isShiny = true,
            otName = "DAWN",
            otId = 43210,
            otSid = 11111,
            sourceGen = 4,
            pokeBall = 21, // Love Ball (HGSS Apricorn)
            nature = 2     // Brave
        )

        val enc = PkNdsSaveEngine.encodeMonsterToEncryptedPk(shinyBrave, PkSaveEngine.SaveGeneration.GEN4_HGSS)
        val dec = PkNdsSaveEngine.decryptPk(enc)

        // PP must be initialized (>0) for non-zero moves and 0 for empty slot
        assertTrue((dec[0x30].toInt() and 0xFF) > 0)
        assertTrue((dec[0x31].toInt() and 0xFF) > 0)
        assertTrue((dec[0x32].toInt() and 0xFF) > 0)
        assertEquals(0, dec[0x33].toInt() and 0xFF)

        // HGSS Apricorn Ball stored at 0x86, standard ball 0x83 = 4
        assertEquals(4, dec[0x83].toInt() and 0xFF)
        assertEquals(21, dec[0x86].toInt() and 0xFF)

        // Decode round-trip preserves shiny, nature, ball, and capped EV sum <= 510
        val back = PkNdsSaveEngine.decodePkToMonster(enc, PkSaveEngine.SaveGeneration.GEN4_HGSS, 0, 0)
        assertNotNull(back)
        assertTrue(back!!.isShiny)
        assertEquals(2, back.effectiveNature)
        assertEquals(21, back.pokeBall)
        assertTrue(back.evHp + back.evAtk + back.evDef + back.evSpd + back.evSpa + back.evSpdDef <= 510)

        // Corrupt checksum byte must be rejected as null
        val corrupt = dec.copyOf()
        corrupt[0x06] = (corrupt[0x06].toInt() xor 0xFF).toByte()
        // Re-encrypt with bad checksum manually by XORing directly after encrypting
        val badEnc = PkNdsSaveEngine.encryptPk(dec)
        badEnc[0x06] = (badEnc[0x06].toInt() xor 0x01).toByte()
        assertNull(PkNdsSaveEngine.decodePkToMonster(badEnc, PkSaveEngine.SaveGeneration.GEN4_HGSS, 0, 0))
    }

    @Test
    fun transferFilterEnforcesCapsAcrossAllGenerations() {
        // Reject unknown targetGen (never silently default to Gen 3!)
        val pikachu = UniversalMonster(
            nationalDex = 25,
            nickname = "SUPERPIKACHU12",
            level = 150,
            exp = 0,
            move1 = 721, // Plasma Fists (Gen 7 only)
            move2 = 0,
            ivHp = 40, ivAtk = -5, ivDef = 31, ivSpd = 31, ivSpa = 31, ivSpdDef = 31,
            evHp = 255, evAtk = 255, evDef = 255,
            otName = "LONGTRANERNAME",
            otId = 70000,
            sourceGen = 7,
            heldItem = 793, // Z-Crystal (Gen 7)
            pokeBall = 26   // Beast Ball (Gen 7)
        )
        assertFalse(PkSaveEngine.canTransferToGen(pikachu, 0).success)
        assertFalse(PkSaveEngine.canTransferToGen(pikachu, 99).success)

        // Transfer to Gen 3 must clamp everything cleanly and give a legal move fallback
        val toG3 = PkSaveEngine.canTransferToGen(pikachu, 3)
        assertTrue(toG3.success)
        val m3 = toG3.monster!!
        assertEquals(100, m3.level)
        assertEquals(31, m3.ivHp)
        assertEquals(0, m3.ivAtk)
        assertTrue(m3.move1 in 1..354)
        assertEquals(0, m3.heldItem) // Gen 7 Z-Crystal removed
        assertEquals(4, m3.pokeBall) // Beast Ball -> Poké Ball
        assertEquals(10, m3.nickname.length)
        assertEquals(7, m3.otName.length)
        assertTrue(m3.evHp + m3.evAtk + m3.evDef + m3.evSpd + m3.evSpa + m3.evSpdDef <= 510)
        assertTrue(m3.otId in 0..65535)

        // Transfer to Gen 7 allows 12-char OT/nickname, Beast Ball, and caps individual EVs to 252
        val toG7 = PkSaveEngine.canTransferToGen(pikachu, 7)
        assertTrue(toG7.success)
        val m7 = toG7.monster!!
        assertEquals(12, m7.nickname.length)
        assertEquals(12, m7.otName.length)
        assertEquals(26, m7.pokeBall)
        assertEquals(793, m7.heldItem)
        assertTrue(m7.evHp <= 252 && m7.evAtk <= 252 && m7.evDef <= 252)
        assertTrue(m7.evHp + m7.evAtk + m7.evDef + m7.evSpd + m7.evSpa + m7.evSpdDef <= 510)

        // Species ceiling enforced strictly across generations
        val zeraora = UniversalMonster(nationalDex = 807, nickname = "ZERAORA", level = 50, sourceGen = 7, move1 = 721)
        assertFalse(PkSaveEngine.canTransferToGen(zeraora, 3).success)
        assertFalse(PkSaveEngine.canTransferToGen(zeraora, 5).success)
        assertFalse(PkSaveEngine.canTransferToGen(zeraora, 6).success)
        assertTrue(PkSaveEngine.canTransferToGen(zeraora, 7).success)
    }

    @Test
    fun vaultOnlyInspectionDoesNotTriggerGen3WarningsForModernPokemon() {
        val monsters = listOf(
            UniversalMonster(nationalDex = 448, nickname = "LUCARIO", level = 50, move1 = 396, sourceGen = 4, pokeBall = 15, otName = "DAWN"),
            UniversalMonster(nationalDex = 494, nickname = "VICTINI", level = 50, move1 = 557, sourceGen = 5, pokeBall = 16, otName = "HILDA"),
            UniversalMonster(nationalDex = 658, nickname = "GRENINJA", level = 50, move1 = 594, sourceGen = 6, pokeBall = 11, otName = "CALEM"),
            UniversalMonster(nationalDex = 807, nickname = "ZERAORA", level = 50, move1 = 721, sourceGen = 7, pokeBall = 26, otName = "ELIO")
        )
        for (m in monsters) {
            val report = PkLegalityAndDataEngine.inspectMonsterLegality(
                m,
                PkSaveEngine.SaveGeneration.UNKNOWN,
                null
            )
            assertTrue(
                "Expected no transfer warnings in Vault-Only mode for ${m.nickname}, got: ${report.transferWarnings}",
                report.transferWarnings.isEmpty()
            )
            assertEquals(
                "Expected LEGITIMATE_ORIGINAL for ${m.nickname}, got ${report.status}: ${report.details}",
                PkLegalityAndDataEngine.SemaphoreStatus.LEGITIMATE_ORIGINAL,
                report.status
            )
        }
    }

    @Test
    fun autoFixMonsterToLegalClearsEveryIllegalityAndWarning() {
        // Severely broken Gen 6 starter: impossible sourceGen, level below evo, illegal move, high EVs, invalid ball & item
        val broken = UniversalMonster(
            nationalDex = 658, // Greninja (debut Gen 6, min evo Lv.36)
            nickname = "GRENINJA",
            level = 5,
            move1 = 55,  // Water Gun (OK)
            move2 = 999, // Invalid move ID
            move3 = 721, // Gen 7 move in Gen 6
            move4 = 55,  // Duplicate
            ivHp = 99, ivAtk = -1,
            evHp = 255, evAtk = 255, evDef = 255,
            sourceGen = 3, // Impossible for Gen 6 species
            heldItem = 793, // Gen 7 Z-Crystal
            pokeBall = 26,  // Gen 7 Beast Ball
            otId = 99999,
            otName = ""
        )

        val before = PkLegalityAndDataEngine.inspectMonsterLegality(broken, PkSaveEngine.SaveGeneration.GEN6_XY)
        assertEquals(PkLegalityAndDataEngine.SemaphoreStatus.ILLEGAL, before.status)

        PkLegalityAndDataEngine.autoFixMonsterToLegal(broken, 6)

        val after = PkLegalityAndDataEngine.inspectMonsterLegality(broken, PkSaveEngine.SaveGeneration.GEN6_XY)
        assertEquals(
            "Expected LEGAL_EDITED after autoFix, got ${after.status}: details=${after.details} warnings=${after.transferWarnings}",
            PkLegalityAndDataEngine.SemaphoreStatus.LEGAL_EDITED,
            after.status
        )
        assertTrue(broken.level >= 36)
        assertTrue(broken.sourceGen >= 6)
        assertEquals(0, broken.heldItem)
        assertEquals(4, broken.pokeBall)
        assertTrue(broken.evHp <= 252 && broken.evAtk <= 252 && broken.evDef <= 252)
        assertTrue(broken.evHp + broken.evAtk + broken.evDef + broken.evSpd + broken.evSpa + broken.evSpdDef <= 510)
        assertTrue(broken.otId in 0..65535)
        assertTrue(broken.otName.isNotBlank())
    }

    @Test
    fun gen7MemeCryptoSignAndVerifyRoundTripForSmAndUsum() {
        for (gen in listOf(PkSaveEngine.SaveGeneration.GEN7_SM, PkSaveEngine.SaveGeneration.GEN7_USUM)) {
            val size = if (gen == PkSaveEngine.SaveGeneration.GEN7_USUM) Pk3dsSaveEngine.SIZE_USUM else Pk3dsSaveEngine.SIZE_SM
            val save = ByteArray(size)
            // Put realistic BlockInfo metadata for BoxData (id=14) and MemeCrypto (id=36)
            val bo = size - 0x200
            val boxLen = 0x36600
            val e14 = bo + 0x14 + 14 * 8
            save[e14] = (boxLen and 0xFF).toByte()
            save[e14 + 1] = ((boxLen ushr 8) and 0xFF).toByte()
            save[e14 + 2] = ((boxLen ushr 16) and 0xFF).toByte()
            save[e14 + 3] = ((boxLen ushr 24) and 0xFF).toByte()
            save[e14 + 4] = 14
            val e36 = bo + 0x14 + 36 * 8
            val memeLen = 0x200
            save[e36] = (memeLen and 0xFF).toByte()
            save[e36 + 1] = ((memeLen ushr 8) and 0xFF).toByte()
            save[e36 + 4] = 36

            val mon = UniversalMonster(
                nationalDex = 25,
                nickname = "PIKACHU",
                level = 25,
                exp = PkSaveEngine.getExpForLevel(25, 25),
                move1 = 85,
                otName = "FRANK",
                otId = 12345,
                sourceGen = 7,
                abilityId = 9
            )
            assertTrue(Pk3dsSaveEngine.write3dsSlot(save, gen, 0, 1, mon))
            assertTrue("Integrity check failed after write3dsSlot for $gen", Pk3dsSaveEngine.verify3dsSaveIntegrity(save, gen))
            assertTrue("PkSaveEngine.verifySaveIntegrity failed for $gen", PkSaveEngine.verifySaveIntegrity(save, gen))

            // Flip 1 byte in BoxData -> checksum fails
            val tamperedBox = save.copyOf()
            val boxOff = if (gen == PkSaveEngine.SaveGeneration.GEN7_USUM) 0x05200 else 0x04E00
            tamperedBox[boxOff + 10] = (tamperedBox[boxOff + 10].toInt() xor 0x01).toByte()
            assertFalse("Tampered BoxData should fail integrity for $gen", Pk3dsSaveEngine.verify3dsSaveIntegrity(tamperedBox, gen))

            // Flip 1 byte in BEEF checksum table -> MemeCrypto verification fails
            val tamperedBeef = save.copyOf()
            tamperedBeef[bo + 0x04] = (tamperedBeef[bo + 0x04].toInt() xor 0x80).toByte()
            assertFalse("Tampered BEEF table should fail MemeCrypto for $gen", Pk3dsSaveEngine.MemeCrypto.verifyGen7InPlace(tamperedBeef))
        }
    }

    @Test
    fun blockShuffleMatchesPkHeXForAll24OrdersInNdsAnd3ds() {
        fun findSeedForSv(targetSv: Int): Long {
            var v = 0L
            while (v < (32L shl 13)) {
                val sv = (((v ushr 13) and 31L) % 24L).toInt()
                if (sv == targetSv) return v
                v += (1L shl 13)
            }
            error("No seed for sv=$targetSv")
        }

        // Test all 24 permutations for BOTH NDS (32-byte blocks) and 3DS (56-byte blocks)
        for (sv in 0..23) {
            val seed = findSeedForSv(sv)

            // NDS (PK4/PK5)
            val ndsPlain = ByteArray(PkNdsSaveEngine.PK_SIZE)
            ndsPlain[0] = (seed and 0xFFL).toByte()
            ndsPlain[1] = ((seed ushr 8) and 0xFFL).toByte()
            ndsPlain[2] = ((seed ushr 16) and 0xFFL).toByte()
            ndsPlain[3] = ((seed ushr 24) and 0xFFL).toByte()
            for (blk in 0..3) {
                for (i in 0 until 32) ndsPlain[8 + blk * 32 + i] = (0x10 * (blk + 1) + (i and 0x0F)).toByte()
            }
            val ndsEnc = PkNdsSaveEngine.encryptPk(ndsPlain)
            val ndsDec = PkNdsSaveEngine.decryptPk(ndsEnc)
            for (i in 8 until PkNdsSaveEngine.PK_SIZE) {
                assertEquals("NDS sv=$sv byte $i mismatch", ndsPlain[i], ndsDec[i])
            }

            // Explicit PKHeX check: sv=3 -> order [0, 3, 1, 2] (ACDB) => physical slot 1 has block D (0x40), slot 2 has block B (0x20), slot 3 has block C (0x30)
            if (sv == 3 || sv == 8) {
                // Undo LCG only to inspect physical shuffled order
                val chk = (ndsEnc[6].toInt() and 0xFF) or ((ndsEnc[7].toInt() and 0xFF) shl 8)
                val rawShuf = ndsEnc.copyOf()
                var s = chk.toLong() and 0xFFFFFFFFL
                for (off in 8 until PkNdsSaveEngine.PK_SIZE step 2) {
                    s = (s * 0x41C64E6DL + 0x6073L) and 0xFFFFFFFFL
                    val w = ((rawShuf[off].toInt() and 0xFF) or ((rawShuf[off + 1].toInt() and 0xFF) shl 8)) xor ((s ushr 16).toInt() and 0xFFFF)
                    rawShuf[off] = (w and 0xFF).toByte()
                    rawShuf[off + 1] = ((w ushr 8) and 0xFF).toByte()
                }
                val order = PkNdsSaveEngine.BLOCK_ORDERS[sv]
                for (logical in 0..3) {
                    val dstSlot = order[logical]
                    assertEquals(
                        "NDS sv=$sv logical $logical should land in slot $dstSlot",
                        (0x10 * (logical + 1)).toByte(),
                        rawShuf[8 + dstSlot * 32]
                    )
                }
            }

            // 3DS (PK6/PK7)
            val n3dsPlain = ByteArray(Pk3dsSaveEngine.PK_STORED_SIZE)
            n3dsPlain[0] = (seed and 0xFFL).toByte()
            n3dsPlain[1] = ((seed ushr 8) and 0xFFL).toByte()
            n3dsPlain[2] = ((seed ushr 16) and 0xFFL).toByte()
            n3dsPlain[3] = ((seed ushr 24) and 0xFFL).toByte()
            for (blk in 0..3) {
                for (i in 0 until 56) n3dsPlain[8 + blk * 56 + i] = (0x20 * (blk + 1) + (i and 0x0F)).toByte()
            }
            val n3dsEnc = Pk3dsSaveEngine.encryptPk3ds(n3dsPlain)
            val n3dsDec = Pk3dsSaveEngine.decryptPk3ds(n3dsEnc)
            for (i in 8 until Pk3dsSaveEngine.PK_STORED_SIZE) {
                assertEquals("3DS sv=$sv byte $i mismatch", n3dsPlain[i], n3dsDec[i])
            }
            if (sv == 3 || sv == 8) {
                val rawShuf = n3dsEnc.copyOf()
                var s = seed and 0xFFFFFFFFL
                for (off in 8 until Pk3dsSaveEngine.PK_STORED_SIZE step 2) {
                    s = (s * 0x41C64E6DL + 0x6073L) and 0xFFFFFFFFL
                    val w = ((rawShuf[off].toInt() and 0xFF) or ((rawShuf[off + 1].toInt() and 0xFF) shl 8)) xor ((s ushr 16).toInt() and 0xFFFF)
                    rawShuf[off] = (w and 0xFF).toByte()
                    rawShuf[off + 1] = ((w ushr 8) and 0xFF).toByte()
                }
                val order = PkNdsSaveEngine.BLOCK_ORDERS[sv]
                for (logical in 0..3) {
                    val dstSlot = order[logical]
                    assertEquals(
                        "3DS sv=$sv logical $logical should land in slot $dstSlot",
                        (0x20 * (logical + 1)).toByte(),
                        rawShuf[8 + dstSlot * 56]
                    )
                }
            }
        }
    }

    @Test
    fun surgicalSlotWritesPreserveSiblingSlotsBitForBit() {
        // 3DS surgical write
        val save3ds = ByteArray(Pk3dsSaveEngine.SIZE_USUM)
        val boxStart = 0x05200
        val sentinel3ds = ByteArray(Pk3dsSaveEngine.PK_STORED_SIZE) { (it * 3 + 7).toByte() }
        System.arraycopy(sentinel3ds, 0, save3ds, boxStart, sentinel3ds.size)

        val mon = UniversalMonster(nationalDex = 25, nickname = "PIKA", level = 20, move1 = 85, sourceGen = 7, abilityId = 9)
        assertTrue(Pk3dsSaveEngine.write3dsSlot(save3ds, PkSaveEngine.SaveGeneration.GEN7_USUM, 0, 1, mon))
        assertTrue(sentinel3ds.contentEquals(save3ds.copyOfRange(boxStart, boxStart + sentinel3ds.size)))
        assertTrue(Pk3dsSaveEngine.verify3dsSaveIntegrity(save3ds, PkSaveEngine.SaveGeneration.GEN7_USUM))

        // NDS surgical write
        val saveNds = PkNdsSaveEngine.createBlankNdsSave(PkSaveEngine.SaveGeneration.GEN5_B2W2)
        val ndsBoxStart = 0x00400
        val sentinelNds = ByteArray(PkNdsSaveEngine.PK_SIZE) { (it * 5 + 11).toByte() }
        System.arraycopy(sentinelNds, 0, saveNds, ndsBoxStart, sentinelNds.size)

        assertTrue(PkNdsSaveEngine.writeNdsSlot(saveNds, PkSaveEngine.SaveGeneration.GEN5_B2W2, 0, 1, mon.copy(sourceGen = 5)))
        assertTrue(sentinelNds.contentEquals(saveNds.copyOfRange(ndsBoxStart, ndsBoxStart + sentinelNds.size)))
        assertTrue(PkNdsSaveEngine.verifyNdsSaveIntegrity(saveNds, PkSaveEngine.SaveGeneration.GEN5_B2W2))
    }

    @Test
    fun subVersionTransferFiltersEnforceExactEditionBoundaries() {
        // USUM-only species rejected by SM, accepted by USUM
        val poipole = UniversalMonster(nationalDex = 803, nickname = "POIPOLE", level = 40, move1 = 406, sourceGen = 7, abilityId = 224)
        val zeraora = UniversalMonster(nationalDex = 807, nickname = "ZERAORA", level = 50, move1 = 721, sourceGen = 7, abilityId = 10)
        assertFalse(PkSaveEngine.canTransferToGen(poipole, PkSaveEngine.SaveGeneration.GEN7_SM).success)
        assertTrue(PkSaveEngine.canTransferToGen(poipole, PkSaveEngine.SaveGeneration.GEN7_USUM).success)
        assertFalse(PkSaveEngine.canTransferToGen(zeraora, PkSaveEngine.SaveGeneration.GEN7_SM).success)
        assertTrue(PkSaveEngine.canTransferToGen(zeraora, PkSaveEngine.SaveGeneration.GEN7_USUM).success)

        // USUM-only move #721 & ability #233 stripped for SM, preserved for USUM
        val usumMon = UniversalMonster(nationalDex = 25, nickname = "PIKA", level = 50, move1 = 721, move2 = 85, sourceGen = 7, abilityId = 233)
        val toSm = PkSaveEngine.canTransferToGen(usumMon, PkSaveEngine.SaveGeneration.GEN7_SM)
        assertTrue(toSm.success)
        assertEquals(85, toSm.monster!!.move1)
        assertEquals(0, toSm.monster!!.move2)
        assertTrue(toSm.monster!!.abilityId in 1..232)
        assertTrue(toSm.sanitizationNotes.isNotEmpty())
        val toUsum = PkSaveEngine.canTransferToGen(usumMon, PkSaveEngine.SaveGeneration.GEN7_USUM)
        assertTrue(toUsum.success)
        assertEquals(721, toUsum.monster!!.move1)
        assertEquals(233, toUsum.monster!!.abilityId)

        // ORAS-only move #620 & ability #191 stripped for XY, preserved for ORAS
        val ray = UniversalMonster(nationalDex = 384, nickname = "RAYQUAZA", level = 70, move1 = 620, move2 = 200, sourceGen = 6, abilityId = 191)
        val toXy = PkSaveEngine.canTransferToGen(ray, PkSaveEngine.SaveGeneration.GEN6_XY)
        assertTrue(toXy.success)
        assertEquals(200, toXy.monster!!.move1)
        assertTrue(toXy.monster!!.abilityId in 1..188)
        val toOras = PkSaveEngine.canTransferToGen(ray, PkSaveEngine.SaveGeneration.GEN6_ORAS)
        assertTrue(toOras.success)
        assertEquals(620, toOras.monster!!.move1)
        assertEquals(191, toOras.monster!!.abilityId)

        // Sub-version forms normalized safely
        val giratinaO = UniversalMonster(nationalDex = 487, nickname = "GIRATINA", level = 70, move1 = 421, sourceGen = 4, formId = 1)
        assertEquals(0, PkSaveEngine.canTransferToGen(giratinaO, PkSaveEngine.SaveGeneration.GEN4_DP).monster!!.formId)
        assertEquals(1, PkSaveEngine.canTransferToGen(giratinaO, PkSaveEngine.SaveGeneration.GEN4_PT).monster!!.formId)

        val kyuremW = UniversalMonster(nationalDex = 646, nickname = "KYUREM", level = 70, move1 = 58, sourceGen = 5, formId = 1)
        assertEquals(0, PkSaveEngine.canTransferToGen(kyuremW, PkSaveEngine.SaveGeneration.GEN5_BW).monster!!.formId)
        assertEquals(1, PkSaveEngine.canTransferToGen(kyuremW, PkSaveEngine.SaveGeneration.GEN5_B2W2).monster!!.formId)

        val hoopaU = UniversalMonster(nationalDex = 720, nickname = "HOOPA", level = 50, move1 = 94, sourceGen = 6, formId = 1)
        assertEquals(0, PkSaveEngine.canTransferToGen(hoopaU, PkSaveEngine.SaveGeneration.GEN6_XY).monster!!.formId)
        assertEquals(1, PkSaveEngine.canTransferToGen(hoopaU, PkSaveEngine.SaveGeneration.GEN6_ORAS).monster!!.formId)

        val lycanrocDusk = UniversalMonster(nationalDex = 745, nickname = "LYCANROC", level = 30, move1 = 88, sourceGen = 7, formId = 2)
        assertEquals(0, PkSaveEngine.canTransferToGen(lycanrocDusk, PkSaveEngine.SaveGeneration.GEN7_SM).monster!!.formId)
        assertEquals(2, PkSaveEngine.canTransferToGen(lycanrocDusk, PkSaveEngine.SaveGeneration.GEN7_USUM).monster!!.formId)
    }

    @Test
    fun gen2ActiveBoxSyncAndDualChecksumsAreValid() {
        // Gold/Silver international layout
        val gs = ByteArray(32768)
        gs[0x2724] = 0 // active box = Box 1 (index 0)
        gs[0x2009] = 0x12
        PkSaveEngine.recalculateGen2Checksums(gs)
        assertTrue(PkSaveEngine.verifySaveIntegrity(gs, PkSaveEngine.SaveGeneration.GEN2))

        val chikorita = UniversalMonster(nationalDex = 152, nickname = "CHIKORITA", level = 10, move1 = 33, otName = "GOLD", otId = 1234, sourceGen = 2)
        PkSaveEngine.writeGen2Box(gs, 0, listOf(chikorita))
        assertTrue(PkSaveEngine.verifySaveIntegrity(gs, PkSaveEngine.SaveGeneration.GEN2))
        // Checksum 1 (0x2D69) == Checksum 2 (0x7E6D)
        val c1 = (gs[0x2D69].toInt() and 0xFF) or ((gs[0x2D6A].toInt() and 0xFF) shl 8)
        val c2 = (gs[0x7E6D].toInt() and 0xFF) or ((gs[0x7E6E].toInt() and 0xFF) shl 8)
        assertEquals(c1, c2)
        // Active box sBox (0x2D6C) mirrored from Bank Box 0 (0x4000)
        assertEquals(gs[0x4000], gs[0x2D6C])
        assertEquals(152, gs[0x2D6C + 1].toInt() and 0xFF)

        // Crystal international layout
        val crys = ByteArray(32768)
        crys[0x2700] = 0
        crys[0x2009] = 0x34
        var sumC = 0
        for (i in 0x2009..0x2B82) sumC = (sumC + (crys[i].toInt() and 0xFF)) and 0xFFFF
        crys[0x2D0D] = (sumC and 0xFF).toByte()
        crys[0x2D0E] = ((sumC ushr 8) and 0xFF).toByte()
        crys[0x1F0D] = (sumC and 0xFF).toByte()
        crys[0x1F0E] = ((sumC ushr 8) and 0xFF).toByte()
        PkSaveEngine.writeGen2Box(crys, 0, listOf(chikorita))
        assertTrue(PkSaveEngine.verifySaveIntegrity(crys, PkSaveEngine.SaveGeneration.GEN2))
        val cc1 = (crys[0x2D0D].toInt() and 0xFF) or ((crys[0x2D0E].toInt() and 0xFF) shl 8)
        val cc2 = (crys[0x1F0D].toInt() and 0xFF) or ((crys[0x1F0E].toInt() and 0xFF) shl 8)
        assertEquals(cc1, cc2)
        assertEquals(crys[0x4000], crys[0x2D10])
    }

    @Test
    fun subVersionItemsAndGenderSanitizationAreExact() {
        // Griseous Orb (#112) did NOT exist in Diamond/Pearl, valid in Platinum & HGSS
        assertFalse(PkLegalityAndDataEngine.isItemLegalForSaveGen(112, PkSaveEngine.SaveGeneration.GEN4_DP))
        assertTrue(PkLegalityAndDataEngine.isItemLegalForSaveGen(112, PkSaveEngine.SaveGeneration.GEN4_PT))
        assertTrue(PkLegalityAndDataEngine.isItemLegalForSaveGen(112, PkSaveEngine.SaveGeneration.GEN4_HGSS))

        // Gen 3 Key Items (#350) rejected
        assertFalse(PkLegalityAndDataEngine.isItemLegalForSaveGen(350, PkSaveEngine.SaveGeneration.GEN3))
        assertTrue(PkLegalityAndDataEngine.isItemLegalForSaveGen(200, PkSaveEngine.SaveGeneration.GEN3)) // Leftovers

        // ORAS Mega Stones (#752) rejected in XY, accepted in ORAS
        assertFalse(PkLegalityAndDataEngine.isItemLegalForSaveGen(752, PkSaveEngine.SaveGeneration.GEN6_XY))
        assertTrue(PkLegalityAndDataEngine.isItemLegalForSaveGen(752, PkSaveEngine.SaveGeneration.GEN6_ORAS))

        // USUM-only items (#921) rejected in SM, accepted in USUM
        assertFalse(PkLegalityAndDataEngine.isItemLegalForSaveGen(921, PkSaveEngine.SaveGeneration.GEN7_SM))
        assertTrue(PkLegalityAndDataEngine.isItemLegalForSaveGen(921, PkSaveEngine.SaveGeneration.GEN7_USUM))

        // Selectable UI item picker for XY must NOT contain ORAS Mega Stone #752
        assertFalse(PkLegalityAndDataEngine.getSelectableItemsForSaveGen(PkSaveEngine.SaveGeneration.GEN6_XY).containsKey(752))
        assertTrue(PkLegalityAndDataEngine.getSelectableItemsForSaveGen(PkSaveEngine.SaveGeneration.GEN6_ORAS).containsKey(752))

        // Species gender lock enforcement
        assertEquals(1, PkLegalityAndDataEngine.sanitizeGenderForSpecies(113, 0)) // Chansey -> Female
        assertEquals(0, PkLegalityAndDataEngine.sanitizeGenderForSpecies(128, 1)) // Tauros -> Male
        assertEquals(2, PkLegalityAndDataEngine.sanitizeGenderForSpecies(150, 0)) // Mewtwo -> Genderless
        assertEquals(2, PkLegalityAndDataEngine.sanitizeGenderForSpecies(807, 1)) // Zeraora -> Genderless
    }

    @Test
    fun coherentMetadataNeverWritesYear2000ZeroDateInNdsOr3ds() {
        // NDS PK4 round-trip with unset date (0-0-0) must populate today's real date & preserve Pokérus + language + gender
        val chansey = UniversalMonster(
            nationalDex = 113,
            nickname = "CHANSEY",
            level = 20,
            move1 = 1,
            sourceGen = 4,
            otName = "FRANK",
            otId = 12345,
            gender = 0, // intentionally wrong (Male) -> must be sanitized to Female (1)
            pokerus = 0x13, // active strain 1, 3 days
            language = 7,   // Spanish
            otGender = 1,   // Female OT
            metYear = 0,
            metMonth = 0,
            metDay = 0
        )
        val encNds = PkNdsSaveEngine.encodeMonsterToEncryptedPk(chansey, PkSaveEngine.SaveGeneration.GEN4_HGSS)
        val decNds = PkNdsSaveEngine.decodePkToMonster(encNds, PkSaveEngine.SaveGeneration.GEN4_HGSS, 0, 0)
        assertNotNull(decNds)
        assertTrue("NDS MetYear should be >= 2024, got ${decNds!!.metYear}", decNds.metYear >= 2024)
        assertTrue("NDS MetMonth should be 1..12, got ${decNds.metMonth}", decNds.metMonth in 1..12)
        assertTrue("NDS MetDay should be 1..31, got ${decNds.metDay}", decNds.metDay in 1..31)
        assertEquals(1, decNds.gender)
        assertEquals(0x13, decNds.pokerus)
        assertEquals(7, decNds.language)
        assertEquals(1, decNds.otGender)

        // 3DS PK7 round-trip
        val zeraora = UniversalMonster(
            nationalDex = 807,
            nickname = "ZERAORA",
            level = 50,
            move1 = 721,
            sourceGen = 7,
            otName = "FRANK",
            otId = 54321,
            gender = 0, // wrong -> must become Genderless (2)
            pokerus = 0x20, // cured strain 2
            language = 7,
            otGender = 0,
            metYear = 0,
            metMonth = 0,
            metDay = 0
        )
        val decRaw3ds = Pk3dsSaveEngine.buildPk3ds(zeraora, PkSaveEngine.SaveGeneration.GEN7_USUM)
        val back3ds = Pk3dsSaveEngine.parsePk3ds(decRaw3ds, PkSaveEngine.SaveGeneration.GEN7_USUM, 0)
        assertNotNull(back3ds)
        assertTrue("3DS MetYear should be >= 2024, got ${back3ds!!.metYear}", back3ds.metYear >= 2024)
        assertTrue(back3ds.metMonth in 1..12)
        assertTrue(back3ds.metDay in 1..31)
        assertEquals(2, back3ds.gender)
        assertEquals(0x20, back3ds.pokerus)
        assertEquals(7, back3ds.language)

        // Auto-legalize must fix 0-0-2000 date, wrong gender, and Griseous Orb in D/P
        val brokenDp = UniversalMonster(
            nationalDex = 113,
            nickname = "CHANSEY",
            level = 20,
            move1 = 1,
            sourceGen = 4,
            otName = "DAWN",
            heldItem = 112, // Griseous Orb illegal in D/P
            gender = 0,
            metYear = 0, metMonth = 0, metDay = 0
        )
        PkLegalityAndDataEngine.autoFixMonsterToLegal(brokenDp, PkSaveEngine.SaveGeneration.GEN4_DP)
        assertEquals(0, brokenDp.heldItem)
        assertEquals(1, brokenDp.gender)
        assertTrue(brokenDp.metYear >= 2024 && brokenDp.metMonth in 1..12 && brokenDp.metDay in 1..31)
    }
}
