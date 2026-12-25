package com.retrosnes.emulator.input

import com.retrosnes.emulator.db.ControlBounds
import com.retrosnes.emulator.library.ConsoleType
import com.retrosnes.emulator.ui.ScreenFormFactor
import kotlin.math.min

/**
 * Motor de posicionamiento responsivo de controles táctiles.
 * Calcula posiciones y proporciones ergonómicas para las 8 consolas en los 4 perfiles:
 *  - PORTRAIT_TALL      (teléfonos verticales 9:16..9:21)
 *  - SQUARE_COMPACT     (pantallas 1:1 RG Cube, plegables, split-screen, 4:5..5:4)
 *  - LANDSCAPE_STANDARD (tablets 4:3, 3:2, 16:10)
 *  - LANDSCAPE_WIDE     (teléfonos horizontales 16:9..21:9)
 */
object ControlLayoutEngine {

    fun buildDefaultControls(
        console: ConsoleType,
        formFactor: ScreenFormFactor,
        widthPx: Float,
        heightPx: Float,
        isPsxDualAnalog: Boolean = false
    ): MutableMap<String, ControlBounds> {
        val w = if (widthPx > 0f) widthPx else 1080f
        val h = if (heightPx > 0f) heightPx else 1920f
        val map = mutableMapOf<String, ControlBounds>()

        // Ayudante que devuelve (widthPercent, heightPercent) para un botón cuadrado de lado `sidePx`
        fun sq(sidePx: Float): Pair<Float, Float> = (sidePx / w) to (sidePx / h)

        when (formFactor) {
            ScreenFormFactor.PORTRAIT_TALL -> buildPortrait(map, console, w, h, ::sq, isPsxDualAnalog)
            ScreenFormFactor.SQUARE_COMPACT -> buildSquare(map, console, w, h, ::sq, isPsxDualAnalog)
            ScreenFormFactor.LANDSCAPE_STANDARD -> buildLandscape(map, console, w, h, ::sq, isPsxDualAnalog, isWide = false)
            ScreenFormFactor.LANDSCAPE_WIDE -> buildLandscape(map, console, w, h, ::sq, isPsxDualAnalog, isWide = true)
        }
        return map
    }

