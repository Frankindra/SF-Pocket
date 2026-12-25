package com.retrosnes.emulator.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

class RetroCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class Stroke(
        val path: Path,
        val color: Int,
        val width: Float,
        val isEraser: Boolean
    )

    private val strokes = mutableListOf<Stroke>()
    private var currentPath = Path()
    private var initialBackgroundBitmap: Bitmap? = null

    var currentColor = Color.parseColor("#0A0B0E")
    var currentWidth = 14f
    var isEraserMode = false

    private val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                currentPath = Path()
                currentPath.moveTo(x, y)
                strokes.add(Stroke(currentPath, currentColor, currentWidth, isEraserMode))
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                currentPath.lineTo(x, y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    fun loadExistingBitmap(bmp: Bitmap) {
        initialBackgroundBitmap = bmp
        strokes.clear()
        currentPath = Path()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)

        initialBackgroundBitmap?.let { bg ->
            val srcRect = android.graphics.Rect(0, 0, bg.width, bg.height)
            val dstRect = android.graphics.Rect(0, 0, width, height)
            canvas.drawBitmap(bg, srcRect, dstRect, null)
        }

        for (s in strokes) {
            drawPaint.color = if (s.isEraser) Color.WHITE else s.color
            drawPaint.strokeWidth = s.width
            canvas.drawPath(s.path, drawPaint)
        }
    }

    fun clear() {
        initialBackgroundBitmap = null
        strokes.clear()
        currentPath = Path()
        invalidate()
    }

    fun exportBitmap(size: Int = 360): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        initialBackgroundBitmap?.let { bg ->
            val srcRect = android.graphics.Rect(0, 0, bg.width, bg.height)
            val dstRect = android.graphics.Rect(0, 0, size, size)
            canvas.drawBitmap(bg, srcRect, dstRect, null)
        }

        val scaleX = if (width > 0) size.toFloat() / width else 1f
        val scaleY = if (height > 0) size.toFloat() / height else 1f
        canvas.scale(scaleX, scaleY)

        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }

        for (s in strokes) {
            p.color = if (s.isEraser) Color.WHITE else s.color
            p.strokeWidth = s.width
            canvas.drawPath(s.path, p)
        }

        return bmp
    }
}
