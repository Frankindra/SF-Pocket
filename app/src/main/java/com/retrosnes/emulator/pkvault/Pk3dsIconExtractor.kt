package com.retrosnes.emulator.pkvault

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Pure-Kotlin, zero-copyright, random-access extractor for Nintendo 3DS Pokémon menu/box icons.
 *
 * Reads ONLY from the user's own decrypted 3DS Pokémon ROMs (.cci/.3ds/.cxi/.app or installed CIA .app):
 *   NCCH/NCSD -> IVFC/RomFS -> GARC v4/v6 -> LZ11 -> BCLIM (Morton 8x8 tiled)
 *
 * All binary parsing & BCLIM decoding operates on pure ByteArray / IntArray so it is 100% JVM unit-testable.
 */
object Pk3dsIconExtractor {

    private const val TAG = "Pk3dsIconExtractor"
    private const val CLIM_HEADER_SIZE = 40
    private const val MAGIC_NCSD = 0x4453434E // "NCSD"
    private const val MAGIC_NCCH = 0x4843434E // "NCCH"
    private const val MAGIC_Z3DS = 0x5344335A // "Z3DS"
    private const val ZSTD_FRAME_MAGIC = 0xFD2FB528.toInt()
    private const val ZSTD_SEEKABLE_MAGIC = 0x8F92EAB1.toInt()
    private const val MAGIC_IVFC = 0x43465649 // "IVFC"
    private const val MAGIC_GARC = 0x47415243 // "CRAG" on disk (LE uint32)
    private const val MAGIC_FATO = 0x4641544F // "OTAF" on disk (LE uint32)
    private const val MAGIC_FATB = 0x46415442 // "BTAF" on disk (LE uint32)
    private const val MAGIC_FIMB = 0x46494D42 // "BMIF" on disk (LE uint32)
    private const val MAGIC_CLIM = 0x4D494C43 // "CLIM"
    private const val MAGIC_FLIM = 0x4D494C46 // "FLIM"
    private const val MAGIC_IMAG = 0x67616D69 // "imag"

    private const val MAX_ROMFS_META_BYTES = 32 * 1024 * 1024
    private const val MAX_GARC_ENTRY_BYTES = 16 * 1024 * 1024

    // Official 3DS Pokémon Title IDs -> max National Dex species
    private val POKEMON_3DS_TITLES: Map<Long, Pair<String, Int>> = mapOf(
        0x0004000000055D00L to ("Pokémon X" to 721),
        0x0004000000055E00L to ("Pokémon Y" to 721),
        0x000400000011C400L to ("Pokémon Omega Ruby" to 721),
        0x000400000011C500L to ("Pokémon Alpha Sapphire" to 721),
        0x0004000000164800L to ("Pokémon Sun" to 802),
        0x0004000000175E00L to ("Pokémon Moon" to 802),
        0x00040000001B5000L to ("Pokémon Ultra Sun" to 807),
        0x00040000001B5100L to ("Pokémon Ultra Moon" to 807)
    )

    private val PRIORITY_ICON_PATHS = listOf(
        "a/0/6/2", // Gen 7 (SM / USUM) BFLIM icons
        "a/0/9/1", // Gen 6 (ORAS) BCLIM icons
        "a/0/9/3", // Gen 6 (XY) BCLIM icons
        "a/0/9/2",
        "a/0/9/0",
        "a/0/8/3",
        "a/0/8/2",
        "a/0/9/4"
    )

    // Standard ETC1 modifier table (Ericsson/Khronos)
    private val ETC1_MODIFIER_TABLES = arrayOf(
        intArrayOf(2, 8, -2, -8),
        intArrayOf(5, 17, -5, -17),
        intArrayOf(9, 29, -9, -29),
        intArrayOf(13, 42, -13, -42),
        intArrayOf(18, 60, -18, -60),
        intArrayOf(24, 80, -24, -80),
        intArrayOf(33, 106, -33, -106),
        intArrayOf(47, 183, -47, -183)
    )

    data class DecodedImage(
        val width: Int,
        val height: Int,
        val argb: IntArray
    )

    data class RomFsFileRef(
        val path: String,
        val absOffset: Long,
        val size: Long
    )

    data class GarcSubEntry(
        val start: Int,
        val end: Int,
        val length: Int
    )

    data class GarcHeader(
        val version: Int,
        val dataOffset: Int,
        val fileSize: Int,
        val entries: List<List<GarcSubEntry>>
    )

    data class NcchInfo(
        val ncchOffset: Long,
        val programId: Long,
        val isNoCrypto: Boolean,
        val romfsOffset: Long,
        val romfsSize: Long,
        val exefsOffset: Long = 0L,
        val exefsSize: Long = 0L,
        val isCodeCompressed: Boolean = false
    )

    data class ExtractionResult(
        val savedCount: Int,
        val totalPresent: Int,
        val maxDex: Int,
        val matchedPath: String,
        val gameName: String
    )

    data class GameTextCatalog(
        val moveNames: Map<Int, String>,
        val itemNames: Map<Int, String>,
        val maxMoveId: Int,
        val maxItemId: Int
    )

    private inline fun <T> withRomFileChannel(
        context: Context,
        uri: Uri,
        cachedAppPath: String?,
        block: (FileChannel, String) -> T?
    ): T? {
        if (!cachedAppPath.isNullOrBlank()) {
            val f = File(cachedAppPath)
            if (f.isFile) {
                return FileInputStream(f).use { fis -> block(fis.channel, f.name) }
            }
        }
        return if (uri.scheme == "file" || uri.scheme.isNullOrEmpty()) {
            val p = uri.path ?: return null
            val f = File(p)
            if (!f.isFile) return null
            FileInputStream(f).use { fis -> block(fis.channel, f.name) }
        } else {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
            pfd.use { fd ->
                FileInputStream(fd.fileDescriptor).use { fis ->
                    block(fis.channel, uri.lastPathSegment ?: "3ds")
                }
            }
        }
    }

    /**
     * Reads the NCCH ProgramID (Title ID) from any plain or Z3DS 3DS ROM without loading it.
     */
    fun readProgramIdFromUriOrFile(
        context: Context,
        uri: Uri,
        cachedAppPath: String?
    ): Long {
        return runCatching {
            withRomFileChannel(context, uri, cachedAppPath) { ch, label ->
                val src = openSource(ch, label)
                parseNcchInfo(src)?.programId
            } ?: 0L
        }.getOrDefault(0L)
    }

    /**
     * Extracts 3DS Pokémon icons from either a cached installed CIA .app file or a SAF Uri/file path.
     */
    fun extractFromUriOrFile(
        context: Context,
        uri: Uri,
        cachedAppPath: String?,
        spritesDir: File
    ): ExtractionResult? {
        return withRomFileChannel(context, uri, cachedAppPath) { ch, label ->
            extractFromChannel(ch, spritesDir, label)
        }
    }

    /**
     * Extracts official move & item names directly from the user's decrypted 3DS Pokémon ROM.
     * Supports Gen 6 (XY, ORAS) and Gen 7 (SM, USUM) in Spanish or English.
     */
    fun extractGameTextFromUriOrFile(
        context: Context,
        uri: Uri,
        cachedAppPath: String?,
        preferSpanish: Boolean
    ): GameTextCatalog? {
        return runCatching {
            withRomFileChannel(context, uri, cachedAppPath) { ch, label ->
                val src = openSource(ch, label)
                val ncch = parseNcchInfo(src) ?: return@withRomFileChannel null
                if (!ncch.isNoCrypto || !POKEMON_3DS_TITLES.containsKey(ncch.programId)) {
                    return@withRomFileChannel null
                }
                if (ncch.romfsOffset <= 0L || ncch.romfsSize <= 0x100L) return@withRomFileChannel null
                val files = parseRomFsFiles(src, ncch.romfsOffset) ?: return@withRomFileChannel null
                val byPath = files.associateBy { it.path.lowercase() }

                val lowTid = ncch.programId and 0xFFFFFFFFL
                val candidateGarcs = when (lowTid) {
                    0x00164800L, 0x00175E00L, 0x001B5000L, 0x001B5100L ->
                        if (preferSpanish) listOf("a/0/3/6", "a/0/3/2") else listOf("a/0/3/2", "a/0/3/6")
                    0x0011C400L, 0x0011C500L ->
                        if (preferSpanish) listOf("a/0/7/7", "a/0/7/3") else listOf("a/0/7/3", "a/0/7/7")
                    0x00055D00L, 0x00055E00L ->
                        if (preferSpanish) listOf("a/0/7/6", "a/0/7/1", "a/0/7/2") else listOf("a/0/7/1", "a/0/7/2", "a/0/7/6")
                    else -> emptyList()
                }

                for (path in candidateGarcs) {
                    val ref = byPath[path] ?: continue
                    val header = parseGarcHeader(src, ref.absOffset, ref.size) ?: continue
                    val moveNames = HashMap<Int, String>()
                    val itemNames = HashMap<Int, String>()

                    for (idx in header.entries.indices) {
                        if (moveNames.isNotEmpty() && itemNames.isNotEmpty()) break
                        val sub = header.entries[idx].firstOrNull() ?: continue
                        if (sub.length !in 4000..MAX_GARC_ENTRY_BYTES) continue
                        val absStart = ref.absOffset + header.dataOffset.toLong() + (sub.start.toLong() and 0xFFFFFFFFL)
                        val head = src.readSlice(absStart, 0x20) ?: continue
                        val nSec = readLe16(head, 0)
                        val nLines = readLe16(head, 2)
                        if (nSec != 1 || nLines !in 600..1000) continue

                        if (nLines in 700..970 && itemNames.isEmpty()) {
                            val raw = src.readSlice(absStart, sub.length) ?: continue
                            val lines = decodeGen67TextFile(raw)
                            if (lines.size > 700 && lines[1].equals("Master Ball", ignoreCase = true)) {
                                for (i in 1 until lines.size) {
                                    val v = lines[i].trim()
                                    if (v.isNotEmpty()) itemNames[i] = v
                                }
                            }
                        } else if (nLines in 620..735 && moveNames.isEmpty()) {
                            val raw = src.readSlice(absStart, sub.length) ?: continue
                            val lines = decodeGen67TextFile(raw)
                            if (lines.size > 620 &&
                                (lines[1].equals("Pound", ignoreCase = true) || lines[1].equals("Destructor", ignoreCase = true))
                            ) {
                                for (i in 1 until lines.size) {
                                    val v = lines[i].trim()
                                    if (v.isNotEmpty()) moveNames[i] = v
                                }
                            }
                        }
                    }

                    if (moveNames.isNotEmpty() || itemNames.isNotEmpty()) {
                        Log.i(TAG, "Extracted 3DS GameText ($path): moves=${moveNames.size}, items=${itemNames.size}")
                        return@withRomFileChannel GameTextCatalog(
                            moveNames = moveNames,
                            itemNames = itemNames,
                            maxMoveId = moveNames.keys.maxOrNull() ?: 0,
                            maxItemId = itemNames.keys.maxOrNull() ?: 0
                        )
                    }
                }
                null
            }
        }.getOrNull()
    }

