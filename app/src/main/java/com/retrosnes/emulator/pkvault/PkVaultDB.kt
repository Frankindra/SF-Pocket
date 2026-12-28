package com.retrosnes.emulator.pkvault

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Modelo agnóstico universal de criatura Pokémon.
 * Permite representar e intercambiar datos de forma neutral entre Gen 1, Gen 2 y Gen 3.
 */
data class UniversalMonster(
    var id: Long = 0,
    var vaultBox: Int = 0,          // 0..9 (10 Cajas del Banco)
    var vaultSlot: Int = 0,         // 0..29 (30 Espacios por Caja)
    var nationalDex: Int = 1,       // 1..386
    var nickname: String = "",
    var level: Int = 5,
    var exp: Int = 0,
    var move1: Int = 0,
    var move2: Int = 0,
    var move3: Int = 0,
    var move4: Int = 0,
    var ivHp: Int = 15,             // 0..31
    var ivAtk: Int = 15,            // 0..31
    var ivDef: Int = 15,            // 0..31
    var ivSpd: Int = 15,            // 0..31
    var ivSpa: Int = 15,            // 0..31 (Especial en Gen 1/2)
    var ivSpdDef: Int = 15,         // 0..31 (Def. Especial en Gen 3)
    var isShiny: Boolean = false,
    var otName: String = "ENTRENADOR",
    var otId: Int = 12345,
    var sourceGen: Int = 1,         // 1, 2, 3, 4 o 5
    var rawGen3Bytes: ByteArray? = null, // 80 bytes originales para fidelidad total en Gen 3
    var rawNdsBytes: ByteArray? = null,  // 136 bytes PK4/PK5 descifrados para fidelidad total en NDS
    var raw3dsBytes: ByteArray? = null,  // 232 bytes PK6/PK7 descifrados para fidelidad total en 3DS
    var otSid: Int = 0,             // Secret ID (Gen 3/4/5/6/7)
    var abilityId: Int = 0,         // ID de habilidad (Gen 3..7)
    var formId: Int = 0,            // Forma alternativa (Gen 4..7)
    var heldItem: Int = 0,          // ID del objeto equipado (Gen 2..5)
    var pokeBall: Int = 4,          // 1=Master, 2=Ultra, 3=Great, 4=Poke, etc.
    var nature: Int = -1,           // 0..24 (-1 = derivada automáticamente de PID/EXP)
    var isEdited: Boolean = false,  // Marca si fue modificado en el Editor de PK-Vault
    var evHp: Int = 0,
    var evAtk: Int = 0,
    var evDef: Int = 0,
    var evSpd: Int = 0,
    var evSpa: Int = 0,
    var evSpdDef: Int = 0,
    var metYear: Int = 0,           // Año completo (ej. 2026), 0 = sin definir
    var metMonth: Int = 0,          // 1..12, 0 = sin definir
    var metDay: Int = 0,            // 1..31, 0 = sin definir
    var gender: Int = -1,           // -1 = auto, 0 = Macho, 1 = Hembra, 2 = Sin género
    var pokerus: Int = 0,           // 0x00 = Sano, (strain<<4)|dias = Activo, (strain<<4) = Curado
    var originGame: Int = 0,        // Juego de origen (ID oficial por generación)
    var language: Int = 0,          // 0 = auto, 1=JPN, 2=ENG, 3=FRE, 4=ITA, 5=GER, 7=SPA, 8=KOR
    var otGender: Int = 0,          // 0 = Macho, 1 = Hembra
    var metLocation: Int = 0        // ID del lugar de encuentro
) {
    val effectiveNature: Int
        get() = if (nature in 0..24) nature else ((exp.toLong() and 0xFFFFFFFFL) % 25L).toInt()
    val speciesName: String
        get() = PkSaveEngine.getSpeciesName(nationalDex)

    val displayName: String
        get() = if (nickname.isNotBlank()) nickname else speciesName

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UniversalMonster) return false
        if (id != 0L && other.id != 0L) return id == other.id
        return vaultBox == other.vaultBox && vaultSlot == other.vaultSlot &&
               nationalDex == other.nationalDex && otId == other.otId
    }

    override fun hashCode(): Int {
        return if (id != 0L) id.hashCode() else (31 * vaultBox + vaultSlot)
    }
}

