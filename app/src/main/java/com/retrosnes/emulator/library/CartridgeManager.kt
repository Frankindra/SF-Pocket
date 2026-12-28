package com.retrosnes.emulator.library

import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.retrosnes.emulator.R
import com.retrosnes.emulator.core.NativeCoreBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class GameCartridge(
    val uriString: String,
    val title: String,
    val crc32: Long,
    val console: ConsoleType = ConsoleType.SNES,
    val isSpacer: Boolean = false
)

object CartridgeManager {

    private const val PREFS_NAME = "sfemu_library"
    private const val LEGACY_PREFS_NAME = "sftendo_library"

    private fun getPrefs(context: Context): SharedPreferences {
        val newPrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val oldPrefs = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        if (oldPrefs.all.isNotEmpty() && newPrefs.all.isEmpty()) {
            val editor = newPrefs.edit()
            for ((k, v) in oldPrefs.all) {
                when (v) {
                    is Boolean -> editor.putBoolean(k, v)
                    is Float -> editor.putFloat(k, v)
                    is Int -> editor.putInt(k, v)
                    is Long -> editor.putLong(k, v)
                    is String -> editor.putString(k, v)
                    is Set<*> -> @Suppress("UNCHECKED_CAST") editor.putStringSet(k, v as Set<String>)
                }
            }
            editor.apply()
        }
        return newPrefs
    }
    private const val KEY_GAMES = "saved_games"
    private const val KEY_FOLDER_URI = "saved_folder_uri"
    const val KEY_MASTER_FOLDER_URI = "saved_master_folder_uri"
    private const val KEY_LAST_PLAYED_URI = "last_played_rom_uri"
    private const val KEY_LAST_PLAYED_TITLE = "last_played_rom_title"
    private const val KEY_LAST_PLAYED_CONSOLE = "last_played_rom_console"

    fun setLastPlayedGame(context: Context, uri: Uri, title: String, console: ConsoleType) {
        val prefs = getPrefs(context)
        prefs.edit()
            .putString(KEY_LAST_PLAYED_URI, uri.toString())
            .putString(KEY_LAST_PLAYED_TITLE, title)
            .putString(KEY_LAST_PLAYED_CONSOLE, console.id)
            .apply()
    }

    fun getLastPlayedGame(context: Context): Triple<Uri, String, ConsoleType>? {
        val prefs = getPrefs(context)
        val uriStr = prefs.getString(KEY_LAST_PLAYED_URI, null) ?: return null
        val title = prefs.getString(KEY_LAST_PLAYED_TITLE, "") ?: ""
        val consoleId = prefs.getString(KEY_LAST_PLAYED_CONSOLE, "snes")
        val console = ConsoleType.fromId(consoleId)
        return Triple(Uri.parse(uriStr), title, console)
    }

    private val cartridgeCache = android.util.LruCache<String, Bitmap>(120)

    fun clearCache() {
        cartridgeCache.evictAll()
    }

    fun sanitizeKey(title: String?): String {
        if (title.isNullOrBlank()) return ""
        return title.lowercase()
            .replace(Regex("\\[.*?\\]|\\(.*?\\)"), "")
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
    }

    // Directorios de guardado
    fun getSavesDir(context: Context): File {
        val dir = File(context.filesDir, "saves")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getCoversDir(context: Context): File {
        val dir = File(context.filesDir, "covers")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getCoverFileByCRC(context: Context, crc32: Long): File {
        return File(getCoversDir(context), "cover_${crc32}.png")
    }

    fun getCoverFileByTitle(context: Context, title: String): File {
        val sanitized = sanitizeKey(title)
        return File(getCoversDir(context), "cover_title_${sanitized}.png")
    }

    internal fun computeTitleCrc(title: String): Long = title.hashCode().toLong() and 0xFFFFFFFFL

    fun markCoverAsDownloaded(context: Context, crc32: Long, title: String?) {
        val editor = getPrefs(context).edit()
        if (crc32 != 0L) editor.putBoolean("cover_downloaded_$crc32", true)
        if (!title.isNullOrBlank()) {
            editor.putBoolean("cover_downloaded_title_${sanitizeKey(title)}", true)
            editor.putBoolean("cover_downloaded_${computeTitleCrc(title)}", true)
        }
        editor.apply()
    }

    fun isDownloadedCover(context: Context, crc32: Long, title: String?): Boolean {
        val prefs = getPrefs(context)
        if (crc32 != 0L && prefs.getBoolean("cover_downloaded_$crc32", false)) return true
        if (!title.isNullOrBlank()) {
            if (prefs.getBoolean("cover_downloaded_title_${sanitizeKey(title)}", false)) return true
            if (prefs.getBoolean("cover_downloaded_${computeTitleCrc(title)}", false)) return true
        }
        return false
    }

    fun findCoverFile(context: Context, crc32: Long, title: String? = null): File? {
        if (crc32 != 0L) {
            val byCrc = getCoverFileByCRC(context, crc32)
            if (byCrc.exists() && byCrc.length() > 0) return byCrc
        }
        if (!title.isNullOrBlank()) {
            val byTitle = getCoverFileByTitle(context, title)
            if (byTitle.exists() && byTitle.length() > 0) return byTitle
            if (title.contains(" - ")) {
                val subTitle = title.substringAfter(" - ").trim()
                if (subTitle.isNotBlank()) {
                    val bySub = getCoverFileByTitle(context, subTitle)
                    if (bySub.exists() && bySub.length() > 0) return bySub
                }
            }
            // Fallback al CRC provisional por título (conserva portadas descargadas antes de abrir el juego por primera vez)
            val titleCrc = computeTitleCrc(title)
            if (titleCrc != crc32) {
                val byTitleCrc = getCoverFileByCRC(context, titleCrc)
                if (byTitleCrc.exists() && byTitleCrc.length() > 0) return byTitleCrc
            }
            if (title.contains(" - ")) {
                val subTitle = title.substringAfter(" - ").trim()
                if (subTitle.isNotBlank()) {
                    val subCrc = computeTitleCrc(subTitle)
                    if (subCrc != crc32) {
                        val bySubCrc = getCoverFileByCRC(context, subCrc)
                        if (bySubCrc.exists() && bySubCrc.length() > 0) return bySubCrc
                    }
                }
            }
        }
        return null
    }

    fun isCoverFileBlack(file: File): Boolean {
        return try {
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return true
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) return true
            var nonBlack = 0
            val stepX = (w / 10).coerceAtLeast(1)
            val stepY = (h / 10).coerceAtLeast(1)
            var samples = 0
            for (y in 0 until h step stepY) {
                for (x in 0 until w step stepX) {
                    val p = bmp.getPixel(x, y) and 0x00FFFFFF
                    if (p > 0x050505) nonBlack++
                    samples++
                }
            }
            bmp.recycle()
            (nonBlack.toFloat() / samples.coerceAtLeast(1)) < 0.03f
        } catch (_: Exception) {
            true
        }
    }

    fun hasCover(context: Context, crc32: Long, title: String? = null): Boolean {
        val f = findCoverFile(context, crc32, title) ?: return false
        return f.length() > 0
    }

    fun isBogusPsxTitle(title: String): Boolean {
        val lower = title.lowercase()
        if (lower.contains("scph") || lower.contains("bios") || lower.contains("firmware") || lower.contains("bootrom") || lower.contains("psxonpsp")) return true
        if (Regex("""(?i)(\(track\s*[2-9]\d*\)|[\s._-]track\s*[2-9]\d*|[\s._-]track[2-9]\d*)""").containsMatchIn(lower)) return true
        return false
    }

    fun isValidPsxRomFile(size: Long, name: String, lower: String): Boolean {
        if (isBogusPsxTitle(name)) return false
        // Cualquier disco de PSX comercial o homebrew jugable pesa más de 8 MB (las BIOS son de 512KB o 1MB)
        if (size in 1 until (8 * 1024 * 1024L)) {
            return false
        }
        if (lower.endsWith(".pbp")) {
            if (lower.contains("update") || (size in 1 until (18 * 1024 * 1024L))) {
                return false
            }
        }
        return true
    }

    fun isValidPsxRomFile(f: DocumentFile, name: String, lower: String): Boolean {
        val size = try { f.length() } catch (_: Exception) { -1L }
        return isValidPsxRomFile(size, name, lower)
    }

    fun evaluateFrameQuality(pixels: IntArray, width: Int, height: Int): Float {
        if (pixels.isEmpty() || width <= 0 || height <= 0) return 0f
        val stepX = (width / 16).coerceAtLeast(1)
        val stepY = (height / 16).coerceAtLeast(1)
        var totalSamples = 0
        var nonBlackSamples = 0
        var whiteSamples = 0
        val colorCounts = HashMap<Int, Int>()

        for (y in 0 until height step stepY) {
            for (x in 0 until width step stepX) {
                val idx = y * width + x
                if (idx < pixels.size) {
                    val p = pixels[idx] and 0x00FFFFFF
                    totalSamples++
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    if (p > 0x080808) {
                        nonBlackSamples++
                    }
                    if (r > 240 && g > 240 && b > 240) {
                        whiteSamples++
                    }
                    val q = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
                    colorCounts[q] = (colorCounts[q] ?: 0) + 1
                }
            }
        }

        if (totalSamples == 0) return 0f
        val nonBlackRatio = nonBlackSamples.toFloat() / totalSamples
        if (nonBlackRatio < 0.015f) return 0f // Pantalla 99% negra pura de transición/carga inicial

        val whiteRatio = whiteSamples.toFloat() / totalSamples
        if (whiteRatio > 0.985f) return 0f // Pantalla 99% blanca pura de reseteo

        val maxColorCount = colorCounts.values.maxOrNull() ?: 0
        val dominantRatio = maxColorCount.toFloat() / totalSamples
        if (dominantRatio > 0.985f) return 0f // Pantalla monocroma plana sólida (sin texto ni logo)

        // Variedad de la imagen: qué tanto se aleja del color de fondo dominante
        val variance = 1.0f - dominantRatio
        val colorFactor = (colorCounts.size.coerceAtMost(16)).toFloat() / 16f
        val contrastFactor = if (nonBlackRatio > 0.08f) 1.0f else (nonBlackRatio * 12.5f)

        return (variance * 0.6f + colorFactor * 0.4f) * contrastFactor
    }

    fun getSafeGameFileName(title: String?): String {
        if (title.isNullOrBlank()) return "game"
        val clean = title.replace(Regex("[\\\\/:*?\"<>|]"), "").trim()
        return if (clean.isBlank()) "game" else clean
    }

    fun isMeaningfulSaveData(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < 64) return false
        val first = bytes[0]
        for (i in 1 until bytes.size) {
            if (bytes[i] != first) return true
        }
        return false
    }

    fun isMeaningfulSaveFile(file: File?): Boolean {
        if (file == null || !file.exists() || file.length() < 64L) return false
        return try {
            val checkLen = file.length().toInt().coerceAtMost(131072)
            val sample = ByteArray(checkLen)
            file.inputStream().use { input ->
                var total = 0
                while (total < checkLen) {
                    val r = input.read(sample, total, checkLen - total)
                    if (r <= 0) break
                    total += r
                }
            }
            isMeaningfulSaveData(sample)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Cuenta cuántos sectores válidos de guardado de Pokémon GBA Gen 3 (FireRed, LeafGreen, Emerald, Ruby, Sapphire)
     * están presentes en el buffer. Cada sector de 4096 bytes tiene el magic 0x08012025 en offset 0x0FF8..0x0FFB.
     * Una partida completa tiene entre 14 y 30 sectores válidos. Menos de 14 sectores indica corrupción o guardado incompleto.
     */
    fun countGen3Sectors(bytes: ByteArray?): Int {
        if (bytes == null || bytes.size < 4096) return 0
        var valid = 0
        val numSectors = bytes.size / 4096
        for (i in 0 until numSectors) {
            val footerOffset = i * 4096 + 0x0FF8
            if (footerOffset + 4 <= bytes.size) {
                if (bytes[footerOffset] == 0x25.toByte() &&
                    bytes[footerOffset + 1] == 0x20.toByte() &&
                    bytes[footerOffset + 2] == 0x01.toByte() &&
                    bytes[footerOffset + 3] == 0x08.toByte()) {
                    valid++
                }
            }
        }
        return valid
    }

    fun countGen3Sectors(file: File?): Int {
        if (file == null || !file.exists() || file.length() < 4096L) return 0
        return try {
            val len = file.length().toInt().coerceAtMost(131072)
            val buf = ByteArray(len)
            file.inputStream().use { input ->
                var total = 0
                while (total < len) {
                    val r = input.read(buf, total, len - total)
                    if (r <= 0) break
                    total += r
                }
            }
            countGen3Sectors(buf)
        } catch (_: Exception) {
            0
        }
    }

    private val safSyncExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "SFEMU-SafSync").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }
    private val cachedConsoleSavesDir = java.util.concurrent.ConcurrentHashMap<String, DocumentFile>()
    private val cachedSaveDocUris = java.util.concurrent.ConcurrentHashMap<String, Uri>()

