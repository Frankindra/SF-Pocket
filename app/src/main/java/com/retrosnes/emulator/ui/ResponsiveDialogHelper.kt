package com.retrosnes.emulator.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.WindowManager
import kotlin.math.min

/**
 * Helper centralizado para que todos los diálogos (menú, biblioteca, PK-Vault,
 * skins, sala Wi-Fi/QR) se adapten con elegancia a pantallas verticales,
 * cuadradas 1:1, 4:3 y horizontales panorámicas sin recortar botones.
 */
object ResponsiveDialogHelper {

    fun applyWindowBounds(
        dialog: Dialog,
        context: Context,
        maxWidthDp: Float = 560f,
        maxHeightRatio: Float = 0.90f,
        fillHeightInLandscape: Boolean = false
    ) {
        val window = dialog.window ?: return
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val dm = context.resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val density = dm.density
        val formFactor = ScreenFormFactor.fromDimensions(screenW, screenH)

        val widthRatio = when (formFactor) {
            ScreenFormFactor.PORTRAIT_TALL -> 0.94f
            ScreenFormFactor.SQUARE_COMPACT -> 0.92f
            ScreenFormFactor.LANDSCAPE_STANDARD -> 0.84f
            ScreenFormFactor.LANDSCAPE_WIDE -> 0.72f
        }
        val targetWidth = min((screenW * widthRatio).toInt(), (maxWidthDp * density).toInt())
            .coerceAtLeast((screenW * 0.60f).toInt())

        val targetHeight = if (fillHeightInLandscape && (formFactor.isLandscape || formFactor.isSquare)) {
            (screenH * maxHeightRatio).toInt()
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }

        window.setLayout(targetWidth, targetHeight)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    /**
     * Calcula el número óptimo de columnas de cuadrícula para el Home Board
     * o la biblioteca según el ancho en dp y el perfil de pantalla.
     */
    fun computeLibraryColumns(widthPx: Int, heightPx: Int, density: Float): Int {
        if (widthPx <= 0 || density <= 0f) return 3
        val widthDp = widthPx / density
        val formFactor = ScreenFormFactor.fromDimensions(widthPx, heightPx)
        return when (formFactor) {
            ScreenFormFactor.PORTRAIT_TALL -> if (widthDp >= 520f) 4 else 3
            ScreenFormFactor.SQUARE_COMPACT -> if (widthDp >= 600f) 5 else 4
            ScreenFormFactor.LANDSCAPE_STANDARD -> if (widthDp >= 720f) 6 else 5
            ScreenFormFactor.LANDSCAPE_WIDE -> if (widthDp >= 900f) 7 else 6
        }
    }
}
