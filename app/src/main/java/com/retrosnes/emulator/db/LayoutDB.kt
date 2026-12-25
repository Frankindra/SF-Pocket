package com.retrosnes.emulator.db

import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.retrosnes.emulator.library.ConsoleType
import com.retrosnes.emulator.ui.ScreenFormFactor

data class ControlBounds(
    var name: String,
    var xPercent: Float,     // 0.0 to 1.0 relative to screen width
    var yPercent: Float,     // 0.0 to 1.0 relative to screen height
    var widthPercent: Float, // 0.0 to 1.0
    var heightPercent: Float,// 0.0 to 1.0
    var alpha: Float = 0.85f
)

class LayoutDB(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        const val DATABASE_NAME = "controls_layout.db"
        const val DATABASE_VERSION = 6
        const val TABLE_LAYOUT = "layout"

        const val COL_CHECKSUM = "checksum"
        const val COL_ORIENTATION = "orientation" // Almacena ScreenFormFactor.dbKey (1..4)
        const val COL_NAME = "name"
        const val COL_X = "x"
        const val COL_Y = "y"
        const val COL_WIDTH = "width"
        const val COL_HEIGHT = "height"
        const val COL_ALPHA = "alpha"

        const val GLOBAL_CHECKSUM = 0L

        fun getConsoleBaseKey(console: ConsoleType, isAnalog: Boolean = false): Long {
            return when (console) {
                ConsoleType.SNES -> -100L
                ConsoleType.GB -> -200L
                ConsoleType.GBA -> -300L
                ConsoleType.NES -> -400L
                ConsoleType.GENESIS -> -500L
                ConsoleType.PSX -> if (isAnalog) -601L else -600L
                ConsoleType.N64 -> -700L
                ConsoleType.NDS -> -800L
                ConsoleType.PSP -> -900L
                ConsoleType.N3DS -> -1000L
            }
        }

        fun orientationToFormFactorKey(orientationOrKey: Int): Int {
            return when (orientationOrKey) {
                ScreenFormFactor.PORTRAIT_TALL.dbKey,
                ScreenFormFactor.SQUARE_COMPACT.dbKey,
                ScreenFormFactor.LANDSCAPE_STANDARD.dbKey,
                ScreenFormFactor.LANDSCAPE_WIDE.dbKey -> orientationOrKey
                Configuration.ORIENTATION_LANDSCAPE -> ScreenFormFactor.LANDSCAPE_WIDE.dbKey
                else -> ScreenFormFactor.PORTRAIT_TALL.dbKey
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        val createQuery = """
            CREATE TABLE $TABLE_LAYOUT (
                $COL_CHECKSUM INTEGER,
                $COL_ORIENTATION INTEGER,
                $COL_NAME TEXT,
                $COL_X REAL,
                $COL_Y REAL,
                $COL_WIDTH REAL,
                $COL_HEIGHT REAL,
                $COL_ALPHA REAL,
                PRIMARY KEY ($COL_CHECKSUM, $COL_ORIENTATION, $COL_NAME)
            )
        """.trimIndent()
        db.execSQL(createQuery)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_LAYOUT")
        onCreate(db)
    }

    fun getLayout(
        checksum: Long = GLOBAL_CHECKSUM,
        orientation: Int = ScreenFormFactor.PORTRAIT_TALL.dbKey,
        console: ConsoleType = ConsoleType.GBA,
        isAnalog: Boolean = false
    ): Map<String, ControlBounds> {
        val db = readableDatabase
        val map = mutableMapOf<String, ControlBounds>()
        val baseConsoleKey = getConsoleBaseKey(console, isAnalog)
        val profileKey = orientationToFormFactorKey(orientation)

        var cursor = db.query(
            TABLE_LAYOUT, null,
            "$COL_CHECKSUM = ? AND $COL_ORIENTATION = ?",
            arrayOf(baseConsoleKey.toString(), profileKey.toString()),
            null, null, null
        )

        if ((cursor == null || cursor.count == 0) && checksum != GLOBAL_CHECKSUM && checksum != baseConsoleKey) {
            cursor?.close()
            cursor = db.query(
                TABLE_LAYOUT, null,
                "$COL_CHECKSUM = ? AND $COL_ORIENTATION = ?",
                arrayOf(checksum.toString(), profileKey.toString()),
                null, null, null
            )
        }

        cursor?.let {
            while (it.moveToNext()) {
                val name = it.getString(it.getColumnIndexOrThrow(COL_NAME))
                val x = it.getFloat(it.getColumnIndexOrThrow(COL_X))
                val y = it.getFloat(it.getColumnIndexOrThrow(COL_Y))
                val w = it.getFloat(it.getColumnIndexOrThrow(COL_WIDTH))
                val h = it.getFloat(it.getColumnIndexOrThrow(COL_HEIGHT))
                val alpha = it.getFloat(it.getColumnIndexOrThrow(COL_ALPHA))
                map[name] = ControlBounds(name, x, y, w, h, alpha)
            }
            it.close()
        }
        return map
    }

    fun saveControl(
        checksum: Long = GLOBAL_CHECKSUM,
        orientation: Int = ScreenFormFactor.PORTRAIT_TALL.dbKey,
        bounds: ControlBounds,
        console: ConsoleType = ConsoleType.GBA,
        isAnalog: Boolean = false
    ) {
        val db = writableDatabase
        val effectiveChecksum = getConsoleBaseKey(console, isAnalog)
        val profileKey = orientationToFormFactorKey(orientation)

        val values = ContentValues().apply {
            put(COL_CHECKSUM, effectiveChecksum)
            put(COL_ORIENTATION, profileKey)
            put(COL_NAME, bounds.name)
            put(COL_X, bounds.xPercent)
            put(COL_Y, bounds.yPercent)
            put(COL_WIDTH, bounds.widthPercent)
            put(COL_HEIGHT, bounds.heightPercent)
            put(COL_ALPHA, bounds.alpha)
        }

        db.insertWithOnConflict(TABLE_LAYOUT, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun resetLayout(
        checksum: Long = GLOBAL_CHECKSUM,
        orientation: Int = ScreenFormFactor.PORTRAIT_TALL.dbKey,
        console: ConsoleType = ConsoleType.GBA,
        isAnalog: Boolean = false
    ) {
        val db = writableDatabase
        val effectiveChecksum = getConsoleBaseKey(console, isAnalog)
        val profileKey = orientationToFormFactorKey(orientation)
        db.delete(
            TABLE_LAYOUT,
            "$COL_CHECKSUM = ? AND $COL_ORIENTATION = ?",
            arrayOf(effectiveChecksum.toString(), profileKey.toString())
        )
    }
}
