package com.retrosnes.emulator.library

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File

/**
 * Gestor de Caché Persistente Local (On-Demand + Offline) para RetroAchievements en SF-Pocket.
 *
 * Almacena únicamente los sets de logros descargados bajo demanda para los juegos de GB, GBC y GBA
 * del usuario en una base de datos SQLite ligera en `context.filesDir` (`sf_pocket_ra_cache.db`),
 * junto con la cola persistente de logros desbloqueados sin conexión pendientes de sincronizar.
 */
object OfflineVaultManager {
    private const val TAG = "OfflineVaultManager"
    private const val DB_FILE_NAME = "sf_pocket_ra_cache.db"
    private const val LEGACY_DB_V2 = "ra_offline_vault_v2.db"
    private const val LEGACY_DB_V1 = "ra_offline_vault.db"

    private val lock = Any()
    private var cachedDb: SQLiteDatabase? = null

    data class AchievementItem(
        val achId: Long,
        val title: String,
        val description: String,
        val points: Int,
        val badgeName: String,
        val memAddr: String
    )

    data class PendingUnlockEntry(
        val achId: Long,
        val gameId: Long,
        val hardcore: Boolean,
        val timestamp: Long
    )

    fun ensureDatabaseReadyAsync(context: Context) {
        Thread {
            ensureDatabaseReady(context)
        }.start()
    }

    fun ensureDatabaseReady(context: Context): Boolean {
        synchronized(lock) {
            try {
                // Limpiar bases de datos monolíticas heredadas si existieran
                File(context.filesDir, LEGACY_DB_V2).takeIf { it.exists() }?.delete()
                File(context.filesDir, LEGACY_DB_V1).takeIf { it.exists() }?.delete()
            } catch (_: Exception) {}

            return getDatabase(context) != null
        }
    }

