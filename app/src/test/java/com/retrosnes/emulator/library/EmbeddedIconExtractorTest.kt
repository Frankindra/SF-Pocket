package com.retrosnes.emulator.library

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

class EmbeddedIconExtractorTest {

    private fun fakePngBytes(size: Int = 96): ByteArray {
        val out = ByteArray(size)
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        System.arraycopy(sig, 0, out, 0, sig.size)
        for (i in sig.size until size) out[i] = (i * 17 and 0xFF).toByte()
        return out
    }

    private fun writeLe32(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun writeLe64(buf: ByteArray, off: Int, v: Long) {
        writeLe32(buf, off, (v and 0xFFFFFFFFL).toInt())
        writeLe32(buf, off + 4, ((v ushr 32) and 0xFFFFFFFFL).toInt())
    }

    private fun buildSyntheticPspIso(iconBytes: ByteArray): ByteArray {
        val sectorSize = 2048
        val totalSectors = 24
        val iso = ByteArray(totalSectors * sectorSize)

        // Sector 16: Primary Volume Descriptor
        val pvd = 16 * sectorSize
        iso[pvd] = 1
        "CD001".toByteArray(Charsets.US_ASCII).copyInto(iso, pvd + 1)
        // Root dir record at pvd + 156 -> points to sector 18
        iso[pvd + 156] = 34
        writeLe32(iso, pvd + 156 + 2, 18)
        writeLe32(iso, pvd + 156 + 10, sectorSize)
        iso[pvd + 156 + 25] = 0x02

        // Sector 18: Root directory containing PSP_GAME directory (sector 19)
        fun writeDirRecord(base: Int, lba: Int, size: Int, isDir: Boolean, name: String): Int {
            val nb = name.toByteArray(Charsets.US_ASCII)
            val recLen = 33 + nb.size + (if ((33 + nb.size) % 2 == 1) 1 else 0)
            iso[base] = recLen.toByte()
            writeLe32(iso, base + 2, lba)
            writeLe32(iso, base + 10, size)
            iso[base + 25] = if (isDir) 0x02 else 0x00
            iso[base + 32] = nb.size.toByte()
            nb.copyInto(iso, base + 33)
            return recLen
        }

        val rootBase = 18 * sectorSize
        var pos = 0
        pos += writeDirRecord(rootBase + pos, 18, sectorSize, true, "\u0000")
        pos += writeDirRecord(rootBase + pos, 18, sectorSize, true, "\u0001")
        writeDirRecord(rootBase + pos, 19, sectorSize, true, "PSP_GAME")

        // Sector 19: PSP_GAME directory containing ICON0.PNG;1 (sector 20)
        val pspGameBase = 19 * sectorSize
        pos = 0
        pos += writeDirRecord(pspGameBase + pos, 19, sectorSize, true, "\u0000")
        pos += writeDirRecord(pspGameBase + pos, 18, sectorSize, true, "\u0001")
        writeDirRecord(pspGameBase + pos, 20, iconBytes.size, false, "ICON0.PNG;1")

        // Sector 20: ICON0.PNG payload
        iconBytes.copyInto(iso, 20 * sectorSize)
        return iso
    }

    private fun buildSyntheticCso(iso: ByteArray): ByteArray {
        val blockSize = 2048
        val numBlocks = iso.size / blockSize
        val headerSize = 24
        val indexBytes = (numBlocks + 1) * 4
        val bodyStart = headerSize + indexBytes

        val body = ByteArrayOutputStream()
        val offsets = IntArray(numBlocks + 1)
        for (i in 0 until numBlocks) {
            offsets[i] = bodyStart + body.size()
            val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
            deflater.setInput(iso, i * blockSize, blockSize)
            deflater.finish()
            val tmp = ByteArray(4096)
            while (!deflater.finished()) {
                val n = deflater.deflate(tmp)
                if (n > 0) body.write(tmp, 0, n)
            }
            deflater.end()
        }
        offsets[numBlocks] = bodyStart + body.size()

        val out = ByteArray(bodyStart + body.size())
        "CISO".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        writeLe32(out, 4, headerSize)
        writeLe64(out, 8, iso.size.toLong())
        writeLe32(out, 16, blockSize)
        out[20] = 1
        out[21] = 0 // align = 0

        for (i in 0..numBlocks) {
            writeLe32(out, headerSize + i * 4, offsets[i])
        }
        body.toByteArray().copyInto(out, bodyStart)
        return out
    }

    @Test
    fun extractsIconFromPbp() {
        val expected = fakePngBytes(128)
        val header = ByteArray(40)
        header[0] = 0x00
        header[1] = 'P'.code.toByte()
        header[2] = 'B'.code.toByte()
        header[3] = 'P'.code.toByte()
        writeLe32(header, 0x0C, 40)
        writeLe32(header, 0x10, 40 + expected.size)
        val file = header + expected

        val extracted = CartridgeManager.extractPbpIconBytes { off, len ->
            if (off < 0 || off + len > file.size) null
            else file.copyOfRange(off.toInt(), (off + len).toInt())
        }
        assertNotNull(extracted)
        assertArrayEquals(expected, extracted)
    }

    @Test
    fun extractsIconFromPspIso() {
        val expected = fakePngBytes(2100) // Spans 2 ISO sectors
        val iso = buildSyntheticPspIso(expected)

        val extracted = CartridgeManager.extractIso9660PspIconBytes { lba ->
            val off = (lba * 2048L).toInt()
            if (off < 0 || off + 2048 > iso.size) null
            else iso.copyOfRange(off, off + 2048)
        }
        assertNotNull(extracted)
        assertArrayEquals(expected, extracted)
    }

    @Test
    fun extractsIconFromDeflatedPspCso() {
        val expected = fakePngBytes(300)
        val iso = buildSyntheticPspIso(expected)
        val cso = buildSyntheticCso(iso)

        val extracted = CartridgeManager.extractCsoPspIconBytes { off, len ->
            if (off < 0 || off >= cso.size) null
            else {
                val end = minOf(cso.size.toLong(), off + len).toInt()
                cso.copyOfRange(off.toInt(), end)
            }
        }
        assertNotNull(extracted)
        assertArrayEquals(expected, extracted)
    }

    @Test
    fun decodesSmdhMortonTiledRgb565Icon() {
        val smdhSize = 0x36C0
        val smdh = ByteArray(smdhSize)
        "SMDH".toByteArray(Charsets.US_ASCII).copyInto(smdh, 0)
        smdh[4] = 0
        smdh[5] = 0

        // Fill tile (0,0) with pure red (0xF800) and all others with pure blue (0x001F)
        val iconOffset = 0x24C0
        for (ty in 0 until 6) {
            for (tx in 0 until 6) {
                val color = if (tx == 0 && ty == 0) 0xF800 else 0x001F
                val tileBase = iconOffset + (ty * 6 + tx) * 128
                for (t in 0 until 64) {
                    smdh[tileBase + t * 2] = (color and 0xFF).toByte()
                    smdh[tileBase + t * 2 + 1] = ((color ushr 8) and 0xFF).toByte()
                }
            }
        }

        val argb = CartridgeManager.findAndDecodeSmdhIconFromBytes(ByteArray(32) + smdh)
        assertNotNull(argb)
        assertEquals(48 * 48, argb!!.size)
        // Top-left pixel (0,0) is pure red
        assertEquals(0xFFFF0000.toInt(), argb[0])
        // Pixel (8,0) is in tile (1,0) -> pure blue
        assertEquals(0xFF0000FF.toInt(), argb[8])
        // Also verify packed IntArray conversion matches
        val packed = IntArray((48 * 48) / 2)
        val bb = ByteBuffer.wrap(ByteArray(4)).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(0, 0xF800.toShort())
        bb.putShort(2, 0x001F.toShort())
        packed[0] = bb.getInt(0)
        val decoded = CartridgeManager.decodeCitraIconIntArrayToArgb(packed)
        assertNotNull(decoded)
        assertEquals(0xFFFF0000.toInt(), decoded!![0])
        assertEquals(0xFF0000FF.toInt(), decoded[1])
    }
}