    fun ensureSavesFolder(context: Context, console: ConsoleType): DocumentFile? {
        val masterUri = getMasterFolderUri(context)
        val folderUri = getSavedFolderUri(context, console)
        val cacheKey = "${console.id}_${masterUri}_${folderUri}"
        cachedConsoleSavesDir[cacheKey]?.let { cached ->
            if (cached.exists()) return cached
        }

        if (masterUri != null) {
            try {
                val masterDoc = DocumentFile.fromTreeUri(context, masterUri)
                if (masterDoc != null && masterDoc.exists() && masterDoc.canWrite()) {
                    val savesDir = masterDoc.findFile("saves")?.takeIf { it.isDirectory }
                        ?: masterDoc.createDirectory("saves")
                    if (savesDir != null && savesDir.exists() && savesDir.canWrite()) {
                        val consoleSavesDir = savesDir.findFile(console.id)?.takeIf { it.isDirectory }
                            ?: savesDir.createDirectory(console.id)
                        if (consoleSavesDir != null && consoleSavesDir.exists()) {
                            cachedConsoleSavesDir[cacheKey] = consoleSavesDir
                            return consoleSavesDir
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        if (folderUri == null) return null
        return try {
            val rootDoc = DocumentFile.fromTreeUri(context, folderUri) ?: return null
            if (!rootDoc.exists() || !rootDoc.canWrite()) return null
            val existing = rootDoc.findFile("saves")
            val resolved = if (existing != null && existing.isDirectory) {
                existing
            } else {
                rootDoc.createDirectory("saves")
            }
            if (resolved != null) {
                cachedConsoleSavesDir[cacheKey] = resolved
            }
            resolved
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    internal fun shouldCopyToDestination(
        srcLen: Long,
        srcModifiedMs: Long,
        dstExists: Boolean,
        dstLen: Long,
        dstModifiedMs: Long
    ): Boolean {
        if (srcLen <= 0L) return false
        if (!dstExists || dstLen <= 0L) return true
        if (srcModifiedMs > dstModifiedMs + 2000L) return true
        return srcLen != dstLen && srcModifiedMs >= dstModifiedMs - 1000L
    }

    private fun ensureCustomSavesSubdir(context: Context, subdirName: String): DocumentFile? {
        val masterUri = getMasterFolderUri(context)
        val fallbackUri = getSavedFolderUri(context, ConsoleType.NDS)
            ?: getSavedFolderUri(context, ConsoleType.SNES)
        val rootUri = masterUri ?: fallbackUri ?: return null
        return try {
            val rootDoc = DocumentFile.fromTreeUri(context, rootUri) ?: return null
            if (!rootDoc.exists() || !rootDoc.canWrite()) return null
            val savesDir = rootDoc.findFile("saves")?.takeIf { it.isDirectory }
                ?: rootDoc.createDirectory("saves") ?: return null
            savesDir.findFile(subdirName)?.takeIf { it.isDirectory }
                ?: savesDir.createDirectory(subdirName)
        } catch (_: Throwable) {
            null
        }
    }

    private fun findOrCreateSubdir(parent: DocumentFile, name: String): DocumentFile? {
        return try {
            parent.findFile(name)?.takeIf { it.isDirectory } ?: parent.createDirectory(name)
        } catch (_: Throwable) {
            null
        }
    }

    private fun copyLocalFileToDoc(context: Context, src: File, parentDoc: DocumentFile): Boolean {
        val name = src.name
        val existing = parentDoc.findFile(name)
        if (existing != null && existing.isFile && !shouldCopyToDestination(
                srcLen = src.length(),
                srcModifiedMs = src.lastModified(),
                dstExists = true,
                dstLen = existing.length(),
                dstModifiedMs = existing.lastModified()
            )
        ) {
            return false
        }
        val targetDoc = if (existing != null && existing.isFile) {
            existing
        } else {
            parentDoc.createFile("application/octet-stream", name) ?: return false
        }
        return try {
            src.inputStream().use { input ->
                context.contentResolver.openOutputStream(targetDoc.uri, "wt")?.use { output ->
                    input.copyTo(output)
                    output.flush()
                } ?: return false
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun copyDocFileToLocal(context: Context, srcDoc: DocumentFile, dstFile: File): Boolean {
        if (!srcDoc.isFile) return false
        if (!shouldCopyToDestination(
                srcLen = srcDoc.length(),
                srcModifiedMs = srcDoc.lastModified(),
                dstExists = dstFile.exists(),
                dstLen = dstFile.length(),
                dstModifiedMs = dstFile.lastModified()
            )
        ) {
            return false
        }
        return try {
            dstFile.parentFile?.mkdirs()
            val tmp = File(dstFile.parentFile, "${dstFile.name}.sfptmp")
            context.contentResolver.openInputStream(srcDoc.uri)?.use { input ->
                java.io.FileOutputStream(tmp).use { output ->
                    input.copyTo(output)
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            } ?: return false
            if (tmp.length() > 0L) {
                if (dstFile.exists()) dstFile.delete()
                tmp.renameTo(dstFile)
            } else {
                tmp.delete()
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private val sync3dsInFlight = AtomicBoolean(false)
    private val sync3dsLastMs = AtomicLong(0L)
    private val syncPspInFlight = AtomicBoolean(false)
    private val syncPspLastMs = AtomicLong(0L)
    private val syncPkVaultInFlight = AtomicBoolean(false)
    private val syncPkVaultLastMs = AtomicLong(0L)
    private val restoreOnceTriggered = AtomicBoolean(false)
    private const val MIRROR_SYNC_COOLDOWN_MS = 15_000L

    internal fun is3dsSaveCandidate(relPathLower: String, nameLower: String): Boolean {
        if (nameLower.endsWith(".tmp") || nameLower.endsWith(".bak") ||
            nameLower.endsWith(".pkvtmp") || nameLower.endsWith(".sfptmp")
        ) return false
        // Solo guardados reales de juegos (/title/00040000/.../data/); excluye /extdata/ para no saturar SAF
        return relPathLower.contains("/title/00040000/") && relPathLower.contains("/data/")
    }

    private fun hasLocal3dsTitleSaves(context: Context): Boolean {
        val localRoot = File(com.retrosnes.emulator.core.AzaharRfEngine.getUserDir(context), "sdmc/Nintendo 3DS")
        if (!localRoot.isDirectory) return false
        var found = false
        fun walk(dir: File, depth: Int) {
            if (found || depth > 10) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (found) return
                val lower = child.name.lowercase()
                if (child.isDirectory) {
                    if (lower == "shaders" || lower == "cache" || lower == "gpu" || lower == "log" || lower == "extdata") continue
                    walk(child, depth + 1)
                } else if (child.isFile && child.length() > 0L) {
                    val rel = "/" + child.absolutePath.removePrefix(localRoot.absolutePath).trimStart('\\', '/').replace('\\', '/').lowercase()
                    if (is3dsSaveCandidate(rel, lower)) {
                        found = true
                        return
                    }
                }
            }
        }
        walk(localRoot, 0)
        return found
    }

    private fun hasLocalPspSaves(context: Context): Boolean {
        val localRoot = File(context.filesDir, "PPSSPP/PSP/SAVEDATA")
        return localRoot.isDirectory && (localRoot.listFiles()?.isNotEmpty() == true)
    }

    fun restoreExternalSavesOnceIfNeededAsync(context: Context) {
        if (!restoreOnceTriggered.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        safSyncExecutor.execute {
            runCatching { restorePkVaultDbFromExternalIfEmpty(appCtx) }
            runCatching {
                if (!hasLocalPspSaves(appCtx)) {
                    restorePspSavesFromExternal(appCtx)
                }
            }
            runCatching {
                if (com.retrosnes.emulator.core.AzaharRfEngine.isSupportedOnDevice(appCtx) &&
                    !hasLocal3dsTitleSaves(appCtx)
                ) {
                    restore3dsSavesFromExternal(appCtx)
                }
            }
        }
    }

    fun sync3dsSavesToExternal(context: Context): Int {
        val localRoot = File(com.retrosnes.emulator.core.AzaharRfEngine.getUserDir(context), "sdmc/Nintendo 3DS")
        if (!localRoot.isDirectory) return 0
        val extRoot = ensureCustomSavesSubdir(context, "n3ds") ?: return 0
        var copied = 0
        fun walk(localDir: File, docDir: DocumentFile, depth: Int) {
            if (depth > 10) return
            val children = localDir.listFiles() ?: return
            for (child in children) {
                val lower = child.name.lowercase()
                if (child.isDirectory) {
                    if (lower == "shaders" || lower == "cache" || lower == "gpu" || lower == "log" || lower == "extdata") continue
                    val rel = child.absolutePath.removePrefix(localRoot.absolutePath).replace('\\', '/').lowercase()
                    val isUsefulPrefix = depth <= 4 || rel.contains("/title") || rel.contains("/data")
                    if (!isUsefulPrefix) continue
                    val subDoc = findOrCreateSubdir(docDir, child.name) ?: continue
                    walk(child, subDoc, depth + 1)
                } else if (child.isFile && child.length() > 0L) {
                    val rel = "/" + child.absolutePath.removePrefix(localRoot.absolutePath).trimStart('\\', '/').replace('\\', '/').lowercase()
                    if (is3dsSaveCandidate(rel, lower) && copyLocalFileToDoc(context, child, docDir)) {
                        copied++
                    }
                }
            }
        }
        walk(localRoot, extRoot, 0)
        if (copied > 0) Log.i("CartridgeManager", "Synced $copied 3DS save file(s) to external saves/n3ds/")
        return copied
    }

    fun sync3dsSavesToExternalAsync(context: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && (now - sync3dsLastMs.get()) < MIRROR_SYNC_COOLDOWN_MS) return
        if (!sync3dsInFlight.compareAndSet(false, true)) return
        sync3dsLastMs.set(now)
        val appCtx = context.applicationContext
        safSyncExecutor.execute {
            try {
                runCatching { sync3dsSavesToExternal(appCtx) }
            } finally {
                sync3dsInFlight.set(false)
            }
        }
    }

    fun restore3dsSavesFromExternal(context: Context): Int {
        val extRoot = ensureCustomSavesSubdir(context, "n3ds") ?: return 0
        val localRoot = File(com.retrosnes.emulator.core.AzaharRfEngine.getUserDir(context), "sdmc/Nintendo 3DS")
        var restored = 0
        fun walk(docDir: DocumentFile, localDir: File, depth: Int) {
            if (depth > 10) return
            val children = try { docDir.listFiles() } catch (_: Throwable) { emptyArray() }
            for (child in children) {
                val name = child.name ?: continue
                val target = File(localDir, name)
                if (child.isDirectory) {
                    walk(child, target, depth + 1)
                } else if (child.isFile && child.length() > 0L) {
                    val rel = "/" + target.absolutePath.removePrefix(localRoot.absolutePath).trimStart('\\', '/').replace('\\', '/').lowercase()
                    if (is3dsSaveCandidate(rel, name.lowercase()) && copyDocFileToLocal(context, child, target)) {
                        restored++
                    }
                }
            }
        }
        walk(extRoot, localRoot, 0)
        if (restored > 0) Log.i("CartridgeManager", "Restored $restored 3DS save file(s) from external saves/n3ds/")
        return restored
    }

    fun syncPspSavesToExternal(context: Context): Int {
        val localRoot = File(context.filesDir, "PPSSPP/PSP/SAVEDATA")
        if (!localRoot.isDirectory) return 0
        val pspRoot = ensureCustomSavesSubdir(context, "psp") ?: return 0
        val extRoot = findOrCreateSubdir(pspRoot, "SAVEDATA") ?: return 0
        var copied = 0
        fun walk(localDir: File, docDir: DocumentFile, depth: Int) {
            if (depth > 6) return
            val children = localDir.listFiles() ?: return
            for (child in children) {
                if (child.isDirectory) {
                    val subDoc = findOrCreateSubdir(docDir, child.name) ?: continue
                    walk(child, subDoc, depth + 1)
                } else if (child.isFile && child.length() > 0L) {
                    val lower = child.name.lowercase()
                    if (!lower.endsWith(".tmp") && !lower.endsWith(".sfptmp") && copyLocalFileToDoc(context, child, docDir)) {
                        copied++
                    }
                }
            }
        }
        walk(localRoot, extRoot, 0)
        if (copied > 0) Log.i("CartridgeManager", "Synced $copied PSP save file(s) to external saves/psp/SAVEDATA/")
        return copied
    }

    fun syncPspSavesToExternalAsync(context: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && (now - syncPspLastMs.get()) < MIRROR_SYNC_COOLDOWN_MS) return
        if (!syncPspInFlight.compareAndSet(false, true)) return
        syncPspLastMs.set(now)
        val appCtx = context.applicationContext
        safSyncExecutor.execute {
            try {
                runCatching { syncPspSavesToExternal(appCtx) }
            } finally {
                syncPspInFlight.set(false)
            }
        }
    }

    fun restorePspSavesFromExternal(context: Context): Int {
        val pspRoot = ensureCustomSavesSubdir(context, "psp") ?: return 0
        val extRoot = pspRoot.findFile("SAVEDATA")?.takeIf { it.isDirectory } ?: return 0
        val localRoot = File(context.filesDir, "PPSSPP/PSP/SAVEDATA")
        var restored = 0
        fun walk(docDir: DocumentFile, localDir: File, depth: Int) {
            if (depth > 6) return
            val children = try { docDir.listFiles() } catch (_: Throwable) { emptyArray() }
            for (child in children) {
                val name = child.name ?: continue
                val target = File(localDir, name)
                if (child.isDirectory) {
                    walk(child, target, depth + 1)
                } else if (child.isFile && child.length() > 0L && copyDocFileToLocal(context, child, target)) {
                    restored++
                }
            }
        }
        walk(extRoot, localRoot, 0)
        if (restored > 0) Log.i("CartridgeManager", "Restored $restored PSP save file(s) from external saves/psp/SAVEDATA/")
        return restored
    }

    fun syncPkVaultDbToExternal(context: Context): Boolean {
        val dbHelper = com.retrosnes.emulator.pkvault.PkVaultDB.getInstance(context)
        dbHelper.checkpointAndFlush()
        if (dbHelper.getTotalMonsterCount() <= 0) return false
        val dbFile = context.getDatabasePath(com.retrosnes.emulator.pkvault.PkVaultDB.DATABASE_NAME)
        if (!dbFile.isFile || dbFile.length() < 4096L) return false
        val extDir = ensureCustomSavesSubdir(context, "pkvault") ?: return false
        val ok = copyLocalFileToDoc(context, dbFile, extDir)
        if (ok) Log.i("CartridgeManager", "Synced PK-Vault database to external saves/pkvault/${dbFile.name}")
        return ok
    }

    fun syncPkVaultDbToExternalAsync(context: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && (now - syncPkVaultLastMs.get()) < MIRROR_SYNC_COOLDOWN_MS) return
        if (!syncPkVaultInFlight.compareAndSet(false, true)) return
        syncPkVaultLastMs.set(now)
        val appCtx = context.applicationContext
        safSyncExecutor.execute {
            try {
                runCatching { syncPkVaultDbToExternal(appCtx) }
            } finally {
                syncPkVaultInFlight.set(false)
            }
        }
    }

    fun restorePkVaultDbFromExternalIfEmpty(context: Context): Boolean {
        val currentCount = runCatching {
            com.retrosnes.emulator.pkvault.PkVaultDB.getInstance(context).getTotalMonsterCount()
        }.getOrDefault(0)
        if (currentCount > 0) return false
        val extDir = ensureCustomSavesSubdir(context, "pkvault") ?: return false
        val dbName = com.retrosnes.emulator.pkvault.PkVaultDB.DATABASE_NAME
        val extDoc = extDir.findFile(dbName)?.takeIf { it.isFile && it.length() > 4096L } ?: return false
        val dbFile = context.getDatabasePath(dbName)
        return try {
            val header = ByteArray(16)
            val readOk = context.contentResolver.openInputStream(extDoc.uri)?.use { input ->
                var off = 0
                while (off < 16) {
                    val n = input.read(header, off, 16 - off)
                    if (n <= 0) break
                    off += n
                }
                off == 16 && String(header, Charsets.US_ASCII) == "SQLite format 3\u0000"
            } ?: false
            if (!readOk) return false
            com.retrosnes.emulator.pkvault.PkVaultDB.resetInstance()
            dbFile.parentFile?.mkdirs()
            File("${dbFile.absolutePath}-wal").delete()
            File("${dbFile.absolutePath}-shm").delete()
            context.contentResolver.openInputStream(extDoc.uri)?.use { input ->
                java.io.FileOutputStream(dbFile).use { output ->
                    input.copyTo(output)
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            } ?: return false
            Log.i("CartridgeManager", "Restored PK-Vault database from external saves/pkvault/$dbName (${dbFile.length()} bytes)")
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun syncSaveToExternalStorageAsync(context: Context, console: ConsoleType, title: String?, localFile: File, romBaseName: String? = null) {
        if (!isMeaningfulSaveFile(localFile)) return
        val appCtx = context.applicationContext
        safSyncExecutor.execute {
            try {
                syncSaveToExternalStorage(appCtx, console, title, localFile, romBaseName)
            } catch (_: Throwable) {}
        }
    }

    fun syncSaveToExternalStorage(context: Context, console: ConsoleType, title: String?, localFile: File, romBaseName: String? = null): Boolean {
        if (!isMeaningfulSaveFile(localFile)) return false
        val primarySafeName = if (!romBaseName.isNullOrBlank()) "${getSafeGameFileName(romBaseName)}.sav" else "${getSafeGameFileName(title)}.sav"
        val fallbackSafeName = "${getSafeGameFileName(title)}.sav"
        val docCacheKey = "${console.id}:$primarySafeName"

        val savesDirDoc = ensureSavesFolder(context, console) ?: return false

        return try {
            var targetDoc = savesDirDoc.findFile(primarySafeName)
            if (targetDoc == null && fallbackSafeName != primarySafeName) {
                targetDoc = savesDirDoc.findFile(fallbackSafeName)
            }

            // Protección de integridad: Evitar que una partida completa sea sobreescrita por datos parciales o corruptos
            if (targetDoc != null && targetDoc.exists() && targetDoc.length() > 64L) {
                if (console == ConsoleType.GBA && targetDoc.length() >= 65536L) {
                    val localSectors = countGen3Sectors(localFile)
                    val targetBytes = try {
                        val tLen = targetDoc.length().toInt().coerceAtMost(131072)
                        val buf = ByteArray(tLen)
                        context.contentResolver.openInputStream(targetDoc.uri)?.use { stream ->
                            var total = 0
                            while (total < tLen) {
                                val r = stream.read(buf, total, tLen - total)
                                if (r <= 0) break
                                total += r
                            }
                        }
                        buf
                    } catch (_: Exception) { null }
                    val targetSectors = countGen3Sectors(targetBytes)
                    if (targetSectors >= 14 && localSectors < 14) {
                        Log.w("CartridgeManager", "PROTECCIÓN ACTIVADA: Se rechaza sobreescribir guardado GBA ($targetSectors sectores) con guardado incompleto local ($localSectors sectores) para $primarySafeName")
                        return false
                    }
                }

                // Antes de sobreescribir, generar o actualizar respaldo .bak en almacenamiento externo
                try {
                    val bakDocName = "${primarySafeName}.bak"
                    var bakDoc = savesDirDoc.findFile(bakDocName)
                    if (bakDoc == null || !bakDoc.exists()) {
                        bakDoc = savesDirDoc.createFile("application/octet-stream", bakDocName)
                    }
                    if (bakDoc != null) {
                        context.contentResolver.openInputStream(targetDoc.uri)?.use { inBak ->
                            context.contentResolver.openOutputStream(bakDoc.uri, "wt")?.use { outBak ->
                                inBak.copyTo(outBak)
                                outBak.flush()
                            }
                        }
                    }
                } catch (eBak: Exception) {
                    Log.w("CartridgeManager", "Error creating external backup: ${eBak.message}")
                }
            }

            if (targetDoc == null || !targetDoc.exists()) {
                targetDoc = savesDirDoc.createFile("application/octet-stream", primarySafeName)
            }
            if (targetDoc != null) {
                cachedSaveDocUris[docCacheKey] = targetDoc.uri
                context.contentResolver.openOutputStream(targetDoc.uri, "wt")?.use { out ->
                    localFile.inputStream().use { input ->
                        input.copyTo(out)
                    }
                    out.flush()
                }
                true
            } else false
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun syncSaveFromExternalStorage(context: Context, console: ConsoleType, title: String?, localFile: File, romBaseName: String? = null): Boolean {
        val primarySafeName = if (!romBaseName.isNullOrBlank()) "${getSafeGameFileName(romBaseName)}.sav" else "${getSafeGameFileName(title)}.sav"
        val fallbackSafeName = "${getSafeGameFileName(title)}.sav"
        val docCacheKey = "${console.id}:$primarySafeName"

        // Si el archivo local ya existe, es válido y fue modificado hace menos de 30 segundos en esta sesión, evitar re-escanear SAF
        if (isMeaningfulSaveFile(localFile) && cachedSaveDocUris.containsKey(docCacheKey)) {
            return true
        }

        val savesDirDoc = ensureSavesFolder(context, console)

        return try {
            // 1. Buscar en saves/<console.id>/ por el nombre exacto del archivo ROM (ej. Pokémon_Rojo_fuego_[E].sav)
            var docFile = savesDirDoc?.findFile(primarySafeName)
            // 2. Si no existe, buscar por el nombre limpio (ej. Pokémon Rojo fuego.sav)
            if ((docFile == null || !docFile.exists() || docFile.length() == 0L) && fallbackSafeName != primarySafeName) {
                docFile = savesDirDoc?.findFile(fallbackSafeName)
            }
            // 2b. Si no existe o está vacío, buscar .bak
            if (docFile == null || !docFile.exists() || docFile.length() == 0L) {
                docFile = savesDirDoc?.findFile("${primarySafeName}.bak")
                    ?: if (fallbackSafeName != primarySafeName) savesDirDoc?.findFile("${fallbackSafeName}.bak") else null
            }
            // 3. Si no existe en saves/<console.id>/, buscar en la carpeta saves raíz del master folder (saves planos heredados)
            if (docFile == null || !docFile.exists() || docFile.length() == 0L) {
                val masterUri = getMasterFolderUri(context)
                if (masterUri != null) {
                    val masterDoc = DocumentFile.fromTreeUri(context, masterUri)
                    val generalSaves = masterDoc?.findFile("saves")?.takeIf { it.isDirectory }
                    if (generalSaves != null) {
                        docFile = generalSaves.findFile(primarySafeName)
                            ?: if (fallbackSafeName != primarySafeName) generalSaves.findFile(fallbackSafeName) else null
                            ?: generalSaves.findFile("${primarySafeName}.bak")
                    }
                }
            }
            // 4. Si no existe en saves/, buscar directamente en la carpeta raíz del juego (por si se descargó junto a la rom)
            if (docFile == null || !docFile.exists() || docFile.length() == 0L) {
                val folderUri = getSavedFolderUri(context, console)
                if (folderUri != null) {
                    val rootDoc = DocumentFile.fromTreeUri(context, folderUri)
                    if (rootDoc != null && rootDoc.exists()) {
                        docFile = rootDoc.findFile(primarySafeName)
                            ?: if (fallbackSafeName != primarySafeName) rootDoc.findFile(fallbackSafeName) else null
                            ?: rootDoc.findFile("${primarySafeName}.bak")
                    }
                }
            }

            if (docFile != null && docFile.exists() && docFile.length() > 0) {
                cachedSaveDocUris[docCacheKey] = docFile.uri
                val tmpFile = File("${localFile.absolutePath}.tmp")
                context.contentResolver.openInputStream(docFile.uri)?.use { input ->
                    tmpFile.outputStream().use { out ->
                        input.copyTo(out)
                        out.flush()
                    }
                }
                if (isMeaningfulSaveFile(tmpFile)) {
                    if (console == ConsoleType.GBA) {
                        val tmpSectors = countGen3Sectors(tmpFile)
                        val localSectors = countGen3Sectors(localFile)
                        if (localSectors >= 14 && tmpSectors < 14) {
                            tmpFile.delete()
                            Log.w("CartridgeManager", "PROTECCIÓN: Se rechaza sobreescribir guardado GBA local válido ($localSectors sectores) con guardado remoto incompleto ($tmpSectors sectores)")
                            return false
                        }
                    }
                    if (localFile.exists() && isMeaningfulSaveFile(localFile)) {
                        try {
                            localFile.copyTo(File("${localFile.absolutePath}.bak"), overwrite = true)
                        } catch (_: Exception) {}
                    }
                    if (tmpFile.renameTo(localFile) || tmpFile.copyTo(localFile, overwrite = true).exists()) {
                        tmpFile.delete()
                        return true
                    }
                } else {
                    tmpFile.delete()
                    Log.w("CartridgeManager", "Remote save was uniform blank or corrupt; skipped local overwrite.")
                }
            }
            false
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private val KNOWN_ROM_EXTENSION_REGEX = Regex(
        "\\.(nds|dsi|ids|gba|gb|gbc|sfc|smc|nes|n64|z64|v64|iso|cso|chd|pbp|bin|3ds|cci|cia|cxi)$",
        RegexOption.IGNORE_CASE
    )

    private fun stripKnownRomExtension(name: String?): String? {
        if (name.isNullOrBlank()) return name
        return name.trim().replace(KNOWN_ROM_EXTENSION_REGEX, "")
    }

    fun getSaveFile(context: Context, title: String?, crc32: Long = 0L, romBaseName: String? = null): File {
        val cleanBase = stripKnownRomExtension(romBaseName)
        val cleanTitle = stripKnownRomExtension(title)
        val primarySafeName = if (!cleanBase.isNullOrBlank()) getSafeGameFileName(cleanBase) else getSafeGameFileName(cleanTitle)
        val file = File(getSavesDir(context), "${primarySafeName}.sav")
        if (!file.exists()) {
            val fallbackTitleFile = File(getSavesDir(context), "${getSafeGameFileName(cleanTitle)}.sav")
            if (fallbackTitleFile.exists() && fallbackTitleFile.length() > 0) {
                fallbackTitleFile.copyTo(file, overwrite = true)
            } else if (crc32 != 0L) {
                val legacySavCrc = File(getSavesDir(context), "sram_${crc32}.sav")
                val legacySrmCrc = File(getSavesDir(context), "sram_${crc32}.srm")
                if (legacySavCrc.exists() && legacySavCrc.length() > 0) {
                    legacySavCrc.copyTo(file, overwrite = true)
                } else if (legacySrmCrc.exists() && legacySrmCrc.length() > 0) {
                    legacySrmCrc.copyTo(file, overwrite = true)
                }
            }
        }
        return file
    }

    /**
     * Migrates legacy melonDS saves saved under files/saves/<game>.nds.sav (double extension),
     * files/running_disc.sav, files/running_game.sav, or files/<name>.sav into
     * files/saves/<game>.sav so per-game NDS saves never overwrite each other or mismatch PK-Vault.
     */
    fun migrateLegacyNdsSaveIfNeeded(
        context: Context,
        title: String?,
        crc32: Long = 0L,
        romBaseName: String? = null,
        romHeaderBytes: ByteArray? = null
    ): File {
        val cleanBase = stripKnownRomExtension(romBaseName)
        val cleanTitle = stripKnownRomExtension(title)
        val targetSav = getSaveFile(context, cleanTitle, crc32, cleanBase)
        if (targetSav.exists() && targetSav.length() > 0L) return targetSav

        val expectedGen = if (romHeaderBytes != null && romHeaderBytes.size >= 0x10) {
            val codePrefix = String(romHeaderBytes, 0x0C, 3, Charsets.US_ASCII).uppercase()
            when (codePrefix) {
                "IPK", "IPG" -> com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.GEN4_HGSS
                "ADA", "APA" -> com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.GEN4_DP
                "CPU" -> com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.GEN4_PT
                "IRB", "IRA" -> com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.GEN5_BW
                "IRE", "IRD" -> com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.GEN5_B2W2
                else -> com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.UNKNOWN
            }
        } else {
            val tl = (cleanTitle ?: cleanBase ?: "").lowercase()
            when {
                tl.contains("heart") || tl.contains("hearth") || tl.contains("soul") || tl.contains("plata soul") || tl.contains("oro heart") ->
                    com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.GEN4_HGSS
                tl.contains("platinum") || tl.contains("platino") ->
                    com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.GEN4_PT
                tl.contains("diamond") || tl.contains("diamante") || tl.contains("pearl") || tl.contains("perla") ->
                    com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.GEN4_DP
                tl.contains("black 2") || tl.contains("negro 2") || tl.contains("white 2") || tl.contains("blanco 2") ->
                    com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.GEN5_B2W2
                tl.contains("black") || tl.contains("negro") || tl.contains("white") || tl.contains("blanco") ->
                    com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.GEN5_BW
                else -> com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.UNKNOWN
            }
        }

        val savesDir = getSavesDir(context)
        val safePrimary = getSafeGameFileName(cleanBase ?: cleanTitle)
        val safeTitle = getSafeGameFileName(cleanTitle)
        val doubleExtCandidates = listOf(
            File(savesDir, "${safePrimary}.nds.sav"),
            File(savesDir, "${safePrimary}.dsi.sav"),
            File(savesDir, "${safePrimary}.ids.sav"),
            File(savesDir, "${safeTitle}.nds.sav")
        )
        val doubleExtPaths = doubleExtCandidates.map { it.absolutePath }.toSet()

        val candidates = (doubleExtCandidates + listOf(
            File(context.filesDir, "${safePrimary}.sav"),
            File(context.filesDir, "${safeTitle}.sav"),
            File(context.filesDir, "running_disc.sav"),
            File(context.filesDir, "running_game.sav")
        )).distinctBy { it.absolutePath }

        for (cand in candidates) {
            if (!cand.exists() || cand.length() <= 0L) continue
            if (cand.absolutePath == targetSav.absolutePath) continue
            val isGenericLegacy = cand.name == "running_disc.sav" || cand.name == "running_game.sav"
            val isDoubleExtInSavesDir = cand.absolutePath in doubleExtPaths
            if (isGenericLegacy && cand.length() >= 524_288L) {
                val detGen = runCatching {
                    com.retrosnes.emulator.pkvault.PkSaveEngine.detectGeneration(cand)
                }.getOrDefault(com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.UNKNOWN)
                // If both expectedGen and detGen are known Pokémon NDS saves, require exact match
                if (expectedGen != com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.UNKNOWN &&
                    detGen != com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.UNKNOWN &&
                    detGen != expectedGen
                ) {
                    continue
                }
            }
            try {
                targetSav.parentFile?.mkdirs()
                cand.copyTo(targetSav, overwrite = true)
                if (targetSav.exists() && targetSav.length() == cand.length()) {
                    Log.i("CartridgeManager", "Migrated legacy NDS save '${cand.absolutePath}' (${cand.length()}B) -> '${targetSav.absolutePath}'")
                    // Keep a safety backup next to target and remove shared/double-ext source so games don't clash or duplicate in PK-Vault
                    runCatching {
                        val legacyBak = File("${targetSav.absolutePath}.legacy.bak")
                        if (!legacyBak.exists()) cand.copyTo(legacyBak, overwrite = false)
                    }
                    if (isGenericLegacy || isDoubleExtInSavesDir) {
                        runCatching { cand.delete() }
                    }
                    syncSaveToExternalStorageAsync(context, ConsoleType.NDS, cleanTitle, targetSav, cleanBase)
                    break
                }
            } catch (e: Exception) {
                Log.w("CartridgeManager", "Failed migrating legacy NDS save ${cand.absolutePath}: ${e.message}")
            }
        }
        return targetSav
    }

    fun getPlayerTempSaveFile(context: Context, title: String?, romBaseName: String? = null, playerIndex: Int = 2): File {
        val baseKey = if (!romBaseName.isNullOrBlank()) romBaseName else title
        val safeName = getSafeGameFileName(baseKey)
        return File(getSavesDir(context), "${safeName}_p${playerIndex}_temp.sav")
    }

    fun getP2TempSaveFile(context: Context, title: String?, romBaseName: String? = null): File {
        return getPlayerTempSaveFile(context, title, romBaseName, 2)
    }

    fun preparePlayerClonedSave(context: Context, console: ConsoleType, title: String?, crc32: Long, romBaseName: String? = null, playerIndex: Int = 2): File {
        val original = getSaveFile(context, title, crc32, romBaseName)
        val pFile = getPlayerTempSaveFile(context, title, romBaseName, playerIndex)
        syncSaveFromExternalStorage(context, console, title, original, romBaseName)
        if (original.exists() && original.length() > 0) {
            original.copyTo(pFile, overwrite = true)
        } else {
            if (pFile.exists()) pFile.delete()
        }
        return pFile
    }

    fun prepareP2ClonedSave(context: Context, console: ConsoleType, title: String?, crc32: Long, romBaseName: String? = null): File {
        return preparePlayerClonedSave(context, console, title, crc32, romBaseName, 2)
    }

    fun cleanupPlayerTempSaves(context: Context, title: String?, romBaseName: String? = null) {
        for (p in 2..4) {
            val pFilePrimary = getPlayerTempSaveFile(context, title, romBaseName, p)
            if (pFilePrimary.exists()) {
                pFilePrimary.delete()
            }
            val pFileFallback = getPlayerTempSaveFile(context, title, null, p)
            if (pFileFallback.exists()) {
                pFileFallback.delete()
            }
        }
    }

    fun cleanupP2TempSave(context: Context, title: String?, romBaseName: String? = null) {
        cleanupPlayerTempSaves(context, title, romBaseName)
    }

    fun savePrintedImage(
        context: Context,
        console: ConsoleType,
        gameTitle: String?,
        pixels: IntArray,
        width: Int,
        height: Int
    ): String? {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return null
        return try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            val safeGame = getSafeGameFileName(gameTitle)
            val timestamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            var fileName = "${safeGame}_${timestamp}.jpg"
            var localFile = File(getSavesDir(context), fileName)
            var suffix = 1
            while (localFile.exists()) {
                fileName = "${safeGame}_${timestamp}_${suffix}.jpg"
                localFile = File(getSavesDir(context), fileName)
                suffix++
            }
            FileOutputStream(localFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                out.flush()
            }
            val savesDirDoc = ensureSavesFolder(context, console)
            if (savesDirDoc != null) {
                val docFile = savesDirDoc.createFile("image/jpeg", fileName)
                if (docFile != null) {
                    context.contentResolver.openOutputStream(docFile.uri, "wt")?.use { out ->
                        localFile.inputStream().use { input ->
                            input.copyTo(out)
                        }
                        out.flush()
                    }
                }
            }
            fileName
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }


    fun getSramFile(context: Context, crc32: Long): File {
        val savFile = File(getSavesDir(context), "sram_${crc32}.sav")
        val srmFile = File(getSavesDir(context), "sram_${crc32}.srm")
        if (!savFile.exists() && srmFile.exists()) {
            srmFile.copyTo(savFile, overwrite = true)
        }
        return savFile
    }

    fun getP2TempSramFile(context: Context, crc32: Long): File {
        return File(getSavesDir(context), "sram_link_p2_${crc32}.sav")
    }

    fun prepareP2ClonedSRAM(context: Context, crc32: Long): File {
        val original = getSramFile(context, crc32)
        val p2File = getP2TempSramFile(context, crc32)
        if (original.exists()) {
            original.copyTo(p2File, overwrite = true)
        } else {
            if (p2File.exists()) p2File.delete()
        }
        return p2File
    }

    fun autoSaveP2SRAM(context: Context, crc32: Long): Boolean {
        if (crc32 == 0L || !NativeCoreBridge.isLinkActive()) return false
        val file = getP2TempSramFile(context, crc32)
        return NativeCoreBridge.saveP2SRAM(file.absolutePath)
    }

    fun autoLoadP2SRAM(context: Context, crc32: Long): Boolean {
        if (crc32 == 0L || !NativeCoreBridge.isLinkActive()) return false
        val file = getP2TempSramFile(context, crc32)
        return if (file.exists()) {
            NativeCoreBridge.loadP2SRAM(file.absolutePath)
        } else false
    }

    fun cleanupP2TempSRAM(context: Context, crc32: Long) {
        val p2File = getP2TempSramFile(context, crc32)
        if (p2File.exists()) {
            p2File.delete()
        }
    }

    fun getStateFile(context: Context, crc32: Long, slot: Int = 0): File {
        return File(getSavesDir(context), "state_${crc32}_slot${slot}.bin")
    }

    fun getTempResumeStateFile(context: Context, crc32: Long): File {
        val dir = File(context.filesDir, "states")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "temp_resume_${crc32}.state")
    }

    fun clearAllTempResumeStates(context: Context) {
        runCatching {
            val dir = File(context.filesDir, "states")
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.startsWith("temp_resume_") && f.name.endsWith(".state")) {
                    f.delete()
                }
            }
        }
    }

    fun getStateThumbFile(context: Context, crc32: Long, slot: Int = 0): File {
        return File(getSavesDir(context), "state_${crc32}_slot${slot}.jpg")
    }

    fun setStateSlotTimestamp(context: Context, key: String, slot: Int, timeMs: Long) {
        getPrefs(context).edit().putLong("state_ts_${key}_slot$slot", timeMs).apply()
    }

    fun getStateSlotTimestamp(context: Context, key: String, slot: Int): Long {
        return getPrefs(context).getLong("state_ts_${key}_slot$slot", 0L)
    }

    fun saveStateThumbnailBitmap(context: Context, crc32: Long, slot: Int, bmp: Bitmap): Boolean {
        if (crc32 == 0L || bmp.isRecycled) return false
        return try {
            val file = getStateThumbFile(context, crc32, slot)
            val scaled = scaleDownCover(bmp, 160)
            FileOutputStream(file).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 78, fos)
                fos.flush()
            }
            if (scaled !== bmp) scaled.recycle()
            file.exists() && file.length() > 0L
        } catch (_: Throwable) {
            false
        }
    }

    fun captureStateThumbnailFromCore(context: Context, crc32: Long, slot: Int): Boolean {
        if (crc32 == 0L || !NativeCoreBridge.isRomLoaded()) return false
        return try {
            val w = NativeCoreBridge.getVideoWidth().coerceIn(160, 1024)
            val h = NativeCoreBridge.getVideoHeight().coerceIn(144, 1024)
            val pixels = IntArray(w * h)
            if (!NativeCoreBridge.getFramePixels(pixels)) return false
            val argb = IntArray(pixels.size)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = p and 0xFF
                val g = (p shr 8) and 0xFF
                val b = (p shr 16) and 0xFF
                argb[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            val bmp = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
            val ok = saveStateThumbnailBitmap(context, crc32, slot, bmp)
            bmp.recycle()
            ok
        } catch (_: Throwable) {
            false
        }
    }

    fun autoSaveSRAM(context: Context, console: ConsoleType, title: String?, crc32: Long, romBaseName: String? = null): Boolean {
        if (crc32 == 0L || !NativeCoreBridge.isRomLoaded()) return false
        val file = getSaveFile(context, title, crc32, romBaseName)
        if (file.exists() && isMeaningfulSaveFile(file)) {
            try {
                file.copyTo(File("${file.absolutePath}.bak"), overwrite = true)
            } catch (_: Exception) {}
        }
        val ok = NativeCoreBridge.saveSRAM(file.absolutePath)
        if (ok && isMeaningfulSaveFile(file)) {
            if (console == ConsoleType.GBA && countGen3Sectors(file) < 14) {
                val bak = File("${file.absolutePath}.bak")
                if (bak.exists() && countGen3Sectors(bak) >= 14) {
                    try { bak.copyTo(file, overwrite = true) } catch (_: Exception) {}
                    Log.w("CartridgeManager", "PROTECCIÓN: Save devuelto con sectores insuficientes, restaurado desde backup.")
                }
            }
            if (console == ConsoleType.PSP) {
                syncPspSavesToExternalAsync(context)
            } else {
                syncSaveToExternalStorageAsync(context, console, title, file, romBaseName)
            }
            return true
        }
        return false
    }

    fun autoLoadSRAM(context: Context, console: ConsoleType, title: String?, crc32: Long, romBaseName: String? = null): Boolean {
        if (crc32 == 0L || !NativeCoreBridge.isRomLoaded()) return false
        val file = getSaveFile(context, title, crc32, romBaseName)
        syncSaveFromExternalStorage(context, console, title, file, romBaseName)
        if (!isMeaningfulSaveFile(file) || (console == ConsoleType.GBA && countGen3Sectors(file) < 14)) {
            // Intento de auto-recuperación desde .bak
            val bak = File("${file.absolutePath}.bak")
            if (isMeaningfulSaveFile(bak) && (console != ConsoleType.GBA || countGen3Sectors(bak) >= 14)) {
                try {
                    bak.copyTo(file, overwrite = true)
                    Log.i("CartridgeManager", "Recovered save from .bak backup for $title (${countGen3Sectors(file)} sectors)")
                } catch (_: Exception) {}
            }
        }
        return if (isMeaningfulSaveFile(file)) {
            NativeCoreBridge.loadSRAM(file.absolutePath)
        } else false
    }

    fun autoSaveSRAM(context: Context, crc32: Long): Boolean {
        if (crc32 == 0L || !NativeCoreBridge.isRomLoaded()) return false
        val file = getSramFile(context, crc32)
        val ok = NativeCoreBridge.saveSRAM(file.absolutePath)
        return ok && isMeaningfulSaveFile(file)
    }

    fun autoLoadSRAM(context: Context, crc32: Long): Boolean {
        if (crc32 == 0L || !NativeCoreBridge.isRomLoaded()) return false
        val file = getSramFile(context, crc32)
        if (!isMeaningfulSaveFile(file)) {
            val bak = File("${file.absolutePath}.bak")
            if (isMeaningfulSaveFile(bak)) {
                try { bak.copyTo(file, overwrite = true) } catch (_: Exception) {}
            }
        }
        return if (isMeaningfulSaveFile(file)) {
            NativeCoreBridge.loadSRAM(file.absolutePath)
        } else false
    }

    fun quickSaveState(context: Context, crc32: Long, slot: Int = 0): Boolean {
        if (crc32 == 0L || !NativeCoreBridge.isRomLoaded()) return false
        val file = getStateFile(context, crc32, slot)
        return NativeCoreBridge.saveStateFile(file.absolutePath)
    }

    fun quickLoadState(context: Context, crc32: Long, slot: Int = 0): Boolean {
        if (crc32 == 0L || !NativeCoreBridge.isRomLoaded()) return false
        val file = getStateFile(context, crc32, slot)
        return if (file.exists()) {
            NativeCoreBridge.loadStateFile(file.absolutePath)
        } else false
    }

    fun captureCurrentGameCover(context: Context, crc32: Long, title: String? = null): Boolean {
        val w = NativeCoreBridge.getVideoWidth().coerceIn(160, 1024)
        val h = NativeCoreBridge.getVideoHeight().coerceIn(144, 1024)
        val pixels = IntArray(w * h)
        if (!NativeCoreBridge.getFramePixels(pixels)) return false
        return saveCoverFromPixels(context, crc32, title, pixels, w, h)
    }

    fun scaleDownCover(src: Bitmap, maxDim: Int = 128): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val aspect = w.toFloat() / h.toFloat()
        val targetW: Int
        val targetH: Int
        if (w >= h) {
            targetW = maxDim
            targetH = (maxDim / aspect).toInt().coerceAtLeast(1)
        } else {
            targetH = maxDim
            targetW = (maxDim * aspect).toInt().coerceAtLeast(1)
        }
        return Bitmap.createScaledBitmap(src, targetW, targetH, true)
    }

    private fun writeOptimizedCover(bmp: Bitmap, file: File) {
        val scaled = scaleDownCover(bmp, 192)
        FileOutputStream(file).use { fos ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, fos)
            fos.flush()
        }
        if (scaled != bmp) {
            scaled.recycle()
        }
    }

    fun saveCoverFromPixels(
        context: Context,
        crc32: Long,
        title: String? = null,
        pixels: IntArray,
        width: Int = 256,
        height: Int = 224
    ): Boolean {
        try {
            val argb = IntArray(pixels.size)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = p and 0xFF
                val g = (p shr 8) and 0xFF
                val b = (p shr 16) and 0xFF
                argb[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }

            val bmp = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)

            if (crc32 != 0L) {
                val fileCrc = getCoverFileByCRC(context, crc32)
                writeOptimizedCover(bmp, fileCrc)
            } else if (!title.isNullOrBlank()) {
                val fileTitle = getCoverFileByTitle(context, title)
                writeOptimizedCover(bmp, fileTitle)
            }

            bmp.recycle()
            clearCache()
            return true
        } catch (e: Exception) {
            e.printStackTrace()
            return false
        }
    }

    fun saveCoverBitmap(
        context: Context,
        crc32: Long,
        title: String? = null,
        bmp: Bitmap
    ): Boolean {
        return try {
            if (crc32 != 0L) {
                val fileCrc = getCoverFileByCRC(context, crc32)
                writeOptimizedCover(bmp, fileCrc)
            } else if (!title.isNullOrBlank()) {
                val fileTitle = getCoverFileByTitle(context, title)
                writeOptimizedCover(bmp, fileTitle)
            }
            clearCache()
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun decodeNdsBannerIcon(bannerData: ByteArray): Bitmap? {
        if (bannerData.size < 32 + 512 + 32) return null
        val iconDataOffset = 32
        val paletteOffset = 32 + 512

        val palette = IntArray(16)
        for (i in 0 until 16) {
            val cLo = bannerData[paletteOffset + i * 2].toInt() and 0xFF
            val cHi = bannerData[paletteOffset + i * 2 + 1].toInt() and 0xFF
            val raw = cLo or (cHi shl 8)
            if (i == 0) {
                palette[0] = Color.TRANSPARENT
            } else {
                val r5 = raw and 0x1F
                val g5 = (raw shr 5) and 0x1F
                val b5 = (raw shr 10) and 0x1F
                palette[i] = Color.rgb((r5 * 255) / 31, (g5 * 255) / 31, (b5 * 255) / 31)
            }
        }

        val pixels = IntArray(32 * 32)
        for (tileY in 0 until 4) {
            for (tileX in 0 until 4) {
                val tileIndex = tileY * 4 + tileX
                val tileBase = iconDataOffset + tileIndex * 32
                for (row in 0 until 8) {
                    val py = tileY * 8 + row
                    for (col in 0 until 4) {
                        val byteVal = bannerData[tileBase + row * 4 + col].toInt() and 0xFF
                        val pxLeft = tileX * 8 + col * 2
                        val p0 = byteVal and 0x0F
                        val p1 = (byteVal shr 4) and 0x0F
                        pixels[py * 32 + pxLeft] = palette[p0]
                        pixels[py * 32 + pxLeft + 1] = palette[p1]
                    }
                }
            }
        }

        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, 32, 0, 0, 32, 32)
        return bitmap
    }

    fun extractNdsIcon(context: Context, uri: Uri): Bitmap? {
        // Fast random-access seek via FileChannel (avoids reading megabytes sequentially via SAF skip)
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                    val fileSize = ch.size()
                    if (fileSize <= 512L + 576L) return null
                    val hdrBuf = java.nio.ByteBuffer.allocate(512)
                    var read = 0
                    ch.position(0L)
                    while (read < 512) {
                        val n = ch.read(hdrBuf)
                        if (n <= 0) return null
                        read += n
                    }
                    val header = hdrBuf.array()
                    val b0 = header[0x68].toInt() and 0xFF
                    val b1 = header[0x69].toInt() and 0xFF
                    val b2 = header[0x6A].toInt() and 0xFF
                    val b3 = header[0x6B].toInt() and 0xFF
                    val bannerOffset = (b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)).toLong() and 0xFFFFFFFFL
                    if (bannerOffset <= 512L || bannerOffset + 576L > fileSize) return null

                    ch.position(bannerOffset)
                    val bannerBuf = java.nio.ByteBuffer.allocate(576)
                    var bRead = 0
                    while (bRead < 576) {
                        val n = ch.read(bannerBuf)
                        if (n <= 0) return null
                        bRead += n
                    }
                    return decodeNdsBannerIcon(bannerBuf.array())
                }
            }
        } catch (_: Throwable) {
            // Fall through to stream fallback
        }

        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                extractNdsIcon(stream)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }


    fun extractNdsIcon(stream: java.io.InputStream): Bitmap? {
        return try {
            val header = ByteArray(512)
            var bytesRead = 0
            while (bytesRead < 512) {
                val r = stream.read(header, bytesRead, 512 - bytesRead)
                if (r <= 0) return null
                bytesRead += r
            }

            val b0 = header[0x68].toInt() and 0xFF
            val b1 = header[0x69].toInt() and 0xFF
            val b2 = header[0x6A].toInt() and 0xFF
            val b3 = header[0x6B].toInt() and 0xFF
            val bannerOffset = (b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)).toLong() and 0xFFFFFFFFL

            if (bannerOffset <= 512L || bannerOffset > 0x10000000L) {
                return null
            }

            var toSkip = bannerOffset - 512L
            while (toSkip > 0) {
                val skipped = stream.skip(toSkip)
                if (skipped <= 0) {
                    if (stream.read() == -1) return null
                    toSkip -= 1
                } else {
                    toSkip -= skipped
                }
            }

            val bannerData = ByteArray(32 + 512 + 32)
            var totalBannerRead = 0
            while (totalBannerRead < bannerData.size) {
                val r = stream.read(bannerData, totalBannerRead, bannerData.size - totalBannerRead)
                if (r <= 0) break
                totalBannerRead += r
            }
            if (totalBannerRead < bannerData.size) return null

            decodeNdsBannerIcon(bannerData)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }


    fun createNdsCartridgeCover(icon: Bitmap, title: String): Bitmap {
        val width = 320
        val height = 244
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)

        // Fondo elegante estilo pegatina Nintendo DS
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            Color.parseColor("#252730"), Color.parseColor("#121318"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // Marco sutil de la etiqueta
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = Color.parseColor("#3B3E4D")
        }
        canvas.drawRect(1.5f, 1.5f, width - 1.5f, height - 1.5f, borderPaint)

        // Dibujar el icono oficial original de DS escalado para cubrir todo el ancho sin dejar franjas grises
        val iconDst = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val iconPaint = Paint().apply {
            isFilterBitmap = false // Mantener los píxeles nítidos originales de DS
        }
        canvas.drawBitmap(icon, null, iconDst, iconPaint)

        return result
    }

    // -------------------------------------------------------------------------
    // Embedded Icon Extractors: Nintendo 3DS (SMDH / GameInfo) & PSP (ICON0.PNG)
    // -------------------------------------------------------------------------

    private fun readLe32(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 4 > b.size) return 0
        return (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun readLe64(b: ByteArray, off: Int): Long {
        if (off < 0 || off + 8 > b.size) return 0L
        val lo = readLe32(b, off).toLong() and 0xFFFFFFFFL
        val hi = readLe32(b, off + 4).toLong() and 0xFFFFFFFFL
        return lo or (hi shl 32)
    }

    internal fun rgb565ToArgb(rgb565: Int): Int {
        val r = ((rgb565 ushr 11) and 0x1F) * 255 / 31
        val g = ((rgb565 ushr 5) and 0x3F) * 255 / 63
        val b = (rgb565 and 0x1F) * 255 / 31
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Converts Azahar RF GameInfo.getIcon() packed RGB565 IntArray (1152 ints = 48x48 pixels) to ARGB.
     */
    internal fun decodeCitraIconIntArrayToArgb(iconInts: IntArray): IntArray? {
        if (iconInts.size < (48 * 48) / 2) return null
        val out = IntArray(48 * 48)
        for (i in 0 until (48 * 48) / 2) {
            val packed = iconInts[i]
            out[i * 2] = rgb565ToArgb(packed and 0xFFFF)
            out[i * 2 + 1] = rgb565ToArgb((packed ushr 16) and 0xFFFF)
        }
        return out
    }

    /**
     * Decodes a 48x48 tiled RGB565 SMDH large icon (Morton Z-order 6x6 grid of 8x8 tiles).
     */
    internal fun decodeSmdhLargeIconToArgb(smdhBytes: ByteArray, smdhStart: Int): IntArray? {
        val iconOffset = smdhStart + 0x24C0
        if (iconOffset < 0 || iconOffset + 4608 > smdhBytes.size) return null
        val pixels = IntArray(48 * 48)
        var nonBlack = 0
        for (ty in 0 until 6) {
            for (tx in 0 until 6) {
                val tileBase = iconOffset + ((ty * 6 + tx) * 128)
                for (t in 0 until 64) {
                    val px = tx * 8 + ((t and 1) or ((t and 4) shr 1) or ((t and 16) shr 2))
                    val py = ty * 8 + (((t and 2) shr 1) or ((t and 8) shr 2) or ((t and 32) shr 3))
                    val off = tileBase + t * 2
                    val raw = (smdhBytes[off].toInt() and 0xFF) or ((smdhBytes[off + 1].toInt() and 0xFF) shl 8)
                    val argb = rgb565ToArgb(raw)
                    if ((argb and 0x00FFFFFF) != 0) nonBlack++
                    pixels[py * 48 + px] = argb
                }
            }
        }
        return if (nonBlack > 8) pixels else null
    }

    /**
     * Scans a byte chunk (e.g., tail of a .cia file) for an embedded SMDH block and decodes its 48x48 icon.
     */
    internal fun findAndDecodeSmdhIconFromBytes(bytes: ByteArray): IntArray? {
        if (bytes.size < 0x36C0) return null
        val limit = bytes.size - 0x36C0
        var i = 0
        while (i <= limit) {
            if (bytes[i] == 0x53.toByte() && // 'S'
                bytes[i + 1] == 0x4D.toByte() && // 'M'
                bytes[i + 2] == 0x44.toByte() && // 'D'
                bytes[i + 3] == 0x48.toByte() && // 'H'
                bytes[i + 4] == 0x00.toByte() &&
                bytes[i + 5] == 0x00.toByte()
            ) {
                decodeSmdhLargeIconToArgb(bytes, i)?.let { return it }
            }
            i++
        }
        return null
    }

    /**
     * Extracts ICON0.PNG (or fallback PIC1.PNG) bytes from a PSP .pbp container.
     */
    internal fun extractPbpIconBytes(readAt: (offset: Long, len: Int) -> ByteArray?): ByteArray? {
        val header = readAt(0L, 40) ?: return null
        if (header.size < 40) return null
        if (header[0] != 0x00.toByte() || header[1] != 0x50.toByte() ||
            header[2] != 0x42.toByte() || header[3] != 0x50.toByte()
        ) return null
        // Prefer ICON0.PNG (0x0C..0x10), fallback PIC1.PNG (0x18..0x1C)
        for ((startIdx, endIdx) in arrayOf(0x0C to 0x10, 0x18 to 0x1C)) {
            val startOff = readLe32(header, startIdx).toLong() and 0xFFFFFFFFL
            val endOff = readLe32(header, endIdx).toLong() and 0xFFFFFFFFL
            val len = endOff - startOff
            if (startOff >= 40L && len in 64L..(2L * 1024L * 1024L)) {
                val data = readAt(startOff, len.toInt())
                if (data != null && data.size >= 8 &&
                    data[0] == 0x89.toByte() && data[1] == 0x50.toByte() &&
                    data[2] == 0x4E.toByte() && data[3] == 0x47.toByte()
                ) {
                    return data
                }
            }
        }
        return null
    }

    /**
     * Extracts PSP_GAME/ICON0.PNG (or fallback PIC1.PNG) from any ISO-9660 sector reader.
     */
    internal fun extractIso9660PspIconBytes(readSector: (lba: Long) -> ByteArray?): ByteArray? {
        val pvd = readSector(16L) ?: return null
        if (pvd.size < 200 || pvd[0].toInt() != 1 ||
            pvd[1] != 'C'.code.toByte() || pvd[2] != 'D'.code.toByte() ||
            pvd[3] != '0'.code.toByte() || pvd[4] != '0'.code.toByte() ||
            pvd[5] != '1'.code.toByte()
        ) return null

        val rootLba = readLe32(pvd, 156 + 2).toLong() and 0xFFFFFFFFL
        val rootSize = readLe32(pvd, 156 + 10)
        if (rootLba <= 0L || rootSize <= 0 || rootSize > 4 * 1024 * 1024) return null

        data class DirEntry(val lba: Long, val size: Int, val isDir: Boolean, val name: String)

        fun readDirEntries(dirLba: Long, dirSize: Int): List<DirEntry> {
            val out = mutableListOf<DirEntry>()
            val numSectors = ((dirSize + 2047) / 2048).coerceIn(1, 64)
            var bytesConsumed = 0
            for (s in 0 until numSectors) {
                val sec = readSector(dirLba + s) ?: break
                var pos = 0
                while (pos < sec.size && bytesConsumed + pos < dirSize) {
                    val recLen = sec[pos].toInt() and 0xFF
                    if (recLen == 0) break
                    if (pos + 33 > sec.size || pos + recLen > sec.size) break
                    val eLba = readLe32(sec, pos + 2).toLong() and 0xFFFFFFFFL
                    val eSize = readLe32(sec, pos + 10)
                    val flags = sec[pos + 25].toInt() and 0xFF
                    val nameLen = sec[pos + 32].toInt() and 0xFF
                    if (nameLen > 0 && pos + 33 + nameLen <= sec.size) {
                        val rawName = String(sec, pos + 33, nameLen, Charsets.US_ASCII)
                        val cleanName = rawName.substringBefore(';').uppercase()
                        out.add(DirEntry(eLba, eSize, (flags and 0x02) != 0, cleanName))
                    }
                    pos += recLen
                }
                bytesConsumed += 2048
            }
            return out
        }

        val pspGameDir = readDirEntries(rootLba, rootSize).firstOrNull { it.isDir && it.name == "PSP_GAME" }
            ?: return null
        val gameEntries = readDirEntries(pspGameDir.lba, pspGameDir.size)
        val target = gameEntries.firstOrNull { !it.isDir && it.name == "ICON0.PNG" }
            ?: gameEntries.firstOrNull { !it.isDir && it.name == "PIC1.PNG" }
            ?: return null
        if (target.size !in 64..(2 * 1024 * 1024)) return null

        val result = ByteArray(target.size)
        var written = 0
        var secIdx = 0L
        while (written < target.size) {
            val sec = readSector(target.lba + secIdx) ?: return null
            val toCopy = minOf(2048, sec.size, target.size - written)
            System.arraycopy(sec, 0, result, written, toCopy)
            written += toCopy
            secIdx++
        }
        return result
    }

    /**
     * Extracts PSP_GAME/ICON0.PNG (or PIC1.PNG) from a compressed CISO (.cso) container.
     */
    internal fun extractCsoPspIconBytes(readAt: (offset: Long, len: Int) -> ByteArray?): ByteArray? {
        val header = readAt(0L, 24) ?: return null
        if (header.size < 24 ||
            header[0] != 'C'.code.toByte() || header[1] != 'I'.code.toByte() ||
            header[2] != 'S'.code.toByte() || header[3] != 'O'.code.toByte()
        ) return null

        val headerSize = readLe32(header, 4).let { if (it >= 24) it else 24 }
        val totalBytes = readLe64(header, 8)
        val blockSize = readLe32(header, 16)
        val align = (header[21].toInt() and 0xFF).coerceIn(0, 8)
        if (blockSize < 2048 || blockSize % 2048 != 0 || blockSize > 65536 || totalBytes <= 0L) return null
        val numBlocks = (totalBytes / blockSize).toInt()
        if (numBlocks <= 0 || numBlocks > 4_000_000) return null
        val sectorsPerBlock = blockSize / 2048

        val blockCache = object : LinkedHashMap<Int, ByteArray>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?): Boolean = size > 12
        }

        fun readBlock(blockIdx: Int): ByteArray? {
            if (blockIdx < 0 || blockIdx >= numBlocks) return null
            blockCache[blockIdx]?.let { return it }
            val pair = readAt(headerSize.toLong() + blockIdx.toLong() * 4L, 8) ?: return null
            if (pair.size < 8) return null
            val raw0 = readLe32(pair, 0)
            val raw1 = readLe32(pair, 4)
            val isPlain = (raw0 and -0x80000000) != 0
            val off0 = (raw0.toLong() and 0x7FFFFFFFL) shl align
            val off1 = (raw1.toLong() and 0x7FFFFFFFL) shl align
            val data = if (isPlain) {
                readAt(off0, blockSize) ?: return null
            } else {
                val compLen = (off1 - off0).toInt()
                if (compLen !in 1..(blockSize * 2)) return null
                val comp = readAt(off0, compLen) ?: return null
                val out = ByteArray(blockSize)
                val inflater = java.util.zip.Inflater(true)
                try {
                    inflater.setInput(comp)
                    var got = 0
                    while (got < blockSize && !inflater.finished()) {
                        val n = inflater.inflate(out, got, blockSize - got)
                        if (n <= 0) break
                        got += n
                    }
                    if (got < 1) return null
                } finally {
                    inflater.end()
                }
                out
            }
            blockCache[blockIdx] = data
            return data
        }

        return extractIso9660PspIconBytes { lba ->
            val blockIdx = (lba / sectorsPerBlock).toInt()
            val blk = readBlock(blockIdx) ?: return@extractIso9660PspIconBytes null
            if (sectorsPerBlock == 1) {
                blk
            } else {
                val subOff = ((lba % sectorsPerBlock).toInt()) * 2048
                if (subOff + 2048 > blk.size) null else blk.copyOfRange(subOff, subOff + 2048)
            }
        }
    }

    fun extractPspIcon(context: Context, uri: Uri, filename: String = ""): Bitmap? {
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                    val fileLen = runCatching { ch.size() }.getOrDefault(0L)
                    val readAt: (Long, Int) -> ByteArray? = { offset, len ->
                        if (offset < 0L || len <= 0 || (fileLen > 0L && offset >= fileLen)) {
                            null
                        } else {
                            val actual = if (fileLen > 0L) minOf(len.toLong(), fileLen - offset).toInt() else len
                            val buf = java.nio.ByteBuffer.allocate(actual)
                            var total = 0
                            while (total < actual) {
                                val r = ch.read(buf, offset + total)
                                if (r <= 0) break
                                total += r
                            }
                            if (total > 0) {
                                if (total == actual) buf.array() else buf.array().copyOf(total)
                            } else null
                        }
                    }

                    val lower = filename.lowercase()
                    val bytes = when {
                        lower.endsWith(".pbp") -> extractPbpIconBytes(readAt)
                        lower.endsWith(".cso") -> extractCsoPspIconBytes(readAt)
                        lower.endsWith(".iso") -> extractIso9660PspIconBytes { lba -> readAt(lba * 2048L, 2048) }
                        else -> extractPbpIconBytes(readAt)
                            ?: extractCsoPspIconBytes(readAt)
                            ?: extractIso9660PspIconBytes { lba -> readAt(lba * 2048L, 2048) }
                    } ?: return null

                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }
        } catch (e: Throwable) {
            Log.w("CartridgeManager", "extractPspIcon failed ($filename): ${e.message}")
            null
        }
    }

    fun extract3dsIcon(context: Context, uri: Uri, filename: String = ""): Bitmap? {
        return try {
            val isCia = com.retrosnes.emulator.core.AzaharRfEngine.isCiaFilename(filename)
            if (!isCia && com.retrosnes.emulator.core.AzaharRfEngine.initialize(context)) {
                val resolved = com.retrosnes.emulator.core.AzaharRfEngine.resolveNativeRomPath(context, uri)
                if (resolved != null) {
                    val (nativePath, pfd) = resolved
                    try {
                        org.citra.citra_emu.model.GameInfo(nativePath).use { gi ->
                            if (gi.pointer != 0L && gi.isValid()) {
                                val iconInts = gi.getIcon()
                                if (iconInts != null) {
                                    decodeCitraIconIntArrayToArgb(iconInts)?.let { argb ->
                                        return Bitmap.createBitmap(argb, 48, 48, Bitmap.Config.ARGB_8888)
                                    }
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        Log.w("CartridgeManager", "GameInfo icon failed ($filename): ${t.message}")
                    } finally {
                        runCatching { pfd?.close() }
                    }
                }
            }

            // Pure-Kotlin SMDH fallback (works for .cia and any container storing an uncompressed SMDH block in tail)
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                    val sz = ch.size()
                    if (sz < 0x36C0L) return null
                    val scanLen = minOf(sz, 0x20000L).toInt()
                    val buf = java.nio.ByteBuffer.allocate(scanLen)
                    ch.read(buf, sz - scanLen)
                    val argb = findAndDecodeSmdhIconFromBytes(buf.array()) ?: return null
                    Bitmap.createBitmap(argb, 48, 48, Bitmap.Config.ARGB_8888)
                }
            }
        } catch (t: Throwable) {
            Log.w("CartridgeManager", "extract3dsIcon failed ($filename): ${t.message}")
            null
        }
    }

    fun create3dsCartridgeCover(icon: Bitmap, title: String): Bitmap {
        val width = 256
        val height = 256
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                Color.parseColor("#252730"), Color.parseColor("#121318"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(icon, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), iconPaint)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.parseColor("#3B3E4D")
        }
        canvas.drawRect(1.5f, 1.5f, width - 1.5f, height - 1.5f, borderPaint)
        return result
    }

    fun createPspCartridgeCover(icon: Bitmap): Bitmap {
        val width = 288
        val height = 160
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.parseColor("#10141C"))
        val dstAspect = width.toFloat() / height.toFloat()
        val srcAspect = icon.width.toFloat() / icon.height.coerceAtLeast(1)
        val srcRect = if (srcAspect > dstAspect) {
            val cropW = (icon.height * dstAspect).toInt().coerceIn(1, icon.width)
            val left = (icon.width - cropW) / 2
            Rect(left, 0, left + cropW, icon.height)
        } else {
            val cropH = (icon.width / dstAspect).toInt().coerceIn(1, icon.height)
            val top = (icon.height - cropH) / 2
            Rect(0, top, icon.width, top + cropH)
        }
        canvas.drawBitmap(icon, srcRect, RectF(0f, 0f, width.toFloat(), height.toFloat()), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return result
    }

    fun tryAutoExtractEmbeddedCover(
        context: Context,
        console: ConsoleType,
        uri: Uri,
        filename: String,
        crc: Long,
        cleanTitle: String
    ): Boolean {
        val prefs = getPrefs(context)
        val verKey = "${console.id}_cover_version_$crc"
        val requiredVer = if (console == ConsoleType.PSP) 2 else 1
        if (hasCover(context, crc, cleanTitle) && isDownloadedCover(context, crc, cleanTitle)) return true
        if (hasCover(context, crc, cleanTitle) && prefs.getInt(verKey, 0) >= requiredVer) return true
        if (prefs.getBoolean("${console.id}_icon_missing_$crc", false)) return false

        val icon = when (console) {
            ConsoleType.NDS -> extractNdsIcon(context, uri)
            ConsoleType.PSP -> extractPspIcon(context, uri, filename)
            ConsoleType.N3DS -> extract3dsIcon(context, uri, filename)
            else -> null
        } ?: run {
            prefs.edit().putBoolean("${console.id}_icon_missing_$crc", true).apply()
            return false
        }

        val cover = when (console) {
            ConsoleType.NDS -> createNdsCartridgeCover(icon, cleanTitle)
            ConsoleType.PSP -> createPspCartridgeCover(icon)
            ConsoleType.N3DS -> create3dsCartridgeCover(icon, cleanTitle)
            else -> icon
        }
        val ok = saveCoverBitmap(context, crc, cleanTitle, cover)
        if (ok) {
            prefs.edit().putInt(verKey, requiredVer).apply()
        }
        if (cover !== icon) cover.recycle()
        icon.recycle()
        return ok
    }

    fun downloadN64Cover(title: String): Bitmap? = downloadConsoleCover(ConsoleType.N64, title)

    /**
     * Descarga la carátula oficial (Named_Boxarts) desde libretro-thumbnails para las 8 consolas.
     * Para GB/GBC intenta primero Nintendo_-_Game_Boy y luego Nintendo_-_Game_Boy_Color.
     */
    fun downloadConsoleCover(console: ConsoleType, title: String): Bitmap? {
        val repos = when (console) {
            ConsoleType.SNES -> listOf("Nintendo_-_Super_Nintendo_Entertainment_System")
            ConsoleType.NES -> listOf("Nintendo_-_Nintendo_Entertainment_System")
            ConsoleType.GB -> listOf("Nintendo_-_Game_Boy", "Nintendo_-_Game_Boy_Color")
            ConsoleType.GBA -> listOf("Nintendo_-_Game_Boy_Advance")
            ConsoleType.GENESIS -> listOf("Sega_-_Mega_Drive_-_Genesis")
            ConsoleType.PSX -> listOf("Sony_-_PlayStation")
            ConsoleType.N64 -> listOf("Nintendo_-_Nintendo_64")
            ConsoleType.NDS -> listOf("Nintendo_-_Nintendo_DS")
            ConsoleType.PSP -> listOf("Sony_-_PlayStation_Portable")
            ConsoleType.N3DS -> listOf("Nintendo_-_Nintendo_3DS")
        }

        val clean = title
            .replace(Regex("\\.(sfc|smc|fig|swc|nes|fds|gb|gbc|gba|md|gen|smd|bin|cue|chd|pbp|iso|cso|z64|n64|v64|nds|3ds|3dsx|cci|cxi|app|zcci|zcxi|z3dsx|bcci|bcxi|cia|zcia|bcia|elf|axf|zip|7z)$", RegexOption.IGNORE_CASE), "")
            .trim()
        val withoutTags = clean
            .replace(Regex("\\([^)]*\\)|\\[[^]]*]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

        val candidates = LinkedHashSet<String>()
        if (clean.isNotBlank()) candidates.add(clean)
        if (withoutTags.isNotBlank()) {
            candidates.add(withoutTags)
            candidates.add("$withoutTags (USA)")
            candidates.add("$withoutTags (Europe)")
            candidates.add("$withoutTags (USA, Europe)")
            candidates.add("$withoutTags (World)")
            candidates.add("$withoutTags (Spain)")
            candidates.add("$withoutTags (Japan)")
        }

        for (repo in repos) {
            for (cand in candidates) {
                var conn: java.net.HttpURLConnection? = null
                try {
                    val encoded = java.net.URLEncoder.encode(cand, "UTF-8")
                        .replace("+", "%20")
                        .replace("%26", "&")
                        .replace("%27", "'")
                        .replace("%2C", ",")
                        .replace("%28", "(")
                        .replace("%29", ")")
                    val url = java.net.URL("https://raw.githubusercontent.com/libretro-thumbnails/$repo/master/Named_Boxarts/$encoded.png")
                    conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                        connectTimeout = 3500
                        readTimeout = 3500
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "SF-Pocket/1.0")
                    }
                    if (conn.responseCode == 200) {
                        conn.inputStream.use { stream ->
                            val rawBmp = BitmapFactory.decodeStream(stream)
                            if (rawBmp != null) return rawBmp
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { conn?.disconnect() } catch (_: Throwable) {}
                }
            }
        }
        return null
    }

    /**
     * Recorta los bordes y franjas laterales repetitivas de las cajas comerciales (libretro-thumbnails)
     * para dejar únicamente la ilustración/calcomanía limpia dentro de la pre-etiqueta de cada cartucho.
     */
    fun cropBoxartToSticker(console: ConsoleType, raw: Bitmap): Bitmap {
        val w = raw.width
        val h = raw.height
        if (w < 64 || h < 64) return raw

        fun stripDarkness(xStart: Int, xEnd: Int): Float {
            val stepX = ((xEnd - xStart) / 12).coerceAtLeast(1)
            val stepY = (h / 24).coerceAtLeast(1)
            var sumLum = 0f
            var count = 0
            var y = (h * 0.1f).toInt()
            while (y < (h * 0.9f).toInt()) {
                var x = xStart.coerceIn(0, w - 1)
                while (x < xEnd.coerceIn(0, w)) {
                    val p = raw.getPixel(x, y)
                    val lum = 0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)
                    sumLum += lum
                    count++
                    x += stepX
                }
                y += stepY
            }
            return if (count > 0) sumLum / count else 128f
        }

        val (lPct, tPct, rPct, bPct) = when (console) {
            ConsoleType.SNES -> {
                if (w > h) {
                    val leftLum = stripDarkness(0, (w * 0.18f).toInt())
                    val rightLum = stripDarkness((w * 0.82f).toInt(), w)
                    if (leftLum <= rightLum) {
                        floatArrayOf(0.18f, 0.06f, 0.05f, 0.06f)
                    } else {
                        floatArrayOf(0.05f, 0.06f, 0.18f, 0.06f)
                    }
                } else {
                    floatArrayOf(0.06f, 0.06f, 0.06f, 0.06f)
                }
            }
            ConsoleType.NES -> floatArrayOf(0.07f, 0.10f, 0.07f, 0.10f)
            ConsoleType.GB -> floatArrayOf(0.17f, 0.04f, 0.04f, 0.04f)
            ConsoleType.GBA -> floatArrayOf(0.17f, 0.04f, 0.04f, 0.04f)
            ConsoleType.GENESIS -> floatArrayOf(0.07f, 0.12f, 0.07f, 0.08f)
            ConsoleType.PSX -> floatArrayOf(0.13f, 0.03f, 0.03f, 0.03f)
            ConsoleType.N64 -> {
                if (w > h) {
                    val leftLum = stripDarkness(0, (w * 0.17f).toInt())
                    val rightLum = stripDarkness((w * 0.83f).toInt(), w)
                    if (rightLum <= leftLum) {
                        floatArrayOf(0.05f, 0.06f, 0.17f, 0.06f)
                    } else {
                        floatArrayOf(0.17f, 0.06f, 0.05f, 0.06f)
                    }
                } else {
                    floatArrayOf(0.07f, 0.08f, 0.07f, 0.08f)
                }
            }
            ConsoleType.NDS -> floatArrayOf(0.14f, 0.03f, 0.03f, 0.03f)
            ConsoleType.PSP -> floatArrayOf(0.05f, 0.14f, 0.05f, 0.04f)
            ConsoleType.N3DS -> floatArrayOf(0.13f, 0.03f, 0.03f, 0.03f)
        }

        val cx = (w * lPct).toInt().coerceIn(0, w - 32)
        val cy = (h * tPct).toInt().coerceIn(0, h - 32)
        val cw = (w * (1f - lPct - rPct)).toInt().coerceIn(32, w - cx)
        val ch = (h * (1f - tPct - bPct)).toInt().coerceIn(32, h - cy)
        return Bitmap.createBitmap(raw, cx, cy, cw, ch)
    }

    private fun computeCenterCropSrcRect(srcW: Int, srcH: Int, dstW: Float, dstH: Float): Rect {
        val srcAspect = srcW.toFloat() / srcH.coerceAtLeast(1)
        val dstAspect = dstW / dstH.coerceAtLeast(1f)
        return if (srcAspect > dstAspect) {
            val cropW = (srcH * dstAspect).toInt().coerceIn(1, srcW)
            val left = (srcW - cropW) / 2
            Rect(left, 0, left + cropW, srcH)
        } else {
            val cropH = (srcW / dstAspect).toInt().coerceIn(1, srcH)
            val top = (srcH - cropH) / 2
            Rect(0, top, srcW, top + cropH)
        }
    }



    fun detectZipConsole(context: Context, uri: Uri): ConsoleType? {
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                java.util.zip.ZipInputStream(stream).use { zis ->
                    var entry = zis.nextEntry
                    var count = 0
                    while (entry != null && count < 15) {
                        val eName = entry.name.lowercase()
                        if (eName.endsWith(".smc") || eName.endsWith(".sfc") || eName.endsWith(".fig")) return ConsoleType.SNES
                        if (eName.endsWith(".nes") || eName.endsWith(".fds")) return ConsoleType.NES
                        if (eName.endsWith(".gb") || eName.endsWith(".gbc")) return ConsoleType.GB
                        if (eName.endsWith(".gba")) return ConsoleType.GBA
                        if (eName.endsWith(".md") || eName.endsWith(".gen") || eName.endsWith(".smd")) return ConsoleType.GENESIS
                        if (eName.endsWith(".z64") || eName.endsWith(".n64") || eName.endsWith(".v64")) return ConsoleType.N64
                        if (eName.endsWith(".nds")) return ConsoleType.NDS
                        count++
                        entry = zis.nextEntry
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }










    fun createN64CartridgeCover(title: String): Bitmap {
        val width = 360
        val height = 270
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)

        // Fondo degradado elegante gris oscuro / carbón N64
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            intArrayOf(Color.parseColor("#2C2E38"), Color.parseColor("#17181F"), Color.parseColor("#0F1014")),
            floatArrayOf(0f, 0.65f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 14f, 14f, bgPaint)

        // Textura sutil de líneas diagonales retro
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#10FFFFFF")
            strokeWidth = 1.5f
        }
        var lx = -height.toFloat()
        while (lx < width + height) {
            canvas.drawLine(lx, 0f, lx + height, height.toFloat(), linePaint)
            lx += 18f
        }

        // Borde elegante de pegatina N64
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.parseColor("#484C5C")
        }
        canvas.drawRoundRect(2f, 2f, width - 2f, height - 2f, 12f, 12f, borderPaint)

        // Franja superior clásica roja Nintendo
        val topBandH = 34f
        val topBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), 0f,
                Color.parseColor("#D32F2F"), Color.parseColor("#B71C1C"),
                Shader.TileMode.CLAMP
            )
        }
        val topBandPath = Path().apply {
            addRoundRect(RectF(3f, 3f, width - 3f, topBandH), floatArrayOf(10f, 10f, 10f, 10f, 0f, 0f, 0f, 0f), Path.Direction.CW)
        }
        canvas.drawPath(topBandPath, topBandPaint)

        // Texto SISTEMA 64 en la franja superior
        val n64TopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            setShadowLayer(2f, 1f, 1f, Color.parseColor("#80000000"))
        }
        canvas.drawText("SISTEMA 64", width / 2f, 23f, n64TopPaint)

        // Emblema icónico 3D "N" N64 en el centro
        val nSize = 76f
        val nLeft = (width - nSize) / 2f
        val nTop = 50f
        drawN64Emblem(canvas, nLeft, nTop, nSize)

        // Título del juego formateado
        val cleanTitle = title.replace(Regex("\\(.*\\)|\\[.*\\]"), "").trim()
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F5F5FA")
            textSize = if (cleanTitle.length > 20) 17f else 21f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            setShadowLayer(4f, 2f, 2f, Color.parseColor("#DD000000"))
        }

        // Si el título es largo, partir en dos líneas
        val words = cleanTitle.split(" ")
        if (words.size > 2 && cleanTitle.length > 18) {
            val mid = words.size / 2
            val line1 = words.subList(0, mid).joinToString(" ")
            val line2 = words.subList(mid, words.size).joinToString(" ")
            canvas.drawText(line1, width / 2f, 172f, titlePaint)
            canvas.drawText(line2, width / 2f, 198f, titlePaint)
        } else {
            canvas.drawText(cleanTitle, width / 2f, 185f, titlePaint)
        }

        // Franja inferior con sello oficial y código NUS
        val bottomBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#15161C")
        }
        val bottomRect = RectF(3f, height - 34f, width - 3f, height - 3f)
        val bottomPath = Path().apply {
            addRoundRect(bottomRect, floatArrayOf(0f, 0f, 0f, 0f, 10f, 10f, 10f, 10f), Path.Direction.CW)
        }
        canvas.drawPath(bottomPath, bottomBandPaint)

