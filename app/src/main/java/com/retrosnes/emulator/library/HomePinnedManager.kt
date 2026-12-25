package com.retrosnes.emulator.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import org.json.JSONArray
import org.json.JSONObject

object HomePinnedManager {
    private const val PREF_KEY = "home_pinned_games_v1"

    @Synchronized
    fun isPinned(context: Context, console: ConsoleType, crc32: Long, title: String): Boolean {
        return getAllPinned(context).any { it.console == console && it.crc32 == crc32 && it.title == title }
    }

    @Synchronized
    fun togglePinned(context: Context, game: GameCartridge): Boolean {
        val list = getAllPinned(context).toMutableList()
        val existingIndex = list.indexOfFirst { it.console == game.console && it.crc32 == game.crc32 && it.title == game.title }
        val willBePinned: Boolean
        if (existingIndex >= 0) {
            list.removeAt(existingIndex)
            willBePinned = false
        } else {
            list.add(game)
            willBePinned = true
        }
        persistList(context, list)
        return willBePinned
    }

    @Synchronized
    fun getAllPinned(context: Context): List<GameCartridge> {
        val prefs = context.getSharedPreferences("retro_shelf_prefs", Context.MODE_PRIVATE)
        val raw = prefs.getString(PREF_KEY, null) ?: return emptyList()
        val list = mutableListOf<GameCartridge>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val consoleStr = obj.optString("console")
                val console = ConsoleType.values().firstOrNull { it.name == consoleStr || it.id == consoleStr } ?: continue
                list.add(
                    GameCartridge(
                        uriString = obj.optString("uriString"),
                        title = obj.optString("title"),
                        crc32 = obj.optLong("crc32"),
                        console = console
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    private fun persistList(context: Context, list: List<GameCartridge>) {
        val arr = JSONArray()
        for (item in list) {
            val obj = JSONObject().apply {
                put("uriString", item.uriString)
                put("title", item.title)
                put("crc32", item.crc32)
                put("console", item.console.name)
            }
            arr.put(obj)
        }
        val prefs = context.getSharedPreferences("retro_shelf_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString(PREF_KEY, arr.toString()).apply()
    }

    /**
     * Genera un efecto de pegatina / sticker: Silueta recortada del cartucho con borde blanco grueso y sombra suave proyectada detrás
     */
    fun createStickerBitmap(src: Bitmap, strokeWidthPx: Float = 28f): Bitmap {
        val extraPadding = strokeWidthPx + 16f
        val w = (src.width + extraPadding * 2).toInt()
        val h = (src.height + extraPadding * 2).toInt()
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)

        // 1. Sombra exterior profunda proyectada detrás del borde blanco para que nunca se pierda en el fondo
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = PorterDuffColorFilter(Color.parseColor("#48090D16"), PorterDuff.Mode.SRC_IN)
        }
        val shadowRadius = strokeWidthPx + 4f
        val shadowSteps = 24
        for (i in 0 until shadowSteps) {
            val angle = i * (2.0 * Math.PI / shadowSteps)
            val dx = (shadowRadius * Math.cos(angle)).toFloat()
            val dy = (shadowRadius * Math.sin(angle)).toFloat() + 6f
            canvas.drawBitmap(src, extraPadding + dx, extraPadding + dy, shadowPaint)
        }

        // 2. Trazo blanco ultra grueso y sólido troquelado alrededor de la silueta
        val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
        }
        val radii = floatArrayOf(strokeWidthPx * 0.30f, strokeWidthPx * 0.60f, strokeWidthPx * 0.85f, strokeWidthPx)
        for (r in radii) {
            val steps = 28
            for (i in 0 until steps) {
                val angle = i * (2.0 * Math.PI / steps)
                val dx = (r * Math.cos(angle)).toFloat()
                val dy = (r * Math.sin(angle)).toFloat()
                canvas.drawBitmap(src, extraPadding + dx, extraPadding + dy, outlinePaint)
            }
        }

        // 3. Cartucho original centrado sobre el borde blanco troquelado
        canvas.drawBitmap(src, extraPadding, extraPadding, null)
        return result
    }
}
