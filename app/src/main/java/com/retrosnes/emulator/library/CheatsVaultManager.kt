package com.retrosnes.emulator.library

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/**
 * Gestor del Catálogo Completo de Cheats Oficiales de Libretro (GB / GBC / GBA).
 * Descomprime y consulta el almacén SQLite indexado (cheats_offline_vault.sqlite.gz).
 */
object CheatsVaultManager {
    private const val TAG = "CheatsVaultManager"
    private const val DB_FILE_NAME = "cheats_offline_vault_v3.db"
    private const val LEGACY_DB_FILE_NAME = "cheats_offline_vault_v2.db"
    private const val ASSET_NAME = "cheats_offline_vault.dbz"
    private const val MIN_EXPECTED_SIZE = 500 * 1024L

    private val isExtracting = AtomicBoolean(false)
    private val lock = Any()
    private var cachedDb: SQLiteDatabase? = null

    fun ensureDatabaseReadyAsync(context: Context) {
        val dbFile = File(context.filesDir, DB_FILE_NAME)
        if (dbFile.exists() && dbFile.length() >= MIN_EXPECTED_SIZE) {
            return
        }
        Thread {
            ensureDatabaseReady(context)
        }.start()
    }

    fun ensureDatabaseReady(context: Context): Boolean {
        try {
            val legacyFile = File(context.filesDir, LEGACY_DB_FILE_NAME)
            if (legacyFile.exists()) legacyFile.delete()
        } catch (_: Exception) {}
        val dbFile = File(context.filesDir, DB_FILE_NAME)
        if (dbFile.exists() && dbFile.length() >= MIN_EXPECTED_SIZE) {
            return true
        }

        synchronized(lock) {
            if (dbFile.exists() && dbFile.length() >= MIN_EXPECTED_SIZE) {
                return true
            }

            if (!isExtracting.compareAndSet(false, true)) {
                while (isExtracting.get()) {
                    try {
                        Thread.sleep(100)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                return dbFile.exists() && dbFile.length() >= MIN_EXPECTED_SIZE
            }

            try {
                Log.i(TAG, "Extrayendo base de datos oficial de cheats desde assets...")
                val tempFile = File(context.filesDir, "$DB_FILE_NAME.tmp")
                if (tempFile.exists()) tempFile.delete()

                val assetStream: InputStream? = try {
                    context.assets.open(ASSET_NAME)
                } catch (_: Exception) {
                    try { context.assets.open("cheats_offline_vault.sqlite.gz") } catch (_: Exception) { null }
                }
                if (assetStream != null) {
                    GZIPInputStream(assetStream).use { gzipIn ->
                        FileOutputStream(tempFile).use { out ->
                            val buffer = ByteArray(64 * 1024)
                            var read: Int
                            while (gzipIn.read(buffer).also { read = it } != -1) {
                                out.write(buffer, 0, read)
                            }
                            out.flush()
                        }
                    }
                } else {
                    // AAPT puede descomprimir *.gz a *.sqlite dentro del APK
                    context.assets.open("cheats_offline_vault.sqlite").use { rawIn ->
                        FileOutputStream(tempFile).use { out ->
                            val buffer = ByteArray(64 * 1024)
                            var read: Int
                            while (rawIn.read(buffer).also { read = it } != -1) {
                                out.write(buffer, 0, read)
                            }
                            out.flush()
                        }
                    }
                }

                if (tempFile.length() >= MIN_EXPECTED_SIZE) {
                    if (dbFile.exists()) dbFile.delete()
                    if (tempFile.renameTo(dbFile)) {
                        Log.i(TAG, "Base de datos de cheats lista (${dbFile.length() / (1024 * 1024)} MB).")
                        return true
                    }
                }
                return false
            } catch (e: Exception) {
                Log.e(TAG, "Error extrayendo base de datos de cheats", e)
                return false
            } finally {
                isExtracting.set(false)
            }
        }
    }

    private fun getReadableDb(context: Context): SQLiteDatabase? {
        synchronized(lock) {
            if (cachedDb != null && cachedDb!!.isOpen) {
                return cachedDb
            }
            if (!ensureDatabaseReady(context)) return null
            val dbFile = File(context.filesDir, DB_FILE_NAME)
            return try {
                cachedDb = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
                cachedDb
            } catch (e: Exception) {
                Log.e(TAG, "Error abriendo base de datos de cheats", e)
                null
            }
        }
    }

    private fun cleanTitle(raw: String): String {
        return raw.replace(Regex("""\s*\([^)]*\)|\s*\[[^\]]*\]"""), "").trim().lowercase()
    }

    fun getPresetsForGame(context: Context, console: ConsoleType, gameTitle: String): List<PresetCheat> {
        val db = getReadableDb(context) ?: return emptyList()
        val cName = console.name
        val clean = cleanTitle(gameTitle)
        if (clean.isBlank()) return emptyList()

        try {
            // 1. Búsqueda exacta por clean_title
            var gameId: Long = -1
            var cursor = db.rawQuery(
                "SELECT id FROM games WHERE console = ? AND clean_title = ? LIMIT 1",
                arrayOf(cName, clean)
            )
            if (cursor.moveToFirst()) {
                gameId = cursor.getLong(0)
            }
            cursor.close()

            // 2. Si no coincide exacto, búsqueda por LIKE
            if (gameId == -1L) {
                cursor = db.rawQuery(
                    "SELECT id FROM games WHERE console = ? AND (clean_title LIKE ? OR title LIKE ?) LIMIT 1",
                    arrayOf(cName, "%$clean%", "%$clean%")
                )
                if (cursor.moveToFirst()) {
                    gameId = cursor.getLong(0)
                }
                cursor.close()
            }

            // 3. Búsqueda por primera palabra significativa
            if (gameId == -1L) {
                val words = clean.split(" ", "_", "-").filter { it.length >= 4 }
                for (w in words) {
                    cursor = db.rawQuery(
                        "SELECT id FROM games WHERE console = ? AND (clean_title LIKE ? OR title LIKE ?) LIMIT 1",
                        arrayOf(cName, "%$w%", "%$w%")
                    )
                    if (cursor.moveToFirst()) {
                        gameId = cursor.getLong(0)
                        cursor.close()
                        break
                    }
                    cursor.close()
                }
            }

            if (gameId == -1L) return emptyList()

            // Obtener cheats para ese juego ordenados por prioridad
            val result = mutableListOf<PresetCheat>()
            val cCursor = db.rawQuery(
                "SELECT desc, code FROM cheats WHERE game_id = ? ORDER BY priority DESC, id ASC LIMIT 35",
                arrayOf(gameId.toString())
            )
            while (cCursor.moveToNext()) {
                val desc = cCursor.getString(0) ?: ""
                val code = cCursor.getString(1) ?: ""
                if (desc.isNotBlank() && code.isNotBlank()) {
                    val category = when {
                        desc.contains("life", ignoreCase = true) || desc.contains("vida", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Lives", "Vidas")
                        desc.contains("health", ignoreCase = true) || desc.contains("salud", ignoreCase = true) || desc.contains("invincib", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Health", "Salud")
                        desc.contains("money", ignoreCase = true) || desc.contains("dinero", ignoreCase = true) || desc.contains("rupee", ignoreCase = true) || desc.contains("gold", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Economy", "Economía")
                        desc.contains("ball", ignoreCase = true) || desc.contains("candy", ignoreCase = true) || desc.contains("item", ignoreCase = true) || desc.contains("objeto", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Items", "Objetos")
                        desc.contains("event", ignoreCase = true) || desc.contains("ticket", ignoreCase = true) || desc.contains("arceus", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Events", "Eventos")
                        desc.contains("wall", ignoreCase = true) || desc.contains("walk", ignoreCase = true) || desc.contains("jump", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Ability", "Habilidad")
                        else -> "General"
                    }
                    result.add(PresetCheat(desc, desc, code, category))
                }
            }
            cCursor.close()
            return result
        } catch (e: Exception) {
            Log.e(TAG, "Error consultando cheats para $gameTitle", e)
            return emptyList()
        }
    }

    fun searchPresets(context: Context, query: String, console: ConsoleType? = null): List<GameCheatsPreset> {
        val db = getReadableDb(context) ?: return emptyList()
        val q = query.trim().lowercase()
        val cName = console?.name

        try {
            val sql = if (cName != null) {
                if (q.isBlank()) "SELECT id, console, title FROM games WHERE console = ? LIMIT 50"
                else "SELECT id, console, title FROM games WHERE console = ? AND (clean_title LIKE ? OR title LIKE ?) LIMIT 50"
            } else {
                if (q.isBlank()) "SELECT id, console, title FROM games LIMIT 50"
                else "SELECT id, console, title FROM games WHERE (clean_title LIKE ? OR title LIKE ?) LIMIT 50"
            }

            val args = if (cName != null) {
                if (q.isBlank()) arrayOf(cName) else arrayOf(cName, "%$q%", "%$q%")
            } else {
                if (q.isBlank()) emptyArray() else arrayOf("%$q%", "%$q%")
            }

            val cursor = db.rawQuery(sql, args)
            val groups = mutableListOf<GameCheatsPreset>()

            while (cursor.moveToNext()) {
                val gId = cursor.getLong(0)
                val cStr = cursor.getString(1) ?: "GBA"
                val gTitle = cursor.getString(2) ?: ""
                val cType = try { ConsoleType.valueOf(cStr) } catch (_: Exception) { console ?: ConsoleType.GBA }

                val cheats = mutableListOf<PresetCheat>()
                val cCursor = db.rawQuery(
                    "SELECT desc, code FROM cheats WHERE game_id = ? ORDER BY priority DESC, id ASC LIMIT 25",
                    arrayOf(gId.toString())
                )
                while (cCursor.moveToNext()) {
                    val desc = cCursor.getString(0) ?: ""
                    val code = cCursor.getString(1) ?: ""
                    if (desc.isNotBlank() && code.isNotBlank()) {
                        val category = when {
                            desc.contains("life", ignoreCase = true) || desc.contains("vida", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Lives", "Vidas")
                            desc.contains("health", ignoreCase = true) || desc.contains("salud", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Health", "Salud")
                            desc.contains("money", ignoreCase = true) || desc.contains("dinero", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Economy", "Economía")
                            desc.contains("ball", ignoreCase = true) || desc.contains("candy", ignoreCase = true) || desc.contains("item", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Items", "Objetos")
                            desc.contains("event", ignoreCase = true) || desc.contains("ticket", ignoreCase = true) -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Events", "Eventos")
                            else -> "General"
                        }
                        cheats.add(PresetCheat(desc, desc, code, category))
                    }
                }
                cCursor.close()

                if (cheats.isNotEmpty()) {
                    groups.add(GameCheatsPreset(gTitle.lowercase(), cType, gTitle, cheats))
                }
            }
            cursor.close()
            return groups
        } catch (e: Exception) {
            Log.e(TAG, "Error buscando cheats para $query", e)
            return emptyList()
        }
    }
}
