package com.retrosnes.emulator.ui

/**
 * Clasificación geométrica real de la ventana/pantalla para adaptar viewport,
 * carcasa, controles táctiles y diálogos a vertical, 1:1, 4:3/3:2 y horizontal panorámico.
 */
enum class ScreenFormFactor(val dbKey: Int, val label: String) {
    /** Teléfonos verticales (aspect < 0.78: 9:16, 9:19.5, 9:21) */
    PORTRAIT_TALL(1, "Vertical"),

    /** Pantallas cuadradas / compactas (0.78 <= aspect <= 1.25: 1:1 RG Cube, plegables, split-screen, 4:5..5:4) */
    SQUARE_COMPACT(2, "Cuadrada 1:1"),

    /** Pantallas horizontales estándar (1.25 < aspect <= 1.75: 4:3, 3:2, 16:10, tablets) */
    LANDSCAPE_STANDARD(3, "Horizontal 4:3/3:2"),

    /** Teléfonos horizontales panorámicos (aspect > 1.75: 16:9, 19.5:9, 20:9, 21:9) */
    LANDSCAPE_WIDE(4, "Horizontal Ancho");

    val isPortraitLike: Boolean
        get() = this == PORTRAIT_TALL

    val isSquare: Boolean
        get() = this == SQUARE_COMPACT

    val isLandscape: Boolean
        get() = this == LANDSCAPE_STANDARD || this == LANDSCAPE_WIDE

    companion object {
        fun fromDimensions(width: Int, height: Int): ScreenFormFactor {
            if (width <= 0 || height <= 0) return PORTRAIT_TALL
            val aspect = width.toFloat() / height.toFloat()
            return when {
                aspect < 0.78f -> PORTRAIT_TALL
                aspect <= 1.25f -> SQUARE_COMPACT
                aspect <= 1.75f -> LANDSCAPE_STANDARD
                else -> LANDSCAPE_WIDE
            }
        }
    }
}
