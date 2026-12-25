package com.retrosnes.emulator.pkvault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Pk3dsIconExtractorTest {

    private fun leBuf(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun buildClimFooter(width: Int, height: Int, format: Int, orientation: Int, dataSize: Int): ByteArray {
        val bb = leBuf(40)
        bb.putInt(0x4D494C43) // CLIM
        bb.putShort(0xFEFF.toShort())
        bb.putInt(0x14)
        bb.put(0)
        bb.put(0)
        bb.putInt(dataSize + 40)
        bb.putInt(1)
        bb.putInt(0x67616D69) // imag
        bb.putInt(0x10)
        bb.putShort(width.toShort())
        bb.putShort(height.toShort())
        bb.put(format.toByte())
        bb.put(orientation.toByte())
        bb.putShort(0)
        bb.putInt(dataSize)
        return bb.array()
    }

    private fun mortonIndex(x: Int, y: Int): Int {
        var d = 0
        for (b in 0..2) {
            d = d or (((x ushr b) and 1) shl (b * 2))
            d = d or (((y ushr b) and 1) shl (b * 2 + 1))
        }
        return d
    }

    @Test
    fun decompressLz11_handlesLiteralAndShortAndExtendedMatches() {
        // Case 1: 24-bit header, literal + short backreference (indicator >= 2)
        // Output: "ABCABCA" (7 bytes)
        // flags = 0b0001_0000 -> bits: 0('A'),0('B'),0('C'),1(len=4,disp=3)
        val compressedShort = byteArrayOf(
            0x11, 0x07, 0x00, 0x00,
            0x10,
            'A'.code.toByte(), 'B'.code.toByte(), 'C'.code.toByte(),
            0x30.toByte(), 0x02.toByte() // top=3 -> len=4, disp=3
        )
        val decShort = Pk3dsIconExtractor.decompressLz11(compressedShort)
        assertNotNull(decShort)
        assertEquals("ABCABCA", String(decShort!!, Charsets.US_ASCII))

        // Case 2: Extended 32-bit length header (24-bit size = 0) + indicator 0 (medium match len=0x11+2=19)
        // Output: 20 'X' bytes
        val compressedExt = byteArrayOf(
            0x11, 0x00, 0x00, 0x00,
            0x14, 0x00, 0x00, 0x00, // length = 20
            0x40, // bit 7 = 0 (literal 'X'), bit 6 = 1 (compressed len=19, disp=1)
            'X'.code.toByte(),
            0x00, 0x20, 0x00 // ind=0, len = 0x02 + 0x11 = 19, disp = 0 + 1 = 1
        )
        val decExt = Pk3dsIconExtractor.decompressLz11(compressedExt)
        assertNotNull(decExt)
        assertEquals("X".repeat(20), String(decExt!!, Charsets.US_ASCII))
    }

    @Test
    fun parseGarcFromBytes_parsesV4AndV6() {
        fun buildGarc(version: Int): ByteArray {
            val headerSize = if (version == 0x0600) 0x24 else 0x1C
            val fatoSize = 0x0C + 8 // 2 entries
            val fatbSize = 0x0C + (4 + 12) + (4 + 12) // 2 single-file entries
            val fimbSize = 0x0C
            val dataOffset = headerSize + fatoSize + fatbSize + fimbSize
            val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
            val bb = leBuf(dataOffset + payload.size)

            bb.putInt(0x47415243) // "CRAG" on disk (3DS GARC magic)
            bb.putInt(headerSize)
            bb.putShort(0xFEFF.toShort())
            bb.putShort(version.toShort())
            bb.putInt(4)
            bb.putInt(dataOffset)
            bb.putInt(dataOffset + payload.size)
            bb.putInt(4)
            if (version == 0x0600) {
                bb.putInt(4)
                bb.putInt(4)
            }
            // FATO ("OTAF" on disk)
            bb.putInt(0x4641544F)
            bb.putInt(fatoSize)
            bb.putShort(2)
            bb.putShort(0xFFFF.toShort())
            bb.putInt(0)
            bb.putInt(16)
            // FATB ("BTAF" on disk)
            bb.putInt(0x46415442)
            bb.putInt(fatbSize)
            bb.putInt(2)
            bb.putInt(1); bb.putInt(0); bb.putInt(4); bb.putInt(4)
            bb.putInt(1); bb.putInt(4); bb.putInt(8); bb.putInt(4)
            // FIMB ("BMIF" on disk)
            bb.putInt(0x46494D42)
            bb.putInt(fimbSize)
            bb.putInt(payload.size)
            bb.put(payload)
            return bb.array()
        }

        val v4Bytes = buildGarc(0x0400)
        assertEquals("CRAG", String(v4Bytes, 0, 4, Charsets.US_ASCII))
        val v4 = Pk3dsIconExtractor.parseGarcFromBytes(v4Bytes)
        assertNotNull(v4)
        assertEquals(0x0400, v4!!.version)
        assertEquals(2, v4.entries.size)
        assertEquals(4, v4.entries[1][0].start)
        assertEquals(4, v4.entries[1][0].length)

        val v6 = Pk3dsIconExtractor.parseGarcFromBytes(buildGarc(0x0600))
        assertNotNull(v6)
        assertEquals(0x0600, v6!!.version)
        assertEquals(2, v6.entries.size)
        assertEquals(0, v6.entries[0][0].start)
    }

    @Test
    fun walkRomFsTables_findsNestedPathA093() {
        fun utf16(s: String) = s.toByteArray(Charsets.UTF_16LE)
        fun pad4(n: Int) = (n + 3) and 3.inv()

        // Dirs: root(0) -> "a"(0x18) -> "0"(0x34) -> "9"(0x50)
        val dirBuf = leBuf(0x6C)
        // root
        dirBuf.putInt(0); dirBuf.putInt(-1); dirBuf.putInt(0x18); dirBuf.putInt(-1); dirBuf.putInt(-1); dirBuf.putInt(0)
        // "a" at 0x18
        dirBuf.putInt(0); dirBuf.putInt(-1); dirBuf.putInt(0x34); dirBuf.putInt(-1); dirBuf.putInt(-1); dirBuf.putInt(2); dirBuf.put(utf16("a")); dirBuf.put(ByteArray(2))
        // "0" at 0x34
        dirBuf.putInt(0x18); dirBuf.putInt(-1); dirBuf.putInt(0x50); dirBuf.putInt(-1); dirBuf.putInt(-1); dirBuf.putInt(2); dirBuf.put(utf16("0")); dirBuf.put(ByteArray(2))
        // "9" at 0x50 (has file at 0)
        dirBuf.putInt(0x34); dirBuf.putInt(-1); dirBuf.putInt(-1); dirBuf.putInt(0); dirBuf.putInt(-1); dirBuf.putInt(2); dirBuf.put(utf16("9")); dirBuf.put(ByteArray(2))

        // File: "3" at 0 in fileMeta
        val fileBuf = leBuf(0x20 + pad4(2))
        fileBuf.putInt(0x50) // parent
        fileBuf.putInt(-1)   // sibling
        fileBuf.putLong(0x1200L) // dataOffset
        fileBuf.putLong(0x5000L) // dataSize
        fileBuf.putInt(-1)
        fileBuf.putInt(2)
        fileBuf.put(utf16("3"))

        val files = Pk3dsIconExtractor.walkRomFsTables(dirBuf.array(), fileBuf.array(), 0x10000L)
        assertEquals(1, files.size)
        assertEquals("a/0/9/3", files[0].path)
        assertEquals(0x11200L, files[0].absOffset)
        assertEquals(0x5000L, files[0].size)
    }

    @Test
    fun decodeBclim_decodesRgba8Rgba4Rgb5a1Gen6PaletteAndEtc1a4() {
        // 1. RGBA8 (8x8): pixel (3,2) = opaque red (0xFFFF0000)
        val rgba8 = leBuf(8 * 8 * 4)
        val idx32 = mortonIndex(3, 2)
        rgba8.putInt(idx32 * 4, 0xFF0000FF.toInt()) // R=FF, G=00, B=00, A=FF
        val imgRgba8 = Pk3dsIconExtractor.decodeBclim(rgba8.array() + buildClimFooter(8, 8, 9, 0, 256))
        assertNotNull(imgRgba8)
        assertEquals(0xFFFF0000.toInt(), imgRgba8!!.argb[2 * 8 + 3])

        // 2. RGBA4 (8x8): pixel (1,1) = opaque green (R=0,G=F,B=0,A=F -> 0x0F0F)
        val rgba4 = leBuf(8 * 8 * 2)
        rgba4.putShort(mortonIndex(1, 1) * 2, 0x0F0F.toShort())
        val imgRgba4 = Pk3dsIconExtractor.decodeBclim(rgba4.array() + buildClimFooter(8, 8, 8, 0, 128))
        assertNotNull(imgRgba4)
        assertEquals(0xFF00FF00.toInt(), imgRgba4!!.argb[1 * 8 + 1])

        // 3. RGB5A1 (8x8): pixel (0,0) = opaque blue (R=0,G=0,B=31,A=1 -> 0x003F)
        val rgb5a1 = leBuf(8 * 8 * 2)
        rgb5a1.putShort(0, 0x003F.toShort())
        val imgRgb5a1 = Pk3dsIconExtractor.decodeBclim(rgb5a1.array() + buildClimFooter(8, 8, 7, 0, 128))
        assertNotNull(imgRgb5a1)
        assertEquals(0xFF0000FF.toInt(), imgRgb5a1!!.argb[0])

        // 4. Gen6 Palette 4bpp (8x8, 2 colors: transparent, red) — high nibble first
        val pal4 = leBuf(4 + 4 + 32)
        pal4.putShort(2) // color format tag
        pal4.putShort(2) // 2 colors (<=16 -> 4bpp)
        pal4.putShort(0) // index 0 = transparent
        pal4.putShort(0xF801.toShort()) // index 1 = opaque red (RGBA5551)
        val pix4 = ByteArray(32)
        // Morton index 0 = pixel (0,0) -> high nibble = 1, Morton index 1 = pixel (1,0) -> low nibble = 0
        pix4[0] = 0x10
        pal4.put(pix4)
        val imgPal4 = Pk3dsIconExtractor.decodeBclim(pal4.array() + buildClimFooter(8, 8, 7, 0, pal4.capacity()))
        assertNotNull(imgPal4)
        assertEquals(0xFFFF0000.toInt(), imgPal4!!.argb[0])
        assertEquals(0, imgPal4.argb[1])

        // 4b. Gen6 Palette 4bpp boundary: colorCount == 16 MUST still decode as 4bpp (Venusaur fix)
        val pal16 = leBuf(4 + 32 + 32)
        pal16.putShort(2)
        pal16.putShort(16) // ==16 -> 4bpp
        pal16.putShort(0) // index 0 transparent
        for (i in 1 until 15) pal16.putShort(0)
        pal16.putShort(0x003F.toShort()) // index 15 = opaque blue (RGBA5551)
        val pix16 = ByteArray(32)
        pix16[0] = 0xF0.toByte() // high nibble 15 at pixel (0,0), low nibble 0 at pixel (1,0)
        pal16.put(pix16)
        val imgPal16 = Pk3dsIconExtractor.decodeBclim(pal16.array() + buildClimFooter(8, 8, 7, 0, pal16.capacity()))
        assertNotNull(imgPal16)
        assertEquals(0xFF0000FF.toInt(), imgPal16!!.argb[0])
        assertEquals(0, imgPal16.argb[1])

        // 5. Gen6 Palette 8bpp (8x8, 17 colors > 16 -> 8bpp)
        val pal8 = leBuf(4 + 34 + 64)
        pal8.putShort(2)
        pal8.putShort(17) // >16 -> 8bpp
        pal8.putShort(0) // index 0 transparent
        pal8.putShort(0x07C1.toShort()) // index 1 opaque green (RGBA5551)
        for (i in 2 until 17) pal8.putShort(0)
        val pix8 = ByteArray(64)
        pix8[mortonIndex(2, 3)] = 1
        pal8.put(pix8)
        val imgPal8 = Pk3dsIconExtractor.decodeBclim(pal8.array() + buildClimFooter(8, 8, 7, 0, pal8.capacity()))
        assertNotNull(imgPal8)
        assertEquals(0xFF00FF00.toInt(), imgPal8!!.argb[3 * 8 + 2])

        // 6. ETC1A4 (8x8 = 4 sub-blocks of 4x4, each 16 bytes)
        val etcBuf = leBuf(64)
        // First 4x4 block (0,0..3,3): full alpha (all 0xF), flat white individual mode
        etcBuf.putLong(-1L) // alpha = 0xFFFFFFFFFFFFFFFF
        // individual mode (diff=0, flip=0), table=0, r1=F,r2=F,g1=F,g2=F,b1=F,b2=F -> upper 32 bits = 0xFFFFFF00
        val colorWord = 0xFFFFFF00L shl 32
        etcBuf.putLong(colorWord)
        val imgEtc = Pk3dsIconExtractor.decodeBclim(etcBuf.array() + buildClimFooter(8, 8, 0x0B, 0, 64))
        assertNotNull(imgEtc)
        assertArrayEquals(intArrayOf(0xFFFFFFFF.toInt()), intArrayOf(imgEtc!!.argb[0]))
    }

    @Test
    fun decodeBclim_decodesGen7BflimRgb5a1Rotate90() {
        val width = 64
        val height = 32
        val dataSize = width * height * 2 // 4096 bytes RGB5A1
        val pixels = leBuf(dataSize)
        // Set first u16 = 0x0002 to prove BFLIM is NEVER misread as Gen6 palette format
        pixels.putShort(0, 0x0002.toShort())

        // Put opaque red (0xF801) at Morton (x=5, y=10) in stride=32 layout (baseH=32 -> 4 panels per width)
        val x = 5
        val y = 10
        val tileX = x / 8
        val tileY = y / 8
        val tile = tileY * 4 + tileX
        val i = (tile shl 6) or mortonIndex(x and 7, y and 7)
        pixels.putShort(i * 2, 0xF801.toShort())

        val footer = leBuf(40)
        footer.putInt(0x4D494C46) // "FLIM"
        footer.putShort(0xFEFF.toShort())
        footer.putInt(0x14)
        footer.put(0)
        footer.put(0)
        footer.putInt(dataSize + 40)
        footer.putInt(1)
        footer.putInt(0x67616D69) // "imag"
        footer.putInt(0x10)
        footer.putShort(width.toShort())
        footer.putShort(height.toShort())
        footer.putShort(0x0080.toShort()) // alignment at +0x20
        footer.put(0x07)                  // RGB5A1 format at +0x22
        footer.put(0x04)                  // Rotate90 swizzle at +0x23
        footer.putInt(dataSize)

        val img = Pk3dsIconExtractor.decodeBclim(pixels.array() + footer.array())
        assertNotNull(img)
        assertEquals(64, img!!.width)
        assertEquals(32, img.height)
        // After Rotate90: nx = y = 10, ny = 31 - x = 26
        assertEquals(0xFFFF0000.toInt(), img.argb[26 * 64 + 10])
    }

    @Test
    fun decompressBlz_restoresCompressedCodeBinary() {
        // Original uncompressed output (10 bytes): "ABCDEFGDEF"
        // Working backwards from end:
        //   out[0..4] = "ABCDE", out[5..9] = "FGDEF"
        // Let's encode the last 5 bytes as literals and a backreference!
        //   Actually simpler: output = "XYZABXYZAB" (10 bytes)
        //   Backwards stream (from outPos=10 down to 0):
        //     flags = 0b0010_0000? Let's encode step by step:
        //     bit 0 (0x80): literal 'B' -> out[9]='B'
        //     bit 1 (0x40): literal 'A' -> out[8]='A'
        //     bit 2 (0x20): literal 'Z' -> out[7]='Z'
        //     bit 3 (0x10): literal 'Y' -> out[6]='Y'
        //     bit 4 (0x08): literal 'X' -> out[5]='X'
        //     bit 5 (0x04): match len=5 (5-3=2), disp=5 (5-3=2) -> copies out[9,8,7,6,5] to out[4,3,2,1,0] -> "XYZAB"
        //   Total compressed payload bytes before flags:
        //     match(2 bytes): v = (2 << 12) | 2 = 0x2002 -> LE bytes 0x02, 0x20 (placed first since read backwards!)
        //     literals placed in reverse reading order: 'X', 'Y', 'Z', 'A', 'B'
        //     flags byte last: 0x04
        //   So compressed region = [0x02, 0x20, 'X', 'Y', 'Z', 'A', 'B', 0x04] (8 bytes)
        //   Trailer (8 bytes): bufTop = 16 (8 payload + 8 header), hdrLen = 8, extraSize = 10 - 16?
        //   Since decompressed is smaller? No, real BLZ expands: let's add 12-byte match so out.size > data.size!
        //   Output = "ABCDEF" + "ABCDEF" + "ABCDEF" + "ABCDEF" (24 bytes)
        //   Backward stream:
        //     bits 0..5: 6 literals 'F','E','D','C','B','A' -> out[18..23] = "ABCDEF"
        //     bit 6: match len=18 (18-3=15 -> 0xF), disp=6 (6-3=3 -> 0x003) -> v = 0xF003 -> LE 0x03, 0xF0
        //     Wait: copying backward from outPos=18 down to 0 with disp=6:
        //       out[17]=out[23]='F', out[16]=out[22]='E', ..., out[0]=out[6]='A' -> "ABCDEF"*4!
        //     flags = 0b0000_0010 = 0x02
        //   Compressed bytes (9 bytes): [0x03, 0xF0, 'A', 'B', 'C', 'D', 'E', 'F', 0x02]
        //   Trailer (8 bytes): bufTop = 9 + 8 = 17, hdrLen = 8, extraSize = 24 - 17 = 7
        val bb = leBuf(17)
        bb.put(0x03)
        bb.put(0xF0.toByte())
        bb.put("ABCDEF".toByteArray(Charsets.US_ASCII))
        bb.put(0x02)
        bb.putInt((8 shl 24) or 17)
        bb.putInt(7)

        val decompressed = Pk3dsIconExtractor.decompressBlz(bb.array())
        assertNotNull(decompressed)
        assertEquals("ABCDEF".repeat(4), String(decompressed!!, Charsets.US_ASCII))
    }

    @Test
    fun findSpeciesIconIndexTable_matchesGen6AndGen7StructTables() {
        fun putRow(buf: ByteBuffer, base: Int, sp: Int, male: Int, fem: Int, formPtr: Int, femFormPtr: Int, maleFormCnt: Int, femFormCnt: Int = 0) {
            val r = base + sp * 16
            buf.putShort(r, male.toShort())
            buf.putShort(r + 2, fem.toShort())
            buf.putInt(r + 4, formPtr)
            buf.putInt(r + 8, femFormPtr)
            buf.putShort(r + 12, maleFormCnt.toShort())
            buf.putShort(r + 14, femFormCnt.toShort())
        }

        // Gen 7 (maxDex=807, garcEntryCount=1154) with non-zero femaleFormCount at +0x0E and non-monotonic #650/#653
        val g7Prefix = 0x40
        val g7Buf = leBuf(g7Prefix + 808 * 16 + 0x20)
        for (i in 0 until g7Prefix) g7Buf.put(i, 0x55)
        for (sp in 1..807) putRow(g7Buf, g7Prefix, sp, sp + 100, sp + 100, 0, 0, 0)
        putRow(g7Buf, g7Prefix, 0, 0, 0, 0, 0, 0)
        putRow(g7Buf, g7Prefix, 1, 1, 1, 0, 0, 0)
        putRow(g7Buf, g7Prefix, 2, 2, 2, 0, 0, 0)
        putRow(g7Buf, g7Prefix, 3, 3, 3, 0x5BD7F0, 0, 2)
        putRow(g7Buf, g7Prefix, 4, 5, 5, 0, 0, 0)
        putRow(g7Buf, g7Prefix, 5, 6, 6, 0, 0, 0)
        putRow(g7Buf, g7Prefix, 6, 7, 7, 0x5BD7F4, 0, 3)
        putRow(g7Buf, g7Prefix, 7, 10, 10, 0, 0, 0)
        putRow(g7Buf, g7Prefix, 8, 11, 11, 0, 0, 0)
        putRow(g7Buf, g7Prefix, 9, 12, 12, 0x5BD7FA, 0, 2)
        putRow(g7Buf, g7Prefix, 25, 34, 34, 0x5BD810, 0x5BDB50, 8, 8)
        putRow(g7Buf, g7Prefix, 650, 929, 929, 0, 0, 0)
        putRow(g7Buf, g7Prefix, 653, 926, 926, 0, 0, 0)
        putRow(g7Buf, g7Prefix, 807, 1152, 1152, 0, 0, 0)

        val g7Map = Pk3dsIconExtractor.findSpeciesIconIndexTable(g7Buf.array(), 807, 1154)
        assertNotNull(g7Map)
        assertEquals(929, g7Map!![650])
        assertEquals(926, g7Map[653])
        assertEquals(1152, g7Map[807])

        // Gen 6 (maxDex=721, garcEntryCount=974) with sp=3->4, sp=6->9, sp=9->13
        val g6Prefix = 0x20
        val g6Buf = leBuf(g6Prefix + 722 * 16 + 0x20)
        for (i in 0 until g6Prefix) g6Buf.put(i, 0xAA.toByte())
        for (sp in 1..721) putRow(g6Buf, g6Prefix, sp, sp + 150, sp + 150, 0, 0, 0)
        putRow(g6Buf, g6Prefix, 0, 0, 0, 0, 0, 0)
        putRow(g6Buf, g6Prefix, 1, 1, 1, 0, 0, 0)
        putRow(g6Buf, g6Prefix, 2, 2, 2, 0, 0, 0)
        putRow(g6Buf, g6Prefix, 3, 4, 4, 0x5807BC, 0, 2)
        putRow(g6Buf, g6Prefix, 4, 5, 5, 0, 0, 0)
        putRow(g6Buf, g6Prefix, 5, 6, 6, 0, 0, 0)
        putRow(g6Buf, g6Prefix, 6, 9, 9, 0x5807C0, 0, 3)
        putRow(g6Buf, g6Prefix, 7, 10, 10, 0, 0, 0)
        putRow(g6Buf, g6Prefix, 8, 11, 11, 0, 0, 0)
        putRow(g6Buf, g6Prefix, 9, 13, 13, 0x5807C6, 0, 2)
        putRow(g6Buf, g6Prefix, 650, 908, 908, 0, 0, 0)
        putRow(g6Buf, g6Prefix, 721, 970, 970, 0, 0, 0)

        val g6Map = Pk3dsIconExtractor.findSpeciesIconIndexTable(g6Buf.array(), 721, 974)
        assertNotNull(g6Map)
        assertEquals(908, g6Map!![650])
        assertEquals(970, g6Map[721])
    }

    @Test
    fun decodeGen67TextFile_decryptsItemAndMoveLines() {
        val sampleLines = listOf("---", "Master Ball", "Destructor")
        val secOff = 0x10
        val tableLen = 4 + sampleLines.size * 8
        val encodedLines = ArrayList<ByteArray>()
        var baseKey = 0x7C89
        for (line in sampleLines) {
            var k = baseKey
            baseKey = (baseKey + 0x2983) and 0xFFFF
            val lb = leBuf((line.length + 1) * 2)
            for (ch in line) {
                lb.putShort((ch.code xor k).toShort())
                k = ((k shl 3) or (k ushr 13)) and 0xFFFF
            }
            lb.putShort((0x0000 xor k).toShort())
            encodedLines.add(lb.array())
        }
        val totalData = encodedLines.sumOf { it.size }
        val buf = leBuf(secOff + tableLen + totalData)
        buf.putShort(1) // nSec
        buf.putShort(sampleLines.size.toShort())
        buf.putInt(tableLen + totalData)
        buf.putInt(0)
        buf.putInt(secOff) // secOff @ +0x0C
        buf.putInt(tableLen + totalData) // section length
        var rel = tableLen
        for (i in sampleLines.indices) {
            buf.putInt(rel)
            buf.putShort((sampleLines[i].length + 1).toShort())
            buf.putShort(0)
            rel += encodedLines[i].size
        }
        for (eb in encodedLines) buf.put(eb)

        val decoded = Pk3dsIconExtractor.decodeGen67TextFile(buf.array())
        assertEquals(sampleLines, decoded)
    }

    @Test
    fun extractBclimFromEntryBytes_unwrapsMiniAndEmbeddedClim() {
        // Build an 8x8 RGBA8 BCLIM with pixel (0,0) = opaque red
        val rgba8 = leBuf(8 * 8 * 4)
        rgba8.putInt(0, 0xFF0000FF.toInt())
        val bclim = rgba8.array() + buildClimFooter(8, 8, 9, 0, 256)

        // 1. Mini container ("PC" + count=1 + offsets [12, 12 + bclim.size])
        val mini = leBuf(12 + bclim.size)
        mini.put('P'.code.toByte())
        mini.put('C'.code.toByte())
        mini.putShort(1)
        mini.putInt(12)
        mini.putInt(12 + bclim.size)
        mini.put(bclim)

        val fromMini = Pk3dsIconExtractor.extractBclimFromEntryBytes(mini.array())
        assertNotNull(fromMini)
        assertEquals(8, fromMini!!.width)
        assertEquals(0xFFFF0000.toInt(), fromMini.argb[0])

        // 2. Embedded CLIM inside a darc-prefixed wrapper with trailing padding
        val wrapped = "darc".toByteArray(Charsets.US_ASCII) + ByteArray(28) + bclim + ByteArray(16)
        val fromDarc = Pk3dsIconExtractor.extractBclimFromEntryBytes(wrapped)
        assertNotNull(fromDarc)
        assertEquals(8, fromDarc!!.height)
        assertEquals(0xFFFF0000.toInt(), fromDarc.argb[0])
    }

    @Test
    fun z3dsChannelSource_readsCrossFrameUncompressedSlicesAndNcchHeader() {
        // Build a synthetic 0x600-byte uncompressed NCSD + Partition 0 NCCH (Ultra Moon, NoCrypto)
        val rawSize = 0x600
        val raw = ByteArray(rawSize)
        val ncsdBuf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        ncsdBuf.putInt(0x100, 0x4453434E) // "NCSD"
        ncsdBuf.putInt(0x120, 0x02)       // Partition 0 starts at offset 0x400
        ncsdBuf.putInt(0x400 + 0x100, 0x4843434E) // "NCCH"
        ncsdBuf.putLong(0x400 + 0x118, 0x00040000001B5100L) // Ultra Moon
        raw[0x400 + 0x18E] = 0x00         // media unit 0x200
        raw[0x400 + 0x18F] = 0x04         // NoCrypto flag
        ncsdBuf.putInt(0x400 + 0x1B0, 0x03) // romfsOffset = 0x400 + 0x600
        ncsdBuf.putInt(0x400 + 0x1B4, 0x10) // romfsSize = 0x2000

        // Split into 3 frames of 0x200 bytes each, "compressed" by simple XOR 0x5A with ZSTD frame magic prefix
        val frameSize = 0x200
        val compFrames = (0 until 3).map { i ->
            val plain = raw.copyOfRange(i * frameSize, (i + 1) * frameSize)
            val comp = ByteArray(4 + plain.size)
            val cb = ByteBuffer.wrap(comp).order(ByteOrder.LITTLE_ENDIAN)
            cb.putInt(0, 0xFD2FB528.toInt())
            for (j in plain.indices) comp[4 + j] = (plain[j].toInt() xor 0x5A).toByte()
            comp
        }

        val headerSize = 0x20
        val metadataSize = 0x80
        val totalComp = compFrames.sumOf { it.size }
        val tableSize = 3 * 8
        val footerSize = 9
        val out = leBuf(headerSize + metadataSize + totalComp + tableSize + footerSize)

        // Z3DS header (32 bytes)
        out.putInt(0x5344335A) // "Z3DS"
        out.putInt(0x4453434E) // "NCSD"
        out.put(1)             // version
        out.put(0)             // reserved
        out.putShort(headerSize.toShort())
        out.putInt(metadataSize)
        out.putLong(totalComp.toLong())
        out.putLong(rawSize.toLong())
        // metadata
        out.put(ByteArray(metadataSize))
        // compressed frames
        for (cf in compFrames) out.put(cf)
        // seek table (descriptor = 0x00 -> 8 bytes/entry: compSize, decompSize)
        for (cf in compFrames) {
            out.putInt(cf.size)
            out.putInt(frameSize)
        }
        // footer
        out.putInt(3) // numFrames
        out.put(0)    // descriptor (no checksums)
        out.putInt(0x8F92EAB1.toInt())

        val tmp = java.io.File.createTempFile("z3ds_test", ".cci")
        try {
            tmp.writeBytes(out.array())
            java.io.FileInputStream(tmp).use { fis ->
                val mockDecomp: (ByteArray, ByteArray) -> Int = { src, dst ->
                    for (j in dst.indices) dst[j] = (src[4 + j].toInt() xor 0x5A).toByte()
                    dst.size
                }
                val src = Pk3dsIconExtractor.openZ3dsSource(fis.channel, mockDecomp)
                assertNotNull(src)
                assertEquals(rawSize.toLong(), src!!.size)

                // Verify cross-frame read spanning frame 0 and frame 1
                val cross = src.readSlice(0x1F0L, 0x20)
                assertNotNull(cross)
                assertArrayEquals(raw.copyOfRange(0x1F0, 0x210), cross)

                // Verify NCCH header read across Partition 0 (frame 2)
                val ncch = Pk3dsIconExtractor.parseNcchInfo(src)
                assertNotNull(ncch)
                assertEquals(0x400L, ncch!!.ncchOffset)
                assertEquals(0x00040000001B5100L, ncch.programId)
                assertEquals(true, ncch.isNoCrypto)
                assertEquals(0xA00L, ncch.romfsOffset)
                assertEquals(0x2000L, ncch.romfsSize)
            }
        } finally {
            tmp.delete()
        }
    }
}
