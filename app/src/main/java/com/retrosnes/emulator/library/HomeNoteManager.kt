package com.retrosnes.emulator.library

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class HomeNote(
    val id: String,
    val timestamp: Long,
    val filePath: String
)

object HomeNoteManager {
    private const val PREF_KEY = "home_doodle_notes_v1"
    private const val NOTE_DIR_NAME = "home_notes"

    private fun getDir(context: Context): File {
        val dir = File(context.filesDir, NOTE_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    @Synchronized
    fun saveNote(context: Context, bitmap: Bitmap): Boolean {
        try {
            val dir = getDir(context)
            val timestamp = System.currentTimeMillis()
            val id = "note_$timestamp"
            val file = File(dir, "$id.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
            }

            val list = getAllNotes(context).toMutableList()
            list.add(HomeNote(id, timestamp, file.absolutePath))
            persistList(context, list)
            return true
        } catch (_: Exception) {
            return false
        }
    }

    @Synchronized
    fun getAllNotes(context: Context): List<HomeNote> {
        val prefs = context.getSharedPreferences("retro_shelf_prefs", Context.MODE_PRIVATE)
        val raw = prefs.getString(PREF_KEY, null) ?: return emptyList()
        val list = mutableListOf<HomeNote>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val filePath = obj.optString("filePath")
                if (File(filePath).exists()) {
                    list.add(
                        HomeNote(
                            id = obj.optString("id"),
                            timestamp = obj.optLong("timestamp"),
                            filePath = filePath
                        )
                    )
                }
            }
        } catch (_: Exception) {}
        return list
    }

    @Synchronized
    fun deleteNote(context: Context, id: String) {
        val list = getAllNotes(context).toMutableList()
        val item = list.firstOrNull { it.id == id } ?: return
        try { File(item.filePath).delete() } catch (_: Exception) {}
        list.removeAll { it.id == id }
        persistList(context, list)
    }

    private fun persistList(context: Context, list: List<HomeNote>) {
        val arr = JSONArray()
        for (item in list) {
            val obj = JSONObject().apply {
                put("id", item.id)
                put("timestamp", item.timestamp)
                put("filePath", item.filePath)
            }
            arr.put(obj)
        }
        val prefs = context.getSharedPreferences("retro_shelf_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString(PREF_KEY, arr.toString()).apply()
    }
}