    private fun buildPortrait(
        c: MutableMap<String, ControlBounds>,
        console: ConsoleType,
        w: Float,
        h: Float,
        sq: (Float) -> Pair<Float, Float>,
        isPsxDualAnalog: Boolean
    ) {
        when (console) {
            ConsoleType.SNES -> {
                val (dw, dh) = sq(w * 0.42f)
                c["dpad"] = ControlBounds("dpad", 0.05f, 0.58f, dw, dh, 1.0f)
                c["abxy"] = ControlBounds("abxy", 0.53f, 0.58f, dw, dh, 1.0f)
                c["btn_l"] = ControlBounds("btn_l", 0.05f, 0.47f, 0.25f, 0.065f, 1.0f)
                c["btn_r"] = ControlBounds("btn_r", 0.70f, 0.47f, 0.25f, 0.065f, 1.0f)
                c["select"] = ControlBounds("select", 0.23f, 0.82f, 0.22f, 0.056f, 1.0f)
                c["start"] = ControlBounds("start", 0.55f, 0.82f, 0.22f, 0.056f, 1.0f)
            }
            ConsoleType.NES -> {
                val (dw, dh) = sq(w * 0.42f)
                val (aw, ah) = sq(w * 0.38f)
                c["dpad"] = ControlBounds("dpad", 0.06f, 0.60f, dw, dh, 1.0f)
                c["ab"] = ControlBounds("ab", 0.56f, 0.63f, aw, ah * 0.55f, 1.0f)
                c["select"] = ControlBounds("select", 0.24f, 0.82f, 0.22f, 0.056f, 1.0f)
                c["start"] = ControlBounds("start", 0.54f, 0.82f, 0.22f, 0.056f, 1.0f)
            }
            ConsoleType.GB -> {
                val (dw, dh) = sq(w * 0.42f)
                c["dpad"] = ControlBounds("dpad", 0.06f, 0.58f, dw, dh, 1.0f)
                c["ab"] = ControlBounds("ab", 0.52f, 0.58f, dw, dh, 1.0f)
                c["select"] = ControlBounds("select", 0.24f, 0.83f, 0.22f, 0.055f, 1.0f)
                c["start"] = ControlBounds("start", 0.54f, 0.83f, 0.22f, 0.055f, 1.0f)
            }
            ConsoleType.GBA -> {
                val (dw, dh) = sq(w * 0.42f)
                c["dpad"] = ControlBounds("dpad", 0.05f, 0.58f, dw, dh, 1.0f)
                c["ab"] = ControlBounds("ab", 0.53f, 0.58f, dw, dh, 1.0f)
                c["btn_l"] = ControlBounds("btn_l", 0.05f, 0.47f, 0.25f, 0.065f, 1.0f)
                c["btn_r"] = ControlBounds("btn_r", 0.70f, 0.47f, 0.25f, 0.065f, 1.0f)
                c["select"] = ControlBounds("select", 0.23f, 0.82f, 0.22f, 0.055f, 1.0f)
                c["start"] = ControlBounds("start", 0.55f, 0.82f, 0.22f, 0.055f, 1.0f)
            }
            ConsoleType.GENESIS -> {
                val (dw, dh) = sq(w * 0.42f)
                val (aw, ah) = sq(w * 0.44f)
                c["dpad"] = ControlBounds("dpad", 0.05f, 0.58f, dw, dh, 1.0f)
                c["abxy"] = ControlBounds("abxy", 0.50f, 0.60f, aw, ah, 1.0f)
                c["start"] = ControlBounds("start", 0.39f, 0.82f, 0.22f, 0.056f, 1.0f)
            }
            ConsoleType.PSX -> {
                if (isPsxDualAnalog) {
                    val (dw, dh) = sq(w * 0.33f)
                    val (sw, sh) = sq(w * 0.28f)
                    c["btn_l"] = ControlBounds("btn_l", 0.04f, 0.430f, 0.21f, 0.044f, 1.0f)
                    c["btn_l2"] = ControlBounds("btn_l2", 0.04f, 0.480f, 0.21f, 0.044f, 1.0f)
                    c["btn_r"] = ControlBounds("btn_r", 0.75f, 0.430f, 0.21f, 0.044f, 1.0f)
                    c["btn_r2"] = ControlBounds("btn_r2", 0.75f, 0.480f, 0.21f, 0.044f, 1.0f)
                    c["dpad"] = ControlBounds("dpad", 0.04f, 0.540f, dw, dh, 1.0f)
                    c["abxy"] = ControlBounds("abxy", 0.63f, 0.540f, dw, dh, 1.0f)
                    c["btn_analog"] = ControlBounds("btn_analog", 0.42f, 0.715f, 0.16f, 0.042f, 1.0f)
                    c["stick"] = ControlBounds("stick", 0.08f, 0.715f, sw, sh, 1.0f)
                    c["stick_r"] = ControlBounds("stick_r", 0.64f, 0.715f, sw, sh, 1.0f)
                    c["select"] = ControlBounds("select", 0.24f, 0.895f, 0.21f, 0.046f, 1.0f)
                    c["start"] = ControlBounds("start", 0.55f, 0.895f, 0.21f, 0.046f, 1.0f)
                } else {
                    val (dw, dh) = sq(w * 0.38f)
                    c["btn_l"] = ControlBounds("btn_l", 0.04f, 0.435f, 0.22f, 0.046f, 1.0f)
                    c["btn_l2"] = ControlBounds("btn_l2", 0.04f, 0.488f, 0.22f, 0.046f, 1.0f)
                    c["btn_r"] = ControlBounds("btn_r", 0.74f, 0.435f, 0.22f, 0.046f, 1.0f)
                    c["btn_r2"] = ControlBounds("btn_r2", 0.74f, 0.488f, 0.22f, 0.046f, 1.0f)
                    c["dpad"] = ControlBounds("dpad", 0.05f, 0.555f, dw, dh, 1.0f)
                    c["abxy"] = ControlBounds("abxy", 0.57f, 0.555f, dw, dh, 1.0f)
                    c["btn_analog"] = ControlBounds("btn_analog", 0.41f, 0.775f, 0.18f, 0.044f, 1.0f)
                    c["select"] = ControlBounds("select", 0.24f, 0.885f, 0.21f, 0.048f, 1.0f)
                    c["start"] = ControlBounds("start", 0.55f, 0.885f, 0.21f, 0.048f, 1.0f)
                }
            }
            ConsoleType.N64 -> {
                val (tw, th) = sq(w * 0.22f)
                val (sw, sh) = sq(w * 0.36f)
                val (aw, ah) = sq(w * 0.44f)
                val (stW, stH) = sq(w * 0.14f)
                c["btn_l"] = ControlBounds("btn_l", 0.04f, 0.435f, 0.22f, 0.055f, 1.0f)
                c["btn_z"] = ControlBounds("btn_z", 0.28f, 0.435f, 0.20f, 0.055f, 1.0f)
                c["btn_r"] = ControlBounds("btn_r", 0.74f, 0.435f, 0.22f, 0.055f, 1.0f)
                c["btn_toggle"] = ControlBounds("btn_toggle", 0.06f, 0.505f, tw, th * 0.42f, 1.0f)
                c["stick"] = ControlBounds("stick", 0.04f, 0.58f, sw, sh, 1.0f)
                c["abxy"] = ControlBounds("abxy", 0.52f, 0.57f, aw, ah, 1.0f)
                c["start"] = ControlBounds("start", 0.43f, 0.81f, stW, stH, 1.0f)
            }
            ConsoleType.NDS -> {
                val (dw, dh) = sq(w * 0.34f)
                val (hideW, hideH) = sq(w * 0.075f)
                c["btn_l"] = ControlBounds("btn_l", 0.04f, 0.705f, 0.20f, 0.042f, 1.0f)
                c["select"] = ControlBounds("select", 0.27f, 0.705f, 0.21f, 0.042f, 1.0f)
                c["start"] = ControlBounds("start", 0.52f, 0.705f, 0.21f, 0.042f, 1.0f)
                c["btn_r"] = ControlBounds("btn_r", 0.76f, 0.705f, 0.20f, 0.042f, 1.0f)
                c["dpad"] = ControlBounds("dpad", 0.05f, 0.760f, dw, dh, 1.0f)
                c["abxy"] = ControlBounds("abxy", 0.61f, 0.760f, dw, dh, 1.0f)
                c["btn_hide_controls"] = ControlBounds("btn_hide_controls", 0.04f, 0.915f, hideW, hideH, 0.95f)
            }
            ConsoleType.PSP -> {
                val (dw, dh) = sq(w * 0.33f)
                val (sw, sh) = sq(w * 0.24f)
                c["btn_l"] = ControlBounds("btn_l", 0.04f, 0.435f, 0.24f, 0.052f, 1.0f)
                c["btn_r"] = ControlBounds("btn_r", 0.72f, 0.435f, 0.24f, 0.052f, 1.0f)
                c["dpad"] = ControlBounds("dpad", 0.05f, 0.525f, dw, dh, 1.0f)
                c["stick"] = ControlBounds("stick", 0.09f, 0.725f, sw, sh, 1.0f)
                c["abxy"] = ControlBounds("abxy", 0.59f, 0.565f, dw * 1.08f, dh * 1.08f, 1.0f)
                c["select"] = ControlBounds("select", 0.26f, 0.895f, 0.21f, 0.046f, 1.0f)
                c["start"] = ControlBounds("start", 0.53f, 0.895f, 0.21f, 0.046f, 1.0f)
            }
            ConsoleType.N3DS -> {
                val (sw, sh) = sq(w * 0.27f)
                val (dw, dh) = sq(w * 0.25f)
                val (aw, ah) = sq(w * 0.33f)
                val (cw, ch) = sq(w * 0.145f)
                c["btn_l"] = ControlBounds("btn_l", 0.03f, 0.552f, 0.19f, 0.046f, 0.96f)
                c["btn_l2"] = ControlBounds("btn_l2", 0.24f, 0.552f, 0.16f, 0.046f, 0.96f)
                c["btn_r2"] = ControlBounds("btn_r2", 0.60f, 0.552f, 0.16f, 0.046f, 0.96f)
                c["btn_r"] = ControlBounds("btn_r", 0.78f, 0.552f, 0.19f, 0.046f, 0.96f)
                c["stick"] = ControlBounds("stick", 0.06f, 0.620f, sw, sh, 0.98f)
                c["dpad"] = ControlBounds("dpad", 0.07f, 0.775f, dw, dh, 0.98f)
                c["stick_r"] = ControlBounds("stick_r", 0.475f, 0.612f, cw, ch, 0.98f)
                c["abxy"] = ControlBounds("abxy", 0.615f, 0.665f, aw, ah, 0.98f)
                c["select"] = ControlBounds("select", 0.34f, 0.910f, 0.145f, 0.044f, 0.95f)
                c["start"] = ControlBounds("start", 0.515f, 0.910f, 0.145f, 0.044f, 0.95f)
            }
        }
    }