        val bottomTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8F94A6")
            textSize = 10f
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.LEFT
        }
        canvas.drawText("SF64-SYS", 16f, height - 14f, bottomTextPaint)

        val sealPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFD54F")
            textSize = 9.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText("★ SISTEMA 64 SEAL", width - 16f, height - 14f, sealPaint)

        return result
    }

    private fun drawN64Emblem(canvas: Canvas, x: Float, y: Float, size: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val w = size
        val h = size
        val cx = x + w / 2f
        val cy = y + h / 2f

        // Faceta Verde (Superior / Izquierda)
        p.color = Color.parseColor("#00C853")
        val pathGreen = Path().apply {
            moveTo(cx, y + 4f)
            lineTo(x + w * 0.88f, y + h * 0.26f)
            lineTo(cx, y + h * 0.52f)
            lineTo(x + w * 0.12f, y + h * 0.26f)
            close()
        }
        canvas.drawPath(pathGreen, p)

        // Faceta Azul (Inferior Izquierda)
        p.color = Color.parseColor("#2979FF")
        val pathBlue = Path().apply {
            moveTo(x + w * 0.12f, y + h * 0.26f)
            lineTo(cx, y + h * 0.52f)
            lineTo(cx, y + h - 4f)
            lineTo(x + w * 0.12f, y + h * 0.74f)
            close()
        }
        canvas.drawPath(pathBlue, p)

        // Faceta Roja (Inferior Derecha)
        p.color = Color.parseColor("#FF1744")
        val pathRed = Path().apply {
            moveTo(cx, y + h * 0.52f)
            lineTo(x + w * 0.88f, y + h * 0.26f)
            lineTo(x + w * 0.88f, y + h * 0.74f)
            lineTo(cx, y + h - 4f)
            close()
        }
        canvas.drawPath(pathRed, p)

        // Letra N en relieve central (Amarillo Dorado / Blanco)
        val textN = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFEA00")
            textSize = size * 0.46f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            setShadowLayer(3f, 1f, 1f, Color.parseColor("#80000000"))
        }
        canvas.drawText("N", cx, cy + size * 0.16f, textN)
    }

    private const val KEY_FAVORITES = "favorite_games_crc_set"

    fun isFavoriteGame(context: Context, console: ConsoleType, crc32: Long, title: String? = null): Boolean {
        val prefs = getPrefs(context)
        val set = prefs.getStringSet(KEY_FAVORITES, null) ?: return false
        if (crc32 != 0L && set.contains("${console.id}_$crc32")) return true
        if (!title.isNullOrBlank()) {
            val titleKey = "${console.id}_title_${sanitizeKey(title)}"
            if (set.contains(titleKey)) return true
            val fakeCrc = title.hashCode().toLong() and 0xFFFFFFFFL
            if (set.contains("${console.id}_$fakeCrc")) return true
        }
        return false
    }

    fun toggleFavoriteGame(context: Context, console: ConsoleType, crc32: Long, title: String? = null): Boolean {
        val prefs = getPrefs(context)
        val currentSet = prefs.getStringSet(KEY_FAVORITES, emptySet()) ?: emptySet()
        val set = HashSet(currentSet)
        val crcKey = if (crc32 != 0L) "${console.id}_$crc32" else null
        val titleKey = if (!title.isNullOrBlank()) "${console.id}_title_${sanitizeKey(title)}" else null
        val fakeCrcKey = if (!title.isNullOrBlank()) "${console.id}_${title.hashCode().toLong() and 0xFFFFFFFFL}" else null

        val isCurrentlyFav = (crcKey != null && set.contains(crcKey)) ||
                (titleKey != null && set.contains(titleKey)) ||
                (fakeCrcKey != null && set.contains(fakeCrcKey))

        val isNowFav = if (isCurrentlyFav) {
            if (crcKey != null) set.remove(crcKey)
            if (titleKey != null) set.remove(titleKey)
            if (fakeCrcKey != null) set.remove(fakeCrcKey)
            false
        } else {
            if (crcKey != null) set.add(crcKey)
            if (titleKey != null) set.add(titleKey)
            true
        }
        prefs.edit().putStringSet(KEY_FAVORITES, HashSet(set)).commit()
        clearCache()
        return isNowFav
    }

    fun isGoldThemeActive(context: Context, console: ConsoleType): Boolean {
        // Compatibilidad: la skin ya no fuerza oro, el oro es para favoritos
        return false
    }

    fun getCachedBitmap(crc32: Long, title: String?, console: ConsoleType, targetWidth: Int = 450, isGold: Boolean = false): Bitmap? {
        val cacheKey = "${console.id}_${crc32}_${sanitizeKey(title)}_${targetWidth}_gold$isGold"
        val cached = cartridgeCache.get(cacheKey)
        return if (cached != null && !cached.isRecycled) cached else null
    }

    fun getCachedBitmap(context: Context, crc32: Long, title: String?, console: ConsoleType, targetWidth: Int = 450): Bitmap? {
        val isGold = isFavoriteGame(context, console, crc32, title)
        return getCachedBitmap(crc32, title, console, targetWidth, isGold)
    }

    fun getCartridgeBitmap(
        context: Context,
        crc32: Long,
        title: String? = null,
        console: ConsoleType = ConsoleType.SNES,
        targetWidth: Int = 500,
        forceGold: Boolean? = null
    ): Bitmap {
        val isGold = forceGold ?: isFavoriteGame(context, console, crc32, title)
        val cacheKey = "${console.id}_${crc32}_${sanitizeKey(title)}_${targetWidth}_gold$isGold"
        cartridgeCache.get(cacheKey)?.let { if (!it.isRecycled) return it }

        val defRes = if (isGold) console.cartridgeGoldDefaultDrawable else console.cartridgeDefaultDrawable
        var coverFile = findCoverFile(context, crc32, title)
        if (coverFile == null) {
            val opt = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val raw = BitmapFactory.decodeResource(context.resources, defRes, opt)
                ?: return Bitmap.createBitmap(targetWidth, (targetWidth * 0.65f).toInt(), Bitmap.Config.RGB_565)
            val scaledH = (raw.height * targetWidth) / raw.width
            val res = Bitmap.createScaledBitmap(raw, targetWidth, scaledH, true)
            if (res != raw) raw.recycle()

            val illuminated = Bitmap.createBitmap(targetWidth, scaledH, Bitmap.Config.ARGB_8888)
            val c = Canvas(illuminated)
            val cm = ColorMatrix(floatArrayOf(
                0.92f, 0f, 0f, 0f, 18f,
                0f, 0.92f, 0f, 0f, 18f,
                0f, 0f, 0.92f, 0f, 18f,
                0f, 0f, 0f, 1f, 0f
            ))
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(cm)
            }
            c.drawBitmap(res, 0f, 0f, p)
            res.recycle()
            cartridgeCache.put(cacheKey, illuminated)
            return illuminated
        }

        // Cartucho base (oro si es favorito, o estándar) + portada del juego
        val opt = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val baseRaw = BitmapFactory.decodeResource(context.resources, defRes, opt)
            ?: return Bitmap.createBitmap(targetWidth, (targetWidth * 0.65f).toInt(), Bitmap.Config.RGB_565)
        val scaledH = (baseRaw.height * targetWidth) / baseRaw.width
        val result = Bitmap.createBitmap(targetWidth, scaledH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)

        // Filtro de iluminación suave: suaviza trazos negros profundos y eleva el brillo sin quemar
        val cm = ColorMatrix(floatArrayOf(
            0.92f, 0f, 0f, 0f, 18f,
            0f, 0.92f, 0f, 0f, 18f,
            0f, 0f, 0.92f, 0f, 18f,
            0f, 0f, 0f, 1f, 0f
        ))
        val cartridgePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }

        val baseScaled = Bitmap.createScaledBitmap(baseRaw, targetWidth, scaledH, true)
        canvas.drawBitmap(baseScaled, 0f, 0f, cartridgePaint)
        if (baseScaled != result) baseScaled.recycle()
        baseRaw.recycle()

        try {
            val coverBmp = BitmapFactory.decodeFile(coverFile.absolutePath)
            if (coverBmp != null) {
                val coords = console.chromaCoords
                val left = targetWidth * coords[0]
                val top = scaledH * coords[1]
                val right = targetWidth * coords[2]
                val bottom = scaledH * coords[3]

                val dstRect = RectF(left, top, right, bottom)
                // Micro-sangrado de 1.5px hacia afuera para encajar con el bisel del cartucho sin dejar bordes
                dstRect.inset(-1.5f, -1.5f)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

                canvas.save()
                if (console == ConsoleType.PSX) {
                    val cx = targetWidth * 0.4989f
                    val cy = scaledH * 0.4989f
                    val outerR = targetWidth * 0.4545f
                    val innerR = targetWidth * 0.1565f
                    val discPath = Path().apply {
                        fillType = Path.FillType.EVEN_ODD
                        addCircle(cx, cy, outerR, Path.Direction.CW)
                        addCircle(cx, cy, innerR, Path.Direction.CW)
                    }
                    canvas.clipPath(discPath)
                    canvas.clipRect(0f, scaledH * 0.2590f, targetWidth.toFloat(), scaledH.toFloat())
                    val coverRect = RectF(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
                    canvas.drawBitmap(coverBmp, null, coverRect, paint)
                } else if (console == ConsoleType.NDS) {
                    val cornerR = dstRect.width() * 0.035f
                    val notchW = dstRect.width() * 0.145f
                    val notchH = dstRect.height() * 0.115f
                    val ndsPath = Path().apply {
                        moveTo(dstRect.left + cornerR, dstRect.top)
                        lineTo(dstRect.right - cornerR, dstRect.top)
                        quadTo(dstRect.right, dstRect.top, dstRect.right, dstRect.top + cornerR)
                        lineTo(dstRect.right, dstRect.bottom - cornerR)
                        quadTo(dstRect.right, dstRect.bottom, dstRect.right - cornerR, dstRect.bottom)
                        lineTo(dstRect.left + notchW, dstRect.bottom)
                        lineTo(dstRect.left, dstRect.bottom - notchH)
                        lineTo(dstRect.left, dstRect.top + cornerR)
                        quadTo(dstRect.left, dstRect.top, dstRect.left + cornerR, dstRect.top)
                        close()
                    }
                    canvas.clipPath(ndsPath)
                    canvas.drawBitmap(coverBmp, null, dstRect, paint)
                } else if (console == ConsoleType.PSP) {
                    val cornerR = dstRect.height() * 0.085f
                    val umdPath = Path().apply {
                        addRoundRect(dstRect, cornerR, cornerR, Path.Direction.CW)
                    }
                    canvas.clipPath(umdPath)
                    canvas.drawBitmap(coverBmp, null, dstRect, paint)
                    // Subtle diagonal polycarbonate window gloss matching the UMD shell
                    val glossPath = Path().apply {
                        moveTo(dstRect.left, dstRect.top)
                        lineTo(dstRect.left + dstRect.width() * 0.28f, dstRect.top)
                        lineTo(dstRect.left + dstRect.width() * 0.13f, dstRect.bottom)
                        lineTo(dstRect.left, dstRect.bottom)
                        close()
                    }
                    val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(26, 255, 255, 255)
                    }
                    canvas.drawPath(glossPath, glossPaint)
                } else {
                    canvas.drawBitmap(coverBmp, null, dstRect, paint)
                }
                canvas.restore()
                coverBmp.recycle()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        cartridgeCache.put(cacheKey, result)
        return result
    }

    // Persistencia y escaneo de carpeta general de ROMs y por consola
    fun setMasterFolderUri(context: Context, uri: Uri) {
        val prefs = getPrefs(context)
        prefs.edit().putString(KEY_MASTER_FOLDER_URI, uri.toString()).commit()
        try {
            val masterDoc = DocumentFile.fromTreeUri(context, uri)
            if (masterDoc != null && masterDoc.exists() && masterDoc.canWrite()) {
                val savesDir = masterDoc.findFile("saves")?.takeIf { it.isDirectory }
                    ?: masterDoc.createDirectory("saves")
                if (savesDir != null && savesDir.exists()) {
                    for (c in ConsoleType.entries) {
                        val sub = savesDir.findFile(c.id)
                        if (sub == null || !sub.isDirectory) {
                            savesDir.createDirectory(c.id)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun getMasterFolderUri(context: Context): Uri? {
        val prefs = getPrefs(context)
        val str = prefs.getString(KEY_MASTER_FOLDER_URI, null)
        return if (str != null) Uri.parse(str) else null
    }

    fun setSavedFolderUri(context: Context, console: ConsoleType, uri: Uri) {
        val prefs = getPrefs(context)
        prefs.edit().putString("${KEY_FOLDER_URI}_${console.id}", uri.toString()).commit()
        ensureSavesFolder(context, console)
    }

    fun getSavedFolderUri(context: Context, console: ConsoleType): Uri? {
        val prefs = getPrefs(context)
        val str = prefs.getString("${KEY_FOLDER_URI}_${console.id}", null)
            ?: if (console == ConsoleType.SNES) prefs.getString(KEY_FOLDER_URI, null) else null
        return if (str != null) Uri.parse(str) else getMasterFolderUri(context)
    }

    internal val IGNORED_SCAN_DIRS = setOf(
        "saves", "states", "savestates", "shaders", "covers",
        "bios", "firmware", "system", "cache", "temp", "tmp",
        "logs", "log", "screenshots", "cheats", "pkvault",
        "android", "lost.dir"
    )

    private data class FastSafEntry(
        val docId: String,
        val uri: Uri,
        val name: String,
        val isDirectory: Boolean,
        val size: Long
    )

    private fun listSafChildrenFast(context: Context, treeUri: Uri, parentDocId: String): List<FastSafEntry>? {
        val childrenUri = try {
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        } catch (_: Throwable) {
            return null
        }
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        return try {
            val out = mutableListOf<FastSafEntry>()
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0 && !cursor.isNull(idIdx)) cursor.getString(idIdx) else continue
                    val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else continue
                    val mime = if (mimeIdx >= 0 && !cursor.isNull(mimeIdx)) cursor.getString(mimeIdx) else ""
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else -1L
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out.add(FastSafEntry(docId, docUri, name, isDir, size))
                }
            }
            out
        } catch (_: Throwable) {
            null
        }
    }

    fun scanMasterFolderForRoms(context: Context, masterUri: Uri): List<GameCartridge> {
        val list = mutableListOf<GameCartridge>()
        val savedGames = getSavedGames(context)
        val savedByUri = savedGames.associateBy { it.uriString }
        val savedByClean = savedGames.associateBy { "${it.console.id}_${sanitizeKey(it.title)}" }
        val is3dsSupported = com.retrosnes.emulator.core.AzaharRfEngine.isSupportedOnDevice(context)

        val extMap = mutableMapOf<String, ConsoleType>()
        for (c in ConsoleType.entries) {
            if (c == ConsoleType.N3DS && !is3dsSupported) continue
            for (ext in c.extensions) {
                extMap[ext.lowercase()] = c
            }
        }

        fun processEntry(entryUri: Uri, name: String, size: Long, parentDirLower: String) {
            val lower = name.lowercase().trim()
            val uriStr = entryUri.toString()
            val isArchive = lower.endsWith(".zip") || lower.endsWith(".7z")
            val matchedConsole = if (isArchive) {
                // Reutilizar consola de archivos comprimidos ya indexados (evita reabrir cientos de ZIPs)
                savedByUri[uriStr]?.console ?: detectZipConsole(context, entryUri) ?: return
            } else if (lower.endsWith(".chd") && parentDirLower.contains("psp")) {
                ConsoleType.PSP
            } else {
                extMap.entries.firstOrNull { lower.endsWith(it.key) }?.value ?: return
            }

            if (matchedConsole == ConsoleType.N3DS && !is3dsSupported) return
            if (matchedConsole == ConsoleType.PSX && !isValidPsxRomFile(size, name, lower)) return
            if (matchedConsole == ConsoleType.PSP && lower.endsWith(".pbp")) {
                if (lower.contains("update") || (size in 1 until (2 * 1024 * 1024L))) return
            }

            val cleanTitle = name.substringBeforeLast(".")
                .replace("_", " ")
                .replace(Regex("\\[.*?\\]|\\(.*?\\)"), "")
                .trim()

            val sanitized = sanitizeKey(cleanTitle)
            val known = savedByUri[uriStr] ?: savedByClean["${matchedConsole.id}_$sanitized"]
            val titleCrc = (cleanTitle.hashCode().toLong() and 0xFFFFFFFFL)
            val crc = if (matchedConsole == ConsoleType.PSX || matchedConsole == ConsoleType.PSP || matchedConsole == ConsoleType.N3DS) titleCrc else (known?.crc32 ?: titleCrc)

            // Iconos embebidos (NDS/PSP/3DS) se extraen perezosamente en segundo plano al abrir la Biblioteca
            list.add(GameCartridge(uriStr, cleanTitle, crc, matchedConsole))
        }

        try {
            val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(masterUri) }.getOrNull()
            if (rootDocId != null) {
                fun scanFast(parentDocId: String, parentDirLower: String, depth: Int) {
                    if (depth > 5) return
                    val children = listSafChildrenFast(context, masterUri, parentDocId) ?: return
                    for (entry in children) {
                        val lowerName = entry.name.lowercase().trim()
                        if (entry.isDirectory) {
                            if (lowerName.startsWith(".") || lowerName in IGNORED_SCAN_DIRS) continue
                            scanFast(entry.docId, lowerName, depth + 1)
                        } else {
                            processEntry(entry.uri, entry.name, entry.size, parentDirLower)
                        }
                    }
                }
                scanFast(rootDocId, "", 0)
            } else {
                val rootDoc = DocumentFile.fromTreeUri(context, masterUri) ?: return emptyList()
                fun scanFallback(dir: DocumentFile, depth: Int) {
                    if (depth > 5) return
                    val dirLower = dir.name?.lowercase()?.trim() ?: ""
                    val children = try { dir.listFiles() } catch (_: Exception) { emptyArray() }
                    for (f in children) {
                        val name = f.name ?: continue
                        val lower = name.lowercase().trim()
                        if (f.isDirectory) {
                            if (lower.startsWith(".") || lower in IGNORED_SCAN_DIRS) continue
                            scanFallback(f, depth + 1)
                        } else {
                            val sz = try { f.length() } catch (_: Exception) { -1L }
                            processEntry(f.uri, name, sz, dirLower)
                        }
                    }
                }
                scanFallback(rootDoc, 0)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return list
    }

    fun scanFolderForRoms(context: Context, folderUri: Uri, console: ConsoleType): List<GameCartridge> {
        if (console == ConsoleType.N3DS &&
            !com.retrosnes.emulator.core.AzaharRfEngine.isSupportedOnDevice(context)
        ) {
            return emptyList()
        }
        val list = mutableListOf<GameCartridge>()
        val savedGames = getSavedGames(context).filter { it.console == console }
        val savedByUri = savedGames.associateBy { it.uriString }
        val savedByClean = savedGames.associateBy { sanitizeKey(it.title) }
        val allowedExts = console.extensions

        fun processEntry(entryUri: Uri, name: String, size: Long) {
            val lower = name.lowercase().trim()
            if (!(allowedExts.any { lower.endsWith(it) } || (console == ConsoleType.PSP && lower.endsWith(".chd")))) {
                return
            }
            if (console == ConsoleType.PSX && !isValidPsxRomFile(size, name, lower)) return
            if (console == ConsoleType.PSP && lower.endsWith(".pbp")) {
                if (lower.contains("update") || (size in 1 until (2 * 1024 * 1024L))) return
            }
            val cleanTitle = name.substringBeforeLast(".")
                .replace("_", " ")
                .replace(Regex("\\[.*?\\]|\\(.*?\\)"), "")
                .trim()

            val uriStr = entryUri.toString()
            val sanitized = sanitizeKey(cleanTitle)
            val known = savedByUri[uriStr] ?: savedByClean[sanitized]
            val titleCrc = (cleanTitle.hashCode().toLong() and 0xFFFFFFFFL)
            // En PSX/PSP/3DS forzar CRC derivado del título para prevenir colisiones del archivo temporal
            val crc = if (console == ConsoleType.PSX || console == ConsoleType.PSP || console == ConsoleType.N3DS) titleCrc else (known?.crc32 ?: titleCrc)
            list.add(GameCartridge(uriStr, cleanTitle, crc, console))
        }

        try {
            val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(folderUri) }.getOrNull()
            if (rootDocId != null) {
                fun scanFast(parentDocId: String, depth: Int) {
                    if (depth > 5) return
                    val children = listSafChildrenFast(context, folderUri, parentDocId) ?: return
                    for (entry in children) {
                        val lowerName = entry.name.lowercase().trim()
                        if (entry.isDirectory) {
                            if (lowerName.startsWith(".") || lowerName in IGNORED_SCAN_DIRS) continue
                            scanFast(entry.docId, depth + 1)
                        } else {
                            processEntry(entry.uri, entry.name, entry.size)
                        }
                    }
                }
                scanFast(rootDocId, 0)
            } else {
                val rootDoc = DocumentFile.fromTreeUri(context, folderUri) ?: return emptyList()
                fun scanFallback(dir: DocumentFile, depth: Int) {
                    if (depth > 5) return
                    val children = try { dir.listFiles() } catch (_: Exception) { emptyArray() }
                    for (f in children) {
                        val name = f.name ?: continue
                        val lower = name.lowercase().trim()
                        if (f.isDirectory) {
                            if (lower.startsWith(".") || lower in IGNORED_SCAN_DIRS) continue
                            scanFallback(f, depth + 1)
                        } else {
                            val sz = try { f.length() } catch (_: Exception) { -1L }
                            processEntry(f.uri, name, sz)
                        }
                    }
                }
                scanFallback(rootDoc, 0)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return list
    }

    fun setLibraryGames(context: Context, games: List<GameCartridge>) {
        val prefs = getPrefs(context)
        val favSet = HashSet(prefs.getStringSet(KEY_FAVORITES, emptySet()) ?: emptySet())
        val seen = mutableSetOf<String>()
        val jsonArray = JSONArray()
        for (g in games) {
            val key = "${g.console.id}_${g.uriString}"
            if (seen.add(key)) {
                val obj = JSONObject().apply {
                    put("uri", g.uriString)
                    put("title", g.title)
                    put("crc32", g.crc32)
                    put("console", g.console.id)
                }
                jsonArray.put(obj)
                if (isFavoriteGame(context, g.console, g.crc32, g.title)) {
                    favSet.add("${g.console.id}_${g.crc32}")
                    favSet.add("${g.console.id}_title_${sanitizeKey(g.title)}")
                }
            }
        }
        prefs.edit()
            .putString(KEY_GAMES, jsonArray.toString())
            .putStringSet(KEY_FAVORITES, favSet)
            .commit()
    }

    fun addGamesToLibrary(context: Context, newGames: List<GameCartridge>) {
        if (newGames.isEmpty()) return
        val list = getSavedGames(context).toMutableList()
        val prefs = getPrefs(context)
        val favSet = HashSet(prefs.getStringSet(KEY_FAVORITES, emptySet()) ?: emptySet())
        var favModified = false

        val existingKeys = mutableSetOf<String>()
        val resultList = mutableListOf<GameCartridge>()

        for (g in newGames) {
            val key = "${g.console.id}_${g.uriString}"
            if (existingKeys.add(key)) {
                resultList.add(g)
                if (isFavoriteGame(context, g.console, g.crc32, g.title)) {
                    val crcKey = "${g.console.id}_${g.crc32}"
                    val titleKey = "${g.console.id}_title_${sanitizeKey(g.title)}"
                    favSet.add(crcKey)
                    favSet.add(titleKey)
                    favModified = true
                }
            }
        }

        for (g in list) {
            val key = "${g.console.id}_${g.uriString}"
            if (existingKeys.add(key)) {
                resultList.add(g)
            }
        }

        if (favModified) {
            prefs.edit().putStringSet(KEY_FAVORITES, favSet).commit()
        }

        val jsonArray = JSONArray()
        for (g in resultList) {
            val obj = JSONObject().apply {
                put("uri", g.uriString)
                put("title", g.title)
                put("crc32", g.crc32)
                put("console", g.console.id)
            }
            jsonArray.put(obj)
        }
        prefs.edit().putString(KEY_GAMES, jsonArray.toString()).commit()
    }

    fun addGameToLibrary(context: Context, game: GameCartridge) {
        if (game.crc32 != 0L && game.title.isNotBlank()) {
            val target = getCoverFileByCRC(context, game.crc32)
            if (!target.exists() || target.length() == 0L) {
                val prev = findCoverFile(context, 0L, game.title)
                if (prev != null && prev.exists() && prev.length() > 0L && prev.absolutePath != target.absolutePath) {
                    try {
                        prev.copyTo(target, overwrite = false)
                        if (isDownloadedCover(context, 0L, game.title)) {
                            markCoverAsDownloaded(context, game.crc32, game.title)
                        }
                        clearCache()
                    } catch (_: Throwable) {}
                }
            }
        }
        if (!hasCover(context, game.crc32, game.title)) {
            try {
                val uri = Uri.parse(game.uriString)
                when (game.console) {
                    ConsoleType.NDS -> {
                        val icon = extractNdsIcon(context, uri)
                        if (icon != null) {
                            val cover = createNdsCartridgeCover(icon, game.title)
                            saveCoverBitmap(context, game.crc32, game.title, cover)
                            cover.recycle()
                            icon.recycle()
                        }
                    }
                    ConsoleType.PSP, ConsoleType.N3DS -> {
                        tryAutoExtractEmbeddedCover(context, game.console, uri, game.title, game.crc32, game.title)
                    }
                    else -> {}
                }
            } catch (_: Exception) {}
        }

        val list = getSavedGames(context).toMutableList()
        list.removeAll { (it.crc32 == game.crc32 || it.uriString == game.uriString) && it.console == game.console }
        list.add(0, game)

        val prefs = getPrefs(context)

        // Si el juego estaba marcado como favorito por título o CRC previo, asegurar que su CRC real también quede en favoritos
        if (isFavoriteGame(context, game.console, game.crc32, game.title)) {
            val favSet = HashSet(prefs.getStringSet(KEY_FAVORITES, emptySet()) ?: emptySet())
            val crcKey = "${game.console.id}_${game.crc32}"
            val titleKey = "${game.console.id}_title_${sanitizeKey(game.title)}"
            favSet.add(crcKey)
            favSet.add(titleKey)
            prefs.edit().putStringSet(KEY_FAVORITES, favSet).commit()
        }

        val jsonArray = JSONArray()
        for (g in list) {
            val obj = JSONObject().apply {
                put("uri", g.uriString)
                put("title", g.title)
                put("crc32", g.crc32)
                put("console", g.console.id)
            }
            jsonArray.put(obj)
        }
        prefs.edit().putString(KEY_GAMES, jsonArray.toString()).commit()
    }

    fun getSavedGames(context: Context): List<GameCartridge> {
        val prefs = getPrefs(context)
        val jsonStr = prefs.getString(KEY_GAMES, null) ?: return emptyList()
        val list = mutableListOf<GameCartridge>()
        try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val consoleId = obj.optString("console", "snes")
                val console = ConsoleType.fromId(consoleId)
                val title = obj.getString("title")
                if (console == ConsoleType.PSX && isBogusPsxTitle(title)) {
                    continue
                }
                list.add(
                    GameCartridge(
                        obj.getString("uri"),
                        title,
                        obj.getLong("crc32"),
                        console
                    )
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return list
    }

    private const val KEY_RECENT_GAMES = "recent_played_games"
    private const val KEY_RECOMMENDED_DATE = "recommended_games_date"
    private const val KEY_RECOMMENDED_GAMES = "recommended_games_list"

    fun recordRecentGame(context: Context, game: GameCartridge) {
        val list = getRecentGames(context).toMutableList()
        list.removeAll { it.uriString == game.uriString || (it.crc32 == game.crc32 && it.console == game.console) }
        list.add(0, game)
        while (list.size > 9) {
            list.removeAt(list.size - 1)
        }
        val prefs = getPrefs(context)
        val arr = JSONArray()
        for (g in list) {
            val obj = JSONObject().apply {
                put("uri", g.uriString)
                put("title", g.title)
                put("crc32", g.crc32)
                put("console", g.console.id)
            }
            arr.put(obj)
        }
        prefs.edit().putString(KEY_RECENT_GAMES, arr.toString()).commit()
    }

    fun getRecentGames(context: Context): List<GameCartridge> {
        val prefs = getPrefs(context)
        val jsonStr = prefs.getString(KEY_RECENT_GAMES, null) ?: return emptyList()
        val list = mutableListOf<GameCartridge>()
        return try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val console = ConsoleType.fromId(obj.optString("console", "snes"))
                list.add(GameCartridge(obj.getString("uri"), obj.getString("title"), obj.getLong("crc32"), console))
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getDailyRecommendations(context: Context): List<GameCartridge> {
        val prefs = getPrefs(context)
        val todayStr = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val savedDate = prefs.getString(KEY_RECOMMENDED_DATE, null)
        val savedListJson = prefs.getString(KEY_RECOMMENDED_GAMES, null)

        if (todayStr == savedDate && !savedListJson.isNullOrBlank()) {
            try {
                val array = JSONArray(savedListJson)
                val list = mutableListOf<GameCartridge>()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val console = ConsoleType.fromId(obj.optString("console", "snes"))
                    list.add(GameCartridge(obj.getString("uri"), obj.getString("title"), obj.getLong("crc32"), console))
                }
                if (list.isNotEmpty()) return list
            } catch (_: Exception) {}
        }

        // Generate recommendations for today
        val allGames = getSavedGames(context)
        if (allGames.isEmpty()) return emptyList()

        val rand = java.util.Random(todayStr.hashCode().toLong())
        val shuffled = allGames.shuffled(rand)
        val picked = shuffled.take(9)

        val arr = JSONArray()
        for (g in picked) {
            val obj = JSONObject().apply {
                put("uri", g.uriString)
                put("title", g.title)
                put("crc32", g.crc32)
                put("console", g.console.id)
            }
            arr.put(obj)
        }
        prefs.edit()
            .putString(KEY_RECOMMENDED_DATE, todayStr)
            .putString(KEY_RECOMMENDED_GAMES, arr.toString())
            .commit()

        return picked
    }

    fun searchAllGames(context: Context, query: String): List<GameCartridge> {
        val cleanQuery = query.trim().lowercase()
        if (cleanQuery.isEmpty()) return emptyList()
        val all = getSavedGames(context)
        return all.filter { it.title.lowercase().contains(cleanQuery) }
    }
}
