package com.superfrank.pocketbuddy

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.superfrank.pocketbuddy.TamagotchiOverlayWidget

class TamagotchiHomeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var widgetProvider: (() -> TamagotchiOverlayWidget?)? = null
    private val boundsRect = RectF()

    private val animRunnable = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 120)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(animRunnable)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(animRunnable)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        boundsRect.set(
            paddingLeft.toFloat(),
            paddingTop.toFloat(),
            (width - paddingRight).toFloat(),
            (height - paddingBottom).toFloat()
        )
        val widget = widgetProvider?.invoke()
        if (widget != null && !boundsRect.isEmpty) {
            widget.drawMiniVmu(canvas, boundsRect, 1.0f)
        }
    }
}