    /**
     * Pantallas cuadradas 1:1 / plegables / 4:5..5:4:
     * El gameplay ocupa la zona superior ~58% en proporción exacta;
     * los controles se anclan compactos y ergonómicos en la franja inferior ~40%.
     */
    private fun buildSquare(
        c: MutableMap<String, ControlBounds>,
        console: ConsoleType,
        w: Float,
        h: Float,
        sq: (Float) -> Pair<Float, Float>,
        isPsxDualAnalog: Boolean
    ) {
        val base = min(w, h)
        val (padW, padH) = sq(base * 0.28f)
        val bottomY = 0.64f
        val shoulderY = 0.56f
        val startY = 0.90f

        when (console) {
            ConsoleType.GB, ConsoleType.NES -> {
                c["dpad"] = ControlBounds("dpad", 0.04f, bottomY, padW, padH, 0.90f)
                c["ab"] = ControlBounds("ab", 0.96f - padW, bottomY, padW, if (console == ConsoleType.NES) padH * 0.62f else padH, 0.90f)
                c["select"] = ControlBounds("select", 0.34f, startY, 0.14f, 0.068f, 0.88f)
                c["start"] = ControlBounds("start", 0.52f, startY, 0.14f, 0.068f, 0.88f)
            }
            ConsoleType.GBA -> {
                c["dpad"] = ControlBounds("dpad", 0.04f, bottomY, padW, padH, 0.90f)
                c["ab"] = ControlBounds("ab", 0.96f - padW, bottomY, padW, padH, 0.90f)
                c["btn_l"] = ControlBounds("btn_l", 0.04f, shoulderY, 0.18f, 0.062f, 0.88f)
                c["btn_r"] = ControlBounds("btn_r", 0.78f, shoulderY, 0.18f, 0.062f, 0.88f)
                c["select"] = ControlBounds("select", 0.34f, startY, 0.14f, 0.068f, 0.88f)
                c["start"] = ControlBounds("start", 0.52f, startY, 0.14f, 0.068f, 0.88f)
            }
            ConsoleType.SNES -> {
                c["dpad"] = ControlBounds("dpad", 0.04f, bottomY, padW, padH, 0.90f)
                c["abxy"] = ControlBounds("abxy", 0.96f - padW, bottomY, padW, padH, 0.90f)
                c["btn_l"] = ControlBounds("btn_l", 0.04f, shoulderY, 0.18f, 0.062f, 0.88f)
                c["btn_r"] = ControlBounds("btn_r", 0.78f, shoulderY, 0.18f, 0.062f, 0.88f)
                c["select"] = ControlBounds("select", 0.34f, startY, 0.14f, 0.068f, 0.88f)
                c["start"] = ControlBounds("start", 0.52f, startY, 0.14f, 0.068f, 0.88f)
            }
            ConsoleType.GENESIS -> {
                val (aw, ah) = sq(base * 0.30f)
                c["dpad"] = ControlBounds("dpad", 0.04f, bottomY, padW, padH, 0.90f)
                c["abxy"] = ControlBounds("abxy", 0.96f - aw, bottomY, aw, ah, 0.90f)
                c["start"] = ControlBounds("start", 0.42f, startY, 0.16f, 0.068f, 0.88f)
            }
            ConsoleType.PSX -> {
                val (sw, sh) = sq(base * 0.21f)
                c["btn_l"] = ControlBounds("btn_l", 0.03f, shoulderY, 0.14f, 0.056f, 0.88f)
                c["btn_l2"] = ControlBounds("btn_l2", 0.18f, shoulderY, 0.14f, 0.056f, 0.88f)
                c["btn_r"] = ControlBounds("btn_r", 0.83f, shoulderY, 0.14f, 0.056f, 0.88f)
                c["btn_r2"] = ControlBounds("btn_r2", 0.68f, shoulderY, 0.14f, 0.056f, 0.88f)
                c["dpad"] = ControlBounds("dpad", 0.03f, 0.635f, padW * 0.90f, padH * 0.90f, 0.88f)
                c["abxy"] = ControlBounds("abxy", 0.97f - padW * 0.90f, 0.635f, padW * 0.90f, padH * 0.90f, 0.88f)
                if (isPsxDualAnalog) {
                    c["stick"] = ControlBounds("stick", 0.26f, 0.72f, sw, sh, 0.88f)
                    c["stick_r"] = ControlBounds("stick_r", 0.74f - sw, 0.72f, sw, sh, 0.88f)
                }
                c["btn_analog"] = ControlBounds("btn_analog", 0.43f, 0.56f, 0.14f, 0.052f, 0.88f)
                c["select"] = ControlBounds("select", 0.34f, startY, 0.14f, 0.062f, 0.88f)
                c["start"] = ControlBounds("start", 0.52f, startY, 0.14f, 0.062f, 0.88f)
            }
            ConsoleType.N64 -> {
                val (sw, sh) = sq(base * 0.27f)
                val (aw, ah) = sq(base * 0.30f)
                c["btn_l"] = ControlBounds("btn_l", 0.03f, shoulderY, 0.15f, 0.056f, 0.88f)
                c["btn_z"] = ControlBounds("btn_z", 0.19f, shoulderY, 0.14f, 0.056f, 0.88f)
                c["btn_toggle"] = ControlBounds("btn_toggle", 0.42f, shoulderY, 0.16f, 0.056f, 0.88f)
                c["btn_r"] = ControlBounds("btn_r", 0.82f, shoulderY, 0.15f, 0.056f, 0.88f)
                c["stick"] = ControlBounds("stick", 0.04f, 0.64f, sw, sh, 0.90f)
                c["abxy"] = ControlBounds("abxy", 0.96f - aw, 0.625f, aw, ah, 0.90f)
                c["start"] = ControlBounds("start", 0.42f, startY, 0.16f, 0.062f, 0.88f)
            }
            ConsoleType.NDS -> {
                val (dw, dh) = sq(base * 0.26f)
                c["btn_l"] = ControlBounds("btn_l", 0.03f, shoulderY, 0.16f, 0.056f, 0.88f)
                c["btn_r"] = ControlBounds("btn_r", 0.81f, shoulderY, 0.16f, 0.056f, 0.88f)
                c["dpad"] = ControlBounds("dpad", 0.03f, 0.64f, dw, dh, 0.90f)
                c["abxy"] = ControlBounds("abxy", 0.97f - dw, 0.64f, dw, dh, 0.90f)
                c["select"] = ControlBounds("select", 0.34f, startY, 0.14f, 0.062f, 0.88f)
                c["start"] = ControlBounds("start", 0.52f, startY, 0.14f, 0.062f, 0.88f)
            }
            ConsoleType.PSP -> {
                val (dw, dh) = sq(base * 0.24f)
                val (sw, sh) = sq(base * 0.19f)
                c["btn_l"] = ControlBounds("btn_l", 0.03f, shoulderY, 0.17f, 0.056f, 0.88f)
                c["btn_r"] = ControlBounds("btn_r", 0.80f, shoulderY, 0.17f, 0.056f, 0.88f)
                c["dpad"] = ControlBounds("dpad", 0.03f, 0.625f, dw, dh, 0.90f)
                c["stick"] = ControlBounds("stick", 0.24f, 0.725f, sw, sh, 0.88f)
                c["abxy"] = ControlBounds("abxy", 0.97f - dw * 1.08f, 0.64f, dw * 1.08f, dh * 1.08f, 0.90f)
                c["select"] = ControlBounds("select", 0.34f, startY, 0.14f, 0.062f, 0.88f)
                c["start"] = ControlBounds("start", 0.52f, startY, 0.14f, 0.062f, 0.88f)
            }
            ConsoleType.N3DS -> {
                val (sw, sh) = sq(base * 0.21f)
                val (dw, dh) = sq(base * 0.20f)
                val (aw, ah) = sq(base * 0.26f)
                val (cw, ch) = sq(base * 0.13f)
                c["btn_l"] = ControlBounds("btn_l", 0.03f, shoulderY, 0.14f, 0.054f, 0.88f)
                c["btn_l2"] = ControlBounds("btn_l2", 0.19f, shoulderY, 0.13f, 0.054f, 0.88f)
                c["btn_r2"] = ControlBounds("btn_r2", 0.68f, shoulderY, 0.13f, 0.054f, 0.88f)
                c["btn_r"] = ControlBounds("btn_r", 0.83f, shoulderY, 0.14f, 0.054f, 0.88f)
                c["stick"] = ControlBounds("stick", 0.04f, 0.635f, sw, sh, 0.90f)
                c["dpad"] = ControlBounds("dpad", 0.25f, 0.735f, dw, dh, 0.88f)
                c["stick_r"] = ControlBounds("stick_r", 0.54f, 0.635f, cw, ch, 0.90f)
                c["abxy"] = ControlBounds("abxy", 0.96f - aw, 0.635f, aw, ah, 0.90f)
                c["select"] = ControlBounds("select", 0.34f, startY, 0.14f, 0.058f, 0.88f)
                c["start"] = ControlBounds("start", 0.52f, startY, 0.14f, 0.058f, 0.88f)
            }
        }
    }