    /**
     * Decodes a Nintendo 3DS Pokémon Gen 6/7 GameText binary (single section, rolling XOR key 0x7C89).
     */
    internal fun decodeGen67TextFile(buf: ByteArray): List<String> {
        if (buf.size < 0x18) return emptyList()
        val nSec = readLe16(buf, 0)
        val nLines = readLe16(buf, 2)
        if (nSec != 1 || nLines !in 1..5000) return emptyList()
        val secOff = readLe32(buf, 0x0C)
        if (secOff < 0x10 || secOff + 4 + nLines * 8 > buf.size) return emptyList()

        val lines = ArrayList<String>(nLines)
        var baseKey = 0x7C89
        val sb = StringBuilder()
        for (i in 0 until nLines) {
            val relOff = readLe32(buf, secOff + 4 + i * 8)
            val charLen = readLe16(buf, secOff + 4 + i * 8 + 4)
            val pos = secOff + relOff
            var k = baseKey
            baseKey = (baseKey + 0x2983) and 0xFFFF
            sb.setLength(0)
            if (pos >= secOff && charLen in 0..4096) {
                for (j in 0 until charLen) {
                    val chOff = pos + j * 2
                    if (chOff + 2 > buf.size) break
                    val c = readLe16(buf, chOff) xor k
                    k = ((k shl 3) or (k ushr 13)) and 0xFFFF
                    if (c == 0 || c == 0xFFFF) break
                    if (c in 0x20..0xFFFD) sb.append(c.toChar())
                }
            }
            lines.add(sb.toString())
        }
        return lines
    }

    internal interface RandomAccessSource {
        val size: Long
        fun readSlice(offset: Long, length: Int): ByteArray?
    }

    internal class PlainChannelSource(private val ch: FileChannel) : RandomAccessSource {
        override val size: Long get() = ch.size()
        override fun readSlice(offset: Long, length: Int): ByteArray? = readChannelSlice(ch, offset, length)
    }

