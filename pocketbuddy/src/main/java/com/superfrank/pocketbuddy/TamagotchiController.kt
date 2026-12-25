package com.superfrank.pocketbuddy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import kotlin.math.min

/**
 * Fachada limpia para desacoplar completamente el módulo :tamagotchi del módulo :app.
 * Centraliza el ciclo de vida, persistencia, notificaciones del emulador, renderizado
 * (mini-VMU, banners de logro y subtítulos) e interacción táctil.
 */
class TamagotchiController(
    context: Context,
    private val onRequestRedraw: () -> Unit
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val widget: TamagotchiOverlayWidget = TamagotchiOverlayWidget(appContext) { onRequestRedraw() }
    val engine: TamagotchiEngine get() = widget.engine

    private val deviceMonitor = TamagotchiDeviceMonitor(appContext, engine) {
        if (isMonitoringActive && isVisible) {
            onRequestRedraw()
        }
    }
    private var isMonitoringActive = false

    // Estado persistido de visibilidad
    var isVisible: Boolean = prefs.getBoolean(KEY_VISIBLE, false)
        set(value) {
            field = value
            if (value) {
                isPetHidden = false
            }
            prefs.edit()
                .putBoolean(KEY_VISIBLE, value)
                .putBoolean(KEY_PET_HIDDEN, if (value) false else isPetHidden)
                .apply()
            updateMonitoring()
            onRequestRedraw()
        }

    var isPetHidden: Boolean = prefs.getBoolean(KEY_PET_HIDDEN, false)
        set(value) {
            field = value
            widget.isPetHidden = value
            engine.isPetHidden = value
            prefs.edit().putBoolean(KEY_PET_HIDDEN, value).apply()
            onRequestRedraw()
        }

    var areSubtitlesEnabled: Boolean = prefs.getBoolean(KEY_SUBTITLES, false)
        set(value) {
            field = value
            widget.areSubtitlesEnabled = value
            prefs.edit().putBoolean(KEY_SUBTITLES, value).apply()
            onRequestRedraw()
        }

    // Rectángulo actual del mini-monitor VMU dibujado (para hit-test táctil)
    private val lastVmuBounds = RectF()
    private val subtitlePillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 16, 18, 28)
        style = Paint.Style.FILL
    }
    private val subtitleBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 0, 229, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val subtitleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val subtitleRect = RectF()

    init {
        if (isVisible) isPetHidden = false
        widget.isPetHidden = isPetHidden
        engine.isPetHidden = isPetHidden
        widget.areSubtitlesEnabled = areSubtitlesEnabled
    }

    fun onResume() {
        isMonitoringActive = true
        updateMonitoring()
    }

    fun onPause() {
        isMonitoringActive = false
        deviceMonitor.stop()
        engine.saveState()
    }

    fun release() {
        onPause()
    }

    private fun updateMonitoring() {
        if (isMonitoringActive && isVisible) {
            deviceMonitor.start()
        } else {
            deviceMonitor.stop()
        }
    }

    // === Eventos desde el emulador (:app) ===

    var currentGameTitle: String = ""
        private set
    var currentConsoleId: String = ""
        private set

    fun onGameLoaded(title: String, consoleId: String) {
        currentGameTitle = title
        currentConsoleId = consoleId
        engine.resetSessionSpokenHistory()
        engine.wakeUp()
        engine.notifyCartridgeSnack()
    }

    fun onGamePaused(paused: Boolean) {
        engine.notifyGamePaused(paused)
    }

    fun onSaveState() {
        engine.notifySaveState()
    }

    fun onLoadState() {
        engine.notifyLoadState()
    }

    fun onGameReset() {
        engine.notifyGameReset()
    }

    fun onFastForward(active: Boolean) {
        engine.notifyFastForward(active)
    }

    fun onLinkCable(active: Boolean) {
        engine.notifyLinkCable(active)
    }

    fun onSolarLevel(level: Int, isSolarGame: Boolean = true) {
        engine.notifySolarLevel(level, isSolarGame)
    }

    fun onAchievementUnlocked(title: String, points: Int, isHardcore: Boolean = false) {
        engine.triggerAchievementAlert(title, points, isHardcore)
        engine.notifyVictoryDance()
    }

    fun onButtonActivity(buttonId: Int = -1) {
        if (isVisible) {
            engine.notifyGamepadButtonDown(System.currentTimeMillis(), buttonId)
        }
    }

    fun onDirectionInput(dirX: Int) {
        if (isVisible) {
            engine.notifyDirectionInput(dirX, System.currentTimeMillis())
        }
    }

    fun getActivePetName(): String {
        val species = TamaSpriteCatalog.ALL_SPECIES.getOrNull(engine.speciesId)
        return species?.name ?: "Starbit"
    }

    fun recommendedFrameDelayMs(): Long {
        val isAlert = engine.isAchievementAlertActive()
        val isSpeech = if (isVisible) engine.isSpeechActive() else false
        return if (isSpeech || isAlert || engine.isPreSpeechAlertActive) 33L else engine.recommendedFrameDelayMs
    }

    // === Renderizado ===

    fun updateTick(nowMs: Long = System.currentTimeMillis()) {
        engine.update(nowMs)
    }

    fun drawMiniVmu(
        canvas: Canvas,
        bounds: RectF,
        alpha: Float = 1.0f,
        crystalTintColor: Int? = null,
        isClassicMonitor: Boolean = false
    ) {
        if (!isVisible || isPetHidden || bounds.isEmpty) {
            lastVmuBounds.setEmpty()
            return
        }
        lastVmuBounds.set(bounds)
        widget.drawMiniVmu(canvas, bounds, alpha, crystalTintColor, isClassicMonitor)
    }

    fun drawAchievementBanner(canvas: Canvas, screenW: Float, screenH: Float) {
        if (engine.isAchievementAlertActive()) {
            widget.drawTopPortraitAchievementBanner(canvas, screenW, screenH)
        }
    }

    fun drawSubtitles(canvas: Canvas, screenW: Float, screenH: Float, density: Float) {
        if (!areSubtitlesEnabled || !isVisible) return
        val text = when {
            engine.isAchievementAlertActive() -> engine.activeAchievement?.let { "🏆 ${it.title} (+${it.points})" }
            engine.isSpeechActive() -> engine.currentSpeechText
            else -> null
        } ?: return
        if (text.isBlank()) return

        val fontSize = (11.5f * density).coerceIn(20f, 38f)
        subtitleTextPaint.textSize = fontSize
        val padH = 14f * density
        val padV = 7f * density
        val maxTextW = screenW * 0.84f
        val measuredW = min(subtitleTextPaint.measureText(text), maxTextW)
        val pillW = measuredW + padH * 2f
        val pillH = fontSize + padV * 2f
        val cx = screenW * 0.5f
        val top = screenH * 0.08f
        subtitleRect.set(cx - pillW * 0.5f, top, cx + pillW * 0.5f, top + pillH)

        canvas.drawRoundRect(subtitleRect, pillH * 0.5f, pillH * 0.5f, subtitlePillPaint)
        canvas.drawRoundRect(subtitleRect, pillH * 0.5f, pillH * 0.5f, subtitleBorderPaint)
        val display = if (subtitleTextPaint.measureText(text) > maxTextW) {
            val avgChar = subtitleTextPaint.measureText("M").coerceAtLeast(1f)
            val maxChars = ((maxTextW / avgChar).toInt() - 1).coerceAtLeast(6)
            text.take(maxChars) + "…"
        } else text
        val fm = subtitleTextPaint.fontMetrics
        val baseline = subtitleRect.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(display, cx, baseline, subtitleTextPaint)
    }

    // === Interacción táctil sobre el mini-VMU ===

    fun isTouchInsideMiniVmu(x: Float, y: Float): Boolean {
        return isVisible && !isPetHidden && !lastVmuBounds.isEmpty && lastVmuBounds.contains(x, y)
    }

    fun onMiniVmuTapped() {
        engine.notifyPetTouched(isSwipe = false)
        onRequestRedraw()
    }

    fun onMiniVmuSwiped() {
        engine.notifyPetTouched(isSwipe = true)
        onRequestRedraw()
    }

    fun handleFullViewTouch(event: MotionEvent): Boolean = widget.onTouchEvent(event)

    companion object {
        private const val PREFS_NAME = "sfemu_prefs"
        private const val KEY_VISIBLE = "tamagotchi_visible"
        private const val KEY_PET_HIDDEN = "tamagotchi_pet_hidden"
        private const val KEY_SUBTITLES = "avatar_subtitles_enabled"
    }
}