    /**
     * Horizontal estándar (4:3, 3:2, 16:10) y Horizontal panorámico (16:9..21:9):
     * Tamaños derivados de heightPx para evitar estiramientos en pantallas ultrawide.
     */
    private fun buildLandscape(
        c: MutableMap<String, ControlBounds>,
        console: ConsoleType,
        w: Float,
        h: Float,
        sq: (Float) -> Pair<Float, Float>,
        isPsxDualAnalog: Boolean,
        isWide: Boolean
    ) {
        val padFrac = if (isWide) 0.40f else 0.34f
        val (padW, padH) = sq(h * padFrac)
        val marginX = if (isWide) 0.03f else 0.02f
        val shoulderW = if (isWide) 0.14f else 0.16f
        val defaultAlpha = if (isWide) 0.82f else 0.72f
        val startW = if (isWide) 0.11f else 0.13f

        when (console) {
            ConsoleType.GB -> {
                c["dpad"] = ControlBounds("dpad", marginX, 0.48f, padW, padH, defaultAlpha)
                c["ab"] = ControlBounds("ab", 1f - marginX - padW, 0.48f, padW, padH, defaultAlpha)
                c["select"] = ControlBounds("select", 0.5f - startW - 0.015f, 0.86f, startW, 0.095f, defaultAlpha)
                c["start"] = ControlBounds("start", 0.5f + 0.015f, 0.86f, startW, 0.095f, defaultAlpha)
            }
            ConsoleType.NES -> {
                c["dpad"] = ControlBounds("dpad", marginX, 0.48f, padW, padH, defaultAlpha)
                c["ab"] = ControlBounds("ab", 1f - marginX - padW * 1.05f, 0.54f, padW * 1.05f, padH * 0.58f, defaultAlpha)
                c["select"] = ControlBounds("select", 0.5f - startW - 0.015f, 0.86f, startW, 0.095f, defaultAlpha)
                c["start"] = ControlBounds("start", 0.5f + 0.015f, 0.86f, startW, 0.095f, defaultAlpha)
            }
            ConsoleType.GBA, ConsoleType.SNES -> {
                c["dpad"] = ControlBounds("dpad", marginX, 0.50f, padW, padH, defaultAlpha)
                if (console == ConsoleType.SNES) {
                    c["abxy"] = ControlBounds("abxy", 1f - marginX - padW, 0.50f, padW, padH, defaultAlpha)
                } else {
                    c["ab"] = ControlBounds("ab", 1f - marginX - padW, 0.50f, padW, padH, defaultAlpha)
                }
                c["btn_l"] = ControlBounds("btn_l", marginX, 0.14f, shoulderW, 0.11f, defaultAlpha)
                c["btn_r"] = ControlBounds("btn_r", 1f - marginX - shoulderW, 0.14f, shoulderW, 0.11f, defaultAlpha)
                c["select"] = ControlBounds("select", 0.5f - startW - 0.015f, 0.86f, startW, 0.095f, defaultAlpha)
                c["start"] = ControlBounds("start", 0.5f + 0.015f, 0.86f, startW, 0.095f, defaultAlpha)
            }
            ConsoleType.GENESIS -> {
                c["dpad"] = ControlBounds("dpad", marginX, 0.49f, padW, padH, defaultAlpha)
                c["abxy"] = ControlBounds("abxy", 1f - marginX - padW * 1.08f, 0.49f, padW * 1.08f, padH, defaultAlpha)
                c["start"] = ControlBounds("start", 0.5f - startW * 0.5f, 0.86f, startW, 0.095f, defaultAlpha)
            }
            ConsoleType.PSX -> {
                val (dw, dh) = sq(h * (if (isWide) 0.34f else 0.30f))
                val (sw, sh) = sq(h * (if (isWide) 0.32f else 0.27f))
                c["btn_l"] = ControlBounds("btn_l", 0.02f, 0.06f, 0.10f, 0.085f, defaultAlpha)
                c["btn_l2"] = ControlBounds("btn_l2", 0.13f, 0.06f, 0.10f, 0.085f, defaultAlpha)
                c["btn_r"] = ControlBounds("btn_r", 0.88f, 0.06f, 0.10f, 0.085f, defaultAlpha)
                c["btn_r2"] = ControlBounds("btn_r2", 0.77f, 0.06f, 0.10f, 0.085f, defaultAlpha)
                if (isPsxDualAnalog) {
                    c["dpad"] = ControlBounds("dpad", 0.02f, 0.22f, dw, dh, defaultAlpha)
                    c["abxy"] = ControlBounds("abxy", 0.98f - dw, 0.22f, dw, dh, defaultAlpha)
                    c["stick"] = ControlBounds("stick", 0.06f, 0.60f, sw, sh, defaultAlpha)
                    c["stick_r"] = ControlBounds("stick_r", 0.94f - sw, 0.60f, sw, sh, defaultAlpha)
                    c["btn_analog"] = ControlBounds("btn_analog", 0.46f, 0.88f, 0.08f, 0.075f, defaultAlpha)
                } else {
                    c["dpad"] = ControlBounds("dpad", marginX, 0.44f, padW, padH, defaultAlpha)
                    c["abxy"] = ControlBounds("abxy", 1f - marginX - padW, 0.44f, padW, padH, defaultAlpha)
                    c["btn_analog"] = ControlBounds("btn_analog", 0.45f, 0.88f, 0.10f, 0.075f, defaultAlpha)
                }
                c["select"] = ControlBounds("select", 0.34f, 0.88f, 0.095f, 0.075f, defaultAlpha)
                c["start"] = ControlBounds("start", 0.565f, 0.88f, 0.095f, 0.075f, defaultAlpha)
            }
            ConsoleType.N64 -> {
                val (sw, sh) = sq(h * (if (isWide) 0.42f else 0.35f))
                val (aw, ah) = sq(h * (if (isWide) 0.42f else 0.36f))
                val (tw, th) = sq(h * 0.18f)
                val (stW, stH) = sq(h * 0.12f)
                c["btn_l"] = ControlBounds("btn_l", 0.03f, 0.10f, 0.14f, 0.10f, defaultAlpha)
                c["btn_z"] = ControlBounds("btn_z", 0.19f, 0.10f, 0.14f, 0.10f, defaultAlpha)
                c["btn_toggle"] = ControlBounds("btn_toggle", 0.035f, 0.24f, tw, th * 0.52f, defaultAlpha)
                c["btn_r"] = ControlBounds("btn_r", 1f - 0.03f - 0.14f, 0.10f, 0.14f, 0.10f, defaultAlpha)
                c["stick"] = ControlBounds("stick", marginX, 0.48f, sw, sh, defaultAlpha)
                c["abxy"] = ControlBounds("abxy", 1f - marginX - aw, 0.44f, aw, ah, defaultAlpha)
                c["start"] = ControlBounds("start", 0.5f - stW * 0.5f, 0.83f, stW, stH, defaultAlpha)
            }
            ConsoleType.NDS -> {
                val (dw, dh) = sq(h * (if (isWide) 0.36f else 0.31f))
                c["btn_l"] = ControlBounds("btn_l", 0.02f, 0.12f, 0.13f, 0.095f, defaultAlpha)
                c["btn_r"] = ControlBounds("btn_r", 0.85f, 0.12f, 0.13f, 0.095f, defaultAlpha)
                c["dpad"] = ControlBounds("dpad", marginX, 0.48f, dw, dh, defaultAlpha)
                c["abxy"] = ControlBounds("abxy", 1f - marginX - dw, 0.48f, dw, dh, defaultAlpha)
                c["select"] = ControlBounds("select", 0.32f, 0.88f, 0.10f, 0.075f, defaultAlpha)
                c["start"] = ControlBounds("start", 0.58f, 0.88f, 0.10f, 0.075f, defaultAlpha)
            }
            ConsoleType.PSP -> {
                val (dw, dh) = sq(h * (if (isWide) 0.32f else 0.28f))
                val (sw, sh) = sq(h * (if (isWide) 0.26f else 0.22f))
                c["btn_l"] = ControlBounds("btn_l", marginX, 0.08f, shoulderW, 0.10f, defaultAlpha)
                c["btn_r"] = ControlBounds("btn_r", 1f - marginX - shoulderW, 0.08f, shoulderW, 0.10f, defaultAlpha)
                c["dpad"] = ControlBounds("dpad", marginX, 0.25f, dw, dh, defaultAlpha)
                c["stick"] = ControlBounds("stick", marginX + 0.015f, 0.61f, sw, sh, defaultAlpha)
                c["abxy"] = ControlBounds("abxy", 1f - marginX - dw * 1.05f, 0.44f, dw * 1.05f, dh * 1.05f, defaultAlpha)
                c["select"] = ControlBounds("select", 0.33f, 0.88f, 0.10f, 0.075f, defaultAlpha)
                c["start"] = ControlBounds("start", 0.57f, 0.88f, 0.10f, 0.075f, defaultAlpha)
            }
            ConsoleType.N3DS -> {
                val (sw, sh) = sq(h * (if (isWide) 0.29f else 0.25f))
                val (dw, dh) = sq(h * (if (isWide) 0.28f else 0.24f))
                val (aw, ah) = sq(h * (if (isWide) 0.35f else 0.30f))
                val (cw, ch) = sq(h * (if (isWide) 0.155f else 0.14f))
                val shW = if (isWide) 0.082f else 0.090f
                c["btn_l"] = ControlBounds("btn_l", 0.018f, 0.08f, shW, 0.092f, defaultAlpha)
                c["btn_l2"] = ControlBounds("btn_l2", 0.018f + shW + 0.010f, 0.08f, shW * 0.88f, 0.092f, defaultAlpha)
                c["btn_r2"] = ControlBounds("btn_r2", 0.982f - shW - 0.010f - shW * 0.88f, 0.08f, shW * 0.88f, 0.092f, defaultAlpha)
                c["btn_r"] = ControlBounds("btn_r", 0.982f - shW, 0.08f, shW, 0.092f, defaultAlpha)
                c["stick"] = ControlBounds("stick", 0.022f, 0.24f, sw, sh, defaultAlpha)
                c["dpad"] = ControlBounds("dpad", 0.022f, 0.58f, dw, dh, defaultAlpha)
                c["stick_r"] = ControlBounds("stick_r", (0.978f - aw - cw * 0.25f).coerceAtLeast(0.68f), 0.21f, cw, ch, defaultAlpha)
                c["abxy"] = ControlBounds("abxy", 0.978f - aw, 0.40f, aw, ah, defaultAlpha)
                c["select"] = ControlBounds("select", 0.34f, 0.91f, 0.10f, 0.072f, defaultAlpha)
                c["start"] = ControlBounds("start", 0.56f, 0.91f, 0.10f, 0.072f, defaultAlpha)
            }
        }
    }
}
