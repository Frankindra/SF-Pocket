package com.retrosnes.emulator.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

object DotMatrixDrawable {
    fun create(context: Context, isDark: Boolean = false): Drawable {
        val density = context.resources.displayMetrics.density
        val tileSize = (16 * density).toInt().coerceAtLeast(16)
        val bmp = Bitmap.createBitmap(tileSize, tileSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgCol = if (isDark) Color.parseColor("#12141A") else Color.parseColor("#ECEEF2")
        val dotCol = if (isDark) Color.parseColor("#222733") else Color.parseColor("#D0D5DF")

        canvas.drawColor(bgCol)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = dotCol
        }

        val dotRadius = 1.1f * density
        // Patrón matriz de puntos 3DS con punto central y vértices
        canvas.drawCircle(tileSize / 2f, tileSize / 2f, dotRadius, paint)
        canvas.drawCircle(0f, 0f, dotRadius, paint)
        canvas.drawCircle(tileSize.toFloat(), 0f, dotRadius, paint)
        canvas.drawCircle(0f, tileSize.toFloat(), dotRadius, paint)
        canvas.drawCircle(tileSize.toFloat(), tileSize.toFloat(), dotRadius, paint)

        return BitmapDrawable(context.resources, bmp).apply {
            setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }
    }
}