    private fun getDatabase(context: Context): SQLiteDatabase? {
        synchronized(lock) {
            if (cachedDb != null && cachedDb!!.isOpen) {
                return cachedDb
            }
            return try {
                val dbFile = File(context.filesDir, DB_FILE_NAME)
                val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS games (
                        game_id INTEGER PRIMARY KEY,
                        console_id INTEGER NOT NULL,
                        title TEXT NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS hashes (
                        md5 TEXT PRIMARY KEY,
                        game_id INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS achievements (
                        ach_id INTEGER PRIMARY KEY,
                        game_id INTEGER NOT NULL,
                        title TEXT NOT NULL,
                        description TEXT NOT NULL,
                        points INTEGER NOT NULL,
                        badge_name TEXT NOT NULL,
                        mem_addr TEXT NOT NULL,
                        flags INTEGER NOT NULL DEFAULT 3
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pending_sync_queue (
                        ach_id INTEGER NOT NULL,
                        game_id INTEGER NOT NULL,
                        hardcore INTEGER NOT NULL,
                        timestamp INTEGER NOT NULL,
                        PRIMARY KEY (ach_id, hardcore)
                    )
                    """.trimIndent()
                )
                cachedDb = db
                db
            } catch (e: Exception) {
                Log.e(TAG, "Error abriendo o inicializando base de datos SQLite local: ${e.message}")
                null
            }
        }
    }

    /**
     * Guarda en la base de datos SQLite local el set de logros descargado bajo demanda para un juego.
     */
    fun cacheGameAchievementSet(
        context: Context,
        gameId: Long,
        consoleId: Int,
        title: String,
        md5: String?,
        achievements: List<com.retrosnes.emulator.library.AchievementItem>
    ) {
        if (gameId <= 0L) return
        val db = getDatabase(context) ?: return
        synchronized(lock) {
            try {
                db.beginTransaction()
                val now = System.currentTimeMillis()

                val gameValues = ContentValues().apply {
                    put("game_id", gameId)
                    put("console_id", consoleId)
                    put("title", title.trim())
                    put("updated_at", now)
                }
                db.insertWithOnConflict("games", null, gameValues, SQLiteDatabase.CONFLICT_REPLACE)

                if (!md5.isNullOrBlank()) {
                    val hashValues = ContentValues().apply {
                        put("md5", md5.trim().lowercase())
                        put("game_id", gameId)
                    }
                    db.insertWithOnConflict("hashes", null, hashValues, SQLiteDatabase.CONFLICT_REPLACE)
                }

                for (ach in achievements) {
                    if (ach.id <= 0L) continue
                    val achValues = ContentValues().apply {
                        put("ach_id", ach.id)
                        put("game_id", gameId)
                        put("title", ach.title)
                        put("description", ach.description)
                        put("points", ach.points)
                        put("badge_name", ach.badgeName)
                        put("mem_addr", ach.memAddr)
                        put("flags", 3)
                    }
                    db.insertWithOnConflict("achievements", null, achValues, SQLiteDatabase.CONFLICT_REPLACE)
                }

                db.setTransactionSuccessful()
                Log.i(TAG, "Cacheado set de logros on-demand en SQLite: gameId=$gameId ($title), ${achievements.size} logros")
            } catch (e: Exception) {
                Log.w(TAG, "Error guardando set de logros en SQLite: ${e.message}")
            } finally {
                try { db.endTransaction() } catch (_: Exception) {}
            }
        }
    }

    fun saveMd5Mapping(context: Context, md5: String, gameId: Long) {
        if (md5.isBlank() || gameId <= 0L) return
        val db = getDatabase(context) ?: return
        synchronized(lock) {
            try {
                val values = ContentValues().apply {
                    put("md5", md5.trim().lowercase())
                    put("game_id", gameId)
                }
                db.insertWithOnConflict("hashes", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            } catch (e: Exception) {
                Log.w(TAG, "Error guardando mapeo MD5: ${e.message}")
            }
        }
    }

    fun findGameIdByMd5(context: Context, md5: String): Long {
        if (md5.isBlank()) return 0L
        val db = getDatabase(context) ?: return 0L
        return try {
            db.rawQuery("SELECT game_id FROM hashes WHERE LOWER(md5) = LOWER(?) LIMIT 1", arrayOf(md5.trim())).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error buscando GameID por MD5 en caché: ${e.message}")
            0L
        }
    }

    fun findGameByTitle(context: Context, consoleId: Int, rawTitle: String): Pair<Long, String>? {
        if (rawTitle.isBlank()) return null
        val db = getDatabase(context) ?: return null
        val cleanTitle = cleanGameTitleForSearch(rawTitle)
        return try {
            db.rawQuery(
                "SELECT game_id, title FROM games WHERE console_id = ? AND LOWER(title) = LOWER(?) LIMIT 1",
                arrayOf(consoleId.toString(), cleanTitle)
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    return Pair(cursor.getLong(0), cursor.getString(1))
                }
            }

            db.rawQuery(
                "SELECT game_id, title FROM games WHERE console_id = ? AND LOWER(title) LIKE LOWER(?) LIMIT 1",
                arrayOf(consoleId.toString(), "%$cleanTitle%")
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    return Pair(cursor.getLong(0), cursor.getString(1))
                }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Error buscando juego por título en caché: ${e.message}")
            null
        }
    }

    fun getGameTitle(context: Context, gameId: Long): String? {
        if (gameId <= 0L) return null
        val db = getDatabase(context) ?: return null
        return try {
            db.rawQuery("SELECT title FROM games WHERE game_id = ? LIMIT 1", arrayOf(gameId.toString())).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getConsoleForGame(context: Context, gameId: Long): ConsoleType? {
        if (gameId <= 0L) return null
        val db = getDatabase(context) ?: return null
        return try {
            db.rawQuery("SELECT console_id FROM games WHERE game_id = ? LIMIT 1", arrayOf(gameId.toString())).use { cursor ->
                if (cursor.moveToFirst()) {
                    when (cursor.getInt(0)) {
                        1 -> ConsoleType.GENESIS
                        2 -> ConsoleType.N64
                        3 -> ConsoleType.SNES
                        4, 6 -> ConsoleType.GB
                        5 -> ConsoleType.GBA
                        7 -> ConsoleType.NES
                        12 -> ConsoleType.PSX
                        18 -> ConsoleType.NDS
                        41 -> ConsoleType.PSP
                        62 -> ConsoleType.N3DS
                        else -> null
                    }
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getAchievements(context: Context, gameId: Long): List<AchievementItem> {
        if (gameId <= 0L) return emptyList()
        val db = getDatabase(context) ?: return emptyList()
        val list = mutableListOf<AchievementItem>()
        try {
            db.rawQuery(
                "SELECT ach_id, title, description, points, badge_name, mem_addr FROM achievements WHERE game_id = ? AND flags = 3 ORDER BY ach_id ASC",
                arrayOf(gameId.toString())
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    list.add(
                        AchievementItem(
                            achId = cursor.getLong(0),
                            title = cursor.getString(1) ?: "Logro",
                            description = cursor.getString(2) ?: "",
                            points = cursor.getInt(3),
                            badgeName = cursor.getString(4) ?: "",
                            memAddr = cursor.getString(5) ?: ""
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error consultando logros en caché para gameId=$gameId: ${e.message}")
        }
        return list
    }

    /**
     * Encola un logro desbloqueado offline (o cuando falla la red) para sincronizarlo al reconectarse.
     */
    fun enqueuePendingUnlock(context: Context, gameId: Long, achId: Long, hardcore: Boolean) {
        if (achId <= 0L) return
        val db = getDatabase(context) ?: return
        synchronized(lock) {
            try {
                val values = ContentValues().apply {
                    put("ach_id", achId)
                    put("game_id", gameId)
                    put("hardcore", if (hardcore) 1 else 0)
                    put("timestamp", System.currentTimeMillis())
                }
                db.insertWithOnConflict("pending_sync_queue", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            } catch (e: Exception) {
                Log.w(TAG, "Error encolando logro pendiente $achId: ${e.message}")
            }
        }
    }

    fun getPendingUnlocks(context: Context): List<PendingUnlockEntry> {
        val db = getDatabase(context) ?: return emptyList()
        val list = mutableListOf<PendingUnlockEntry>()
        synchronized(lock) {
            try {
                db.rawQuery(
                    "SELECT ach_id, game_id, hardcore, timestamp FROM pending_sync_queue ORDER BY timestamp ASC",
                    null
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        list.add(
                            PendingUnlockEntry(
                                achId = cursor.getLong(0),
                                gameId = cursor.getLong(1),
                                hardcore = cursor.getInt(2) != 0,
                                timestamp = cursor.getLong(3)
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error leyendo cola de logros pendientes: ${e.message}")
            }
        }
        return list
    }

    fun removePendingUnlock(context: Context, achId: Long, hardcore: Boolean) {
        val db = getDatabase(context) ?: return
        synchronized(lock) {
            try {
                db.delete(
                    "pending_sync_queue",
                    "ach_id = ? AND hardcore = ?",
                    arrayOf(achId.toString(), if (hardcore) "1" else "0")
                )
            } catch (e: Exception) {
                Log.w(TAG, "Error eliminando logro pendiente $achId de la cola: ${e.message}")
            }
        }
    }

    private fun cleanGameTitleForSearch(title: String): String {
        return title
            .replace(Regex("""\s*\([^)]*\)"""), "")
            .replace(Regex("""\s*\[[^]]*\]"""), "")
            .replace(Regex("""\s*-\s*"""), " ")
            .replace(Regex("""[_.]+"""), " ")
            .trim()
    }
}
