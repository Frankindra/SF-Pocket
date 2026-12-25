package com.retrosnes.emulator.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class HomeCapture(
    val id: String,
    val title: String,
    val consoleId: String,
    val crc32: Long,
    val uriString: String,
    val timestamp: Long,
    val filePath: String
)

object HomeCaptureManager {
    private const val PREF_KEY = "home_screen_captures_v1"
    private const val MAX_CAPTURES = 15
    private const val CAPTURE_DIR_NAME = "home_captures"

    private fun getDir(context: Context): File {
        val dir = File(context.filesDir, CAPTURE_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun scaleDown(src: Bitmap, maxDim: Int = 360): Bitmap {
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

    @Synchronized
    fun saveCapture(
        context: Context,
        bitmap: Bitmap,
        title: String,
        consoleId: String,
        crc32: Long,
        uriString: String
    ): Boolean {
        try {
            val dir = getDir(context)
            val timestamp = System.currentTimeMillis()
            val id = "cap_$timestamp"
            val file = File(dir, "$id.jpg")
            val scaled = scaleDown(bitmap, 360)
            FileOutputStream(file).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                out.flush()
            }
            if (scaled != bitmap) {
                scaled.recycle()
            }

            val list = getAllCaptures(context).toMutableList()
            // Si excede el límite de 15, eliminar las más antiguas
            while (list.size >= MAX_CAPTURES) {
                val oldest = list.removeAt(0)
                try { File(oldest.filePath).delete() } catch (_: Exception) {}
            }

            list.add(HomeCapture(id, title, consoleId, crc32, uriString, timestamp, file.absolutePath))
            persistList(context, list)
            return true
        } catch (_: Exception) {
            return false
        }
    }

    @Synchronized
    fun getAllCaptures(context: Context): List<HomeCapture> {
        val prefs = context.getSharedPreferences("retro_shelf_prefs", Context.MODE_PRIVATE)
        val raw = prefs.getString(PREF_KEY, null) ?: return emptyList()
        val list = mutableListOf<HomeCapture>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val filePath = obj.optString("filePath")
                if (File(filePath).exists()) {
                    list.add(
                        HomeCapture(
                            id = obj.optString("id"),
                            title = obj.optString("title"),
                            consoleId = obj.optString("consoleId"),
                            crc32 = obj.optLong("crc32"),
                            uriString = obj.optString("uriString"),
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
    fun deleteCapture(context: Context, id: String) {
        val list = getAllCaptures(context).toMutableList()
        val item = list.firstOrNull { it.id == id } ?: return
        try { File(item.filePath).delete() } catch (_: Exception) {}
        list.removeAll { it.id == id }
        persistList(context, list)
    }

    fun loadCaptureBitmap(filePath: String): Bitmap? {
        return try {
            BitmapFactory.decodeFile(filePath)
        } catch (_: Exception) {
            null
        }
    }

    private fun persistList(context: Context, list: List<HomeCapture>) {
        val arr = JSONArray()
        for (item in list) {
            val obj = JSONObject().apply {
                put("id", item.id)
                put("title", item.title)
                put("consoleId", item.consoleId)
                put("crc32", item.crc32)
                put("uriString", item.uriString)
                put("timestamp", item.timestamp)
                put("filePath", item.filePath)
            }
            arr.put(obj)
        }
        val prefs = context.getSharedPreferences("retro_shelf_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString(PREF_KEY, arr.toString()).apply()
    }
}