    internal class Z3dsChannelSource private constructor(
        private val ch: FileChannel,
        override val size: Long,
        private val compOffsets: LongArray,
        private val decompOffsets: LongArray,
        private val decompressor: (src: ByteArray, dst: ByteArray) -> Int
    ) : RandomAccessSource {
        val numFrames: Int get() = compOffsets.size - 1

        private val frameCache = object : LinkedHashMap<Int, ByteArray>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?): Boolean = size > 8
        }

        override fun readSlice(offset: Long, length: Int): ByteArray? {
            if (offset < 0L || length <= 0 || offset + length > size) return null
            val out = ByteArray(length)
            var outPos = 0
            var cur = offset
            while (outPos < length) {
                val frameIdx = findFrameIndex(cur)
                if (frameIdx !in 0 until numFrames) return null
                val fStart = decompOffsets[frameIdx]
                val fLen = (decompOffsets[frameIdx + 1] - fStart).toInt()
                if (fLen <= 0) return null
                val frameData = getDecompressedFrame(frameIdx, fLen) ?: return null
                val inFrameOff = (cur - fStart).toInt()
                val copyLen = minOf(length - outPos, fLen - inFrameOff)
                if (copyLen <= 0) return null
                System.arraycopy(frameData, inFrameOff, out, outPos, copyLen)
                outPos += copyLen
                cur += copyLen.toLong()
            }
            return out
        }

        private fun findFrameIndex(offset: Long): Int {
            var lo = 0
            var hi = numFrames - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val s = decompOffsets[mid]
                val e = decompOffsets[mid + 1]
                when {
                    offset < s -> hi = mid - 1
                    offset >= e -> lo = mid + 1
                    else -> return mid
                }
            }
            return -1
        }

        @Synchronized
        private fun getDecompressedFrame(idx: Int, decompSize: Int): ByteArray? {
            frameCache[idx]?.let { return it }
            val compStart = compOffsets[idx]
            val compSize = (compOffsets[idx + 1] - compStart).toInt()
            if (compSize <= 0 || decompSize <= 0 || decompSize > 16 * 1024 * 1024) return null
            val comp = readChannelSlice(ch, compStart, compSize) ?: return null
            val data: ByteArray = if (compSize == decompSize &&
                (compSize < 4 || readLe32(comp, 0) != ZSTD_FRAME_MAGIC)
            ) {
                comp
            } else {
                val dst = ByteArray(decompSize)
                val written = decompressor(comp, dst)
                if (written != decompSize) return null
                dst
            }
            frameCache[idx] = data
            return data
        }

        companion object {
            fun tryOpen(
                ch: FileChannel,
                decompressor: (src: ByteArray, dst: ByteArray) -> Int
            ): Z3dsChannelSource? {
                val fileSize = ch.size()
                if (fileSize < 64L) return null
                val hdr = readChannelSlice(ch, 0L, 0x20) ?: return null
                if (readLe32(hdr, 0x00) != MAGIC_Z3DS) return null
                val underlying = readLe32(hdr, 0x04)
                if (underlying != MAGIC_NCSD && underlying != MAGIC_NCCH) return null
                val headerSize = readLe16(hdr, 0x0A)
                val metadataSize = readLe32(hdr, 0x0C).toLong() and 0xFFFFFFFFL
                val streamBase = headerSize.toLong() + metadataSize
                if (headerSize < 0x20 || streamBase >= fileSize - 9L) return null

                val tail = readChannelSlice(ch, fileSize - 9L, 9) ?: return null
                if (readLe32(tail, 5) != ZSTD_SEEKABLE_MAGIC) return null
                val numFrames = readLe32(tail, 0)
                if (numFrames !in 1..2_000_000) return null
                val descriptor = tail[4].toInt() and 0xFF
                val hasChecksums = (descriptor and 0x80) != 0
                val entrySize = if (hasChecksums) 12 else 8

                val tableBytesLenLong = numFrames.toLong() * entrySize.toLong()
                val tableStart = fileSize - 9L - tableBytesLenLong
                if (tableBytesLenLong <= 0L || tableBytesLenLong > 32L * 1024L * 1024L || tableStart < streamBase) {
                    return null
                }
                val table = readChannelSlice(ch, tableStart, tableBytesLenLong.toInt()) ?: return null

                val compOffsets = LongArray(numFrames + 1)
                val decompOffsets = LongArray(numFrames + 1)
                var cOff = streamBase
                var dOff = 0L
                compOffsets[0] = cOff
                decompOffsets[0] = dOff
                for (i in 0 until numFrames) {
                    val base = i * entrySize
                    val cSz = readLe32(table, base).toLong() and 0xFFFFFFFFL
                    val dSz = readLe32(table, base + 4).toLong() and 0xFFFFFFFFL
                    cOff += cSz
                    dOff += dSz
                    compOffsets[i + 1] = cOff
                    decompOffsets[i + 1] = dOff
                }
                if (dOff <= 0L || cOff > tableStart) return null
                return Z3dsChannelSource(ch, dOff, compOffsets, decompOffsets, decompressor)
            }
        }
    }

    internal fun openZ3dsSource(
        ch: FileChannel,
        decompressor: (src: ByteArray, dst: ByteArray) -> Int
    ): RandomAccessSource? = Z3dsChannelSource.tryOpen(ch, decompressor)

    private fun openSource(ch: FileChannel, label: String): RandomAccessSource {
        val androidDecompressor: (ByteArray, ByteArray) -> Int = { src, dst ->
            org.citra.citra_emu.NativeLibrary.ensureLoaded()
            com.retrosnes.emulator.core.NativeCoreBridge.zstdDecompress(src, dst)
        }
        val z3ds = Z3dsChannelSource.tryOpen(ch, androidDecompressor)
        if (z3ds != null) {
            Log.i(TAG, "Opened Z3DS Seekable stream for $label: frames=${z3ds.numFrames} uncompressed=${z3ds.size / (1024L * 1024L)}MB")
            return z3ds
        }
        return PlainChannelSource(ch)
    }

    internal fun extractFromChannel(
        ch: FileChannel,
        spritesDir: File,
        label: String
    ): ExtractionResult? {
        val src = openSource(ch, label)
        val ncch = parseNcchInfo(src)
        if (ncch == null) {
            Log.w(TAG, "parseNcchInfo returned null for $label")
            return null
        }
        val gameMeta = POKEMON_3DS_TITLES[ncch.programId]
        if (gameMeta == null) {
            Log.i(TAG, "Skipping non-Pokémon 3DS title $label (programId=0x${java.lang.Long.toHexString(ncch.programId)})")
            return null
        }
        val (gameName, maxDex) = gameMeta
        Log.i(TAG, "NCCH parsed for $gameName ($label): noCrypto=${ncch.isNoCrypto} romfsOff=0x${java.lang.Long.toHexString(ncch.romfsOffset)} romfsSize=0x${java.lang.Long.toHexString(ncch.romfsSize)}")
        if (!ncch.isNoCrypto) {
            Log.i(TAG, "Skipping encrypted 3DS Pokémon ROM: $label ($gameName)")
            return null
        }
        if (ncch.romfsOffset <= 0L || ncch.romfsSize <= 0x100L) return null

        val files = parseRomFsFiles(src, ncch.romfsOffset)
        if (files.isNullOrEmpty()) {
            Log.w(TAG, "parseRomFsFiles returned empty/null for $gameName ($label) at 0x${java.lang.Long.toHexString(ncch.romfsOffset)}")
            return null
        }
        Log.i(TAG, "RomFS indexed for $gameName: ${files.size} files")

        val byPath = files.associateBy { it.path.lowercase() }
        val checked = LinkedHashSet<String>()
        val candidates = ArrayList<RomFsFileRef>()
        for (p in PRIORITY_ICON_PATHS) {
            byPath[p]?.let {
                if (checked.add(it.path.lowercase())) candidates.add(it)
            }
        }
        for (f in files) {
            if (!f.path.startsWith("a/", ignoreCase = true)) continue
            if (f.size in (200L * 1024L)..(40L * 1024L * 1024L)) {
                if (checked.add(f.path.lowercase())) candidates.add(f)
            }
        }
        Log.i(TAG, "Scanning ${candidates.size} GARC candidates in $gameName (maxDex=$maxDex)")

        var cachedCode: ByteArray? = null
        var triedCode = false
        val loadExeFsCode: () -> ByteArray? = {
            if (!triedCode) {
                triedCode = true
                cachedCode = readExeFsCode(src, ncch)
            }
            cachedCode
        }

        val scannedDiag = ArrayList<String>(5)
        for (ref in candidates) {
            val header = parseGarcHeader(src, ref.absOffset, ref.size)
            if (header != null && scannedDiag.size < 5) {
                scannedDiag.add("${ref.path}(entries=${header.entries.size},size=${ref.size / 1024}KB)")
            }
            val res = tryExtractIconsFromGarc(src, ref, maxDex, spritesDir, gameName, header, loadExeFsCode)
            if (res != null && res.totalPresent > 0) {
                Log.i(
                    TAG,
                    "Extracted ${res.savedCount} new (${res.totalPresent}/$maxDex present) 3DS icons from $gameName (${ref.path})"
                )
                return res
            }
            if (header != null && (ref.path.equals("a/0/9/3", true) || ref.path.equals("a/0/9/1", true) || ref.path.equals("a/0/6/2", true))) {
                logEntrySignature(src, ref.path, ref.absOffset, header, 0)
                logEntrySignature(src, ref.path, ref.absOffset, header, 1)
            }
        }
        Log.w(TAG, "No matching BCLIM icon GARC found in $gameName ($label), scanned ${candidates.size} files. Sample GARCs: ${scannedDiag.joinToString()}")
        return null
    }

    private fun logEntrySignature(
        src: RandomAccessSource,
        path: String,
        garcAbsOffset: Long,
        header: GarcHeader,
        entryIdx: Int
    ) {
        val raw = readGarcEntry(src, garcAbsOffset, header, entryIdx, 0) ?: return
        val dec = maybeDecompressLz11(raw) ?: raw
        val n = minOf(16, dec.size)
        val hex = (0 until n).joinToString(" ") { String.format("%02X", dec[it].toInt() and 0xFF) }
        val ascii = (0 until n).map { b ->
            val v = dec[b].toInt() and 0xFF
            if (v in 0x20..0x7E) v.toChar() else '.'
        }.joinToString("")
        Log.i(TAG, "Diag $path[$entryIdx] rawLen=${raw.size} decLen=${dec.size} head=[$hex] \"$ascii\"")
    }

    internal fun parseNcchInfo(ch: FileChannel): NcchInfo? = parseNcchInfo(PlainChannelSource(ch))

    internal fun parseNcchInfo(src: RandomAccessSource): NcchInfo? {
        val first = src.readSlice(0L, 0x200) ?: return null
        val magic100 = readLe32(first, 0x100)
        val ncchOff = when (magic100) {
            MAGIC_NCSD -> {
                val mediaOffset = readLe32(first, 0x120).toLong() and 0xFFFFFFFFL
                mediaOffset * 0x200L
            }
            MAGIC_NCCH -> 0L
            else -> return null
        }

        val ncch = if (ncchOff == 0L) first else src.readSlice(ncchOff, 0x200) ?: return null
        if (readLe32(ncch, 0x100) != MAGIC_NCCH) return null

        val programId = readLe64(ncch, 0x118)
        val flag6 = ncch[0x18E].toInt() and 0xFF
        val mediaUnit = if (flag6 in 0..8) (0x200L shl flag6) else 0x200L
        val flag7 = ncch[0x18F].toInt() and 0xFF
        val isNoCrypto = (flag7 and 0x04) != 0
        val romfsOffUnits = readLe32(ncch, 0x1B0).toLong() and 0xFFFFFFFFL
        val romfsSizeUnits = readLe32(ncch, 0x1B4).toLong() and 0xFFFFFFFFL
        val exefsOffUnits = readLe32(ncch, 0x1A0).toLong() and 0xFFFFFFFFL
        val exefsSizeUnits = readLe32(ncch, 0x1A4).toLong() and 0xFFFFFFFFL
        val exHeaderSize = readLe32(ncch, 0x180).toLong() and 0xFFFFFFFFL
        val isCodeCompressed = if (isNoCrypto && exHeaderSize >= 0x20L) {
            val exh = src.readSlice(ncchOff + 0x200L, 0x20)
            exh != null && (exh[0x0D].toInt() and 1) != 0
        } else {
            false
        }
        return NcchInfo(
            ncchOffset = ncchOff,
            programId = programId,
            isNoCrypto = isNoCrypto,
            romfsOffset = ncchOff + romfsOffUnits * mediaUnit,
            romfsSize = romfsSizeUnits * mediaUnit,
            exefsOffset = if (exefsOffUnits > 0L) ncchOff + exefsOffUnits * mediaUnit else 0L,
            exefsSize = exefsSizeUnits * mediaUnit,
            isCodeCompressed = isCodeCompressed
        )
    }

    internal fun parseRomFsFiles(src: RandomAccessSource, romfsOffset: Long): List<RomFsFileRef>? {
        val candidateBodies = linkedSetOf<Long>(0x1000L)
        val ivfc = src.readSlice(romfsOffset, 0x60)
        if (ivfc != null && readLe32(ivfc, 0x00) == MAGIC_IVFC && readLe32(ivfc, 0x04) == 0x10000) {
            val masterHashSize = readLe32(ivfc, 0x08).toLong() and 0xFFFFFFFFL
            val lvl0HashOff = readLe64(ivfc, 0x0C)
            val lvl2BlockLog2 = readLe32(ivfc, 0x0C + 2 * 0x18 + 0x10)
            val lvl2BlockSize = if (lvl2BlockLog2 in 9..20) 1L shl lvl2BlockLog2 else 0x1000L
            candidateBodies.add(alignUp(0x60L + masterHashSize, lvl2BlockSize))
            candidateBodies.add(alignUp(lvl0HashOff + masterHashSize, lvl2BlockSize))
        }

        for (relBody in candidateBodies) {
            val bodyOff = romfsOffset + relBody
            val infoBytes = src.readSlice(bodyOff, 0x28) ?: continue
            val hdrLen = readLe32(infoBytes, 0x00)
            if (hdrLen != 0x28) continue

            val dirMetaOff = readLe32(infoBytes, 0x0C).toLong() and 0xFFFFFFFFL
            val dirMetaSize = readLe32(infoBytes, 0x10).toLong() and 0xFFFFFFFFL
            val fileMetaOff = readLe32(infoBytes, 0x1C).toLong() and 0xFFFFFFFFL
            val fileMetaSize = readLe32(infoBytes, 0x20).toLong() and 0xFFFFFFFFL
            val dataOffRel = readLe32(infoBytes, 0x24).toLong() and 0xFFFFFFFFL

            if (dirMetaSize < 0x18L || dirMetaSize > MAX_ROMFS_META_BYTES ||
                fileMetaSize > MAX_ROMFS_META_BYTES || dataOffRel < 0x28L
            ) continue

            val dirMeta = src.readSlice(bodyOff + dirMetaOff, dirMetaSize.toInt()) ?: continue
            val fileMeta = if (fileMetaSize > 0L) {
                src.readSlice(bodyOff + fileMetaOff, fileMetaSize.toInt()) ?: continue
            } else {
                ByteArray(0)
            }

            val parsed = walkRomFsTables(dirMeta, fileMeta, bodyOff + dataOffRel)
            if (parsed.isNotEmpty()) return parsed
        }
        return null
    }

    internal fun walkRomFsTables(
        dirMeta: ByteArray,
        fileMeta: ByteArray,
        absDataBase: Long
    ): List<RomFsFileRef> {
        val out = ArrayList<RomFsFileRef>()
        data class DirFrame(val offset: Int, val prefix: String)

        val stack = ArrayDeque<DirFrame>()
        stack.addLast(DirFrame(0, ""))
        val visitedDirs = HashSet<Int>()

        while (stack.isNotEmpty()) {
            val frame = stack.removeLast()
            val dOff = frame.offset
            if (dOff < 0 || dOff + 0x18 > dirMeta.size || !visitedDirs.add(dOff)) continue

            val siblingOff = readLe32(dirMeta, dOff + 0x04)
            val childOff = readLe32(dirMeta, dOff + 0x08)
            val fileOff = readLe32(dirMeta, dOff + 0x0C)
            val nameLen = readLe32(dirMeta, dOff + 0x14)
            val dirName = if (nameLen > 0 && dOff + 0x18 + nameLen <= dirMeta.size) {
                String(dirMeta, dOff + 0x18, nameLen, Charsets.UTF_16LE)
            } else {
                ""
            }
            val curPath = when {
                frame.prefix.isEmpty() -> dirName
                dirName.isEmpty() -> frame.prefix
                else -> "${frame.prefix}/$dirName"
            }

            if (siblingOff != -1 && siblingOff >= 0 && siblingOff + 0x18 <= dirMeta.size) {
                stack.addLast(DirFrame(siblingOff, frame.prefix))
            }
            if (childOff != -1 && childOff >= 0 && childOff + 0x18 <= dirMeta.size) {
                stack.addLast(DirFrame(childOff, curPath))
            }

            var fOff = fileOff
            var fileGuard = 0
            while (fOff != -1 && fOff >= 0 && fOff + 0x20 <= fileMeta.size && fileGuard++ < 50_000) {
                val fSibling = readLe32(fileMeta, fOff + 0x04)
                val dataOffset = readLe64(fileMeta, fOff + 0x08)
                val dataSize = readLe64(fileMeta, fOff + 0x10)
                val fNameLen = readLe32(fileMeta, fOff + 0x1C)
                val fName = if (fNameLen > 0 && fOff + 0x20 + fNameLen <= fileMeta.size) {
                    String(fileMeta, fOff + 0x20, fNameLen, Charsets.UTF_16LE)
                } else {
                    ""
                }
                if (fName.isNotEmpty() && dataSize >= 0L) {
                    val fullPath = if (curPath.isEmpty()) fName else "$curPath/$fName"
                    out.add(RomFsFileRef(fullPath, absDataBase + dataOffset, dataSize))
                }
                fOff = fSibling
            }
        }
        return out
    }

    internal fun parseGarcHeader(src: RandomAccessSource, garcAbsOffset: Long, garcSize: Long): GarcHeader? {
        if (garcSize < 0x40L) return null
        val head = src.readSlice(garcAbsOffset, 0x24) ?: return null
        if (readLe32(head, 0x00) != MAGIC_GARC) return null

        val headerSize = readLe32(head, 0x04)
        val bom = readLe16(head, 0x08)
        val version = readLe16(head, 0x0A)
        val chunkCount = readLe32(head, 0x0C)
        val dataOffset = readLe32(head, 0x10)
        val fileSize = readLe32(head, 0x14)

        if (bom != 0xFEFF || (version != 0x0400 && version != 0x0600) || chunkCount != 4) return null
        if (headerSize < 0x1C || headerSize > 0x100 || dataOffset <= headerSize || dataOffset > garcSize) return null

        val tableLen = (dataOffset - headerSize).coerceAtMost(8 * 1024 * 1024)
        val tableBytes = src.readSlice(garcAbsOffset + headerSize, tableLen) ?: return null
        return parseGarcTables(version, dataOffset, fileSize, tableBytes)
    }

    internal fun parseGarcTables(
        version: Int,
        dataOffset: Int,
        fileSize: Int,
        tableBytes: ByteArray
    ): GarcHeader? {
        var pos = 0
        if (pos + 12 > tableBytes.size || readLe32(tableBytes, pos) != MAGIC_FATO) return null
        val fatoSize = readLe32(tableBytes, pos + 4)
        val entryCount = readLe16(tableBytes, pos + 8)
        if (entryCount <= 0 || fatoSize < 12 || pos + fatoSize > tableBytes.size) return null
        pos += fatoSize

        if (pos + 12 > tableBytes.size || readLe32(tableBytes, pos) != MAGIC_FATB) return null
        val fatbSize = readLe32(tableBytes, pos + 4)
        if (fatbSize < 12 || pos + fatbSize > tableBytes.size) return null
        var fatbPos = pos + 12

        val entries = ArrayList<List<GarcSubEntry>>(entryCount)
        for (i in 0 until entryCount) {
            if (fatbPos + 4 > pos + fatbSize) return null
            var vector = readLe32(tableBytes, fatbPos)
            fatbPos += 4
            val subs = ArrayList<GarcSubEntry>(1)
            for (b in 0 until 32) {
                if ((vector and 1) != 0) {
                    if (fatbPos + 12 > pos + fatbSize) return null
                    val start = readLe32(tableBytes, fatbPos)
                    val end = readLe32(tableBytes, fatbPos + 4)
                    val length = readLe32(tableBytes, fatbPos + 8)
                    fatbPos += 12
                    subs.add(GarcSubEntry(start, end, length))
                }
                vector = vector ushr 1
                if (vector == 0) break
            }
            entries.add(subs)
        }
        pos += fatbSize

        if (pos + 8 > tableBytes.size || readLe32(tableBytes, pos) != MAGIC_FIMB) return null
        return GarcHeader(version, dataOffset, fileSize, entries)
    }

    internal fun parseGarcFromBytes(garcBytes: ByteArray): GarcHeader? {
        if (garcBytes.size < 0x40 || readLe32(garcBytes, 0x00) != MAGIC_GARC) return null
        val headerSize = readLe32(garcBytes, 0x04)
        val bom = readLe16(garcBytes, 0x08)
        val version = readLe16(garcBytes, 0x0A)
        val chunkCount = readLe32(garcBytes, 0x0C)
        val dataOffset = readLe32(garcBytes, 0x10)
        val fileSize = readLe32(garcBytes, 0x14)
        if (bom != 0xFEFF || (version != 0x0400 && version != 0x0600) || chunkCount != 4) return null
        if (headerSize < 0x1C || dataOffset <= headerSize || dataOffset > garcBytes.size) return null
        return parseGarcTables(version, dataOffset, fileSize, garcBytes.copyOfRange(headerSize, dataOffset))
    }

    private fun readGarcEntry(
        src: RandomAccessSource,
        garcAbsOffset: Long,
        header: GarcHeader,
        entryIndex: Int,
        subIndex: Int = 0
    ): ByteArray? {
        if (entryIndex !in header.entries.indices) return null
        val subs = header.entries[entryIndex]
        if (subIndex !in subs.indices) return null
        val sub = subs[subIndex]
        if (sub.length <= 0 || sub.length > MAX_GARC_ENTRY_BYTES) return null
        val absStart = garcAbsOffset + header.dataOffset.toLong() + (sub.start.toLong() and 0xFFFFFFFFL)
        return src.readSlice(absStart, sub.length)
    }

    private fun readGarcEntryAnySub(
        src: RandomAccessSource,
        garcAbsOffset: Long,
        header: GarcHeader,
        entryIndex: Int
    ): DecodedImage? {
        if (entryIndex !in header.entries.indices) return null
        val subs = header.entries[entryIndex]
        for (subIdx in subs.indices) {
            val raw = readGarcEntry(src, garcAbsOffset, header, entryIndex, subIdx) ?: continue
            val img = extractBclimFromEntryBytes(raw)
            if (img != null) return img
        }
        return null
    }

    internal fun extractBclimFromEntryBytes(raw: ByteArray): DecodedImage? {
        val data = maybeDecompressLz11(raw) ?: raw

        // 1. Direct BCLIM
        decodeBclim(data)?.let { return it }

        // 2. Mini container (2 printable ASCII chars + u16 count + (count+1) non-decreasing u32 offsets)
        if (data.size >= 12) {
            val c0 = data[0].toInt() and 0xFF
            val c1 = data[1].toInt() and 0xFF
            val count = readLe16(data, 2)
            val tableEnd = 4 + (count + 1) * 4
            if (c0 in 0x20..0x7E && c1 in 0x20..0x7E && count in 1..64 && tableEnd <= data.size) {
                var prevOff = -1
                var offsetsValid = true
                val offsets = IntArray(count + 1) { i ->
                    val o = readLe32(data, 4 + i * 4)
                    if (o < tableEnd || o > data.size || o < prevOff) offsetsValid = false
                    prevOff = o
                    o
                }
                if (offsetsValid) {
                    for (i in 0 until count) {
                        val s = offsets[i]
                        val e = offsets[i + 1]
                        if (e - s < CLIM_HEADER_SIZE) continue
                        val subRaw = data.copyOfRange(s, e)
                        val subDec = maybeDecompressLz11(subRaw) ?: subRaw
                        decodeBclim(subDec)?.let { return it }
                    }
                }
            }
        }

        // 3. Embedded CLIM / FLIM scan (e.g. inside DARC or any wrapper container)
        if (data.size >= CLIM_HEADER_SIZE + 8) {
            var pos = data.size - CLIM_HEADER_SIZE
            while (pos >= 0) {
                val m = readLe32(data, pos)
                if ((m == MAGIC_CLIM || m == MAGIC_FLIM) &&
                    readLe16(data, pos + 4) == 0xFEFF &&
                    readLe32(data, pos + 0x14) == MAGIC_IMAG
                ) {
                    val totalLen = readLe32(data, pos + 0x0C)
                    val end = pos + CLIM_HEADER_SIZE
                    val start = end - totalLen
                    if (totalLen >= CLIM_HEADER_SIZE + 4 && start in 0 until end && end <= data.size) {
                        val slice = data.copyOfRange(start, end)
                        decodeBclim(slice)?.let { return it }
                    }
                    pos -= 4
                } else {
                    pos--
                }
            }
        }

        return null
    }

    private fun tryExtractIconsFromGarc(
        src: RandomAccessSource,
        ref: RomFsFileRef,
        maxDex: Int,
        spritesDir: File,
        gameName: String,
        preParsedHeader: GarcHeader? = null,
        loadExeFsCode: () -> ByteArray? = { null }
    ): ExtractionResult? {
        val header = preParsedHeader ?: parseGarcHeader(src, ref.absOffset, ref.size) ?: return null
        val entryCount = header.entries.size

        // Layout A: Individual BCLIM/BFLIM per Pokémon/form
        if (entryCount >= maxDex) {
            fun isValidIconEntry(idx: Int): Boolean {
                val img = readGarcEntryAnySub(src, ref.absOffset, header, idx) ?: return false
                if (img.width !in 24..64 || img.height !in 24..64) return false
                return img.argb.any { ((it ushr 24) and 0xFF) > 0 }
            }

            if (isValidIconEntry(1) && isValidIconEntry(25)) {
                val code = loadExeFsCode()
                val speciesTable = code?.let { findSpeciesIconIndexTable(it, maxDex, entryCount) }
                if (speciesTable != null) {
                    val sp650 = if (maxDex >= 650) speciesTable[650] else -1
                    Log.i(
                        TAG,
                        "Matched Layout A via .code species table in ${ref.path} (entries=$entryCount, #1=${speciesTable[1]}, #650=$sp650, #$maxDex=${speciesTable[maxDex]})"
                    )
                    var newlySaved = 0
                    var totalPresent = 0
                    for (natDex in 1..maxDex) {
                        val outFile = File(spritesDir, "mon_$natDex.png")
                        if (outFile.exists() && outFile.length() > 80) {
                            totalPresent++
                            continue
                        }
                        val img = readGarcEntryAnySub(src, ref.absOffset, header, speciesTable[natDex]) ?: continue
                        if (saveSquareIconPng(img, outFile)) {
                            newlySaved++
                            totalPresent++
                        }
                    }
                    if (totalPresent > 0) {
                        return ExtractionResult(newlySaved, totalPresent, maxDex, ref.path, gameName)
                    }
                } else if (entryCount in maxDex..(maxDex + 16)) {
                    val match = detectIndividualIconBaseOffset(src, ref.absOffset, header)
                    if (match != null) {
                        val (baseOffset, stride) = match
                        var newlySaved = 0
                        var totalPresent = 0
                        for (natDex in 1..maxDex) {
                            val outFile = File(spritesDir, "mon_$natDex.png")
                            if (outFile.exists() && outFile.length() > 80) {
                                totalPresent++
                                continue
                            }
                            val img = readGarcEntryAnySub(src, ref.absOffset, header, baseOffset + natDex * stride) ?: continue
                            if (saveSquareIconPng(img, outFile)) {
                                newlySaved++
                                totalPresent++
                            }
                        }
                        if (totalPresent > 0) {
                            Log.i(TAG, "Matched Layout A (individual flat fallback, base=$baseOffset, stride=$stride) in ${ref.path}")
                            return ExtractionResult(newlySaved, totalPresent, maxDex, ref.path, gameName)
                        }
                    }
                } else {
                    Log.w(
                        TAG,
                        "Found icon GARC ${ref.path} (entries=$entryCount) in $gameName but could not locate .code species index table; skipping to avoid shifted sprites."
                    )
                    return null
                }
            }
        }

        // Layout B: Single or multi-sheet 40x30 BCLIM montage
        if (entryCount in 1..32) {
            val sheets = ArrayList<DecodedImage>()
            var totalCapacity = 0
            for (idx in 0 until entryCount) {
                val sheet = readGarcEntryAnySub(src, ref.absOffset, header, idx) ?: continue
                if (sheet.width >= 240 && sheet.height >= 180) {
                    val cap = (sheet.width / 40) * (sheet.height / 30)
                    if (cap > 0) {
                        sheets.add(sheet)
                        totalCapacity += cap
                    }
                }
            }
            if (sheets.isNotEmpty() && totalCapacity >= maxDex) {
                val firstSheet = sheets[0]
                val cell0Blank = isCellBlank(firstSheet, 0, 0, 40, 30)
                val startOffset = if (totalCapacity >= maxDex + 1 && cell0Blank) 1 else 0
                val cells = ArrayList<Triple<DecodedImage, Int, Int>>(totalCapacity)
                for (sh in sheets) {
                    val cols = sh.width / 40
                    val rows = sh.height / 30
                    for (r in 0 until rows) {
                        for (c in 0 until cols) {
                            cells.add(Triple(sh, c * 40, r * 30))
                        }
                    }
                }
                var newlySaved = 0
                var totalPresent = 0
                for (natDex in 1..maxDex) {
                    val outFile = File(spritesDir, "mon_$natDex.png")
                    if (outFile.exists() && outFile.length() > 80) {
                        totalPresent++
                        continue
                    }
                    val cellIdx = (natDex - 1) + startOffset
                    if (cellIdx !in cells.indices) continue
                    val (sh, sx, sy) = cells[cellIdx]
                    val cell = cropCell(sh, sx, sy, 40, 30)
                    if (saveSquareIconPng(cell, outFile)) {
                        newlySaved++
                        totalPresent++
                    }
                }
                if (totalPresent > 0) {
                    Log.i(TAG, "Matched Layout B (sheet x${sheets.size}, cap=$totalCapacity, start=$startOffset) in ${ref.path}")
                    return ExtractionResult(newlySaved, totalPresent, maxDex, ref.path, gameName)
                }
            }
        }

        return null
    }

    private fun isCellBlank(sheet: DecodedImage, sx: Int, sy: Int, cw: Int, ch: Int): Boolean {
        for (y in 0 until ch) {
            val row = (sy + y) * sheet.width
            for (x in 0 until cw) {
                if (((sheet.argb[row + sx + x] ushr 24) and 0xFF) > 0) return false
            }
        }
        return true
    }

    private fun detectIndividualIconBaseOffset(
        src: RandomAccessSource,
        garcAbsOffset: Long,
        header: GarcHeader
    ): Pair<Int, Int>? {
        fun probeIcon(idx: Int): Boolean {
            val img = readGarcEntryAnySub(src, garcAbsOffset, header, idx) ?: return false
            if (img.width !in 24..64 || img.height !in 24..64) return false
            return img.argb.any { ((it ushr 24) and 0xFF) > 0 }
        }

        // Fast check: stride 1 base 0
        if (probeIcon(1) && probeIcon(25)) return 0 to 1
        // Fast check: stride 2 base 0 (paired)
        if (probeIcon(2) && probeIcon(50)) return 0 to 2

        // Probe leading non-BCLIM entries (0..31)
        for (base in 1..minOf(31, header.entries.size - 1)) {
            if (probeIcon(base + 1) && probeIcon(base + 25)) return base to 1
            if (base + 50 < header.entries.size && probeIcon(base + 2) && probeIcon(base + 50)) return base to 2
        }
        return null
    }

    private fun cropCell(sheet: DecodedImage, sx: Int, sy: Int, cw: Int, ch: Int): DecodedImage {
        val out = IntArray(cw * ch)
        for (y in 0 until ch) {
            val srcY = sy + y
            if (srcY !in 0 until sheet.height) continue
            val srcRow = srcY * sheet.width
            val dstRow = y * cw
            for (x in 0 until cw) {
                val srcX = sx + x
                if (srcX in 0 until sheet.width) {
                    out[dstRow + x] = sheet.argb[srcRow + srcX]
                }
            }
        }
        return DecodedImage(cw, ch, out)
    }

    private fun saveSquareIconPng(img: DecodedImage, outFile: File): Boolean {
        return try {
            var minX = img.width
            var minY = img.height
            var maxX = -1
            var maxY = -1
            for (y in 0 until img.height) {
                val row = y * img.width
                for (x in 0 until img.width) {
                    if (((img.argb[row + x] ushr 24) and 0xFF) > 0) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < minX || maxY < minY) return false

            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            val side = maxOf(bw + 4, bh + 4, 32)
            val cropped = IntArray(bw * bh)
            for (y in 0 until bh) {
                val srcRow = (minY + y) * img.width + minX
                val dstRow = y * bw
                System.arraycopy(img.argb, srcRow, cropped, dstRow, bw)
            }
            val offX = (side - bw) / 2
            val offY = (side - bh) / 2
            val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            bmp.setPixels(cropped, 0, bw, offX, offY, bw, bh)
            try {
                FileOutputStream(outFile).use { fos ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                true
            } finally {
                bmp.recycle()
            }
        } catch (_: Throwable) {
            false
        }
    }

    // -----------------------------------------------------------------------------------------
    // ExeFS .code Reader, 3DS BLZ Decompressor, & Species->Icon Index Table Finder
    // -----------------------------------------------------------------------------------------

    internal fun decompressBlz(data: ByteArray): ByteArray? {
        if (data.size < 8) return null
        val extraSize = readLe32(data, data.size - 4)
        val topAndHdr = readLe32(data, data.size - 8)
        val hdrLen = (topAndHdr ushr 24) and 0xFF
        val bufTop = topAndHdr and 0xFFFFFF
        if (hdrLen !in 8..16 || bufTop !in hdrLen..data.size || extraSize !in 0..(24 * 1024 * 1024)) {
            return null
        }

        val out = ByteArray(data.size + extraSize)
        System.arraycopy(data, 0, out, 0, data.size)
        var inPos = data.size - hdrLen
        val stopPos = data.size - bufTop
        var outPos = out.size

        while (inPos > stopPos) {
            val flags = out[--inPos].toInt() and 0xFF
            for (bit in 0 until 8) {
                if (inPos <= stopPos) break
                if (((flags shl bit) and 0x80) == 0) {
                    if (inPos <= 0 || outPos <= 0) return null
                    out[--outPos] = out[--inPos]
                } else {
                    if (inPos < 2) return null
                    inPos -= 2
                    val v = ((out[inPos + 1].toInt() and 0xFF) shl 8) or (out[inPos].toInt() and 0xFF)
                    val len = (v ushr 12) + 3
                    val disp = (v and 0xFFF) + 3
                    if (outPos < len || outPos - 1 + disp >= out.size) return null
                    repeat(len) {
                        outPos--
                        out[outPos] = out[outPos + disp]
                    }
                }
            }
        }
        return out
    }

    private fun readExeFsCode(src: RandomAccessSource, ncch: NcchInfo): ByteArray? {
        if (ncch.exefsOffset <= 0L || ncch.exefsSize < 0x200L) return null
        val hdr = src.readSlice(ncch.exefsOffset, 0x200) ?: return null
        for (i in 0 until 10) {
            val nameOff = i * 16
            var end = nameOff
            while (end < nameOff + 8 && hdr[end].toInt() != 0) end++
            val name = String(hdr, nameOff, end - nameOff, Charsets.US_ASCII)
            if (name == ".code") {
                val off = readLe32(hdr, nameOff + 8).toLong() and 0xFFFFFFFFL
                val sz = readLe32(hdr, nameOff + 12)
                if (sz !in 0x1000..(24 * 1024 * 1024)) return null
                val raw = src.readSlice(ncch.exefsOffset + 0x200L + off, sz) ?: return null
                return if (ncch.isCodeCompressed) decompressBlz(raw) else raw
            }
        }
        return null
    }

    internal fun findSpeciesIconIndexTable(
        code: ByteArray,
        maxDex: Int,
        garcEntryCount: Int
    ): IntArray? {
        val tableBytes = (maxDex + 1) * 16
        if (maxDex < 10 || garcEntryCount <= maxDex || code.size < tableBytes) return null

        fun rowMale(base: Int, sp: Int): Int = readLe16(code, base + sp * 16)
        fun rowFem(base: Int, sp: Int): Int = readLe16(code, base + sp * 16 + 2)
        fun rowFormPtr(base: Int, sp: Int): Int = readLe32(code, base + sp * 16 + 4)
        fun rowFemFormPtr(base: Int, sp: Int): Int = readLe32(code, base + sp * 16 + 8)
        fun rowMaleFormCnt(base: Int, sp: Int): Int = readLe16(code, base + sp * 16 + 12)

        val lastOff = code.size - tableBytes
        var off = 0
        while (off <= lastOff) {
            // Fast check on sp=0..1 before full 10-row signature
            if (rowMale(off, 0) == 0 && rowFem(off, 0) == 0 &&
                rowFormPtr(off, 0) == 0 && rowFemFormPtr(off, 0) == 0 && rowMaleFormCnt(off, 0) == 0 &&
                rowMale(off, 1) == 1 && rowFem(off, 1) == 1 &&
                rowFormPtr(off, 1) == 0 && rowMaleFormCnt(off, 1) == 0 &&
                rowMale(off, 2) == 2 && rowFem(off, 2) == 2 &&
                rowFormPtr(off, 2) == 0 && rowMaleFormCnt(off, 2) == 0
            ) {
                val m3 = rowMale(off, 3)
                val m6 = rowMale(off, 6)
                val m9 = rowMale(off, 9)
                val prefixOk = (m3 == 3 || m3 == 4) && rowFem(off, 3) == m3 && rowFormPtr(off, 3) != 0 && rowMaleFormCnt(off, 3) == 2 &&
                    rowMale(off, 4) == 5 && rowFem(off, 4) == 5 && rowFormPtr(off, 4) == 0 && rowMaleFormCnt(off, 4) == 0 &&
                    rowMale(off, 5) == 6 && rowFem(off, 5) == 6 && rowFormPtr(off, 5) == 0 && rowMaleFormCnt(off, 5) == 0 &&
                    (m6 == 7 || m6 == 9) && rowFem(off, 6) == m6 && rowFormPtr(off, 6) != 0 && rowMaleFormCnt(off, 6) == 3 &&
                    rowMale(off, 7) == 10 && rowFem(off, 7) == 10 && rowFormPtr(off, 7) == 0 && rowMaleFormCnt(off, 7) == 0 &&
                    rowMale(off, 8) == 11 && rowFem(off, 8) == 11 && rowFormPtr(off, 8) == 0 && rowMaleFormCnt(off, 8) == 0 &&
                    (m9 == 12 || m9 == 13) && rowFem(off, 9) == m9 && rowFormPtr(off, 9) != 0 && rowMaleFormCnt(off, 9) == 2
                if (prefixOk) {
                    val map = IntArray(maxDex + 1)
                    val seen = HashSet<Int>(maxDex * 2)
                    var valid = true
                    for (sp in 1..maxDex) {
                        val m = rowMale(off, sp)
                        val f = rowFem(off, sp)
                        if (m !in 1 until garcEntryCount || f !in 1 until garcEntryCount || !seen.add(m)) {
                            valid = false
                            break
                        }
                        map[sp] = m
                    }
                    if (valid) return map
                }
            }
            off += 4
        }
        return null
    }

    // -----------------------------------------------------------------------------------------
    // Nintendo LZ11 Decompressor (0x11)
    // -----------------------------------------------------------------------------------------

    internal fun maybeDecompressLz11(data: ByteArray): ByteArray? {
        if (data.size < 4 || (data[0].toInt() and 0xFF) != 0x11) return null
        return decompressLz11(data)
    }

    internal fun decompressLz11(data: ByteArray): ByteArray? {
        if (data.size < 4 || (data[0].toInt() and 0xFF) != 0x11) return null
        var decompressedSize = (data[1].toInt() and 0xFF) or
            ((data[2].toInt() and 0xFF) shl 8) or
            ((data[3].toInt() and 0xFF) shl 16)
        var src = 4
        if (decompressedSize == 0) {
            if (data.size < 8) return null
            decompressedSize = readLe32(data, 4)
            src = 8
        }
        if (decompressedSize < 0 || decompressedSize > MAX_GARC_ENTRY_BYTES) return null
        if (decompressedSize == 0) return ByteArray(0)

        val out = ByteArray(decompressedSize)
        var dst = 0
        while (dst < decompressedSize && src < data.size) {
            val flags = data[src++].toInt() and 0xFF
            for (bit in 7 downTo 0) {
                if (dst >= decompressedSize) break
                val isCompressed = ((flags ushr bit) and 1) != 0
                if (!isCompressed) {
                    if (src >= data.size) return null
                    out[dst++] = data[src++]
                } else {
                    if (src >= data.size) return null
                    val b1 = data[src++].toInt() and 0xFF
                    val indicator = b1 ushr 4
                    val len: Int
                    val disp: Int
                    when (indicator) {
                        0 -> {
                            if (src + 1 >= data.size) return null
                            val b2 = data[src++].toInt() and 0xFF
                            val b3 = data[src++].toInt() and 0xFF
                            len = (((b1 and 0x0F) shl 4) or (b2 ushr 4)) + 0x11
                            disp = (((b2 and 0x0F) shl 8) or b3) + 1
                        }
                        1 -> {
                            if (src + 2 >= data.size) return null
                            val b2 = data[src++].toInt() and 0xFF
                            val b3 = data[src++].toInt() and 0xFF
                            val b4 = data[src++].toInt() and 0xFF
                            len = (((b1 and 0x0F) shl 12) or (b2 shl 4) or (b3 ushr 4)) + 0x111
                            disp = (((b3 and 0x0F) shl 8) or b4) + 1
                        }
                        else -> {
                            if (src >= data.size) return null
                            val b2 = data[src++].toInt() and 0xFF
                            len = indicator + 1
                            disp = (((b1 and 0x0F) shl 8) or b2) + 1
                        }
                    }
                    if (disp > dst) return null
                    for (i in 0 until len) {
                        if (dst >= decompressedSize) break
                        out[dst] = out[dst - disp]
                        dst++
                    }
                }
            }
        }
        return if (dst == decompressedSize) out else null
    }

    // -----------------------------------------------------------------------------------------
    // BCLIM Decoder (pure Kotlin: Gen6 Palette, L/A/LA/HILO/RGB565/RGBX8/RGB5A1/RGBA4/RGBA8/ETC1/ETC1A4)
    // -----------------------------------------------------------------------------------------

    internal fun decodeBclim(data: ByteArray): DecodedImage? {
        if (data.size < CLIM_HEADER_SIZE + 4) return null
        val fOff = data.size - CLIM_HEADER_SIZE
        val magic = readLe32(data, fOff + 0x00)
        val bom = readLe16(data, fOff + 0x04)
        val imag = readLe32(data, fOff + 0x14)
        if ((magic != MAGIC_CLIM && magic != MAGIC_FLIM) || bom != 0xFEFF || imag != MAGIC_IMAG) return null
        val isFlim = (magic == MAGIC_FLIM)

        val width = readLe16(data, fOff + 0x1C)
        val height = readLe16(data, fOff + 0x1E)
        val format = data[fOff + if (isFlim) 0x22 else 0x20].toInt() and 0xFF
        val orientation = data[fOff + if (isFlim) 0x23 else 0x21].toInt() and 0xFF
        val totalLen = readLe32(data, fOff + 0x0C)
        val declaredDataSize = readLe32(data, fOff + 0x24)

        // If the footer explicitly reports a smaller standalone BCLIM/BFLIM than this buffer,
        // the buffer has a wrapper prefix (e.g. mini-container or DARC) — let the unwrapper slice it.
        if (totalLen in (CLIM_HEADER_SIZE + 4) until data.size) return null
        if (declaredDataSize in 1 until fOff && fOff - declaredDataSize >= 4) return null

        if (width <= 0 || height <= 0 || width > 2048 || height > 2048) return null
        val pixelLen = if (declaredDataSize in 1..fOff) declaredDataSize else fOff
        val pixelData = data.copyOfRange(0, pixelLen)

        val baseW = nextPow2(align8(width))
        val baseH = nextPow2(align8(height))
        val baseSize = maxOf(baseW, baseH)

        // ETC1 / ETC1A4 use 4x4 block encoding inside 8x8 macroblocks
        if (format == 0x0A || format == 0x0B) {
            return decodeEtc1Bclim(pixelData, width, height, baseW, baseH, hasAlpha = (format == 0x0B), orientation = orientation)
        }

        // Gen6 palette format (CLIM only: Format == RGB5A1 && le16(0) == 2)
        val tiledPixels: IntArray = if (!isFlim && format == 0x07 && pixelData.size >= 4 && readLe16(pixelData, 0) == 2) {
            decodeGen6PalettePixels(pixelData, baseSize * baseSize) ?: return null
        } else {
            decodeLinearFormatPixels(pixelData, format) ?: return null
        }

        val stride = if (orientation == 0) baseW else baseH
        val panelsPerWidth = (align8(stride) / 8).coerceAtLeast(1)
        val out = IntArray(width * height)
        val maxPixels = minOf(tiledPixels.size, baseW * baseH)

        for (i in 0 until maxPixels) {
            val d = i and 0x3F
            var x = mortonDeinterleave(d)
            var y = mortonDeinterleave(d ushr 1)
            val tile = i ushr 6
            x = x or ((tile % panelsPerWidth) shl 3)
            y = y or ((tile / panelsPerWidth) shl 3)

            if ((orientation and 4) != 0) { // Rotate90
                val tmp = x
                x = y
                y = baseH - 1 - tmp
            }
            if ((orientation and 8) != 0) { // Transpose
                val tmp = x
                x = y
                y = tmp
            }
            if (x in 0 until width && y in 0 until height) {
                out[y * width + x] = tiledPixels[i]
            }
        }
        return DecodedImage(width, height, out)
    }

    private fun decodeGen6PalettePixels(pixelData: ByteArray, pixelCount: Int): IntArray? {
        if (pixelData.size < 4) return null
        val colorCount = readLe16(pixelData, 2)
        if (colorCount <= 0 || colorCount > 256 || 4 + colorCount * 2 > pixelData.size) return null

        val colors = IntArray(colorCount) { i ->
            val v = readLe16(pixelData, 4 + i * 2)
            // Write16BitColorPalette writes RGBA5551; force index 0 transparent
            if (i == 0) 0 else decodePixelValue(v, 0x07)
        }
        val half = colorCount <= 0x10
        val out = IntArray(pixelCount)
        var src = 4 + colorCount * 2
        var dst = 0
        while (dst < pixelCount && src < pixelData.size) {
            val b = pixelData[src++].toInt() and 0xFF
            if (!half) {
                out[dst++] = if (b < colors.size) colors[b] else 0
            } else {
                val hi = (b ushr 4) and 0x0F
                val lo = b and 0x0F
                out[dst++] = if (hi < colors.size) colors[hi] else 0
                if (dst < pixelCount) {
                    out[dst++] = if (lo < colors.size) colors[lo] else 0
                }
            }
        }
        return out
    }

    private fun decodeLinearFormatPixels(raw: ByteArray, format: Int): IntArray? {
        return when (format) {
            0x00, 0x01, 0x02 -> { // L8, A8, LA4 (8bpp)
                IntArray(raw.size) { i -> decodePixelValue(raw[i].toInt() and 0xFF, format) }
            }
            0x0C, 0x0D -> { // L4, A4 (4bpp)
                val out = IntArray(raw.size * 2)
                for (i in raw.indices) {
                    val b = raw[i].toInt() and 0xFF
                    out[i * 2] = decodePixelValue(b and 0x0F, format)
                    out[i * 2 + 1] = decodePixelValue((b ushr 4) and 0x0F, format)
                }
                out
            }
            0x03, 0x04, 0x05, 0x07, 0x08 -> { // LA8, HILO8, RGB565, RGB5A1, RGBA4 (16bpp)
                val count = raw.size / 2
                IntArray(count) { i -> decodePixelValue(readLe16(raw, i * 2), format) }
            }
            0x06 -> { // RGBX8 (24bpp)
                val count = raw.size / 3
                IntArray(count) { i ->
                    val b = raw[i * 3].toInt() and 0xFF
                    val g = raw[i * 3 + 1].toInt() and 0xFF
                    val r = raw[i * 3 + 2].toInt() and 0xFF
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            0x09 -> { // RGBA8 (32bpp)
                val count = raw.size / 4
                IntArray(count) { i -> decodePixelValue(readLe32(raw, i * 4), format) }
            }
            else -> null
        }
    }

    private fun decodePixelValue(valInt: Int, format: Int): Int {
        val r: Int
        val g: Int
        val b: Int
        val a: Int
        when (format) {
            0x00 -> { // L8
                val v = valInt and 0xFF
                r = v; g = v; b = v; a = 0xFF
            }
            0x01 -> { // A8
                r = 0xFF; g = 0xFF; b = 0xFF; a = valInt and 0xFF
            }
            0x02 -> { // LA4
                val l = ((valInt ushr 4) and 0x0F) * 0x11
                r = l; g = l; b = l; a = (valInt and 0x0F) * 0x11
            }
            0x03 -> { // LA8
                val l = (valInt ushr 8) and 0xFF
                r = l; g = l; b = l; a = valInt and 0xFF
            }
            0x04 -> { // HILO8
                r = (valInt ushr 8) and 0xFF
                g = valInt and 0xFF
                b = 0xFF
                a = 0xFF
            }
            0x05 -> { // RGB565
                r = convert5To8((valInt ushr 11) and 0x1F)
                g = convert6To8((valInt ushr 5) and 0x3F)
                b = convert5To8(valInt and 0x1F)
                a = 0xFF
            }
            0x07 -> { // RGB5A1
                r = convert5To8((valInt ushr 11) and 0x1F)
                g = convert5To8((valInt ushr 6) and 0x1F)
                b = convert5To8((valInt ushr 1) and 0x1F)
                a = if ((valInt and 1) != 0) 0xFF else 0
            }
            0x08 -> { // RGBA4
                r = ((valInt ushr 12) and 0x0F) * 0x11
                g = ((valInt ushr 8) and 0x0F) * 0x11
                b = ((valInt ushr 4) and 0x0F) * 0x11
                a = (valInt and 0x0F) * 0x11
            }
            0x09 -> { // RGBA8
                r = (valInt ushr 24) and 0xFF
                g = (valInt ushr 16) and 0xFF
                b = (valInt ushr 8) and 0xFF
                a = valInt and 0xFF
            }
            0x0C -> { // L4
                val l = (valInt and 0x0F) * 0x11
                r = l; g = l; b = l; a = 0xFF
            }
            0x0D -> { // A4
                r = 0xFF; g = 0xFF; b = 0xFF; a = (valInt and 0x0F) * 0x11
            }
            else -> return 0
        }
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun decodeEtc1Bclim(
        raw: ByteArray,
        width: Int,
        height: Int,
        baseW: Int,
        baseH: Int,
        hasAlpha: Boolean,
        orientation: Int
    ): DecodedImage? {
        val blockBytes = if (hasAlpha) 16 else 8
        val out = IntArray(width * height)
        val stride = if (orientation == 0) baseW else baseH
        val tilesX = (align8(stride) / 8).coerceAtLeast(1)
        val tilesY = (align8(if (orientation == 0) baseH else baseW) / 8).coerceAtLeast(1)
        var off = 0

        for (ty in 0 until tilesY) {
            for (tx in 0 until tilesX) {
                for (sy in 0 until 2) {
                    for (sx in 0 until 2) {
                        if (off + blockBytes > raw.size) return DecodedImage(width, height, out)
                        val alphaWord = if (hasAlpha) {
                            val a = readLe64(raw, off)
                            off += 8
                            a
                        } else {
                            -1L
                        }
                        val colorWord = readLe64(raw, off)
                        off += 8

                        val flip = ((colorWord ushr 32) and 1L) != 0L
                        val diff = ((colorWord ushr 33) and 1L) != 0L
                        val table1 = ((colorWord ushr 37) and 7L).toInt()
                        val table2 = ((colorWord ushr 34) and 7L).toInt()

                        val r1: Int; val g1: Int; val b1: Int
                        val r2: Int; val g2: Int; val b2: Int
                        if (diff) {
                            val br1 = ((colorWord ushr 59) and 0x1FL).toInt()
                            val bg1 = ((colorWord ushr 51) and 0x1FL).toInt()
                            val bb1 = ((colorWord ushr 43) and 0x1FL).toInt()
                            val dr2 = signExtend3(((colorWord ushr 56) and 0x07L).toInt())
                            val dg2 = signExtend3(((colorWord ushr 48) and 0x07L).toInt())
                            val db2 = signExtend3(((colorWord ushr 40) and 0x07L).toInt())
                            r1 = convert5To8(br1); g1 = convert5To8(bg1); b1 = convert5To8(bb1)
                            r2 = convert5To8((br1 + dr2).coerceIn(0, 31))
                            g2 = convert5To8((bg1 + dg2).coerceIn(0, 31))
                            b2 = convert5To8((bb1 + db2).coerceIn(0, 31))
                        } else {
                            r1 = (((colorWord ushr 60) and 0x0FL).toInt()) * 0x11
                            g1 = (((colorWord ushr 52) and 0x0FL).toInt()) * 0x11
                            b1 = (((colorWord ushr 44) and 0x0FL).toInt()) * 0x11
                            r2 = (((colorWord ushr 56) and 0x0FL).toInt()) * 0x11
                            g2 = (((colorWord ushr 48) and 0x0FL).toInt()) * 0x11
                            b2 = (((colorWord ushr 40) and 0x0FL).toInt()) * 0x11
                        }

                        for (py in 0 until 4) {
                            for (px in 0 until 4) {
                                val bitIdx = px * 4 + py
                                val lsb = ((colorWord ushr bitIdx) and 1L).toInt()
                                val msb = ((colorWord ushr (bitIdx + 16)) and 1L).toInt()
                                val modIdx = (msb shl 1) or lsb
                                val useFirst = if (flip) py < 2 else px < 2
                                val modTable = ETC1_MODIFIER_TABLES[if (useFirst) table1 else table2]
                                val mod = when (modIdx) {
                                    0 -> modTable[0]
                                    1 -> modTable[1]
                                    2 -> modTable[2]
                                    else -> modTable[3]
                                }
                                val r = ((if (useFirst) r1 else r2) + mod).coerceIn(0, 255)
                                val g = ((if (useFirst) g1 else g2) + mod).coerceIn(0, 255)
                                val b = ((if (useFirst) b1 else b2) + mod).coerceIn(0, 255)
                                val a = if (hasAlpha) {
                                    (((alphaWord ushr (bitIdx * 4)) and 0x0FL).toInt()) * 0x11
                                } else {
                                    0xFF
                                }

                                var gx = tx * 8 + sx * 4 + px
                                var gy = ty * 8 + sy * 4 + py
                                if ((orientation and 4) != 0) {
                                    val tmp = gx; gx = gy; gy = baseH - 1 - tmp
                                }
                                if ((orientation and 8) != 0) {
                                    val tmp = gx; gx = gy; gy = tmp
                                }
                                if (gx in 0 until width && gy in 0 until height) {
                                    out[gy * width + gx] = (a shl 24) or (r shl 16) or (g shl 8) or b
                                }
                            }
                        }
                    }
                }
            }
        }
        return DecodedImage(width, height, out)
    }

    // -----------------------------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------------------------

    private fun readChannelSlice(ch: FileChannel, offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0 || offset + length > ch.size()) return null
        val buf = ByteBuffer.allocate(length)
        var total = 0
        while (total < length) {
            val n = ch.read(buf, offset + total)
            if (n <= 0) return null
            total += n
        }
        return buf.array()
    }

    private fun mortonDeinterleave(v: Int): Int {
        var x = v and 0x55555555
        x = (x or (x ushr 1)) and 0x33333333
        x = (x or (x ushr 2)) and 0x0F0F0F0F
        x = (x or (x ushr 4)) and 0x00FF00FF
        x = (x or (x ushr 8)) and 0x0000FFFF
        return x
    }

    private fun signExtend3(v: Int): Int = if ((v and 4) != 0) v - 8 else v
    private fun align8(n: Int): Int = (n + 7) and 7.inv()
    private fun alignUp(v: Long, align: Long): Long = if (align <= 1L) v else (v + align - 1L) and (align - 1L).inv()

    private fun nextPow2(x0: Int): Int {
        var x = x0.coerceAtLeast(1) - 1
        x = x or (x ushr 1)
        x = x or (x ushr 2)
        x = x or (x ushr 4)
        x = x or (x ushr 8)
        x = x or (x ushr 16)
        return x + 1
    }

    private fun convert5To8(v: Int): Int = (v shl 3) or (v ushr 2)
    private fun convert6To8(v: Int): Int = (v shl 2) or (v ushr 4)

    internal fun readLe16(d: ByteArray, o: Int): Int =
        (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)

    internal fun readLe32(d: ByteArray, o: Int): Int =
        (d[o].toInt() and 0xFF) or
            ((d[o + 1].toInt() and 0xFF) shl 8) or
            ((d[o + 2].toInt() and 0xFF) shl 16) or
            ((d[o + 3].toInt() and 0xFF) shl 24)

    internal fun readLe64(d: ByteArray, o: Int): Long =
        (readLe32(d, o).toLong() and 0xFFFFFFFFL) or
            ((readLe32(d, o + 4).toLong() and 0xFFFFFFFFL) shl 32)
}