/**
 * Almacenamiento persistente del Banco Pokémon (PK-Vault).
 * Base de datos SQLite independiente ("sfemu_pkvault.db").
 */
class PkVaultDB(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        const val DATABASE_NAME = "sfemu_pkvault.db"
        const val DATABASE_VERSION = 5

        const val TABLE_VAULT = "vault_monsters"
        const val COL_ID = "id"
        const val COL_VAULT_BOX = "vault_box"
        const val COL_VAULT_SLOT = "vault_slot"
        const val COL_NATIONAL_DEX = "national_dex"
        const val COL_NICKNAME = "nickname"
        const val COL_LEVEL = "level"
        const val COL_EXP = "exp"
        const val COL_MOVE1 = "move1"
        const val COL_MOVE2 = "move2"
        const val COL_MOVE3 = "move3"
        const val COL_MOVE4 = "move4"
        const val COL_IV_HP = "iv_hp"
        const val COL_IV_ATK = "iv_atk"
        const val COL_IV_DEF = "iv_def"
        const val COL_IV_SPD = "iv_spd"
        const val COL_IV_SPA = "iv_spa"
        const val COL_IV_SPD_DEF = "iv_spd_def"
        const val COL_IS_SHINY = "is_shiny"
        const val COL_OT_NAME = "ot_name"
        const val COL_OT_ID = "ot_id"
        const val COL_SOURCE_GEN = "source_gen"
        const val COL_RAW_GEN3_BYTES = "raw_gen3_bytes"
        const val COL_RAW_NDS_BYTES = "raw_nds_bytes"
        const val COL_RAW_3DS_BYTES = "raw_3ds_bytes"
        const val COL_OT_SID = "ot_sid"
        const val COL_ABILITY_ID = "ability_id"
        const val COL_FORM_ID = "form_id"
        const val COL_HELD_ITEM = "held_item"
        const val COL_POKE_BALL = "poke_ball"
        const val COL_NATURE = "nature"
        const val COL_IS_EDITED = "is_edited"
        const val COL_EV_HP = "ev_hp"
        const val COL_EV_ATK = "ev_atk"
        const val COL_EV_DEF = "ev_def"
        const val COL_EV_SPD = "ev_spd"
        const val COL_EV_SPA = "ev_spa"
        const val COL_EV_SPD_DEF = "ev_spd_def"
        const val COL_MET_YEAR = "met_year"
        const val COL_MET_MONTH = "met_month"
        const val COL_MET_DAY = "met_day"
        const val COL_GENDER = "gender"
        const val COL_POKERUS = "pokerus"
        const val COL_ORIGIN_GAME = "origin_game"
        const val COL_LANGUAGE = "language"
        const val COL_OT_GENDER = "ot_gender"
        const val COL_MET_LOCATION = "met_location"

        const val TOTAL_BOXES = 10
        const val SLOTS_PER_BOX = 30

        @Volatile
        private var instance: PkVaultDB? = null

        fun getInstance(context: Context): PkVaultDB {
            return instance ?: synchronized(this) {
                instance ?: PkVaultDB(context.applicationContext).also { instance = it }
            }
        }

        fun resetInstance() {
            synchronized(this) {
                runCatching { instance?.close() }
                instance = null
            }
        }
    }

    fun checkpointAndFlush() {
        runCatching {
            writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)?.use { c ->
                c.moveToFirst()
            }
        }
    }

    fun getTotalMonsterCount(): Int {
        return runCatching {
            readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_VAULT", null)?.use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            } ?: 0
        }.getOrDefault(0)
    }

    override fun onCreate(db: SQLiteDatabase) {
        val createSql = """
            CREATE TABLE IF NOT EXISTS $TABLE_VAULT (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_VAULT_BOX INTEGER NOT NULL,
                $COL_VAULT_SLOT INTEGER NOT NULL,
                $COL_NATIONAL_DEX INTEGER NOT NULL,
                $COL_NICKNAME TEXT NOT NULL,
                $COL_LEVEL INTEGER NOT NULL,
                $COL_EXP INTEGER NOT NULL,
                $COL_MOVE1 INTEGER,
                $COL_MOVE2 INTEGER,
                $COL_MOVE3 INTEGER,
                $COL_MOVE4 INTEGER,
                $COL_IV_HP INTEGER,
                $COL_IV_ATK INTEGER,
                $COL_IV_DEF INTEGER,
                $COL_IV_SPD INTEGER,
                $COL_IV_SPA INTEGER,
                $COL_IV_SPD_DEF INTEGER,
                $COL_IS_SHINY INTEGER NOT NULL,
                $COL_OT_NAME TEXT NOT NULL,
                $COL_OT_ID INTEGER NOT NULL,
                $COL_SOURCE_GEN INTEGER NOT NULL,
                $COL_RAW_GEN3_BYTES BLOB,
                $COL_RAW_NDS_BYTES BLOB,
                $COL_RAW_3DS_BYTES BLOB,
                $COL_OT_SID INTEGER DEFAULT 0,
                $COL_ABILITY_ID INTEGER DEFAULT 0,
                $COL_FORM_ID INTEGER DEFAULT 0,
                $COL_HELD_ITEM INTEGER DEFAULT 0,
                $COL_POKE_BALL INTEGER DEFAULT 4,
                $COL_NATURE INTEGER DEFAULT -1,
                $COL_IS_EDITED INTEGER DEFAULT 0,
                $COL_EV_HP INTEGER DEFAULT 0,
                $COL_EV_ATK INTEGER DEFAULT 0,
                $COL_EV_DEF INTEGER DEFAULT 0,
                $COL_EV_SPD INTEGER DEFAULT 0,
                $COL_EV_SPA INTEGER DEFAULT 0,
                $COL_EV_SPD_DEF INTEGER DEFAULT 0,
                $COL_MET_YEAR INTEGER DEFAULT 0,
                $COL_MET_MONTH INTEGER DEFAULT 0,
                $COL_MET_DAY INTEGER DEFAULT 0,
                $COL_GENDER INTEGER DEFAULT -1,
                $COL_POKERUS INTEGER DEFAULT 0,
                $COL_ORIGIN_GAME INTEGER DEFAULT 0,
                $COL_LANGUAGE INTEGER DEFAULT 0,
                $COL_OT_GENDER INTEGER DEFAULT 0,
                $COL_MET_LOCATION INTEGER DEFAULT 0,
                UNIQUE($COL_VAULT_BOX, $COL_VAULT_SLOT) ON CONFLICT REPLACE
            )
        """.trimIndent()
        db.execSQL(createSql)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_vault_box ON $TABLE_VAULT ($COL_VAULT_BOX, $COL_VAULT_SLOT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            val alterStmts = listOf(
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_HELD_ITEM INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_POKE_BALL INTEGER DEFAULT 4",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_NATURE INTEGER DEFAULT -1",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_IS_EDITED INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_EV_HP INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_EV_ATK INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_EV_DEF INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_EV_SPD INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_EV_SPA INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_EV_SPD_DEF INTEGER DEFAULT 0"
            )
            for (stmt in alterStmts) {
                runCatching { db.execSQL(stmt) }
            }
        }
        if (oldVersion < 3) {
            val alterV3 = listOf(
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_RAW_NDS_BYTES BLOB",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_OT_SID INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_ABILITY_ID INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_FORM_ID INTEGER DEFAULT 0"
            )
            for (stmt in alterV3) {
                runCatching { db.execSQL(stmt) }
            }
        }
        if (oldVersion < 4) {
            runCatching { db.execSQL("ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_RAW_3DS_BYTES BLOB") }
        }
        if (oldVersion < 5) {
            val alterV5 = listOf(
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_MET_YEAR INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_MET_MONTH INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_MET_DAY INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_GENDER INTEGER DEFAULT -1",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_POKERUS INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_ORIGIN_GAME INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_LANGUAGE INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_OT_GENDER INTEGER DEFAULT 0",
                "ALTER TABLE $TABLE_VAULT ADD COLUMN $COL_MET_LOCATION INTEGER DEFAULT 0"
            )
            for (stmt in alterV5) {
                runCatching { db.execSQL(stmt) }
            }
        }
    }

    fun getMonster(box: Int, slot: Int): UniversalMonster? {
        val db = readableDatabase
        val cursor = db.query(
            TABLE_VAULT, null,
            "$COL_VAULT_BOX = ? AND $COL_VAULT_SLOT = ?",
            arrayOf(box.toString(), slot.toString()),
            null, null, null, "1"
        )
        return cursor.use {
            if (it.moveToFirst()) cursorToMonster(it) else null
        }
    }

    fun getMonstersInBox(box: Int): Map<Int, UniversalMonster> {
        val db = readableDatabase
        val map = mutableMapOf<Int, UniversalMonster>()
        val cursor = db.query(
            TABLE_VAULT, null,
            "$COL_VAULT_BOX = ?",
            arrayOf(box.toString()),
            null, null, "$COL_VAULT_SLOT ASC"
        )
        cursor.use {
            while (it.moveToNext()) {
                val mon = cursorToMonster(it)
                map[mon.vaultSlot] = mon
            }
        }
        return map
    }

    fun countMonstersInBox(box: Int): Int {
        val db = readableDatabase
        val cursor = db.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_VAULT WHERE $COL_VAULT_BOX = ?",
            arrayOf(box.toString())
        )
        return cursor.use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    fun findFirstEmptySlot(box: Int): Int? {
        val occupied = getMonstersInBox(box).keys
        for (slot in 0 until SLOTS_PER_BOX) {
            if (!occupied.contains(slot)) return slot
        }
        return null
    }

    fun depositMonster(box: Int, slot: Int, monster: UniversalMonster): Boolean {
        monster.vaultBox = box
        monster.vaultSlot = slot
        return saveMonster(monster) > 0
    }

    fun saveMonster(monster: UniversalMonster): Long {
        val db = writableDatabase
        val values = ContentValues().apply {
            put(COL_VAULT_BOX, monster.vaultBox)
            put(COL_VAULT_SLOT, monster.vaultSlot)
            put(COL_NATIONAL_DEX, monster.nationalDex)
            put(COL_NICKNAME, monster.nickname)
            put(COL_LEVEL, monster.level)
            put(COL_EXP, monster.exp)
            put(COL_MOVE1, monster.move1)
            put(COL_MOVE2, monster.move2)
            put(COL_MOVE3, monster.move3)
            put(COL_MOVE4, monster.move4)
            put(COL_IV_HP, monster.ivHp)
            put(COL_IV_ATK, monster.ivAtk)
            put(COL_IV_DEF, monster.ivDef)
            put(COL_IV_SPD, monster.ivSpd)
            put(COL_IV_SPA, monster.ivSpa)
            put(COL_IV_SPD_DEF, monster.ivSpdDef)
            put(COL_IS_SHINY, if (monster.isShiny) 1 else 0)
            put(COL_OT_NAME, monster.otName)
            put(COL_OT_ID, monster.otId)
            put(COL_SOURCE_GEN, monster.sourceGen)
            put(COL_RAW_GEN3_BYTES, monster.rawGen3Bytes)
            put(COL_RAW_NDS_BYTES, monster.rawNdsBytes)
            put(COL_RAW_3DS_BYTES, monster.raw3dsBytes)
            put(COL_OT_SID, monster.otSid)
            put(COL_ABILITY_ID, monster.abilityId)
            put(COL_FORM_ID, monster.formId)
            put(COL_HELD_ITEM, monster.heldItem)
            put(COL_POKE_BALL, monster.pokeBall)
            put(COL_NATURE, monster.nature)
            put(COL_IS_EDITED, if (monster.isEdited) 1 else 0)
            put(COL_EV_HP, monster.evHp)
            put(COL_EV_ATK, monster.evAtk)
            put(COL_EV_DEF, monster.evDef)
            put(COL_EV_SPD, monster.evSpd)
            put(COL_EV_SPA, monster.evSpa)
            put(COL_EV_SPD_DEF, monster.evSpdDef)
            put(COL_MET_YEAR, monster.metYear)
            put(COL_MET_MONTH, monster.metMonth)
            put(COL_MET_DAY, monster.metDay)
            put(COL_GENDER, monster.gender)
            put(COL_POKERUS, monster.pokerus)
            put(COL_ORIGIN_GAME, monster.originGame)
            put(COL_LANGUAGE, monster.language)
            put(COL_OT_GENDER, monster.otGender)
            put(COL_MET_LOCATION, monster.metLocation)
        }
        val insertedId = db.insertWithOnConflict(TABLE_VAULT, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        monster.id = insertedId
        return insertedId
    }

    fun deleteMonster(box: Int, slot: Int): Boolean {
        val db = writableDatabase
        val rows = db.delete(
            TABLE_VAULT,
            "$COL_VAULT_BOX = ? AND $COL_VAULT_SLOT = ?",
            arrayOf(box.toString(), slot.toString())
        )
        return rows > 0
    }

    fun deleteMonsterById(id: Long): Boolean {
        val db = writableDatabase
        return db.delete(TABLE_VAULT, "$COL_ID = ?", arrayOf(id.toString())) > 0
    }

    fun swapOrMove(fromBox: Int, fromSlot: Int, toBox: Int, toSlot: Int): Boolean {
        val monA = getMonster(fromBox, fromSlot) ?: return false
        val monB = getMonster(toBox, toSlot)

        val db = writableDatabase
        db.beginTransaction()
        try {
            // Eliminar origen y destino
            db.delete(TABLE_VAULT, "$COL_VAULT_BOX = ? AND $COL_VAULT_SLOT = ?", arrayOf(fromBox.toString(), fromSlot.toString()))
            if (monB != null) {
                db.delete(TABLE_VAULT, "$COL_VAULT_BOX = ? AND $COL_VAULT_SLOT = ?", arrayOf(toBox.toString(), toSlot.toString()))
            }

            // Colocar A en toBox, toSlot
            monA.vaultBox = toBox
            monA.vaultSlot = toSlot
            saveMonster(monA)

            // Si había B, colocarlo en fromBox, fromSlot
            if (monB != null) {
                monB.vaultBox = fromBox
                monB.vaultSlot = fromSlot
                saveMonster(monB)
            }

            db.setTransactionSuccessful()
            return true
        } catch (_: Exception) {
            return false
        } finally {
            db.endTransaction()
        }
    }

    private fun cursorToMonster(c: android.database.Cursor): UniversalMonster {
        fun getIntSafe(col: String, def: Int): Int {
            val idx = c.getColumnIndex(col)
            return if (idx >= 0 && !c.isNull(idx)) c.getInt(idx) else def
        }
        return UniversalMonster(
            id = c.getLong(c.getColumnIndexOrThrow(COL_ID)),
            vaultBox = c.getInt(c.getColumnIndexOrThrow(COL_VAULT_BOX)),
            vaultSlot = c.getInt(c.getColumnIndexOrThrow(COL_VAULT_SLOT)),
            nationalDex = c.getInt(c.getColumnIndexOrThrow(COL_NATIONAL_DEX)),
            nickname = c.getString(c.getColumnIndexOrThrow(COL_NICKNAME)),
            level = c.getInt(c.getColumnIndexOrThrow(COL_LEVEL)),
            exp = c.getInt(c.getColumnIndexOrThrow(COL_EXP)),
            move1 = c.getInt(c.getColumnIndexOrThrow(COL_MOVE1)),
            move2 = c.getInt(c.getColumnIndexOrThrow(COL_MOVE2)),
            move3 = c.getInt(c.getColumnIndexOrThrow(COL_MOVE3)),
            move4 = c.getInt(c.getColumnIndexOrThrow(COL_MOVE4)),
            ivHp = c.getInt(c.getColumnIndexOrThrow(COL_IV_HP)),
            ivAtk = c.getInt(c.getColumnIndexOrThrow(COL_IV_ATK)),
            ivDef = c.getInt(c.getColumnIndexOrThrow(COL_IV_DEF)),
            ivSpd = c.getInt(c.getColumnIndexOrThrow(COL_IV_SPD)),
            ivSpa = c.getInt(c.getColumnIndexOrThrow(COL_IV_SPA)),
            ivSpdDef = c.getInt(c.getColumnIndexOrThrow(COL_IV_SPD_DEF)),
            isShiny = c.getInt(c.getColumnIndexOrThrow(COL_IS_SHINY)) == 1,
            otName = c.getString(c.getColumnIndexOrThrow(COL_OT_NAME)),
            otId = c.getInt(c.getColumnIndexOrThrow(COL_OT_ID)),
            sourceGen = c.getInt(c.getColumnIndexOrThrow(COL_SOURCE_GEN)),
            rawGen3Bytes = c.getBlob(c.getColumnIndexOrThrow(COL_RAW_GEN3_BYTES)),
            rawNdsBytes = c.getColumnIndex(COL_RAW_NDS_BYTES).let { idx ->
                if (idx >= 0 && !c.isNull(idx)) c.getBlob(idx) else null
            },
            raw3dsBytes = c.getColumnIndex(COL_RAW_3DS_BYTES).let { idx ->
                if (idx >= 0 && !c.isNull(idx)) c.getBlob(idx) else null
            },
            otSid = getIntSafe(COL_OT_SID, 0),
            abilityId = getIntSafe(COL_ABILITY_ID, 0),
            formId = getIntSafe(COL_FORM_ID, 0),
            heldItem = getIntSafe(COL_HELD_ITEM, 0),
            pokeBall = getIntSafe(COL_POKE_BALL, 4).coerceIn(1, 26),
            nature = getIntSafe(COL_NATURE, -1),
            isEdited = getIntSafe(COL_IS_EDITED, 0) == 1,
            evHp = getIntSafe(COL_EV_HP, 0),
            evAtk = getIntSafe(COL_EV_ATK, 0),
            evDef = getIntSafe(COL_EV_DEF, 0),
            evSpd = getIntSafe(COL_EV_SPD, 0),
            evSpa = getIntSafe(COL_EV_SPA, 0),
            evSpdDef = getIntSafe(COL_EV_SPD_DEF, 0),
            metYear = getIntSafe(COL_MET_YEAR, 0),
            metMonth = getIntSafe(COL_MET_MONTH, 0),
            metDay = getIntSafe(COL_MET_DAY, 0),
            gender = getIntSafe(COL_GENDER, -1),
            pokerus = getIntSafe(COL_POKERUS, 0),
            originGame = getIntSafe(COL_ORIGIN_GAME, 0),
            language = getIntSafe(COL_LANGUAGE, 0),
            otGender = getIntSafe(COL_OT_GENDER, 0),
            metLocation = getIntSafe(COL_MET_LOCATION, 0)
        )
    }
}
