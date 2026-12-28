package com.retrosnes.emulator.input

import java.io.File
import java.io.FileOutputStream

import android.content.Context
import android.content.res.Configuration
import android.graphics.*
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.retrosnes.emulator.R
import com.retrosnes.emulator.core.NativeCoreBridge
import com.retrosnes.emulator.db.ControlBounds
import com.retrosnes.emulator.db.LayoutDB
import com.retrosnes.emulator.library.ConsoleType
import com.superfrank.pocketbuddy.TamagotchiOverlayWidget
import com.superfrank.pocketbuddy.TamagotchiDeviceMonitor
import com.retrosnes.emulator.ui.ScreenFormFactor
import kotlin.math.*


    enum class HapticProfile {
        FACE_BUTTON,
        SHOULDER_TRIGGER,
        Z_TRIGGER,
        RUBBER_PILL,
        DPAD,
        STICK_GATE,
        STYLUS_TAP,
        PET_PET,
        PET_SWIPE,
        UI_TOGGLE
    }

class TouchOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

        // ========================================================
    // CACHÉS DE RENDIMIENTO DE INTERFAZ (Zero-Allocation UI)
    // ========================================================
    private var cachedStickCx = -1f
    private var cachedStickCy = -1f
    private var cachedStickR = -1f
    private val cachedStickOctPath = Path()
    private var cachedStickWellShader: Shader? = null
        // Caché en textura de mapa de bits acelerada por GPU para la base estática del joystick
    private var cachedStickBaseBitmap: Bitmap? = null
    private var cachedStickBaseWidth = 0
    private var cachedStickBaseHeight = 0
    private var cachedStickBaseTheme: SkinTheme? = null
    private var cachedStickBaseConsole: ConsoleType? = null
    private val buttonShaderCache = java.util.HashMap<Int, Shader>()
    private var cachedChassisH = -1f
    private var cachedChassisTheme: SkinTheme? = null
    private var cachedChassisGradient: Shader? = null
    val tamagotchiWidget = TamagotchiOverlayWidget(context) { postInvalidateOnAnimation() }
    private val deviceMonitor = TamagotchiDeviceMonitor(context, tamagotchiWidget.engine) {
        postInvalidateOnAnimation()
    }
    var onBrightnessChanged: ((Float) -> Unit)? = null
        set(value) {
            field = value
            deviceMonitor.onBrightnessChanged = value
        }
    val currentBrightness: Float get() = deviceMonitor.currentBrightness
    fun setManualBrightnessRatio(ratio: Float) {
        deviceMonitor.setManualBrightnessRatio(ratio)
    }
    private var isMonitoringActive = true
    private val clipBoundsRect = Rect()
    private var wasStickAtGate = false
    private var lastStickSector = -1
    private var lastRightStickSector = -1
    private var wasStickAtEdge = false
    private var wasRightStickAtEdge = false
    private val hapticExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var panicPressCount = 0
    private var lastPanicCheckTimeMs = 0L
    private var wasRightStickAtGate = false


    fun startMonitoring() {
        isMonitoringActive = true
        deviceMonitor.start()
        invalidate()
    }

    fun stopMonitoring() {
        isMonitoringActive = false
        deviceMonitor.stop()
        resetTouches()
    }

    fun refreshHardwareState() {
        if (isMonitoringActive) {
            deviceMonitor.refreshHardwareState()
        }
    }
    var isTamagotchiVisible: Boolean = true
        set(value) {
            field = value
            invalidate()
        }
    var isPetHidden: Boolean = true
        set(value) {
            field = value
            tamagotchiWidget.isPetHidden = value
            tamagotchiWidget.engine.isPetHidden = value
            invalidate()
        }
    var areSubtitlesEnabled: Boolean = false
        set(value) {
            field = value
            tamagotchiWidget.areSubtitlesEnabled = value
            invalidate()
        }
    private val miniVmuBounds = RectF()
    private val drawVmuRect = RectF()
    private val drawCtrlRect = RectF()
    private val drawLayerRect = RectF()
    private val drawClipRectF = RectF()
    private val monoBoldTypeface: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val layoutDb = LayoutDB(context)
    private var currentChecksum = LayoutDB.GLOBAL_CHECKSUM
    private var currentOrientation = context.resources.configuration.orientation

    var currentConsole: ConsoleType = ConsoleType.SNES
        set(value) {
            field = value
            loadLayout(currentChecksum, currentOrientation)
            invalidate()
        }

    var currentTheme: SkinTheme = SkinTheme.SUPER_FAMICOM
        set(value) {
            field = value
            buttonShaderCache.clear()
            cachedStickCx = -1f
            cachedStickWellShader = null
            cachedStickBaseBitmap?.recycle()
            cachedStickBaseBitmap = null
            cachedChassisGradient = null
            invalidateChassisCache()
            invalidate()
        }

    var isEditMode = false
        set(value) {
            field = value
            selectedControl = null
            onControlSelectionChanged?.invoke(null, 100, 85)
            invalidate()
        }

    var isHapticsOn = true

    var isGamepadActive: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isManualHidden: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    // Callbacks
    var onInputChangedListener: ((padMask: Int) -> Unit)? = null
    var onAnalogStickChangedListener: ((x: Float, y: Float) -> Unit)? = null
    var onRightAnalogStickChangedListener: ((x: Float, y: Float) -> Unit)? = null
    var onControlSelectionChanged: ((name: String?, scale: Int, alpha: Int) -> Unit)? = null
    var onTamagotchiShortcutClicked: (() -> Unit)? = null
    var onPsxAnalogModeChanged: ((Boolean) -> Unit)? = null
    private var wasAchievementBannerDrawn = false
    private val subtitlePillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xDE0B0E14.toInt()
    }
    private val subtitleBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val subtitleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        setShadowLayer(3f, 0f, 1.5f, Color.argb(220, 0, 0, 0))
    }
    private val subtitleIconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val subtitlePillRect = RectF()
    private val subtitleClipRect = RectF()
    private val topBarTitleView: View? by lazy {
        (context as? android.app.Activity)?.findViewById(R.id.txtGameTitle)
    }
    private var currentPadMask = 0

    // Console Control Modes
    var isN64DpadActive: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var isPsxDualAnalogActive: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                post {
                    loadLayout(currentChecksum, currentOrientation)
                    invalidate()
                }
            }
        }

    // Vibrator
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        vm?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    // Paint caches
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val editSelectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 6f
        pathEffect = DashPathEffect(floatArrayOf(16f, 10f), 0f)
    }
    private var stippleShader: BitmapShader? = null
    private val stipplePaint = Paint().apply {
        isDither = true
    }

    // Controls
    private val controls = mutableMapOf<String, ControlBounds>()
    private var selectedControl: ControlBounds? = null
    private var dragStartTouchX = 0f
    private var dragStartTouchY = 0f
    private var dragInitialX = 0f
    private var dragInitialY = 0f

    // Pointers tracking
    private val activePointers = mutableMapOf<Int, PointF>()
    private val pointerLockedControl = mutableMapOf<Int, String>() // pointerId -> Nombre de control exclusivo ("stick", "dpad", "stick_r", "action")
    // Genesis Sticky Drag-Hold Accumulator (Exclusivo para Sega Genesis)
    private val genesisHeldMaskByPointer = mutableMapOf<Int, Int>()
    private var stickNormalizedX: Float = 0f
    private var stickNormalizedY: Float = 0f
    private var rightStickNormalizedX: Float = 0f
    private var rightStickNormalizedY: Float = 0f
    private var lastN64ToggleTime: Long = 0L
    private var lastPsxAnalogToggleTime: Long = 0L
    private var lastHideToggleTime: Long = 0L
    private var vmuPetTouchStartX: Float = 0f
    private var vmuPetTouchStartY: Float = 0f
    private var vmuPetTouchPointerId: Int = -1
    var isNdsMicActive: Boolean = false
        set(value) {
            field = value
            updateNdsMicControl(value)
        }

    fun updateNdsMicControl(active: Boolean) {
        if (currentConsole == ConsoleType.NDS) {
            val ff = ScreenFormFactor.fromDimensions(width, height)
            if (active) {
                if (!controls.containsKey("btn_mic")) {
                    controls["btn_mic"] = when {
                        ff.isSquare -> ControlBounds("btn_mic", 0.64f, 0.56f, 0.15f, 0.056f, 0.90f)
                        ff.isPortraitLike -> ControlBounds("btn_mic", 0.04f, 0.645f, 0.16f, 0.048f, 1.0f)
                        else -> ControlBounds("btn_mic", 0.03f, 0.28f, 0.12f, 0.09f, 0.80f)
                    }
                }
            } else {
                controls.remove("btn_mic")
            }
            invalidate()
        }
    }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        initStippleTexture()
        isPetHidden = context.getSharedPreferences("sfemu_prefs", Context.MODE_PRIVATE).getBoolean("tamagotchi_pet_hidden", true)
        areSubtitlesEnabled = context.getSharedPreferences("sfemu_prefs", Context.MODE_PRIVATE).getBoolean("avatar_subtitles_enabled", false)
        tamagotchiWidget.areSubtitlesEnabled = areSubtitlesEnabled
    }

    private fun initStippleTexture() {
        try {
            val tileSize = 48
            val bm = Bitmap.createBitmap(tileSize, tileSize, Bitmap.Config.ARGB_8888)
            val rnd = java.util.Random(1337)
            for (py in 0 until tileSize) {
                for (px in 0 until tileSize) {
                    val n = rnd.nextFloat()
                    val c = if (n > 0.88f) {
                        Color.argb(14, 255, 255, 255)
                    } else if (n < 0.12f) {
                        Color.argb(16, 0, 0, 0)
                    } else {
                        Color.TRANSPARENT
                    }
                    bm.setPixel(px, py, c)
                }
            }
            stippleShader = BitmapShader(bm, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            stipplePaint.shader = stippleShader
        } catch (_: Exception) {}
    }

    private fun lightenColor(color: Int, factor: Float): Int {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val newR = (r + (255 - r) * factor).toInt().coerceIn(0, 255)
        val newG = (g + (255 - g) * factor).toInt().coerceIn(0, 255)
        val newB = (b + (255 - b) * factor).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), newR, newG, newB)
    }

    private fun darkenColor(color: Int, factor: Float): Int {
        val r = (Color.red(color) * (1f - factor)).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * (1f - factor)).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * (1f - factor)).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), r, g, b)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        buttonShaderCache.clear()
        cachedStickCx = -1f
        cachedStickWellShader = null
        cachedStickBaseBitmap?.recycle()
        cachedStickBaseBitmap = null
        cachedChassisGradient = null
        invalidateChassisCache()
        val newFF = ScreenFormFactor.fromDimensions(w, h)
        currentFormFactor = newFF
        currentOrientation = newFF.dbKey
        loadLayout(currentChecksum, newFF.dbKey)
    }

    fun onOrientationChanged(orientation: Int) {
        currentOrientation = orientation
        selectedControl = null
        loadLayout(currentChecksum, currentOrientation)
    }

    private var currentFormFactor: ScreenFormFactor = ScreenFormFactor.PORTRAIT_TALL

    fun loadLayout(checksum: Long = currentChecksum, orientation: Int = currentOrientation) {
        val consoleKey = LayoutDB.getConsoleBaseKey(currentConsole, isPsxDualAnalogActive)
        currentChecksum = consoleKey
        val ff = if (width > 0 && height > 0) ScreenFormFactor.fromDimensions(width, height) else {
            if (orientation == Configuration.ORIENTATION_LANDSCAPE) ScreenFormFactor.LANDSCAPE_WIDE else ScreenFormFactor.PORTRAIT_TALL
        }
        currentFormFactor = ff
        currentOrientation = ff.dbKey
        val saved = layoutDb.getLayout(consoleKey, ff.dbKey, currentConsole, isPsxDualAnalogActive)
        controls.clear()
        val isValidSaved = if (currentConsole == ConsoleType.PSX) {
            if (isPsxDualAnalogActive) saved.containsKey("stick") && saved.containsKey("stick_r")
            else !saved.containsKey("stick") && !saved.containsKey("stick_r")
        } else if (currentConsole == ConsoleType.N64) {
            saved.containsKey("stick") && saved.containsKey("btn_toggle") && !saved.containsKey("dpad")
        } else if (currentConsole == ConsoleType.N3DS) {
            saved.containsKey("stick") && saved.containsKey("stick_r") && saved.containsKey("dpad")
        } else true

        if (saved.isNotEmpty() && isValidSaved) {
            controls.putAll(saved)
        } else {
            controls.putAll(
                ControlLayoutEngine.buildDefaultControls(
                    console = currentConsole,
                    formFactor = ff,
                    widthPx = if (width > 0) width.toFloat() else 1080f,
                    heightPx = if (height > 0) height.toFloat() else 1920f,
                    isPsxDualAnalog = isPsxDualAnalogActive
                )
            )
        }
        ensureVmuControl(ff)
        if (currentConsole == ConsoleType.NDS) {
            val isPortrait = ff.isPortraitLike
            val isSquare = ff.isSquare
            val w = if (width > 0) width.toFloat() else 1080f
            val h = if (height > 0) height.toFloat() else 1920f
            val hideSize = when {
                isSquare -> 0.065f
                isPortrait -> 0.075f
                else -> 0.06f
            }
            val hideW = hideSize
            val hideH = (hideW * w) / h
            val defaultHideX = when {
                isSquare -> 0.21f
                isPortrait -> 0.04f
                else -> 0.16f
            }
            val defaultHideY = when {
                isSquare -> 0.56f
                isPortrait -> 0.915f
                else -> 0.85f
            }
            val existingHide = controls["btn_hide_controls"]
            if (existingHide == null) {
                controls["btn_hide_controls"] = ControlBounds("btn_hide_controls", defaultHideX, defaultHideY, hideW, hideH, if (isPortrait || isSquare) 0.95f else 0.80f)
            } else {
                val vmu = controls["vmu_screen"]
                val overlapsVmu = vmu != null &&
                    existingHide.xPercent < (vmu.xPercent + vmu.widthPercent) &&
                    (existingHide.xPercent + existingHide.widthPercent) > vmu.xPercent &&
                    existingHide.yPercent < (vmu.yPercent + vmu.heightPercent) &&
                    (existingHide.yPercent + existingHide.heightPercent) > vmu.yPercent
                if (overlapsVmu) {
                    existingHide.xPercent = defaultHideX
                    existingHide.yPercent = defaultHideY
                    layoutDb.saveControl(consoleKey, ff.dbKey, existingHide, currentConsole)
                }
            }
            if (isNdsMicActive && !controls.containsKey("btn_mic")) {
                controls["btn_mic"] = when {
                    isSquare -> ControlBounds("btn_mic", 0.64f, 0.56f, 0.15f, 0.056f, 0.90f)
                    isPortrait -> ControlBounds("btn_mic", 0.04f, 0.645f, 0.16f, 0.048f, 1.0f)
                    else -> ControlBounds("btn_mic", 0.03f, 0.28f, 0.12f, 0.09f, 0.80f)
                }
            } else if (!isNdsMicActive) {
                controls.remove("btn_mic")
            }
        }
        selectedControl = null
        invalidateChassisCache()
        invalidate()
    }

    fun resetLayout() {
        val consoleKey = LayoutDB.getConsoleBaseKey(currentConsole, isPsxDualAnalogActive)
        val ff = if (width > 0 && height > 0) ScreenFormFactor.fromDimensions(width, height) else currentFormFactor
        currentFormFactor = ff
        currentOrientation = ff.dbKey
        layoutDb.resetLayout(consoleKey, ff.dbKey, currentConsole, isPsxDualAnalogActive)
        controls.clear()
        controls.putAll(
            ControlLayoutEngine.buildDefaultControls(
                console = currentConsole,
                formFactor = ff,
                widthPx = if (width > 0) width.toFloat() else 1080f,
                heightPx = if (height > 0) height.toFloat() else 1920f,
                isPsxDualAnalog = isPsxDualAnalogActive
            )
        )
        ensureVmuControl(ff)
        selectedControl = null
        onControlSelectionChanged?.invoke(null, 100, 85)
        invalidateChassisCache()
        invalidate()
    }

    fun saveLayout() {
        val consoleKey = LayoutDB.getConsoleBaseKey(currentConsole, isPsxDualAnalogActive)
        val ff = if (width > 0 && height > 0) ScreenFormFactor.fromDimensions(width, height) else currentFormFactor
        for (c in controls.values) {
            layoutDb.saveControl(consoleKey, ff.dbKey, c, currentConsole, isPsxDualAnalogActive)
        }
        invalidateChassisCache()
    }

    private fun ensureVmuControl(formFactor: ScreenFormFactor) {
        if (!controls.containsKey("vmu_screen")) {
            val w = if (width > 0) width.toFloat() else 1080f
            val h = if (height > 0) height.toFloat() else 1920f
            val bounds = calculateVmuBounds(w, h, formFactor)
            val xPct = bounds.left / w
            val yPct = bounds.top / h
            val widthPct = bounds.width() / w
            val heightPct = bounds.height() / h
            controls["vmu_screen"] = ControlBounds("vmu_screen", xPct, yPct, widthPct, heightPct, 0.90f)
        }
    }

    fun adjustSelectedSize(deltaPercent: Float) {
        selectedControl?.let { c ->
            val factor = 1.0f + deltaPercent
            val newW = (c.widthPercent * factor).coerceIn(0.06f, 0.65f)
            val newH = (c.heightPercent * factor).coerceIn(0.04f, 0.65f)

            val centerX = c.xPercent + c.widthPercent / 2f
            val centerY = c.yPercent + c.heightPercent / 2f

            c.widthPercent = newW
            c.heightPercent = newH
            c.xPercent = (centerX - newW / 2f).coerceIn(0f, 1f - newW)
            c.yPercent = (centerY - newH / 2f).coerceIn(0f, 1f - newH)

            notifySelectionChanged(c)
            invalidate()
        }
    }

    fun adjustSelectedAlpha(deltaAlpha: Float) {
        selectedControl?.let { c ->
            c.alpha = (c.alpha + deltaAlpha).coerceIn(0.15f, 1.0f)
            notifySelectionChanged(c)
            invalidate()
        }
    }

    private fun notifySelectionChanged(c: ControlBounds?) {
        if (c == null) {
            onControlSelectionChanged?.invoke(null, 100, 85)
        } else {
            val friendlyName = when (c.name) {
                "dpad" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("D-Pad", "Cruceta (D-Pad)")
                "stick" -> if (currentConsole == ConsoleType.N64 && isN64DpadActive) {
                    com.retrosnes.emulator.ui.AppLanguageManager.tr("N64 D-Pad", "Cruceta N64")
                } else {
                    com.retrosnes.emulator.ui.AppLanguageManager.tr("Analog Stick (360°)", "Palanca Analógica (360°)")
                }
                "stick_r" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Right Analog Stick (PSX)", "Palanca Analógica Derecha (PSX)")
                "btn_analog" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("ANALOG Button (PSX)", "Botón ANALOG (PSX)")
                "btn_toggle" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Stick / D-Pad Mode (N64)", "Modo Stick / Cruceta (N64)")
                "abxy" -> when (currentConsole) {
                    ConsoleType.GENESIS -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Genesis Buttons (A, B, C)", "Botones Genesis (A, B, C)")
                    ConsoleType.PSX -> com.retrosnes.emulator.ui.AppLanguageManager.tr("PlayStation Buttons (✕, ○, △, □)", "Botones PlayStation (✕, ○, △, □)")
                    ConsoleType.PSP -> com.retrosnes.emulator.ui.AppLanguageManager.tr("PSP Buttons (✕, ○, △, □)", "Botones PSP (✕, ○, △, □)")
                    ConsoleType.N64 -> com.retrosnes.emulator.ui.AppLanguageManager.tr("N64 Buttons (A, B, C-Pad)", "Botones N64 (A, B, C-Pad)")
                    else -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Buttons (A, B, X, Y)", "Botones (A, B, X, Y)")
                }
                "ab" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Buttons (B, A)", "Botones (B, A)")
                "btn_l" -> if (currentConsole == ConsoleType.PSX) com.retrosnes.emulator.ui.AppLanguageManager.tr("L1 Trigger", "Gatillo L1") else com.retrosnes.emulator.ui.AppLanguageManager.tr("L Trigger", "Gatillo L")
                "btn_r" -> if (currentConsole == ConsoleType.PSX) com.retrosnes.emulator.ui.AppLanguageManager.tr("R1 Trigger", "Gatillo R1") else com.retrosnes.emulator.ui.AppLanguageManager.tr("R Trigger", "Gatillo R")
                "btn_l2" -> if (currentConsole == ConsoleType.N3DS) com.retrosnes.emulator.ui.AppLanguageManager.tr("ZL Trigger", "Gatillo ZL") else com.retrosnes.emulator.ui.AppLanguageManager.tr("L2 Trigger", "Gatillo L2")
                "btn_z" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Z Trigger (N64)", "Gatillo Z (N64)")
                "btn_r2" -> if (currentConsole == ConsoleType.N3DS) com.retrosnes.emulator.ui.AppLanguageManager.tr("ZR Trigger", "Gatillo ZR") else com.retrosnes.emulator.ui.AppLanguageManager.tr("R2 Trigger", "Gatillo R2")
                "select" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Select Button", "Botón Select")
                "start" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Start Button", "Botón Start")
                "btn_mic" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("NDS Microphone (Blow)", "Micrófono NDS (Soplar)")
                "btn_hide_controls" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Hide Controls Button", "Botón Ocultar Controles")
                "vmu_screen" -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Virtual Pet Screen", "Pantalla Mascota Virtual")
                else -> c.name
            }
            val scalePct = (c.widthPercent * 250).toInt().coerceIn(40, 200)
            val alphaPct = (c.alpha * 100).toInt()
            onControlSelectionChanged?.invoke(friendlyName, scalePct, alphaPct)
        }
    }

    private fun calculateVmuBounds(w: Float, h: Float, formFactor: ScreenFormFactor): RectF {
        val wPct: Float
        val xPct: Float
        val yPct: Float
        when {
            formFactor.isSquare -> {
                if (currentConsole == ConsoleType.PSX) {
                    wPct = 0.15f
                    xPct = 0.425f
                    yPct = 0.625f
                } else {
                    wPct = 0.18f
                    xPct = 0.41f
                    yPct = 0.66f
                }
            }
            formFactor.isPortraitLike -> {
            when (currentConsole) {
                ConsoleType.SNES -> {
                    wPct = 0.22f
                    xPct = 0.390f // En el centro entre L y R
                    yPct = 0.445f
                }
                ConsoleType.PSX -> {
                    wPct = 0.22f
                    xPct = 0.390f // En el centro entre L2 y R2 sin pisar la chapita superior
                    yPct = 0.455f
                }
                ConsoleType.GBA -> {
                    wPct = 0.21f
                    xPct = 0.395f // En el centro entre L y R
                    yPct = 0.450f
                }
                ConsoleType.GENESIS -> {
                    wPct = 0.21f
                    xPct = 0.680f // Arriba a la derecha sobre el arco ABC
                    yPct = 0.450f
                }
                ConsoleType.NES -> {
                    wPct = 0.21f
                    xPct = 0.680f // Arriba a la derecha sobre los botones AB
                    yPct = 0.460f
                }
                ConsoleType.GB -> {
                    wPct = 0.21f
                    xPct = 0.680f // Arriba a la derecha sobre los botones AB
                    yPct = 0.460f
                }
                ConsoleType.N64 -> {
                    wPct = 0.19f
                    xPct = 0.510f // Perfectamente acoplada entre Z y R: "L, Z, MASCOTA, R"
                    yPct = 0.435f
                }
                ConsoleType.NDS -> {
                    wPct = 0.18f
                    xPct = 0.410f // En la base inferior central despejada
                    yPct = 0.895f
                }
                ConsoleType.PSP -> {
                    wPct = 0.21f
                    xPct = 0.395f // En el centro entre L y R
                    yPct = 0.445f
                }
                ConsoleType.N3DS -> {
                    wPct = 0.16f
                    xPct = 0.420f // En el centro despejado sobre ZL/ZR
                    yPct = 0.555f
                }
            }
        }
            else -> {
            // Modo Horizontal: Ubicación despejada en el lateral derecho superior/medio
            // para no estorbar la pantalla de juego ni amontonarse en el centro
            when (currentConsole) {
                ConsoleType.PSX -> {
                    wPct = 0.13f
                    xPct = 0.840f
                    yPct = 0.260f
                }
                ConsoleType.N64 -> {
                    wPct = 0.13f
                    xPct = 0.840f
                    yPct = 0.260f
                }
                ConsoleType.NDS -> {
                    wPct = 0.13f
                    xPct = 0.840f
                    yPct = 0.260f
                }
                ConsoleType.PSP -> {
                    wPct = 0.13f
                    xPct = 0.840f
                    yPct = 0.260f
                }
                ConsoleType.N3DS -> {
                    wPct = 0.12f
                    xPct = 0.855f
                    yPct = 0.220f
                }
                else -> {
                    wPct = 0.14f
                    xPct = 0.830f
                    yPct = 0.280f
                }
            }
        }
        }
        val vw = w * wPct
        val vh = vw * 0.84f
        val vx = w * xPct
        val vy = h * yPct
        miniVmuBounds.set(vx, vy, vx + vw, vy + vh)
        return miniVmuBounds
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        // Limpiar completamente el Paint compartido para que ningún botón o shader altere el alpha global del chasis
        paint.reset()
        paint.isAntiAlias = true
        paint.alpha = 255
        paint.shader = null
        paint.xfermode = null
        paint.colorFilter = null

        val formFactor = ScreenFormFactor.fromDimensions(width, height)
        currentFormFactor = formFactor
        val isPortrait = formFactor.isPortraitLike || formFactor.isSquare

        val hasClip = canvas.getClipBounds(clipBoundsRect)
        if (hasClip) {
            drawClipRectF.set(
                clipBoundsRect.left.toFloat(),
                clipBoundsRect.top.toFloat(),
                clipBoundsRect.right.toFloat(),
                clipBoundsRect.bottom.toFloat()
            )
        }

        // 1. Chasis de la consola actual
        drawConsoleChassis(canvas, w, h, isPortrait)

        // 1.5. Pantalla LCD Mascota Virtual (actualización ligera para no frenar el hilo UI)
        val vmuCtrl = controls["vmu_screen"]
        val isAlertActive = tamagotchiWidget.engine.isAchievementAlertActive()
        val isSpeechActive = if (isTamagotchiVisible) tamagotchiWidget.engine.isSpeechActive() else false
        if (isTamagotchiVisible || isAlertActive) {
            tamagotchiWidget.engine.update(System.currentTimeMillis())
        }
        val is4PLinkVmu = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode && currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4
        val shouldDrawVmu = (!isPetHidden || isEditMode) && !is4PLinkVmu
        if (isTamagotchiVisible && shouldDrawVmu && vmuCtrl != null && ((!isGamepadActive && !isManualHidden) || isEditMode)) {
            drawVmuRect.set(
                vmuCtrl.xPercent * w,
                vmuCtrl.yPercent * h,
                (vmuCtrl.xPercent + vmuCtrl.widthPercent) * w,
                (vmuCtrl.yPercent + vmuCtrl.heightPercent) * h
            )
            tamagotchiWidget.drawMiniVmu(canvas, drawVmuRect, vmuCtrl.alpha)
            if (isMonitoringActive && windowVisibility == View.VISIBLE && isShown) {
                val delayMs = if (isSpeechActive || isAlertActive || tamagotchiWidget.engine.isPreSpeechAlertActive) 60L else maxOf(tamagotchiWidget.engine.recommendedFrameDelayMs, 140L)
                postInvalidateDelayed(
                    delayMs,
                    (drawVmuRect.left - 4f).toInt(),
                    (drawVmuRect.top - 4f).toInt().coerceAtLeast(0),
                    (drawVmuRect.right + 4f).toInt(),
                    (drawVmuRect.bottom + 4f).toInt()
                )
            }
        }

        // 2. Controles virtuales táctiles (Primero dibujamos los stickers para que queden integrados en la carcasa y debajo de los botones)
        if ((!isGamepadActive && !isManualHidden) || isEditMode) {
            if (!isMouseMode || isEditMode) {
                for ((name, c) in controls) {
                    if (!name.startsWith("sticker_")) continue
                    drawCtrlRect.set(
                        c.xPercent * w,
                        c.yPercent * h,
                        (c.xPercent + c.widthPercent) * w,
                        (c.yPercent + c.heightPercent) * h
                    )
                    drawCustomSticker(canvas, drawCtrlRect, name, c.alpha)
                    if (isEditMode) {
                        canvas.drawRoundRect(drawCtrlRect, 16f, 16f, editSelectionPaint)
                        if (selectedControl == c) {
                            paint.style = Paint.Style.FILL
                            paint.color = 0x4400E5FF
                            canvas.drawRoundRect(drawCtrlRect, 16f, 16f, paint)
                        }
                    }
                }

                for ((name, c) in controls) {
                    if (name == "vmu_screen" && !isEditMode) continue
                    if (name.startsWith("sticker_")) continue
                    drawCtrlRect.set(
                        c.xPercent * w,
                        c.yPercent * h,
                        (c.xPercent + c.widthPercent) * w,
                        (c.yPercent + c.heightPercent) * h
                    )

                    drawLayerRect.set(drawCtrlRect.left - 25f, drawCtrlRect.top - 25f, drawCtrlRect.right + 25f, drawCtrlRect.bottom + 25f)
                    if (hasClip && !RectF.intersects(drawLayerRect, drawClipRectF)) {
                        continue
                    }

                    val alphaInt = (c.alpha * 255).toInt().coerceIn(30, 255)
                    val needsLayer = alphaInt < 255
                    val count = if (needsLayer) canvas.saveLayerAlpha(drawLayerRect, alphaInt) else 0

                    when (name) {
                        "stick" -> {
                            if (currentConsole == ConsoleType.N64 && isN64DpadActive) {
                                drawRealisticDpad(canvas, drawCtrlRect, isPortrait)
                            } else {
                                drawRealisticStick(canvas, drawCtrlRect, isPortrait, stickNormalizedX, stickNormalizedY)
                            }
                        }
                        "stick_r" -> {
                            if (currentConsole == ConsoleType.N3DS) {
                                drawN3dsCStick(canvas, drawCtrlRect, rightStickNormalizedX, rightStickNormalizedY)
                            } else {
                                drawRealisticStick(canvas, drawCtrlRect, isPortrait, rightStickNormalizedX, rightStickNormalizedY)
                            }
                        }
                        "btn_analog" -> drawPsxAnalogButton(canvas, drawCtrlRect, false)
                        "btn_toggle" -> drawN64ToggleButton(canvas, drawCtrlRect, false)
                        "dpad" -> drawRealisticDpad(canvas, drawCtrlRect, isPortrait)
                        "abxy" -> {
                            when (currentConsole) {
                                ConsoleType.GENESIS -> drawRealisticGenesisABC(canvas, drawCtrlRect, isPortrait)
                                ConsoleType.PSX, ConsoleType.PSP -> drawRealisticPSX(canvas, drawCtrlRect, isPortrait)
                                ConsoleType.N64 -> drawRealisticN64(canvas, drawCtrlRect, isPortrait)
                                else -> drawRealisticABXY(canvas, drawCtrlRect, isPortrait)
                            }
                        }
                        "ab" -> drawRealisticAB(canvas, drawCtrlRect, isPortrait)
                        "btn_l" -> drawRealisticShoulder(canvas, drawCtrlRect, if (currentConsole == ConsoleType.PSX) "L1" else "L", (currentPadMask and SNESButton.L) != 0)
                        "btn_r" -> drawRealisticShoulder(canvas, drawCtrlRect, if (currentConsole == ConsoleType.PSX) "R1" else "R", (currentPadMask and SNESButton.R) != 0)
                        "btn_l2" -> drawRealisticShoulder(canvas, drawCtrlRect, if (currentConsole == ConsoleType.N3DS) "ZL" else "L2", (currentPadMask and SNESButton.L2) != 0)
                        "btn_z" -> drawRealisticShoulder(canvas, drawCtrlRect, "Z", (currentPadMask and SNESButton.L2) != 0)
                        "btn_r2" -> drawRealisticShoulder(canvas, drawCtrlRect, if (currentConsole == ConsoleType.N3DS) "ZR" else "R2", (currentPadMask and SNESButton.R2) != 0)
                        "select" -> drawRubberPill(canvas, drawCtrlRect, "SELECT", (currentPadMask and SNESButton.SELECT) != 0)
                        "start" -> drawRubberPill(canvas, drawCtrlRect, "START", (currentPadMask and SNESButton.START) != 0)
                        "btn_mic" -> drawMicButton(canvas, drawCtrlRect, (currentPadMask and SNESButton.L2) != 0)
                        "btn_hide_controls" -> drawHideControlsButton(canvas, drawCtrlRect, isManualHidden)
                    }

                    if (needsLayer) canvas.restoreToCount(count)

                    // Resaltado visual en modo edición
                    if (isEditMode) {
                        val size = min(drawCtrlRect.width(), drawCtrlRect.height())
                        val cx = drawCtrlRect.centerX()
                        val cy = drawCtrlRect.centerY()

                        if (name == "stick" || name == "stick_r" || name == "dpad" || name == "abxy" || (name == "ab" && (currentConsole == ConsoleType.GB || currentConsole == ConsoleType.GBA))) {
                            val r = if (name == "stick" || name == "stick_r") {
                                if (currentConsole == ConsoleType.PSX) size * 0.46f else size * 0.49f
                            } else size * 0.49f
                            canvas.drawCircle(cx, cy, r, editSelectionPaint)
                            if (selectedControl == c) {
                                paint.style = Paint.Style.FILL
                                paint.color = 0x4400E5FF
                                canvas.drawCircle(cx, cy, r, paint)
                            }
                        } else {
                            canvas.drawRoundRect(drawCtrlRect, 16f, 16f, editSelectionPaint)
                            if (selectedControl == c) {
                                paint.style = Paint.Style.FILL
                                paint.color = 0x4400E5FF
                                canvas.drawRoundRect(drawCtrlRect, 16f, 16f, paint)
                            }
                        }
                    }
                }
            }
        }

        // Si los controles táctiles están ocultos por el usuario, mantener visible el botón para restaurarlos
        if (isManualHidden && !isEditMode) {
            controls["btn_hide_controls"]?.let { c ->
                drawCtrlRect.set(
                    c.xPercent * w,
                    c.yPercent * h,
                    (c.xPercent + c.widthPercent) * w,
                    (c.yPercent + c.heightPercent) * h
                )
                drawHideControlsButton(canvas, drawCtrlRect, true)
            }
        }

        // Botones de Mouse Virtual (Mouse SNES)
        if (isMouseMode && !isManualHidden) {
            drawMouseButtons(canvas, w, h, isPortrait)
        }

        // 3. Notificación flotante de logros en la barra superior (Vertical y Horizontal)
        if (isAlertActive) {
            if (isPortrait && topBarTitleView?.alpha != 0f) {
                topBarTitleView?.alpha = 0f
            }
            tamagotchiWidget.drawTopPortraitAchievementBanner(canvas, w, h)
            wasAchievementBannerDrawn = true
            postInvalidateDelayed(33L)
        } else if (wasAchievementBannerDrawn) {
            if (isPortrait) {
                topBarTitleView?.alpha = 1f
            }
            wasAchievementBannerDrawn = false
            invalidate()
        }

        // 4. Subtítulos dinámicos en pantalla de juego (solo si el motor emite habla; los logros ya tienen banner superior y animación en Pocket Buddy)
        if (areSubtitlesEnabled && isSpeechActive) {
            val subtitleText = tamagotchiWidget.engine.currentSpeechText
            if (!subtitleText.isNullOrBlank()) {
                drawGameSubtitles(canvas, w, h, isPortrait, subtitleText)
                postInvalidateDelayed(33L)
            }
        }
    }

    private fun drawZapperShotEffect(canvas: Canvas, x: Float, y: Float, elapsed: Long) {
        val progress = (elapsed / 120f).coerceIn(0f, 1f)
        val alpha = ((1f - progress) * 255).toInt()
        val density = resources.displayMetrics.density
        val radius = 18f * density + progress * 24f * density

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * density
        paint.color = Color.argb(alpha, 255, 60, 60)
        canvas.drawCircle(x, y, radius, paint)

        paint.strokeWidth = 2f * density
        paint.color = Color.argb(alpha, 255, 255, 255)
        canvas.drawLine(x - radius - 10f, y, x + radius + 10f, y, paint)
        canvas.drawLine(x, y - radius - 10f, x, y + radius + 10f, paint)

        paint.style = Paint.Style.FILL
        paint.color = Color.argb(alpha, 255, 220, 0)
        canvas.drawCircle(x, y, 6f * density, paint)
    }

    private fun drawSkinnedMouseButton(
        canvas: Canvas,
        rect: RectF,
        label: String,
        subLabel: String?,
        baseColor: Int,
        isPressed: Boolean,
        cornerRadius: Float
    ) {
        val density = resources.displayMetrics.density
        val pressOffset = if (isPressed) 2.8f * density else 0f

        // 1. Cavidad cóncava en el chasis (Socket Rim)
        val socketRect = RectF(
            rect.left - 2.5f * density,
            rect.top - 2.5f * density,
            rect.right + 2.5f * density,
            rect.bottom + 3.5f * density
        )
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = 0xFF0B0B10.toInt()
        canvas.drawRoundRect(socketRect, cornerRadius + 2f * density, cornerRadius + 2f * density, paint)

        // 2. Extrusión 3D inferior del botón
        if (!isPressed) {
            val extrudeRect = RectF(rect.left, rect.top + 3.2f * density, rect.right, rect.bottom + 3.2f * density)
            paint.color = darkenColor(baseColor, 0.50f)
            canvas.drawRoundRect(extrudeRect, cornerRadius, cornerRadius, paint)
        }

        // 3. Superficie principal con gradiente del skin actual
        val faceRect = RectF(rect.left, rect.top + pressOffset, rect.right, rect.bottom + pressOffset)
        val topCol = if (isPressed) lightenColor(baseColor, 0.35f) else lightenColor(baseColor, 0.18f)
        val botCol = if (isPressed) baseColor else darkenColor(baseColor, 0.22f)
        paint.shader = LinearGradient(
            faceRect.left, faceRect.top,
            faceRect.left, faceRect.bottom,
            topCol, botCol,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(faceRect, cornerRadius, cornerRadius, paint)
        paint.shader = null

        // 4. Bisel superior especular 3D
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = if (isPressed) 2f * density else 1.2f * density
        paint.color = if (isPressed) Color.argb(210, 255, 255, 255) else Color.argb(85, 255, 255, 255)
        canvas.drawRoundRect(faceRect, cornerRadius, cornerRadius, paint)
        paint.style = Paint.Style.FILL

        // 5. Indicador LED lateral de botón
        val ledRadius = 3.2f * density
        val ledCx = faceRect.left + 14f * density
        val ledCy = faceRect.centerY()
        paint.color = if (isPressed) 0xFF00FF88.toInt() else darkenColor(baseColor, 0.45f)
        canvas.drawCircle(ledCx, ledCy, ledRadius, paint)

        // 6. Texto grabado 3D
        textPaint.textSize = 11.5f * density
        val textY = if (subLabel != null) faceRect.centerY() - 1f * density else faceRect.centerY() + 4f * density
        textPaint.color = Color.argb(110, 0, 0, 0)
        canvas.drawText(label, faceRect.centerX() + 4f * density, textY + 1.2f * density, textPaint)
        textPaint.color = Color.WHITE
        canvas.drawText(label, faceRect.centerX() + 4f * density, textY, textPaint)

        if (subLabel != null) {
            textPaint.textSize = 8.5f * density
            textPaint.color = Color.argb(190, 235, 235, 245)
            canvas.drawText(subLabel, faceRect.centerX() + 4f * density, faceRect.centerY() + 10.5f * density, textPaint)
        }
    }

    private fun drawMouseButtons(canvas: Canvas, w: Float, h: Float, isPortrait: Boolean) {
        val density = resources.displayMetrics.density
        val skinPrimary = currentTheme.primaryColorInt
        val skinSecondary = currentTheme.secondaryColorInt
        val leftAccent = currentTheme.buttonAColorInt
        val rightAccent = currentTheme.buttonBColorInt
        val padBaseColor = currentTheme.secondaryColorInt

        if (isPortrait) {
            // Modo Vertical: Carcasa de Mouse / Trackpad integrada con el Skin actual
            val padLeft = 18f * density
            val padRight = w - 18f * density
            val padTop = (gameViewportRect.bottom + 14f * density).coerceAtLeast(h * 0.44f)
            val btnH = 54f * density
            val btnBottom = h - 20f * density
            val btnTop = btnBottom - btnH
            val padBottom = btnTop - 12f * density

            mouseTrackpadRect.set(padLeft, padTop, padRight, padBottom)

            // 1. Marco exterior biselado 3D (Socket del Trackpad) con colores del skin
            val outerHousing = RectF(
                padLeft - 4f * density,
                padTop - 4f * density,
                padRight + 4f * density,
                padBottom + 4f * density
            )
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = darkenColor(skinSecondary, 0.55f)
            canvas.drawRoundRect(outerHousing, 18f * density, 18f * density, paint)

            // 2. Superficie mate de Trackpad de precisión con gradiente del skin
            val surfaceTop = darkenColor(padBaseColor, 0.25f)
            val surfaceBot = darkenColor(padBaseColor, 0.48f)
            paint.shader = LinearGradient(
                mouseTrackpadRect.left, mouseTrackpadRect.top,
                mouseTrackpadRect.left, mouseTrackpadRect.bottom,
                surfaceTop, surfaceBot,
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(mouseTrackpadRect, 15f * density, 15f * density, paint)
            paint.shader = null

            // Textura táctil sutil sobre el trackpad
            stippleShader?.let {
                canvas.drawRoundRect(mouseTrackpadRect, 15f * density, 15f * density, stipplePaint)
            }

            // 3. Cuadrícula y esquinas de precisión estilo touchpad profesional
            val inset = 12f * density
            val cornerLen = 16f * density
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f * density
            paint.color = if (isTrackpadDragLocked) leftAccent else lightenColor(skinPrimary, 0.15f)
            paint.alpha = if (isTrackpadDragLocked) 220 else 95

            // Esquina sup-izq
            canvas.drawLine(mouseTrackpadRect.left + inset, mouseTrackpadRect.top + inset, mouseTrackpadRect.left + inset + cornerLen, mouseTrackpadRect.top + inset, paint)
            canvas.drawLine(mouseTrackpadRect.left + inset, mouseTrackpadRect.top + inset, mouseTrackpadRect.left + inset, mouseTrackpadRect.top + inset + cornerLen, paint)
            // Esquina sup-der
            canvas.drawLine(mouseTrackpadRect.right - inset - cornerLen, mouseTrackpadRect.top + inset, mouseTrackpadRect.right - inset, mouseTrackpadRect.top + inset, paint)
            canvas.drawLine(mouseTrackpadRect.right - inset, mouseTrackpadRect.top + inset, mouseTrackpadRect.right - inset, mouseTrackpadRect.top + inset + cornerLen, paint)
            // Esquina inf-izq
            canvas.drawLine(mouseTrackpadRect.left + inset, mouseTrackpadRect.bottom - inset, mouseTrackpadRect.left + inset + cornerLen, mouseTrackpadRect.bottom - inset, paint)
            canvas.drawLine(mouseTrackpadRect.left + inset, mouseTrackpadRect.bottom - inset - cornerLen, mouseTrackpadRect.left + inset, mouseTrackpadRect.bottom - inset, paint)
            // Esquina inf-der
            canvas.drawLine(mouseTrackpadRect.right - inset - cornerLen, mouseTrackpadRect.bottom - inset, mouseTrackpadRect.right - inset, mouseTrackpadRect.bottom - inset, paint)
            canvas.drawLine(mouseTrackpadRect.right - inset, mouseTrackpadRect.bottom - inset - cornerLen, mouseTrackpadRect.right - inset, mouseTrackpadRect.bottom - inset, paint)

            // 4. Borde luminoso del Trackpad (resalta cuando está en modo arrastrar/pintar con doble toque)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = if (isTrackpadDragLocked || mouseDragPointerId != -1) 2.2f * density else 1.4f * density
            paint.color = when {
                isTrackpadDragLocked -> leftAccent
                mouseDragPointerId != -1 -> lightenColor(leftAccent, 0.25f)
                else -> Color.argb(90, 255, 255, 255)
            }
            canvas.drawRoundRect(mouseTrackpadRect, 15f * density, 15f * density, paint)

            // 5. Anillo visual de toque en vivo cuando el dedo se desliza por el trackpad
            if (mouseDragPointerId != -1 && mouseTrackpadRect.contains(lastMouseTouchX, lastMouseTouchY)) {
                paint.style = Paint.Style.FILL
                paint.color = if (isMouseLeftDown) Color.argb(55, Color.red(leftAccent), Color.green(leftAccent), Color.blue(leftAccent))
                              else Color.argb(35, 255, 255, 255)
                canvas.drawCircle(lastMouseTouchX, lastMouseTouchY, 22f * density, paint)

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.8f * density
                paint.color = if (isMouseLeftDown) leftAccent else Color.argb(150, 255, 255, 255)
                canvas.drawCircle(lastMouseTouchX, lastMouseTouchY, 22f * density, paint)
            }

            // 6. Etiqueta central informativa
            paint.style = Paint.Style.FILL
            paint.color = if (isTrackpadDragLocked) leftAccent else Color.argb(135, 220, 220, 235)
            paint.textSize = 10.5f * density
            paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            paint.textAlign = Paint.Align.CENTER
            val statusTitle = if (isTrackpadDragLocked) {
                com.retrosnes.emulator.ui.AppLanguageManager.tr("● DRAG LOCK ACTIVE (DRAG / PAINT)", "● CLICK SOSTENIDO ACTIVO (ARRASTRAR / PINTAR)")
            } else {
                com.retrosnes.emulator.ui.AppLanguageManager.tr("SNES MOUSE • 1:1 TRACKPAD", "MOUSE SNES • TRACKPAD 1:1")
            }
            val statusSub = if (isTrackpadDragLocked) {
                com.retrosnes.emulator.ui.AppLanguageManager.tr("Lift finger to finish stroke", "Suelta el dedo para terminar el trazo")
            } else {
                com.retrosnes.emulator.ui.AppLanguageManager.tr("Tap = Click  •  Double-tap & hold = Drag", "Toque = Click  •  Doble toque sin soltar = Arrastrar")
            }
            canvas.drawText(statusTitle, mouseTrackpadRect.centerX(), mouseTrackpadRect.centerY() - 4f * density, paint)
            paint.textSize = 9f * density
            paint.color = Color.argb(105, 200, 200, 220)
            canvas.drawText(statusSub, mouseTrackpadRect.centerX(), mouseTrackpadRect.centerY() + 10f * density, paint)

            // 7. Botones de Click Izquierdo y Derecho con relieve 3D y colores del Skin
            val gap = 10f * density
            val btnWidth = (padRight - padLeft - gap) / 2f
            mouseLeftBtnRect.set(padLeft, btnTop, padLeft + btnWidth, btnBottom)
            mouseRightBtnRect.set(padLeft + btnWidth + gap, btnTop, padRight, btnBottom)

            drawSkinnedMouseButton(
                canvas,
                mouseLeftBtnRect,
                com.retrosnes.emulator.ui.AppLanguageManager.tr("LEFT CLICK", "CLICK IZQ"),
                if (isTrackpadDragLocked) com.retrosnes.emulator.ui.AppLanguageManager.tr("HELD", "SOSTENIDO") else com.retrosnes.emulator.ui.AppLanguageManager.tr("ACTION / PAINT", "ACCIÓN / PINTAR"),
                leftAccent,
                isMouseLeftDown,
                12f * density
            )
            drawSkinnedMouseButton(
                canvas,
                mouseRightBtnRect,
                com.retrosnes.emulator.ui.AppLanguageManager.tr("RIGHT CLICK", "CLICK DER"),
                com.retrosnes.emulator.ui.AppLanguageManager.tr("SECONDARY", "SECUNDARIO"),
                rightAccent,
                isMouseRightDown,
                12f * density
            )
        } else {
            // Modo Horizontal: Botones ergonómicos estilizados con el Skin actual en las esquinas inferiores
            mouseTrackpadRect.setEmpty()
            val btnW = 112f * density
            val btnH = 48f * density
            val margin = 18f * density
            val baseY = h - btnH - 16f * density

            mouseLeftBtnRect.set(margin, baseY, margin + btnW, baseY + btnH)
            mouseRightBtnRect.set(w - margin - btnW, baseY, w - margin, baseY + btnH)

            drawSkinnedMouseButton(
                canvas,
                mouseLeftBtnRect,
                "CLICK IZQ",
                if (isTrackpadDragLocked) "SOSTENIDO" else null,
                leftAccent,
                isMouseLeftDown,
                12f * density
            )
            drawSkinnedMouseButton(
                canvas,
                mouseRightBtnRect,
                "CLICK DER",
                null,
                rightAccent,
                isMouseRightDown,
                12f * density
            )
        }
    }

    private val clearXfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    private var gameViewportRect = RectF()
    private var secondaryViewportRect = RectF()
    private var secondaryBezelRect = RectF()
    var onSecondaryScreenClicked: (() -> Unit)? = null
    var onMiniScreenClicked: ((player: Int) -> Unit)? = null
    val miniViewportRects = Array(3) { RectF() }
    var onPrimaryScreenClicked: (() -> Unit)? = null
    var onPrimaryScreenTapAt: ((x: Float, y: Float, viewport: RectF) -> Unit)? = null
    private var primaryTapStartX = 0f
    private var primaryTapStartY = 0f
    private var primaryTapStartTime = 0L
    var activeTouchPlayer: Int = 1
        set(value) {
            field = value
            postInvalidate()
        }

    var isWirelessLinkMode: Boolean = false
        set(value) {
            field = value
            if (value) {
                secondaryViewportRect.setEmpty()
                secondaryBezelRect.setEmpty()
            }
            postInvalidate()
        }

    // Periféricos: Pistola NES y Mouse SNES
    var isZapperMode: Boolean = false
        set(value) {
            field = value
            postInvalidate()
        }
    var onLightgunShot: ((x: Int, y: Int) -> Unit)? = null
    var onDsTouch: ((x: Int, y: Int, pressed: Boolean) -> Unit)? = null
    var onDsTouchPlayer: ((player: Int, x: Int, y: Int, pressed: Boolean) -> Unit)? = null
    var on3dsTouchListener: ((x: Float, y: Float, action: Int) -> Unit)? = null
    var n3dsSwapScreens: Boolean = false
    var onPlayerBadgeClicked: ((player: Int) -> Unit)? = null
    private var dsP1TouchPointerId: Int = -1
    private var dsP2TouchPointerId: Int = -1
    private var n3dsTouchPointerId: Int = -1
    private val p1BadgeRect = RectF()
    private val p2BadgeRect = RectF()

    var isMouseMode: Boolean = false
        set(value) {
            field = value
            if (!value) {
                isTrackpadDragLocked = false
                isMouseLeftDown = false
                isMouseRightDown = false
                mouseAccumX = 0f
                mouseAccumY = 0f
            }
            postInvalidate()
        }
    var mouseSensitivity: Float = 0.40f
    var onMouseMove: ((dx: Int, dy: Int) -> Unit)? = null
    var onMouseButton: ((button: Int, isDown: Boolean) -> Unit)? = null

    private var lastMouseTouchX = 0f
    private var lastMouseTouchY = 0f
    private var mouseAccumX = 0f
    private var mouseAccumY = 0f
    private var isMouseDragging = false
    private var mouseDragPointerId = -1
    private var mouseLeftPointerId = -1
    private var mouseRightPointerId = -1
    private var mouseDragStartX = 0f
    private var mouseDragStartY = 0f
    private var mouseDragStartTime = 0L
    private var lastTrackpadTapTime = 0L
    private var lastTrackpadTapX = 0f
    private var lastTrackpadTapY = 0f
    private var isTrackpadDragLocked = false
    private val pendingTapReleaseRunnable = Runnable {
        if (!isTrackpadDragLocked && mouseLeftPointerId == -1) {
            isMouseLeftDown = false
            onMouseButton?.invoke(0, false)
            invalidate()
        }
    }
    private val mouseTrackpadRect = RectF()
    private val mouseLeftBtnRect = RectF()
    private val mouseRightBtnRect = RectF()
    private var isMouseLeftDown = false
    private var isMouseRightDown = false

    private var zapperFlashX = -1f
    private var zapperFlashY = -1f
    private var zapperFlashTime = 0L

    fun updateGameScreenRect(rect: RectF, secRect: RectF? = null, miniRects: Array<RectF>? = null) {
        gameViewportRect.set(rect)
        val isLink = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode && (currentConsole == ConsoleType.GB || currentConsole == ConsoleType.GBA || currentConsole == ConsoleType.NDS)
        if (isLink && secRect != null && secRect.width() > 0) {
            secondaryViewportRect.set(secRect)
        } else {
            secondaryViewportRect.setEmpty()
            secondaryBezelRect.setEmpty()
        }
        if (miniRects != null && isLink && currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4) {
            for (i in 0..2) {
                if (i < miniRects.size) miniViewportRects[i].set(miniRects[i])
                else miniViewportRects[i].setEmpty()
            }
        } else {
            for (r in miniViewportRects) r.setEmpty()
        }
        postInvalidate()
    }

    private val brandBadgeRect = RectF()

    private fun drawConsoleBrandBadge(canvas: Canvas, outerBezel: RectF, density: Float) {
        val badgeH = 17f * density
        val badgeW = (outerBezel.width() * 0.58f).coerceIn(160f * density, 250f * density)
        val badgeLeft = outerBezel.centerX() - badgeW / 2f
        val badgeTop = outerBezel.bottom + 3.0f * density
        val badgeRect = RectF(badgeLeft, badgeTop, badgeLeft + badgeW, badgeTop + badgeH)
        brandBadgeRect.set(badgeRect)
        val corner = 5.5f * density

        // 1. Fondo oscuro biselado a juego con la Mascota Virtual (Color.rgb(22, 24, 30))
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(22, 24, 30)
        canvas.drawRoundRect(badgeRect, corner, corner, paint)

        // 2. Borde exterior con sutil relieve 3D a juego con el VMU
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f * density
        paint.color = Color.argb(55, 255, 255, 255)
        canvas.drawRoundRect(badgeRect, corner, corner, paint)

        // 3. Título oficial estilizado "SF-EMU" con colores oficiales + Marca de cada consola vertical
        val origTypeface = textPaint.typeface
        val origAlign = textPaint.textAlign
        val origColor = textPaint.color

        textPaint.isAntiAlias = true
        textPaint.textSize = 8.8f * density
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textPaint.textAlign = Paint.Align.LEFT

        val strS = "S"
        val strF = "F"
        val strEmu = "-EMU"
        val dotSep = "  •  "
        val brandName = when (currentConsole) {
            ConsoleType.SNES -> "16-BIT SUPER SYSTEM"
            ConsoleType.NES -> "8-BIT SYSTEM"
            ConsoleType.GB -> "MONO HANDHELD"
            ConsoleType.GBA -> "ADVANCE 32-BIT"
            ConsoleType.GENESIS -> "MEGA 16-BIT"
            ConsoleType.PSX -> "32-BIT PSX"
            ConsoleType.N64 -> "64-BIT ULTRA"
            ConsoleType.NDS -> "DUAL SCREEN"
            ConsoleType.PSP -> "PORTABLE 16:9"
            ConsoleType.N3DS -> "DUAL 3D SYSTEM"
        }

        val wS = textPaint.measureText(strS)
        val wF = textPaint.measureText(strF)
        val wEmu = textPaint.measureText(strEmu)
        val wSep = textPaint.measureText(dotSep)
        val wBrand = textPaint.measureText(brandName)
        val totalTextW = wS + wF + wEmu + wSep + wBrand

        val textY = badgeRect.centerY() + (textPaint.textSize * 0.35f)
        var curX = badgeRect.centerX() - (totalTextW / 2f)

        // S en rojo (#FF3E24)
        textPaint.color = Color.parseColor("#FF3E24")
        canvas.drawText(strS, curX, textY, textPaint)
        curX += wS

        // F en azul (#00B4FF)
        textPaint.color = Color.parseColor("#00B4FF")
        canvas.drawText(strF, curX, textY, textPaint)
        curX += wF

        // -EMU en plata (#AFB9C8)
        textPaint.color = Color.argb(200, 175, 185, 200)
        canvas.drawText(strEmu, curX, textY, textPaint)
        curX += wEmu

        // Separador sutil
        textPaint.color = Color.argb(110, 255, 255, 255)
        canvas.drawText(dotSep, curX, textY, textPaint)
        curX += wSep

        // Nombre de la marca oficial de cada consola
        val brandColor = when (currentConsole) {
            ConsoleType.SNES -> Color.parseColor("#E0E4EC")
            ConsoleType.NES -> Color.parseColor("#E60012")
            ConsoleType.GB -> Color.parseColor("#4A5B8C")
            ConsoleType.GBA -> Color.parseColor("#9D9BC8")
            ConsoleType.GENESIS -> Color.parseColor("#0088FF")
            ConsoleType.PSX -> Color.parseColor("#D0D4DC")
            ConsoleType.N64 -> Color.parseColor("#FFCC00")
            ConsoleType.NDS -> Color.parseColor("#00D2FF")
            ConsoleType.PSP -> Color.parseColor("#38BDF8")
            ConsoleType.N3DS -> Color.parseColor("#EF4444")
        }
        textPaint.color = brandColor
        canvas.drawText(brandName, curX, textY, textPaint)

        textPaint.typeface = origTypeface
        textPaint.textAlign = origAlign
        textPaint.color = origColor
    }

    private var cachedChassisBitmap: Bitmap? = null
    private var chassisBmpWidth: Int = 0
    private var chassisBmpHeight: Int = 0
    private var chassisBmpTheme: SkinTheme? = null
    private var chassisBmpConsole: ConsoleType? = null
    private var chassisBmpPortrait: Boolean = false
    private var chassisBmpFormFactor: ScreenFormFactor = ScreenFormFactor.PORTRAIT_TALL
    private var chassisBmpTouchPlayer: Int = -1
    private var chassisBmpLinkActive: Boolean = false
    private var chassisBmpViewportLeft: Float = -1f
    private var chassisBmpViewportTop: Float = -1f
    private var chassisBmpViewportRight: Float = -1f
    private var chassisBmpViewportBottom: Float = -1f

    fun invalidateChassisCache() {
        cachedChassisBitmap?.recycle()
        cachedChassisBitmap = null
        chassisBmpWidth = 0
        chassisBmpHeight = 0
    }

    private fun drawConsoleChassis(canvas: Canvas, w: Float, h: Float, isPortrait: Boolean) {
        val wInt = w.toInt()
        val hInt = h.toInt()
        if (wInt <= 0 || hInt <= 0) return

        val isLink = NativeCoreBridge.isLinkActive()
        val vpLeft = gameViewportRect.left
        val vpTop = gameViewportRect.top
        val vpRight = gameViewportRect.right
        val vpBottom = gameViewportRect.bottom
        val currentFF = ScreenFormFactor.fromDimensions(wInt, hInt)
        val themeSnap = currentTheme
        val consoleSnap = currentConsole
        val touchPlayerSnap = activeTouchPlayer

        val cached = cachedChassisBitmap
        val viewportClose = kotlin.math.abs(chassisBmpViewportLeft - vpLeft) < 2f &&
                kotlin.math.abs(chassisBmpViewportTop - vpTop) < 2f &&
                kotlin.math.abs(chassisBmpViewportRight - vpRight) < 2f &&
                kotlin.math.abs(chassisBmpViewportBottom - vpBottom) < 2f
        val matches = cached != null && !cached.isRecycled &&
                chassisBmpWidth == wInt && chassisBmpHeight == hInt &&
                chassisBmpTheme == themeSnap && chassisBmpConsole == consoleSnap &&
                chassisBmpPortrait == isPortrait && chassisBmpFormFactor == currentFF &&
                chassisBmpTouchPlayer == touchPlayerSnap &&
                chassisBmpLinkActive == isLink &&
                viewportClose

        if (!matches) {
            cachedChassisBitmap?.recycle()
            val bmp = Bitmap.createBitmap(wInt, hInt, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            drawConsoleChassisDirect(c, w, h, isPortrait)
            cachedChassisBitmap = bmp
            chassisBmpWidth = wInt
            chassisBmpHeight = hInt
            chassisBmpTheme = themeSnap
            chassisBmpConsole = consoleSnap
            chassisBmpPortrait = isPortrait
            chassisBmpFormFactor = currentFF
            chassisBmpTouchPlayer = touchPlayerSnap
            chassisBmpLinkActive = isLink
            chassisBmpViewportLeft = vpLeft
            chassisBmpViewportTop = vpTop
            chassisBmpViewportRight = vpRight
            chassisBmpViewportBottom = vpBottom
        }

        cachedChassisBitmap?.let { bmp ->
            canvas.drawBitmap(bmp, 0f, 0f, null)
        }
    }

    // ===========================================================================
    // MOTOR DE MATERIALES EN CAPAS: CRISTAL TRANSLÚCIDO (BLUR + FLUORESCENCIA + BISEL 3D)
    // Y CARCASA CLÁSICA CON PROFUNDIDAD VOLUMÉTRICA ESCULPIDA
    // ===========================================================================

    private fun blurBitmapBoxFast(bmp: Bitmap, radius: Int) {
        if (radius < 1) return
        val w = bmp.width
        val h = bmp.height
        if (w <= 2 || h <= 2) return
        val pix = IntArray(w * h)
        val tmp = IntArray(w * h)
        bmp.getPixels(pix, 0, w, 0, 0, w, h)

        val div = radius * 2 + 1
        // 2 pasadas de Box Blur (aproxima un desenfoque Gaussiano suave y orgánico)
        for (pass in 0 until 2) {
            // Horizontal
            for (y in 0 until h) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                val rowOff = y * w
                for (i in -radius..radius) {
                    val c = pix[rowOff + i.coerceIn(0, w - 1)]
                    rSum += (c shr 16) and 0xFF
                    gSum += (c shr 8) and 0xFF
                    bSum += c and 0xFF
                }
                for (x in 0 until w) {
                    tmp[rowOff + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val outIdx = (x - radius).coerceIn(0, w - 1)
                    val inIdx = (x + radius + 1).coerceIn(0, w - 1)
                    val cOut = pix[rowOff + outIdx]
                    val cIn = pix[rowOff + inIdx]
                    rSum += ((cIn shr 16) and 0xFF) - ((cOut shr 16) and 0xFF)
                    gSum += ((cIn shr 8) and 0xFF) - ((cOut shr 8) and 0xFF)
                    bSum += (cIn and 0xFF) - (cOut and 0xFF)
                }
            }
            // Vertical
            for (x in 0 until w) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -radius..radius) {
                    val c = tmp[i.coerceIn(0, h - 1) * w + x]
                    rSum += (c shr 16) and 0xFF
                    gSum += (c shr 8) and 0xFF
                    bSum += c and 0xFF
                }
                for (y in 0 until h) {
                    pix[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val outIdx = (y - radius).coerceIn(0, h - 1)
                    val inIdx = (y + radius + 1).coerceIn(0, h - 1)
                    val cOut = tmp[outIdx * w + x]
                    val cIn = tmp[inIdx * w + x]
                    rSum += ((cIn shr 16) and 0xFF) - ((cOut shr 16) and 0xFF)
                    gSum += ((cIn shr 8) and 0xFF) - ((cOut shr 8) and 0xFF)
                    bSum += (cIn and 0xFF) - (cOut and 0xFF)
                }
            }
        }
        bmp.setPixels(pix, 0, w, 0, 0, w, h)
    }

    private fun drawCrystalPcbRegion(
        canvas: Canvas,
        region: RectF,
        fullW: Float,
        fullH: Float,
        isPortrait: Boolean
    ) {
        val palette = currentTheme.crystalPalette ?: return
        val density = resources.displayMetrics.density
        val shellPrimary = Color.parseColor(palette.shellPrimaryHex)
        val shellSecondary = Color.parseColor(palette.shellSecondaryHex)
        val pcbSubstrate = Color.parseColor(palette.pcbSubstrateHex)
        val pcbTrace = Color.parseColor(palette.pcbTraceHex)
        val rimGlow = Color.parseColor(palette.rimGlowHex)

        val saveCount = canvas.save()
        canvas.clipRect(region)

        // =========================================================================
        // CAPA 1 (PROFUNDA DESENFOCADA): PLACA BASE, CAVIDADES, PISTAS Y CHIPS ICs
        // Se dibuja en un buffer propio y se desenfoca ópticamente para simular
        // la distancia real debajo de la carcasa de policarbonato esmerilado.
        // =========================================================================
        val blurScale = 0.25f
        val subW = (region.width() * blurScale).toInt().coerceAtLeast(16)
        val subH = (region.height() * blurScale).toInt().coerceAtLeast(16)
        val deepBmp = Bitmap.createBitmap(subW, subH, Bitmap.Config.ARGB_8888)
        val deepCanvas = Canvas(deepBmp)
        deepCanvas.scale(blurScale, blurScale)
        deepCanvas.translate(-region.left, -region.top)

        // 1A. Sustrato profundo de la placa base (PCB)
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            region.left, region.top,
            region.right, region.bottom,
            intArrayOf(
                darkenColor(pcbSubstrate, 0.35f),
                pcbSubstrate,
                darkenColor(shellSecondary, 0.28f)
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        deepCanvas.drawRect(region, paint)
        paint.shader = null

        // 1B. Módulos oscuros de arquitectura interna (blindajes, recortes de placa, sombras de batería)
        paint.style = Paint.Style.FILL
        val darkCavityCol = Color.argb(155, 4, 5, 10)
        val midCavityCol = Color.argb(105, Color.red(pcbSubstrate) / 2, Color.green(pcbSubstrate) / 2, Color.blue(pcbSubstrate) / 2)
        if (isPortrait) {
            val ctrlTop = region.top + fullH * 0.43f
            val ctrlH = (region.bottom - ctrlTop).coerceAtLeast(80f * density)
            // Bloques de sombra estructural en esquinas inferiores y centro como en la plantilla
            paint.color = darkCavityCol
            deepCanvas.drawRoundRect(
                RectF(region.left + region.width() * 0.04f, ctrlTop + ctrlH * 0.72f, region.left + region.width() * 0.28f, region.bottom - 12f * density),
                10f * density, 10f * density, paint
            )
            deepCanvas.drawRoundRect(
                RectF(region.right - region.width() * 0.28f, ctrlTop + ctrlH * 0.72f, region.right - region.width() * 0.04f, region.bottom - 12f * density),
                10f * density, 10f * density, paint
            )
            paint.color = midCavityCol
            deepCanvas.drawRoundRect(
                RectF(region.left + region.width() * 0.34f, ctrlTop + ctrlH * 0.10f, region.right - region.width() * 0.34f, ctrlTop + ctrlH * 0.36f),
                12f * density, 12f * density, paint
            )
        } else {
            paint.color = darkCavityCol
            deepCanvas.drawRoundRect(
                RectF(region.left + region.width() * 0.12f, region.bottom - region.height() * 0.26f, region.right - region.width() * 0.12f, region.bottom - 10f * density),
                10f * density, 10f * density, paint
            )
        }

        // 1C. Cuadrícula de plano de tierra y pistas gruesas de cobre a 45°/90°
        val gridStep = 24f * density
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f * density
        paint.color = Color.argb(45, Color.red(pcbTrace), Color.green(pcbTrace), Color.blue(pcbTrace))

        var gx = region.left + (gridStep * 0.5f)
        while (gx < region.right) {
            deepCanvas.drawLine(gx, region.top, gx, region.bottom, paint)
            gx += gridStep
        }
        var gy = region.top + (gridStep * 0.5f)
        while (gy < region.bottom) {
            deepCanvas.drawLine(region.left, gy, region.right, gy, paint)
            gy += gridStep
        }

        val seed = (currentConsole.ordinal + 1) * 97 + (if (isPortrait) 13 else 37) + (if (region.left > fullW * 0.4f) 53 else 0)
        val rnd = java.util.Random(seed.toLong())
        val tracePath = Path()
        val numBuses = if (isPortrait) 16 else 10

        for (b in 0 until numBuses) {
            val startX = region.left + rnd.nextFloat() * region.width()
            val startY = region.top + rnd.nextFloat() * region.height()
            val dirHoriz = rnd.nextBoolean()
            val seg1 = (32f + rnd.nextFloat() * 70f) * density
            val diag = (16f + rnd.nextFloat() * 30f) * density
            val seg2 = (26f + rnd.nextFloat() * 60f) * density
            val signX = if (rnd.nextBoolean()) 1f else -1f
            val signY = if (rnd.nextBoolean()) 1f else -1f

            for (lineIdx in -1..1) {
                val off = lineIdx * 3.2f * density
                tracePath.reset()
                val sx = startX + off
                val sy = startY + off
                tracePath.moveTo(sx, sy)
                val mx1: Float
                val my1: Float
                val mx2: Float
                val my2: Float
                val ex: Float
                val ey: Float
                if (dirHoriz) {
                    mx1 = sx + seg1 * signX
                    my1 = sy
                    mx2 = mx1 + diag * signX
                    my2 = my1 + diag * signY
                    ex = mx2
                    ey = my2 + seg2 * signY
                } else {
                    mx1 = sx
                    my1 = sy + seg1 * signY
                    mx2 = mx1 + diag * signX
                    my2 = my1 + diag * signY
                    ex = mx2 + seg2 * signX
                    ey = my2
                }
                tracePath.lineTo(mx1, my1)
                tracePath.lineTo(mx2, my2)
                tracePath.lineTo(ex, ey)

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.2f * density
                paint.color = Color.argb(135, Color.red(pcbTrace), Color.green(pcbTrace), Color.blue(pcbTrace))
                deepCanvas.drawPath(tracePath, paint)

                paint.style = Paint.Style.FILL
                paint.color = Color.argb(175, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
                deepCanvas.drawCircle(sx, sy, 2.8f * density, paint)
                deepCanvas.drawCircle(ex, ey, 2.8f * density, paint)
                paint.color = pcbSubstrate
                deepCanvas.drawCircle(sx, sy, 1.1f * density, paint)
                deepCanvas.drawCircle(ex, ey, 1.1f * density, paint)
            }
        }

        // 1D. Chips integrados (ICs) en la capa profunda (antes del desenfoque)
        val chipLabels = when (currentConsole) {
            ConsoleType.SNES -> arrayOf("SF-CPU 16B", "SF-PPU1", "SF-PPU2", "SF-DSP", "SF-WRAM")
            ConsoleType.NES -> arrayOf("SF-2A03", "SF-2C02", "SF-VRAM", "SF-MMC")
            ConsoleType.GB -> arrayOf("SF-DMG-CPU", "SF-LH52", "SF-AMP", "SF-REG")
            ConsoleType.GBA -> arrayOf("SF-ARM7TDMI", "SF-ewRAM", "SF-DAC", "SF-BIOS")
            ConsoleType.GENESIS -> arrayOf("SF-M68000", "SF-VDP-16", "SF-Z80A", "SF-YM2612")
            ConsoleType.PSX -> arrayOf("SF-R3000A", "SF-GPU-32", "SF-SPU", "SF-EDO-RAM")
            ConsoleType.N64 -> arrayOf("SF-VR4300", "SF-RCP-64", "SF-RDRAM", "SF-PIF")
            ConsoleType.NDS -> arrayOf("SF-ARM946E", "SF-ARM7", "SF-WIFI", "SF-FLASH")
            ConsoleType.PSP -> arrayOf("SF-ALLEGREX", "SF-ME-CPU", "SF-GE-3D", "SF-EDRAM")
            ConsoleType.N3DS -> arrayOf("SF-ARM11", "SF-PICA200", "SF-DSP", "SF-FCRAM")
        }

        if (isPortrait) {
            val topAreaY = max(region.top + fullH * 0.44f, region.top + 20f * density)
            val botAreaY = region.bottom
            val areaH = (botAreaY - topAreaY).coerceAtLeast(80f * density)

            drawInternalChip(
                deepCanvas,
                region.centerX() - 32f * density,
                topAreaY + areaH * 0.42f,
                64f * density,
                44f * density,
                chipLabels[0],
                pcbSubstrate,
                pcbTrace,
                rimGlow,
                density,
                isQuadFlatPackage = true
            )
            drawInternalChip(
                deepCanvas,
                region.left + region.width() * 0.14f,
                topAreaY + areaH * 0.12f,
                48f * density,
                30f * density,
                chipLabels[1 % chipLabels.size],
                pcbSubstrate,
                pcbTrace,
                rimGlow,
                density,
                isQuadFlatPackage = false
            )
            drawInternalChip(
                deepCanvas,
                region.left + region.width() * 0.64f,
                topAreaY + areaH * 0.14f,
                50f * density,
                28f * density,
                chipLabels[2 % chipLabels.size],
                pcbSubstrate,
                pcbTrace,
                rimGlow,
                density,
                isQuadFlatPackage = false
            )
            drawInternalChip(
                deepCanvas,
                region.left + region.width() * 0.10f,
                topAreaY + areaH * 0.78f,
                44f * density,
                32f * density,
                chipLabels[3 % chipLabels.size],
                pcbSubstrate,
                pcbTrace,
                rimGlow,
                density,
                isQuadFlatPackage = true
            )
            drawInternalChip(
                deepCanvas,
                region.left + region.width() * 0.72f,
                topAreaY + areaH * 0.76f,
                46f * density,
                30f * density,
                chipLabels[chipLabels.size - 1],
                pcbSubstrate,
                pcbTrace,
                rimGlow,
                density,
                isQuadFlatPackage = false
            )
        } else {
            val wingW = region.width()
            val wingH = region.height()
            if (wingW > 28f * density) {
                val chipW = min(wingW * 0.58f, 54f * density)
                val chipH = min(wingH * 0.17f, 38f * density)
                val idxOffset = if (region.left < fullW * 0.5f) 0 else 2
                drawInternalChip(
                    deepCanvas,
                    region.centerX() - chipW * 0.5f,
                    region.top + wingH * 0.28f,
                    chipW,
                    chipH,
                    chipLabels[idxOffset % chipLabels.size],
                    pcbSubstrate,
                    pcbTrace,
                    rimGlow,
                    density,
                    isQuadFlatPackage = true
                )
                drawInternalChip(
                    deepCanvas,
                    region.centerX() - chipW * 0.45f,
                    region.top + wingH * 0.72f,
                    chipW * 0.9f,
                    chipH * 0.85f,
                    chipLabels[(idxOffset + 1) % chipLabels.size],
                    pcbSubstrate,
                    pcbTrace,
                    rimGlow,
                    density,
                    isQuadFlatPackage = false
                )
            }
        }

        // Aplicar desenfoque óptico (Frosted Blur) a toda la capa de PCB + Chips
        blurBitmapBoxFast(deepBmp, radius = 2)

        paint.reset()
        paint.isAntiAlias = true
        paint.isFilterBitmap = true
        canvas.drawBitmap(deepBmp, null, region, paint)
        deepBmp.recycle()

        // =========================================================================
        // CAPA 2 (MEDIA): CARCASA DE POLICARBONATO OPACO-LECHOSO + FLUORESCENCIA
        // Tinte lechoso semi-opaco y dispersión subsuperficial (Subsurface Glow)
        // que da profundidad real y aspecto fluorescente vibrante.
        // =========================================================================
        val brightNeon = lightenColor(shellPrimary, 0.24f)

        // 2A. Cuerpo base semi-opaco lechoso del policarbonato
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            region.left, region.top,
            region.left, region.bottom,
            intArrayOf(
                Color.argb(138, Color.red(shellPrimary), Color.green(shellPrimary), Color.blue(shellPrimary)),
                Color.argb(115, Color.red(shellSecondary), Color.green(shellSecondary), Color.blue(shellSecondary)),
                Color.argb(148, Color.red(shellPrimary), Color.green(shellPrimary), Color.blue(shellPrimary))
            ),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(region, paint)
        paint.shader = null

        // 2B. Fluorescencia interna (Subsurface Scattering) en los lóbulos de la carcasa
        if (isPortrait) {
            val ctrlZoneY = region.top + region.height() * 0.68f
            val lobeRadius = region.width() * 0.52f

            // Lóbulo fluorescente izquierdo (bajo cruceta/stick)
            paint.shader = RadialGradient(
                region.left + region.width() * 0.24f, ctrlZoneY, lobeRadius.coerceAtLeast(10f),
                intArrayOf(
                    Color.argb(150, Color.red(brightNeon), Color.green(brightNeon), Color.blue(brightNeon)),
                    Color.argb(95, Color.red(shellPrimary), Color.green(shellPrimary), Color.blue(shellPrimary)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(region, paint)

            // Lóbulo fluorescente derecho (bajo botones A/B/X/Y)
            paint.shader = RadialGradient(
                region.left + region.width() * 0.76f, ctrlZoneY, lobeRadius.coerceAtLeast(10f),
                intArrayOf(
                    Color.argb(150, Color.red(brightNeon), Color.green(brightNeon), Color.blue(brightNeon)),
                    Color.argb(95, Color.red(shellPrimary), Color.green(shellPrimary), Color.blue(shellPrimary)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(region, paint)

            // Fluorescencia superior en el puente bajo la pantalla / gatillos
            val bridgeY = region.top + region.height() * 0.45f
            paint.shader = RadialGradient(
                region.centerX(), bridgeY, (region.width() * 0.58f).coerceAtLeast(10f),
                intArrayOf(
                    Color.argb(115, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow)),
                    Color.argb(65, Color.red(shellPrimary), Color.green(shellPrimary), Color.blue(shellPrimary)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(region, paint)
        } else {
            val wingRad = max(region.width(), region.height()) * 0.62f
            paint.shader = RadialGradient(
                region.centerX(), region.centerY(), wingRad.coerceAtLeast(10f),
                intArrayOf(
                    Color.argb(155, Color.red(brightNeon), Color.green(brightNeon), Color.blue(brightNeon)),
                    Color.argb(95, Color.red(shellPrimary), Color.green(shellPrimary), Color.blue(shellPrimary)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(region, paint)
        }
        paint.shader = null

        // =========================================================================
        // CAPA 3 (ESTRUCTURAL): NERVADURAS DE MOLDE, CAJAS INTERNAS Y POSTES (○)
        // Moldeados en la cara interna del policarbonato con halo de refracción.
        // =========================================================================
        drawCrystalInternalMoldingAndBosses(canvas, region, fullW, fullH, isPortrait, pcbSubstrate, shellPrimary, rimGlow, density)

        // Textura micro-esmerilada (Frosted Matte)
        stippleShader?.let {
            canvas.drawRect(region, stipplePaint)
        }

        // =========================================================================
        // CAPA 4 (SUPERFICIAL): BISELADO 3D FLUORESCENTE DEL CONTORNO DE CARCASA
        // =========================================================================
        drawCrystalOuterBevel(canvas, region, fullH, isPortrait, shellPrimary, shellSecondary, rimGlow, density)

        paint.style = Paint.Style.FILL
        paint.maskFilter = null
        canvas.restoreToCount(saveCount)
    }

    private fun drawCrystalOuterBevel(
        canvas: Canvas,
        region: RectF,
        fullH: Float,
        isPortrait: Boolean,
        shellPrimary: Int,
        shellSecondary: Int,
        rimGlow: Int,
        density: Float
    ) {
        val cornerR = 18f * density
        val brightRim = lightenColor(rimGlow, 0.25f)

        // 1. Sombra interior profunda junto al borde para curvar el volumen 3D de la carcasa
        val bezelThick = 10f * density
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = bezelThick
        paint.color = Color.argb(95, Color.red(shellSecondary) / 2, Color.green(shellSecondary) / 2, Color.blue(shellSecondary) / 2)
        val innerShadowRect = RectF(
            region.left + bezelThick * 0.5f,
            region.top + bezelThick * 0.5f,
            region.right - bezelThick * 0.5f,
            region.bottom - bezelThick * 0.5f
        )
        canvas.drawRoundRect(innerShadowRect, cornerR, cornerR, paint)

        // 2. Tubo de fluorescencia ancha (Refractive Edge Glow con BlurMaskFilter)
        val glowInset = 4.2f * density
        val glowRect = RectF(
            region.left + glowInset,
            region.top + glowInset,
            region.right - glowInset,
            region.bottom - glowInset
        )
        paint.maskFilter = BlurMaskFilter(4.8f * density, BlurMaskFilter.Blur.NORMAL)
        paint.strokeWidth = 6.0f * density
        paint.color = Color.argb(210, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
        canvas.drawRoundRect(glowRect, cornerR, cornerR, paint)

        // 3. En modo Vertical: Bisel fluorescente adicional que contornea el cuerpo inferior del mando (como en la plantilla)
        if (isPortrait) {
            val lowerTop = (region.top + fullH * 0.425f).coerceAtMost(region.bottom - 60f * density)
            val lowerDeckRect = RectF(
                region.left + glowInset,
                lowerTop,
                region.right - glowInset,
                region.bottom - glowInset
            )
            paint.strokeWidth = 5.2f * density
            paint.color = Color.argb(185, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
            canvas.drawRoundRect(lowerDeckRect, 22f * density, 22f * density, paint)

            paint.maskFilter = null
            paint.strokeWidth = 2.0f * density
            paint.color = Color.argb(210, Color.red(brightRim), Color.green(brightRim), Color.blue(brightRim))
            canvas.drawRoundRect(lowerDeckRect, 22f * density, 22f * density, paint)
        }

        // 4. Núcleo nítido de refracción especular en todo el canto de la carcasa
        paint.maskFilter = null
        paint.strokeWidth = 2.4f * density
        paint.color = Color.argb(235, Color.red(brightRim), Color.green(brightRim), Color.blue(brightRim))
        canvas.drawRoundRect(glowRect, cornerR, cornerR, paint)

        paint.strokeWidth = 1.0f * density
        paint.color = Color.argb(145, 255, 255, 255)
        canvas.drawRoundRect(glowRect, cornerR, cornerR, paint)

        // 5. Marco exterior negro/antracita del chasis del dispositivo
        val outerInset = 1.2f * density
        val outerFrameRect = RectF(
            region.left + outerInset,
            region.top + outerInset,
            region.right - outerInset,
            region.bottom - outerInset
        )
        paint.strokeWidth = 2.4f * density
        paint.color = 0xFF0A0B0F.toInt()
        canvas.drawRoundRect(outerFrameRect, cornerR + 1f * density, cornerR + 1f * density, paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawInternalChip(
        canvas: Canvas,
        left: Float,
        top: Float,
        chipW: Float,
        chipH: Float,
        label: String,
        substrateColor: Int,
        traceColor: Int,
        rimGlow: Int,
        density: Float,
        isQuadFlatPackage: Boolean
    ) {
        val bodyRect = RectF(left, top, left + chipW, top + chipH)
        val pinLen = 4.2f * density
        val pinThick = 1.8f * density

        // 1. Patillas metálicas (Gull-wing IC pins) más marcadas para que sobrevivan suavemente al desenfoque
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(185, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))

        val hPins = (chipW / (4.8f * density)).toInt().coerceIn(4, 12)
        val hStep = (chipW - 6f * density) / hPins.toFloat()
        for (i in 0 until hPins) {
            val px = left + 3f * density + i * hStep
            canvas.drawRect(px, top - pinLen, px + pinThick, top, paint)
            canvas.drawRect(px, bodyRect.bottom, px + pinThick, bodyRect.bottom + pinLen, paint)
        }

        if (isQuadFlatPackage) {
            val vPins = (chipH / (4.8f * density)).toInt().coerceIn(3, 9)
            val vStep = (chipH - 6f * density) / vPins.toFloat()
            for (i in 0 until vPins) {
                val py = top + 3f * density + i * vStep
                canvas.drawRect(left - pinLen, py, left, py + pinThick, paint)
                canvas.drawRect(bodyRect.right, py, bodyRect.right + pinLen, py + pinThick, paint)
            }
        }

        // 2. Sombra profunda y empaque epóxico oscuro del chip
        paint.color = Color.argb(195, 0, 0, 0)
        canvas.drawRoundRect(
            RectF(bodyRect.left + 2.5f * density, bodyRect.top + 3f * density, bodyRect.right + 2.5f * density, bodyRect.bottom + 3f * density),
            4f * density, 4f * density, paint
        )

        paint.color = darkenColor(substrateColor, 0.52f)
        canvas.drawRoundRect(bodyRect, 3.5f * density, 3.5f * density, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.6f * density
        paint.color = Color.argb(135, Color.red(traceColor), Color.green(traceColor), Color.blue(traceColor))
        canvas.drawRoundRect(bodyRect, 3.5f * density, 3.5f * density, paint)
        paint.style = Paint.Style.FILL

        // 3. Muesca de orientación (Pin 1 Dimple) y serigrafía técnica
        paint.color = Color.argb(175, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
        canvas.drawCircle(bodyRect.left + 5.5f * density, bodyRect.top + 5.5f * density, 2.0f * density, paint)

        val origSize = textPaint.textSize
        val origColor = textPaint.color
        val origTypeface = textPaint.typeface
        textPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textPaint.textSize = (chipH * 0.24f).coerceIn(6.5f * density, 9.5f * density)
        textPaint.color = Color.argb(165, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
        canvas.drawText(label, bodyRect.centerX(), bodyRect.centerY() + textPaint.textSize * 0.35f, textPaint)
        textPaint.textSize = origSize
        textPaint.color = origColor
        textPaint.typeface = origTypeface
    }

    private fun drawCrystalInternalMoldingAndBosses(
        canvas: Canvas,
        region: RectF,
        fullW: Float,
        fullH: Float,
        isPortrait: Boolean,
        substrateColor: Int,
        shellPrimary: Int,
        rimGlow: Int,
        density: Float
    ) {
        val brightRim = lightenColor(rimGlow, 0.22f)

        // 1. Cajas y nervaduras estructurales de inyección plástica (como en la plantilla de referencia)
        paint.style = Paint.Style.STROKE
        if (isPortrait) {
            val deckTop = max(region.top + fullH * 0.435f, region.top + 16f * density)
            val deckH = (region.bottom - deckTop).coerceAtLeast(60f * density)

            // Costillas horizontales y marcos internos del molde
            val moldBoxLeft = RectF(
                region.left + region.width() * 0.06f,
                deckTop + deckH * 0.72f,
                region.left + region.width() * 0.32f,
                region.bottom - 14f * density
            )
            val moldBoxRight = RectF(
                region.right - region.width() * 0.32f,
                deckTop + deckH * 0.72f,
                region.right - region.width() * 0.06f,
                region.bottom - 14f * density
            )

            paint.maskFilter = BlurMaskFilter(3.2f * density, BlurMaskFilter.Blur.NORMAL)
            paint.strokeWidth = 3.2f * density
            paint.color = Color.argb(95, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
            canvas.drawRoundRect(moldBoxLeft, 8f * density, 8f * density, paint)
            canvas.drawRoundRect(moldBoxRight, 8f * density, 8f * density, paint)
            canvas.drawLine(region.left + 8f * density, deckTop + deckH * 0.19f, region.right - 8f * density, deckTop + deckH * 0.19f, paint)

            paint.maskFilter = null
            paint.strokeWidth = 1.3f * density
            paint.color = Color.argb(125, Color.red(brightRim), Color.green(brightRim), Color.blue(brightRim))
            canvas.drawRoundRect(moldBoxLeft, 8f * density, 8f * density, paint)
            canvas.drawRoundRect(moldBoxRight, 8f * density, 8f * density, paint)
            canvas.drawLine(region.left + 8f * density, deckTop + deckH * 0.19f, region.right - 8f * density, deckTop + deckH * 0.19f, paint)
        } else {
            val innerFrame = RectF(
                region.left + 10f * density,
                region.top + 12f * density,
                region.right - 10f * density,
                region.bottom - 12f * density
            )
            paint.maskFilter = BlurMaskFilter(3.0f * density, BlurMaskFilter.Blur.NORMAL)
            paint.strokeWidth = 2.8f * density
            paint.color = Color.argb(85, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
            canvas.drawRoundRect(innerFrame, 14f * density, 14f * density, paint)

            paint.maskFilter = null
            paint.strokeWidth = 1.2f * density
            paint.color = Color.argb(115, Color.red(brightRim), Color.green(brightRim), Color.blue(brightRim))
            canvas.drawRoundRect(innerFrame, 14f * density, 14f * density, paint)
        }

        // 2. Postes de tornillo (Screw Bosses) en las esquinas de la carcasa
        val bossMargin = 16f * density
        val topBossY = if (isPortrait) max(region.top + fullH * 0.455f, region.top + bossMargin) else region.top + bossMargin
        val botBossY = region.bottom - bossMargin
        val leftBossX = region.left + bossMargin
        val rightBossX = region.right - bossMargin

        drawScrewBoss(canvas, leftBossX, topBossY, 6.2f * density, substrateColor, rimGlow, density)
        drawScrewBoss(canvas, rightBossX, topBossY, 6.2f * density, substrateColor, rimGlow, density)
        drawScrewBoss(canvas, leftBossX, botBossY, 6.2f * density, substrateColor, rimGlow, density)
        drawScrewBoss(canvas, rightBossX, botBossY, 6.2f * density, substrateColor, rimGlow, density)

        // 3. Nervaduras de refuerzo con fluorescencia y pasadores circulares (○) alrededor de los controles
        for ((name, c) in controls) {
            if (name == "vmu_screen") continue
            val cx = (c.xPercent + c.widthPercent * 0.5f) * fullW
            val cy = (c.yPercent + c.heightPercent * 0.5f) * fullH
            if (!region.contains(cx, cy)) continue

            val cw = c.widthPercent * fullW
            val ch = c.heightPercent * fullH
            val rad = min(cw, ch) * 0.50f

            if (name == "dpad" || name == "abxy" || name == "ab" || name == "stick" || name == "stick_r") {
                // Halo difuso del anillo de soporte interno
                paint.style = Paint.Style.STROKE
                paint.maskFilter = BlurMaskFilter(3.5f * density, BlurMaskFilter.Blur.NORMAL)
                paint.strokeWidth = 3.8f * density
                paint.color = Color.argb(110, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
                canvas.drawCircle(cx, cy, rad * 1.03f, paint)

                // Nervaduras radiales de soporte hacia los bordes del chasis
                paint.strokeWidth = 2.8f * density
                canvas.drawLine(cx - rad * 1.36f, cy, cx - rad * 1.03f, cy, paint)
                canvas.drawLine(cx + rad * 1.03f, cy, cx + rad * 1.36f, cy, paint)
                canvas.drawLine(cx, cy - rad * 1.36f, cx, cy - rad * 1.03f, paint)
                canvas.drawLine(cx, cy + rad * 1.03f, cx, cy + rad * 1.36f, paint)

                // Núcleo plástico del anillo y nervaduras
                paint.maskFilter = null
                paint.strokeWidth = 1.5f * density
                paint.color = Color.argb(145, Color.red(brightRim), Color.green(brightRim), Color.blue(brightRim))
                canvas.drawCircle(cx, cy, rad * 1.03f, paint)
                canvas.drawLine(cx - rad * 1.36f, cy, cx - rad * 1.03f, cy, paint)
                canvas.drawLine(cx + rad * 1.03f, cy, cx + rad * 1.36f, cy, paint)
                canvas.drawLine(cx, cy - rad * 1.36f, cx, cy - rad * 1.03f, paint)
                canvas.drawLine(cx, cy + rad * 1.03f, cx, cy + rad * 1.36f, paint)

                // Pasadores circulares del molde (○) idénticos a la plantilla Cristal
                val bossDist = rad * 1.15f
                drawScrewBoss(canvas, cx - bossDist * 0.74f, cy - bossDist * 0.74f, 4.6f * density, substrateColor, rimGlow, density)
                drawScrewBoss(canvas, cx + bossDist * 0.74f, cy + bossDist * 0.74f, 4.6f * density, substrateColor, rimGlow, density)
                drawScrewBoss(canvas, cx + bossDist * 0.74f, cy - bossDist * 0.74f, 4.2f * density, substrateColor, rimGlow, density)
                drawScrewBoss(canvas, cx - bossDist * 0.74f, cy + bossDist * 0.74f, 4.2f * density, substrateColor, rimGlow, density)
            } else if (name == "btn_l" || name == "btn_r" || name == "select" || name == "start") {
                val rRect = RectF(cx - cw * 0.53f, cy - ch * 0.56f, cx + cw * 0.53f, cy + ch * 0.56f)
                paint.style = Paint.Style.STROKE
                paint.maskFilter = BlurMaskFilter(3.0f * density, BlurMaskFilter.Blur.NORMAL)
                paint.strokeWidth = 3.2f * density
                paint.color = Color.argb(115, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
                canvas.drawRoundRect(rRect, ch * 0.48f, ch * 0.48f, paint)

                paint.maskFilter = null
                paint.strokeWidth = 1.4f * density
                paint.color = Color.argb(150, Color.red(brightRim), Color.green(brightRim), Color.blue(brightRim))
                canvas.drawRoundRect(rRect, ch * 0.48f, ch * 0.48f, paint)
            }
        }
        paint.maskFilter = null
        paint.style = Paint.Style.FILL
    }

    private fun drawScrewBoss(
        canvas: Canvas,
        x: Float,
        y: Float,
        radius: Float,
        substrateColor: Int,
        rimGlow: Int,
        density: Float
    ) {
        val brightRim = lightenColor(rimGlow, 0.25f)
        // Halo difuso de refracción del poste en el policarbonato
        paint.style = Paint.Style.FILL
        paint.maskFilter = BlurMaskFilter(2.5f * density, BlurMaskFilter.Blur.NORMAL)
        paint.color = Color.argb(115, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
        canvas.drawCircle(x, y, radius * 1.15f, paint)
        paint.maskFilter = null

        // Sombra exterior del poste cilíndrico
        paint.color = Color.argb(105, 0, 0, 0)
        canvas.drawCircle(x, y + 1.2f * density, radius * 1.06f, paint)

        // Pared de policarbonato del poste
        paint.color = Color.argb(120, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
        canvas.drawCircle(x, y, radius, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.3f * density
        paint.color = Color.argb(195, Color.red(brightRim), Color.green(brightRim), Color.blue(brightRim))
        canvas.drawCircle(x, y, radius, paint)

        // Cavidad central del tornillo
        paint.style = Paint.Style.FILL
        paint.color = darkenColor(substrateColor, 0.42f)
        canvas.drawCircle(x, y, radius * 0.44f, paint)
    }

    // ===========================================================================
    // PROFUNDIDAD VOLUMÉTRICA Y BISELADO 3D PARA LAS VERSIONES CLÁSICAS (ABS)
    // ===========================================================================
    private fun drawClassicChassisRegion(
        canvas: Canvas,
        region: RectF,
        fullW: Float,
        fullH: Float,
        isPortrait: Boolean
    ) {
        val bodyColor1 = currentTheme.primaryColorInt
        val bodyColor2 = currentTheme.secondaryColorInt
        val density = resources.displayMetrics.density

        val saveCount = canvas.save()
        canvas.clipRect(region)

        // 1. Gradiente cenital base del plástico ABS moldeado
        paint.style = Paint.Style.FILL
        paint.alpha = 255
        paint.shader = LinearGradient(
            region.left, region.top,
            region.left, region.bottom,
            intArrayOf(
                lightenColor(bodyColor1, 0.10f),
                bodyColor1,
                bodyColor2,
                darkenColor(bodyColor2, 0.16f)
            ),
            floatArrayOf(0f, 0.35f, 0.82f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(region, paint)
        paint.shader = null

        // 2. Iluminación volumétrica radial (abombamiento suave del cuerpo de la consola)
        val lightCx = region.centerX()
        val lightCy = if (isPortrait) region.top + region.height() * 0.58f else region.top + region.height() * 0.35f
        val lightR = max(region.width(), region.height()) * 0.72f
        paint.shader = RadialGradient(
            lightCx, lightCy, lightR.coerceAtLeast(10f),
            intArrayOf(
                Color.argb(48, 255, 255, 255),
                Color.TRANSPARENT,
                Color.argb(65, 0, 0, 0)
            ),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(region, paint)
        paint.shader = null

        // 3. Textura micro-porosa mate de plástico ABS retro
        stippleShader?.let {
            canvas.drawRect(region, stipplePaint)
        }

        // 4. Biselado perimetral 3D esculpido (Chaflán de carcasa moldeada)
        val cornerR = 18f * density
        val bevelW = 8.5f * density
        val innerBevelRect = RectF(
            region.left + bevelW * 0.5f,
            region.top + bevelW * 0.5f,
            region.right - bevelW * 0.5f,
            region.bottom - bevelW * 0.5f
        )

        // Sombra suave de transición del chaflán
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = bevelW
        paint.shader = LinearGradient(
            region.left, region.top,
            region.right, region.bottom,
            intArrayOf(
                Color.argb(75, 255, 255, 255),
                Color.argb(20, 255, 255, 255),
                Color.argb(95, 0, 0, 0)
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(innerBevelRect, cornerR, cornerR, paint)
        paint.shader = null

        // Arista especular del bisel exterior
        val ridgeInset = 3.8f * density
        val ridgeRect = RectF(
            region.left + ridgeInset,
            region.top + ridgeInset,
            region.right - ridgeInset,
            region.bottom - ridgeInset
        )
        paint.strokeWidth = 1.8f * density
        paint.shader = LinearGradient(
            region.left, region.top,
            region.left, region.bottom,
            intArrayOf(
                Color.argb(145, 255, 255, 255),
                Color.argb(55, 255, 255, 255),
                Color.argb(120, 0, 0, 0)
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(ridgeRect, cornerR, cornerR, paint)
        paint.shader = null

        // Marco exterior oscuro de cierre de carcasa
        val outerInset = 1.1f * density
        val outerFrameRect = RectF(
            region.left + outerInset,
            region.top + outerInset,
            region.right - outerInset,
            region.bottom - outerInset
        )
        paint.strokeWidth = 2.2f * density
        paint.color = 0xFF0E1015.toInt()
        canvas.drawRoundRect(outerFrameRect, cornerR + 1f * density, cornerR + 1f * density, paint)

        paint.style = Paint.Style.FILL
        canvas.restoreToCount(saveCount)
    }

    private fun drawClassicHardwareDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        outerBezel: RectF,
        isPortrait: Boolean,
        density: Float
    ) {
        if (!isPortrait) return
        val reliefY = outerBezel.bottom + 8f * density
        val bodyColor1 = currentTheme.primaryColorInt
        val bodyColor2 = currentTheme.secondaryColorInt

        // 1. Panel inferior esculpido en bajorrelieve (Costura de molde 3D común al hardware clásico)
        val deckRect = RectF(w * 0.022f, reliefY + 4f * density, w * 0.978f, h - 6f * density)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.8f * density
        paint.color = Color.argb(75, 0, 0, 0)
        canvas.drawRoundRect(deckRect, 22f * density, 22f * density, paint)

        paint.strokeWidth = 1.2f * density
        paint.color = Color.argb(85, 255, 255, 255)
        canvas.drawRoundRect(
            RectF(deckRect.left + 1.4f * density, deckRect.top + 1.4f * density, deckRect.right - 1.4f * density, deckRect.bottom - 1.4f * density),
            21f * density, 21f * density, paint
        )
        paint.style = Paint.Style.FILL

        when (currentConsole) {
            ConsoleType.NES -> {
                // Franja antracita clásica de 8-Bit con profundidad hundida, nervaduras 3D y línea carmesí
                val stripRect = RectF(w * 0.025f, reliefY + 4f * density, w * 0.975f, reliefY + 27f * density)
                paint.style = Paint.Style.FILL
                paint.shader = LinearGradient(
                    0f, stripRect.top, 0f, stripRect.bottom,
                    0xFF141519.toInt(), 0xFF23252C.toInt(), Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(stripRect, 4f * density, 4f * density, paint)
                paint.shader = null

                // Costillas plateadas centrales con sombra inferior y brillo superior
                val ribL = w * 0.34f
                val ribR = w * 0.66f
                for (i in 0..2) {
                    val ry = reliefY + (7.5f + i * 6f) * density
                    paint.color = Color.argb(140, 0, 0, 0)
                    canvas.drawRoundRect(RectF(ribL, ry + 1.2f * density, ribR, ry + 4.2f * density), 2f * density, 2f * density, paint)
                    paint.color = 0xFFADB2BE.toInt()
                    canvas.drawRoundRect(RectF(ribL, ry, ribR, ry + 3.2f * density), 2f * density, 2f * density, paint)
                }

                // Filete rojo clásico con bisel luminoso
                paint.color = 0xFFD62828.toInt()
                canvas.drawRect(w * 0.05f, reliefY + 26.5f * density, w * 0.95f, reliefY + 29.5f * density, paint)
            }
            ConsoleType.SNES -> {
                // Contorno esculpido en bajorrelieve alrededor de los dos hemisferios del mando de 16-Bit
                val archRect = RectF(w * 0.032f, reliefY + 12f * density, w * 0.968f, h * 0.955f)
                paint.style = Paint.Style.FILL
                paint.color = Color.argb(24, 0, 0, 0)
                canvas.drawRoundRect(archRect, 48f * density, 48f * density, paint)

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.0f * density
                paint.color = Color.argb(85, 0, 0, 0)
                canvas.drawRoundRect(archRect, 48f * density, 48f * density, paint)
                paint.strokeWidth = 1.4f * density
                paint.color = Color.argb(115, 255, 255, 255)
                canvas.drawRoundRect(
                    RectF(archRect.left + 1.5f * density, archRect.top + 1.5f * density, archRect.right - 1.5f * density, archRect.bottom - 1.5f * density),
                    47f * density, 47f * density, paint
                )
                paint.style = Paint.Style.FILL
            }
            ConsoleType.GB -> {
                // Doble filete magenta/azul alrededor del bisel de pantalla estilo DMG-01
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.8f * density
                paint.color = 0xFF8E1B4E.toInt()
                val gbFrame1 = RectF(outerBezel.left + 3f * density, outerBezel.top + 3f * density, outerBezel.right - 3f * density, outerBezel.bottom - 3f * density)
                canvas.drawRoundRect(gbFrame1, 6f * density, 6f * density, paint)

                paint.color = 0xFF283593.toInt()
                val gbFrame2 = RectF(gbFrame1.left + 3f * density, gbFrame1.top + 3f * density, gbFrame1.right - 3f * density, gbFrame1.bottom - 3f * density)
                canvas.drawRoundRect(gbFrame2, 5f * density, 5f * density, paint)

                // Rejilla de altavoz diagonal clásica con profundidad 3D (ranura oscura + labio iluminado)
                paint.strokeCap = Paint.Cap.ROUND
                val sx = w * 0.73f
                val sy = h * 0.90f
                for (i in 0 until 6) {
                    val ox = i * 9f * density
                    paint.strokeWidth = 3.8f * density
                    paint.color = Color.argb(110, 255, 255, 255)
                    canvas.drawLine(sx + ox + 1.0f * density, sy + 22f * density + 1.0f * density, sx + ox + 14f * density + 1.0f * density, sy + 1.0f * density, paint)

                    paint.strokeWidth = 3.4f * density
                    paint.color = Color.argb(145, 22, 20, 22)
                    canvas.drawLine(sx + ox, sy + 22f * density, sx + ox + 14f * density, sy, paint)
                }
                paint.strokeCap = Paint.Cap.BUTT
                paint.style = Paint.Style.FILL
            }
            ConsoleType.GBA -> {
                // Sin líneas curvas que crucen los controles
            }
            ConsoleType.GENESIS -> {
                // Arco característico de 16-Bit y filete rojo carmesí con relieve 3D
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.4f * density
                paint.color = 0xFFE53935.toInt()
                canvas.drawLine(w * 0.10f, reliefY + 6f * density, w * 0.90f, reliefY + 6f * density, paint)

                val mdArc = RectF(w * 0.032f, reliefY + 12f * density, w * 0.968f, h * 0.955f)
                paint.strokeWidth = 2.2f * density
                paint.color = Color.argb(120, 0, 0, 0)
                canvas.drawRoundRect(mdArc, 54f * density, 54f * density, paint)

                paint.strokeWidth = 1.4f * density
                paint.color = Color.argb(65, 255, 255, 255)
                canvas.drawRoundRect(
                    RectF(mdArc.left + 1.4f * density, mdArc.top + 1.4f * density, mdArc.right - 1.4f * density, mdArc.bottom - 1.4f * density),
                    53f * density, 53f * density, paint
                )
                paint.style = Paint.Style.FILL
            }
            ConsoleType.PSX -> {
                // Costura central esculpida y relieves circulares de los dos módulos de mando de 32-Bit
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.0f * density
                paint.color = Color.argb(80, 0, 0, 0)
                canvas.drawLine(w * 0.5f, reliefY + 14f * density, w * 0.5f, h * 0.86f, paint)
                paint.strokeWidth = 1.2f * density
                paint.color = Color.argb(75, 255, 255, 255)
                canvas.drawLine(w * 0.5f + 1.4f * density, reliefY + 14f * density, w * 0.5f + 1.4f * density, h * 0.86f, paint)
                paint.style = Paint.Style.FILL
            }
            ConsoleType.N64 -> {
                // Líneas de contorno de triple agarre de 64-Bit con sombra y arista de luz
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.2f * density
                paint.color = Color.argb(75, 0, 0, 0)
                canvas.drawArc(RectF(w * 0.20f, h * 0.74f, w * 0.80f, h * 1.05f), 200f, 140f, false, paint)
                paint.strokeWidth = 1.3f * density
                paint.color = Color.argb(85, 255, 255, 255)
                canvas.drawArc(RectF(w * 0.20f, h * 0.74f + 1.5f * density, w * 0.80f, h * 1.05f + 1.5f * density), 200f, 140f, false, paint)
                paint.style = Paint.Style.FILL
            }
            ConsoleType.NDS -> {
                // Perforaciones simétricas de altavoz estéreo estilo DS Lite con bisel inferior
                paint.style = Paint.Style.FILL
                val dotY = reliefY + 7.5f * density
                for (i in 0..5) {
                    val lx = w * 0.12f + i * 5.8f * density
                    val rx = w * 0.88f - i * 5.8f * density
                    paint.color = Color.argb(140, 255, 255, 255)
                    canvas.drawCircle(lx, dotY + 0.8f * density, 1.6f * density, paint)
                    canvas.drawCircle(rx, dotY + 0.8f * density, 1.6f * density, paint)
                    paint.color = Color.argb(135, 35, 40, 50)
                    canvas.drawCircle(lx, dotY, 1.5f * density, paint)
                    canvas.drawCircle(rx, dotY, 1.5f * density, paint)
                }
            }
            ConsoleType.PSP -> {
                // Filete cromado PSP y micro-perforaciones estéreo
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.6f * density
                paint.color = Color.argb(115, 190, 210, 230)
                canvas.drawLine(w * 0.08f, reliefY + 4f * density, w * 0.92f, reliefY + 4f * density, paint)
                paint.style = Paint.Style.FILL
                val dotY = reliefY + 12f * density
                for (i in 0..3) {
                    val lx = w * 0.14f + i * 5.2f * density
                    val rx = w * 0.86f - i * 5.2f * density
                    paint.color = Color.argb(130, 56, 189, 248)
                    canvas.drawCircle(lx, dotY, 1.4f * density, paint)
                    canvas.drawCircle(rx, dotY, 1.4f * density, paint)
                }
            }
            ConsoleType.N3DS -> {
                // Filete crimson 3DS y perforaciones de altavoces estéreo
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * density
                paint.color = Color.argb(130, 239, 68, 68)
                canvas.drawLine(w * 0.06f, reliefY + 3f * density, w * 0.94f, reliefY + 3f * density, paint)
                paint.style = Paint.Style.FILL
                val dotY = reliefY + 10f * density
                for (i in 0..4) {
                    val lx = w * 0.11f + i * 5.5f * density
                    val rx = w * 0.89f - i * 5.5f * density
                    paint.color = Color.argb(120, 200, 208, 220)
                    canvas.drawCircle(lx, dotY, 1.4f * density, paint)
                    canvas.drawCircle(rx, dotY, 1.4f * density, paint)
                }
            }
        }
    }

    private fun drawConsoleChassisDirect(canvas: Canvas, w: Float, h: Float, isPortrait: Boolean) {
        paint.reset()
        paint.isAntiAlias = true
        paint.alpha = 255
        paint.shader = null
        paint.xfermode = null
        paint.colorFilter = null

        val bodyColor1 = currentTheme.primaryColorInt
        val bodyColor2 = currentTheme.secondaryColorInt
        val accentColor = currentTheme.buttonAColorInt
        val density = resources.displayMetrics.density
        val isCrystal = currentTheme.isCrystalSkin

        if (currentConsole == ConsoleType.N3DS) {
            val rects = com.retrosnes.emulator.core.AzaharRfEngine.computeScreenRects(
                w.toInt(), h.toInt(), currentFormFactor, n3dsSwapScreens, density
            )
            val rTop = RectF(rects.top)
            val rBot = RectF(rects.bottom)
            if (isCrystal) {
                drawCrystalPcbRegion(canvas, RectF(0f, 0f, w, h), w, h, isPortrait)
            } else {
                drawClassicChassisRegion(canvas, RectF(0f, 0f, w, h), w, h, isPortrait)
            }
            val bm = if (currentFormFactor.isSquare) 3.0f * density else 3.5f * density
            val rimCol = if (isCrystal) Color.parseColor(currentTheme.crystalPalette!!.rimGlowHex) else accentColor
            // Pass 1: draw both dark bezels + glowing rims
            for (sr in arrayOf(rTop, rBot)) {
                val bz = RectF(
                    (sr.left - bm).coerceAtLeast(0f),
                    (sr.top - bm).coerceAtLeast(0f),
                    (sr.right + bm).coerceAtMost(w),
                    (sr.bottom + bm).coerceAtMost(h)
                )
                paint.style = Paint.Style.FILL
                paint.color = 0xFF141419.toInt()
                canvas.drawRoundRect(bz, 6f * density, 6f * density, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * density
                paint.color = rimCol
                canvas.drawRoundRect(bz, 6f * density, 6f * density, paint)
            }
            // Pass 2: clear both screen apertures so bezels can never cover either screen
            paint.style = Paint.Style.FILL
            paint.xfermode = clearXfermode
            for (sr in arrayOf(rTop, rBot)) {
                canvas.drawRoundRect(sr, 2.5f * density, 2.5f * density, paint)
            }
            paint.xfermode = null
            if (isPortrait) {
                val bottomLimit = max(rTop.bottom, rBot.bottom)
                val bzUnion = RectF(0f, 0f, w, bottomLimit)
                drawConsoleBrandBadge(canvas, bzUnion, density)
            }
            return
        }

        if (isPortrait) {
            // 1. Carcasa de la consola (Cristal Translúcido con PCB o Hardware Clásico con Profundidad 3D)
            if (isCrystal) {
                drawCrystalPcbRegion(canvas, RectF(0f, 0f, w, h), w, h, true)
            } else {
                drawClassicChassisRegion(canvas, RectF(0f, 0f, w, h), w, h, true)
            }

            // Calcular rect de la pantalla de juego con fallback seguro
            val screenRect = if (gameViewportRect.width() > 0 && gameViewportRect.height() > 0) {
                gameViewportRect
            } else {
                val defaultBottom = min(h * 0.44f, w * (1.0f / currentConsole.defaultAspect) + (h * 0.06f))
                RectF(w * 0.035f, h * 0.06f, w * 0.965f, defaultBottom)
            }

            val bezelMargin = if (currentFormFactor.isSquare) 4f * density else 6f * density

            // 2. Bisel / Marco exterior de pantalla retro (CRT / LCD Bezel)
            val outerBezel = RectF(
                screenRect.left - bezelMargin,
                screenRect.top - bezelMargin,
                screenRect.right + bezelMargin,
                screenRect.bottom + bezelMargin
            )

            // Fondo oscuro del marco
            paint.style = Paint.Style.FILL
            paint.color = 0xFF141419.toInt()
            canvas.drawRoundRect(outerBezel, 8f * density, 8f * density, paint)

            val isLinkActive = NativeCoreBridge.isLinkActive() && (currentConsole == ConsoleType.GB || currentConsole == ConsoleType.GBA || currentConsole == ConsoleType.NDS)
            if (isLinkActive) {
                val isSync = (activeTouchPlayer == 0)
                val isMainP1 = (activeTouchPlayer == 1 || activeTouchPlayer == 0)
                val mainColor = Color.parseColor(if (isSync) "#FFD700" else if (isMainP1) "#00E5FF" else "#FF3D00")

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.5f * density
                paint.color = mainColor
                canvas.drawRoundRect(outerBezel, 8f * density, 8f * density, paint)

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1f * density
                paint.color = Color.argb(60, 255, 255, 255)
                canvas.drawRoundRect(outerBezel, 8f * density, 8f * density, paint)
            } else {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * density
                val bezelRimCol = if (isCrystal) {
                    val rg = Color.parseColor(currentTheme.crystalPalette!!.rimGlowHex)
                    Color.argb(135, Color.red(rg), Color.green(rg), Color.blue(rg))
                } else {
                    Color.argb(55, 255, 255, 255)
                }
                paint.color = bezelRimCol
                canvas.drawRoundRect(outerBezel, 8f * density, 8f * density, paint)

                // Filete de acento en la base del marco
                paint.style = Paint.Style.FILL
                paint.color = if (isCrystal) Color.parseColor(currentTheme.crystalPalette!!.rimGlowHex) else accentColor
                canvas.drawRect(outerBezel.left + 6f * density, outerBezel.bottom - 2.2f * density, outerBezel.right - 6f * density, outerBezel.bottom, paint)
            }

            // 3. Ventana transparente para el gameplay de OpenGL
            paint.style = Paint.Style.FILL
            paint.xfermode = clearXfermode
            canvas.drawRoundRect(screenRect, 3f * density, 3f * density, paint)
            paint.xfermode = null

            // 4. Borde fino interior de la pantalla
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f * density
            paint.color = Color.argb(80, 0, 0, 0)
            canvas.drawRoundRect(screenRect, 3f * density, 3f * density, paint)

            if (isLinkActive) {
                val is4P = (currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4)
                val isSync = (activeTouchPlayer == 0)
                val isMainP1 = (activeTouchPlayer == 1 || activeTouchPlayer == 0)
                val mainTag = if (is4P) (if (isSync) "1a4" else "P$activeTouchPlayer") else (if (isSync) "1+2" else if (isMainP1) "P1" else "P2")
                val mainColor = when (if (isSync) 0 else if (is4P) activeTouchPlayer else (if (isMainP1) 1 else 2)) {
                    0 -> Color.parseColor("#FFD700")
                    1 -> Color.parseColor("#00E5FF")
                    2 -> Color.parseColor("#FF3D00")
                    3 -> Color.parseColor("#00E676")
                    4 -> Color.parseColor("#E040FB")
                    else -> Color.parseColor("#00E5FF")
                }

                val bWidth = 28f * density
                val bHeight = 15f * density
                val bRight = screenRect.right - 2.5f * density
                val bBottom = screenRect.bottom - 2.5f * density
                val badgeRect = RectF(bRight - bWidth, bBottom - bHeight, bRight, bBottom)

                paint.style = Paint.Style.FILL
                paint.color = mainColor
                canvas.drawRoundRect(badgeRect, 3f * density, 3f * density, paint)

                paint.color = Color.WHITE
                paint.textSize = 9.5f * density
                paint.typeface = monoBoldTypeface
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText(mainTag, badgeRect.centerX(), badgeRect.centerY() + 3.2f * density, paint)
            }

            // 4b. Pantallas Secundarias con bisel retro (Cable Link en Vertical)
            val isLink = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode && (currentConsole == ConsoleType.GB || currentConsole == ConsoleType.GBA || currentConsole == ConsoleType.NDS)
            val is4PGbaMode = isLink && currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4

            if (is4PGbaMode) {
                val effectiveMainPlayer = if (activeTouchPlayer == 0) 1 else activeTouchPlayer
                val miniPlayers = (1..4).filter { it != effectiveMainPlayer }
                for (i in 0..2) {
                    val mRect = miniViewportRects[i]
                    if (mRect.width() <= 0) continue
                    val pNum = miniPlayers[i]
                    val pColor = when (pNum) {
                        1 -> Color.parseColor("#00E5FF")
                        2 -> Color.parseColor("#FF3D00")
                        3 -> Color.parseColor("#00E676")
                        else -> Color.parseColor("#E040FB")
                    }

                    val mBezelMargin = 3.5f * density
                    val mBezel = RectF(
                        mRect.left - mBezelMargin,
                        mRect.top - mBezelMargin,
                        mRect.right + mBezelMargin,
                        mRect.bottom + mBezelMargin
                    )

                    paint.style = Paint.Style.FILL
                    paint.color = 0xFF121218.toInt()
                    canvas.drawRoundRect(mBezel, 6f * density, 6f * density, paint)

                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 1.8f * density
                    paint.color = pColor
                    canvas.drawRoundRect(mBezel, 6f * density, 6f * density, paint)

                    paint.style = Paint.Style.FILL
                    paint.xfermode = clearXfermode
                    canvas.drawRoundRect(mRect, 3f * density, 3f * density, paint)
                    paint.xfermode = null

                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 1f * density
                    paint.color = Color.argb(90, 0, 0, 0)
                    canvas.drawRoundRect(mRect, 3f * density, 3f * density, paint)

                    val mbWidth = 22f * density
                    val mbHeight = 13f * density
                    val mbRight = mRect.right - 2f * density
                    val mbBottom = mRect.bottom - 2f * density
                    val miniBadgeRect = RectF(mbRight - mbWidth, mbBottom - mbHeight, mbRight, mbBottom)

                    paint.style = Paint.Style.FILL
                    paint.color = pColor
                    canvas.drawRoundRect(miniBadgeRect, 2.5f * density, 2.5f * density, paint)

                    textPaint.color = Color.WHITE
                    textPaint.textSize = 8.5f * density
                    textPaint.typeface = monoBoldTypeface
                    textPaint.textAlign = Paint.Align.CENTER
                    canvas.drawText("P$pNum", miniBadgeRect.centerX(), miniBadgeRect.centerY() + 2.8f * density, textPaint)

                    paint.style = Paint.Style.FILL
                    paint.color = pColor
                    paint.textSize = 7.5f * density
                    paint.typeface = Typeface.MONOSPACE
                    paint.textAlign = Paint.Align.CENTER
                    canvas.drawText("● P$pNum", mBezel.centerX(), mBezel.top - 2.5f * density, paint)
                }
            } else {
                val effectiveSecRect = if (isLink) {
                    if (secondaryViewportRect.width() > 0 && secondaryViewportRect.height() > 0) {
                        secondaryViewportRect
                    } else {
                        val secWidth = if (currentConsole == ConsoleType.NDS) w * 0.24f else w * 0.44f
                        val secAspect = currentConsole.defaultAspect
                        val secHeight = secWidth / secAspect
                        val secLeft = (w - secWidth) * 0.5f
                        val secTop = screenRect.bottom + (12f * (w / 360f).coerceAtLeast(1.2f))
                        RectF(secLeft, secTop, secLeft + secWidth, secTop + secHeight)
                    }
                } else {
                    secondaryViewportRect.setEmpty()
                    secondaryBezelRect.setEmpty()
                    null
                }

                if (effectiveSecRect != null && effectiveSecRect.width() > 0 && effectiveSecRect.height() > 0) {
                    val secBezelMargin = if (currentFormFactor.isSquare) 3.5f * density else 5f * density
                    val secBezel = RectF(
                        effectiveSecRect.left - secBezelMargin,
                        effectiveSecRect.top - secBezelMargin,
                        effectiveSecRect.right + secBezelMargin,
                        effectiveSecRect.bottom + secBezelMargin
                    )
                    secondaryBezelRect.set(secBezel)

                    paint.style = Paint.Style.FILL
                    paint.color = 0xFF121218.toInt()
                    canvas.drawRoundRect(secBezel, 7f * density, 7f * density, paint)

                    val isSync = (activeTouchPlayer == 0)
                    val secIsP2 = (activeTouchPlayer == 1 || activeTouchPlayer == 0)
                    val secColor = Color.parseColor(if (secIsP2) "#FF3D00" else "#00E5FF")
                    val secTag = if (secIsP2) "P2" else "P1"

                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2.2f * density
                    paint.color = secColor
                    canvas.drawRoundRect(secBezel, 7f * density, 7f * density, paint)

                    paint.style = Paint.Style.FILL
                    paint.color = secColor
                    paint.textSize = 9f * density
                    paint.typeface = Typeface.MONOSPACE
                    paint.textAlign = Paint.Align.CENTER
                    val secBadgeText = if (currentFormFactor.isSquare) {
                        "● $secTag"
                    } else if (isSync) {
                        "● P2 (TOCA PARA ENFOCAR)"
                    } else if (secIsP2) {
                        "● P2 EN VIVO (TOCA PARA CAMBIAR)"
                    } else {
                        "● P1 EN VIVO (TOCA PARA CAMBIAR)"
                    }
                    canvas.drawText(secBadgeText, secBezel.centerX(), secBezel.top - 3.5f * density, paint)

                    paint.style = Paint.Style.FILL
                    paint.xfermode = clearXfermode
                    canvas.drawRoundRect(effectiveSecRect, 3f * density, 3f * density, paint)
                    paint.xfermode = null

                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 1f * density
                    paint.color = Color.argb(90, 0, 0, 0)
                    canvas.drawRoundRect(effectiveSecRect, 3f * density, 3f * density, paint)

                    val sbWidth = 24f * density
                    val sbHeight = 13f * density
                    val sbRight = effectiveSecRect.right - 2f * density
                    val sbBottom = effectiveSecRect.bottom - 2f * density
                    val secBadgeRect = RectF(sbRight - sbWidth, sbBottom - sbHeight, sbRight, sbBottom)

                    paint.style = Paint.Style.FILL
                    paint.color = secColor
                    canvas.drawRoundRect(secBadgeRect, 2.5f * density, 2.5f * density, paint)

                    paint.color = Color.WHITE
                    paint.textSize = 8.5f * density
                    paint.typeface = monoBoldTypeface
                    paint.textAlign = Paint.Align.CENTER
                    canvas.drawText(secTag, secBadgeRect.centerX(), secBadgeRect.centerY() + 3f * density, paint)
                } else {
                    secondaryBezelRect.setEmpty()
                }
            }

            // 5. Líneas de relieve y detalles de hardware según modo Clásico o Cristal
            val hasSpaceBelowBezel = !currentFormFactor.isSquare || outerBezel.bottom < h * 0.88f
            if (hasSpaceBelowBezel) {
                val reliefY = outerBezel.bottom + 8f * density
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2f
                paint.color = Color.argb(50, 255, 255, 255)
                canvas.drawLine(0f, reliefY, w, reliefY, paint)
                paint.color = Color.argb(50, 0, 0, 0)
                canvas.drawLine(0f, reliefY + 2f, w, reliefY + 2f, paint)
                paint.style = Paint.Style.FILL

                if (!isCrystal) {
                    drawClassicHardwareDetails(canvas, w, h, outerBezel, true, density)
                }

                // 6. Chapita distintiva SF-EMU en primer plano absoluto
                drawConsoleBrandBadge(canvas, outerBezel, density)
            }
        } else {
            // Modo Horizontal
            val isLink = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode && (currentConsole == ConsoleType.GB || currentConsole == ConsoleType.GBA || currentConsole == ConsoleType.NDS)
            if (!isLink) {
                secondaryBezelRect.setEmpty()
                secondaryViewportRect.setEmpty()
            }
            val screenRect = if (gameViewportRect.width() > 0 && gameViewportRect.height() > 0) {
                gameViewportRect
            } else {
                val gameAspect = currentConsole.defaultAspect
                val gameW = min(w, h * gameAspect)
                val gameLeft = (w - gameW) / 2.0f
                val gameRight = (w + gameW) / 2.0f
                RectF(gameLeft, 0f, gameRight, h)
            }

            paint.style = Paint.Style.FILL

            if (isLink && secondaryViewportRect.width() > 0) {
                secondaryBezelRect.set(secondaryViewportRect)

                if (isCrystal) {
                    if (screenRect.left > 0f) drawCrystalPcbRegion(canvas, RectF(0f, 0f, screenRect.left, h), w, h, false)
                    if (secondaryViewportRect.left > screenRect.right) drawCrystalPcbRegion(canvas, RectF(screenRect.right, 0f, secondaryViewportRect.left, h), w, h, false)
                    if (secondaryViewportRect.right < w) drawCrystalPcbRegion(canvas, RectF(secondaryViewportRect.right, 0f, w, h), w, h, false)
                } else {
                    paint.color = bodyColor1
                    canvas.drawRect(0f, 0f, screenRect.left, h, paint)
                    canvas.drawRect(screenRect.right, 0f, secondaryViewportRect.left, h, paint)
                    paint.color = bodyColor2
                    canvas.drawRect(secondaryViewportRect.right, 0f, w, h, paint)
                }

                paint.color = bodyColor1
                if (screenRect.top > 0f) {
                    canvas.drawRect(screenRect.left, 0f, screenRect.right, screenRect.top, paint)
                    canvas.drawRect(secondaryViewportRect.left, 0f, secondaryViewportRect.right, secondaryViewportRect.top, paint)
                }
                if (screenRect.bottom < h) {
                    canvas.drawRect(screenRect.left, screenRect.bottom, screenRect.right, h, paint)
                    canvas.drawRect(secondaryViewportRect.left, secondaryViewportRect.bottom, secondaryViewportRect.right, h, paint)
                }

                paint.color = 0xFF141419.toInt()
                canvas.drawRect(screenRect.left - 3f * density, 0f, screenRect.left, h, paint)
                canvas.drawRect(screenRect.right, 0f, screenRect.right + 3f * density, h, paint)
                canvas.drawRect(secondaryViewportRect.left - 3f * density, 0f, secondaryViewportRect.left, h, paint)
                canvas.drawRect(secondaryViewportRect.right, 0f, secondaryViewportRect.right + 3f * density, h, paint)

                paint.xfermode = clearXfermode
                canvas.drawRect(screenRect, paint)
                canvas.drawRect(secondaryViewportRect, paint)
                paint.xfermode = null

                val isSync = (activeTouchPlayer == 0)
                val p1Focused = (activeTouchPlayer == 1 || isSync)
                val p2Focused = (activeTouchPlayer == 2 || isSync)
                val p1Color = Color.parseColor(if (isSync) "#FFD700" else if (p1Focused) "#00E5FF" else "#5500E5FF")
                val p2Color = Color.parseColor(if (isSync) "#FFD700" else if (p2Focused) "#FF3D00" else "#55FF3D00")

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.5f * density
                paint.color = p1Color
                canvas.drawRect(screenRect, paint)
                paint.color = p2Color
                canvas.drawRect(secondaryViewportRect, paint)

                val bWidth = 36f * density
                val bHeight = 18f * density
                p1BadgeRect.set(screenRect.right - bWidth - 4f * density, screenRect.top + 4f * density, screenRect.right - 4f * density, screenRect.top + 4f * density + bHeight)
                p2BadgeRect.set(secondaryViewportRect.right - bWidth - 4f * density, secondaryViewportRect.top + 4f * density, secondaryViewportRect.right - 4f * density, secondaryViewportRect.top + 4f * density + bHeight)
                val p1Badge = p1BadgeRect
                val p2Badge = p2BadgeRect

                paint.style = Paint.Style.FILL
                paint.color = p1Color
                canvas.drawRoundRect(p1Badge, 3f * density, 3f * density, paint)
                paint.color = p2Color
                canvas.drawRoundRect(p2Badge, 3f * density, 3f * density, paint)

                textPaint.textSize = 9.5f * density
                textPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = Color.WHITE
                canvas.drawText("P1", p1Badge.centerX(), p1Badge.centerY() + 3.2f * density, textPaint)
                canvas.drawText("P2", p2Badge.centerX(), p2Badge.centerY() + 3.2f * density, textPaint)
            } else {
                // Carcasa envolvente en los 4 lados (Cristal con PCB o Clásica 3D) para 1:1, 4:3, 3:2 y Horizontal
                val fullRegion = RectF(0f, 0f, w, h)
                if (isCrystal) {
                    drawCrystalPcbRegion(canvas, fullRegion, w, h, false)
                } else {
                    drawClassicChassisRegion(canvas, fullRegion, w, h, false)
                }

                // Bisel oscuro envolvente alrededor de los 4 lados de la pantalla
                val bezelMargin = 5f * density
                val bezelRect = RectF(
                    (screenRect.left - bezelMargin).coerceAtLeast(0f),
                    (screenRect.top - bezelMargin).coerceAtLeast(0f),
                    (screenRect.right + bezelMargin).coerceAtMost(w),
                    (screenRect.bottom + bezelMargin).coerceAtMost(h)
                )
                paint.style = Paint.Style.FILL
                paint.color = 0xFF141419.toInt()
                canvas.drawRoundRect(bezelRect, 6f * density, 6f * density, paint)

                // Ventana de juego transparente exacta
                paint.xfermode = clearXfermode
                canvas.drawRect(screenRect, paint)
                paint.xfermode = null

                // Borde de acento/neón alrededor de los 4 lados
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2f * density
                paint.color = if (isCrystal) Color.parseColor(currentTheme.crystalPalette!!.rimGlowHex) else accentColor
                canvas.drawRoundRect(bezelRect, 6f * density, 6f * density, paint)
                paint.style = Paint.Style.FILL

                // Modo Horizontal 4 Jugadores GBA
                val is4PLandscape = NativeCoreBridge.isLinkActive() && currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4
                if (is4PLandscape) {
                    val cx = screenRect.centerX()
                    val cy = screenRect.centerY()

                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2.5f * density
                    paint.color = Color.argb(200, 15, 15, 20)
                    canvas.drawLine(cx, screenRect.top, cx, screenRect.bottom, paint)
                    canvas.drawLine(screenRect.left, cy, screenRect.right, cy, paint)

                    for (p in 1..4) {
                        val qRect = when (p) {
                            1 -> RectF(screenRect.left, screenRect.top, cx, cy)
                            2 -> RectF(cx, screenRect.top, screenRect.right, cy)
                            3 -> RectF(screenRect.left, cy, cx, screenRect.bottom)
                            else -> RectF(cx, cy, screenRect.right, screenRect.bottom)
                        }
                        val pColor = when (p) {
                            1 -> Color.parseColor("#00E5FF")
                            2 -> Color.parseColor("#FF3D00")
                            3 -> Color.parseColor("#00E676")
                            else -> Color.parseColor("#E040FB")
                        }

                        val isFocused = (activeTouchPlayer == p || activeTouchPlayer == 0)
                        val fColor = if (activeTouchPlayer == 0) Color.parseColor("#FFD700") else pColor

                        if (isFocused) {
                            paint.style = Paint.Style.STROKE
                            paint.strokeWidth = 3f * density
                            paint.color = fColor
                            canvas.drawRect(qRect, paint)
                        }

                        val bW = 28f * density
                        val bH = 15f * density
                        val bMargin = 4f * density
                        val bRect = RectF(qRect.right - bW - bMargin, qRect.top + bMargin, qRect.right - bMargin, qRect.top + bMargin + bH)

                        paint.style = Paint.Style.FILL
                        paint.color = if (isFocused) fColor else Color.argb(140, 25, 25, 35)
                        canvas.drawRoundRect(bRect, 3f * density, 3f * density, paint)

                        textPaint.color = if (isFocused && activeTouchPlayer == 0) 0xFF1B1B1B.toInt() else Color.WHITE
                        textPaint.textSize = 9.5f * density
                        textPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        textPaint.textAlign = Paint.Align.CENTER
                        canvas.drawText("P$p", bRect.centerX(), bRect.centerY() + 3.2f * density, textPaint)

                        if (isFocused) {
                            val fW = if (activeTouchPlayer == 0) 42f * density else 48f * density
                            val fH = 15f * density
                            val fRect = RectF(qRect.left + bMargin, qRect.top + bMargin, qRect.left + bMargin + fW, qRect.top + bMargin + fH)
                            paint.style = Paint.Style.FILL
                            paint.color = fColor
                            canvas.drawRoundRect(fRect, 3f * density, 3f * density, paint)

                            textPaint.color = if (activeTouchPlayer == 0) 0xFF1B1B1B.toInt() else Color.WHITE
                            textPaint.textSize = 8.5f * density
                            textPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                            textPaint.textAlign = Paint.Align.CENTER
                            val label = if (activeTouchPlayer == 0) "🎮 1a4" else "🎮 FOCO"
                            canvas.drawText(label, fRect.centerX(), fRect.centerY() + 3f * density, textPaint)
                        }
                    }
                }
            }
        }
    }

    // ===========================================================================
    // RENDERIZADO REALISTA Y ARMONIZADO DE CONTROLES VIRTUALES (8 CONSOLAS)
    // ===========================================================================

    private fun drawPsxAnalogButton(canvas: Canvas, rect: RectF, isPressed: Boolean) {
        val density = resources.displayMetrics.density
        val pressOffset = if (isPressed) 1.5f * density else 0f

        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = 0xFF0C0C0F.toInt()
        val corner = min(rect.height() * 0.40f, 8f * density)
        canvas.drawRoundRect(rect, corner, corner, paint)

        val pad = min(2f * density, rect.height() * 0.12f)
        val inner = RectF(rect.left + pad, rect.top + pad + pressOffset, rect.right - pad, rect.bottom - pad + pressOffset)
        paint.shader = LinearGradient(inner.left, inner.top, inner.left, inner.bottom, 0xFF3A3D46.toInt(), 0xFF202228.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(inner, corner * 0.75f, corner * 0.75f, paint)
        paint.shader = null

        val ledRadius = min(2.5f * density, inner.height() * 0.16f)
        val ledX = rect.centerX()
        val ledY = inner.top + inner.height() * 0.32f

        if (isPsxDualAnalogActive) {
            paint.color = Color.argb(120, 255, 23, 68)
            canvas.drawCircle(ledX, ledY, ledRadius * 2.0f, paint)
            paint.color = 0xFFFF1744.toInt()
            canvas.drawCircle(ledX, ledY, ledRadius, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(ledX, ledY, ledRadius * 0.4f, paint)
        } else {
            paint.color = 0xFF381010.toInt()
            canvas.drawCircle(ledX, ledY, ledRadius, paint)
        }

        textPaint.textSize = min(7.5f * density, inner.height() * 0.36f)
        textPaint.color = if (isPsxDualAnalogActive) Color.WHITE else 0xFF9EA2B0.toInt()
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        canvas.drawText("ANALOG", rect.centerX(), inner.bottom - (inner.height() * 0.12f), textPaint)
    }

    private fun drawHideControlsButton(canvas: Canvas, rect: RectF, isHidden: Boolean) {
        val density = resources.displayMetrics.density
        val cx = rect.centerX()
        val cy = rect.centerY()
        val radius = min(rect.width(), rect.height()) * 0.44f

        paint.reset()
        paint.isAntiAlias = true
        paint.alpha = 255
        paint.shader = null
        paint.xfermode = null
        paint.style = Paint.Style.FILL

        paint.color = 0x44000000
        canvas.drawCircle(cx, cy + 1.5f * density, radius, paint)

        val bgTop = if (isHidden) 0xFF383C4C.toInt() else 0xFF262832.toInt()
        val bgBottom = if (isHidden) 0xFF1E2028.toInt() else 0xFF14151B.toInt()
        paint.shader = LinearGradient(
            cx, cy - radius, cx, cy + radius,
            bgTop, bgBottom, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f * density
        paint.color = if (isHidden) 0xFF00E676.toInt() else Color.argb(100, 255, 255, 255)
        canvas.drawCircle(cx, cy, radius, paint)

        paint.style = Paint.Style.FILL
        paint.color = if (isHidden) 0xFF00E676.toInt() else Color.argb(140, 255, 255, 255)
        canvas.drawCircle(cx, cy, radius * 0.35f, paint)

        paint.reset()
        paint.isAntiAlias = true
        paint.alpha = 255
    }

    private fun drawMicButton(canvas: Canvas, rect: RectF, isPressed: Boolean) {
        val density = resources.displayMetrics.density
        val pressOffset = if (isPressed) 2.5f * density else 0f
        val isNdsClassic = currentTheme.isNdsClassic

        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.color = if (isNdsClassic) 0xFFBCC0CA.toInt() else 0xFF0D0D11.toInt()
        canvas.drawRoundRect(rect, 8f * density, 8f * density, paint)

        val btnRect = RectF(
            rect.left + 2.5f * density,
            rect.top + 2f * density + pressOffset,
            rect.right - 2.5f * density,
            rect.bottom - 2f * density + pressOffset
        )
        val colTop = if (isPressed) 0xFF00838F.toInt() else (if (isNdsClassic) 0xFFFFFFFF.toInt() else 0xFF37474F.toInt())
        val colBottom = if (isPressed) 0xFF006064.toInt() else (if (isNdsClassic) 0xFFCFD8DC.toInt() else 0xFF212121.toInt())
        paint.shader = LinearGradient(
            btnRect.left, btnRect.top,
            btnRect.left, btnRect.bottom,
            colTop, colBottom,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(btnRect, 6f * density, 6f * density, paint)
        paint.shader = null

        if (isPressed) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.color = 0xFF00E5FF.toInt()
            canvas.drawRoundRect(btnRect, 6f * density, 6f * density, paint)
            paint.style = Paint.Style.FILL
        }

        val cx = btnRect.centerX()
        val cy = btnRect.centerY()
        val micH = btnRect.height() * 0.40f
        val micW = micH * 0.45f

        val micColor = if (isPressed) Color.WHITE else (if (isNdsClassic) 0xFF263238.toInt() else 0xFF00E5FF.toInt())
        val micPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = micColor
            style = Paint.Style.FILL
        }

        if (btnRect.width() > btnRect.height() * 1.5f) {
            val iconX = btnRect.left + btnRect.width() * 0.32f
            val capsuleRect = RectF(iconX - micW / 2f, cy - micH * 0.50f, iconX + micW / 2f, cy + micH * 0.15f)
            canvas.drawRoundRect(capsuleRect, micW / 2f, micW / 2f, micPaint)

            val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = micColor
                style = Paint.Style.STROKE
                strokeWidth = 1.5f * density
                strokeCap = Paint.Cap.ROUND
            }
            val arcRect = RectF(iconX - micW * 0.85f, cy - micH * 0.20f, iconX + micW * 0.85f, cy + micH * 0.32f)
            canvas.drawArc(arcRect, 0f, 180f, false, arcPaint)
            canvas.drawLine(iconX, cy + micH * 0.32f, iconX, cy + micH * 0.50f, arcPaint)
            canvas.drawLine(iconX - micW * 0.6f, cy + micH * 0.50f, iconX + micW * 0.6f, cy + micH * 0.50f, arcPaint)

            textPaint.textSize = btnRect.height() * 0.38f
            textPaint.color = micColor
            textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            canvas.drawText("MIC", btnRect.left + btnRect.width() * 0.68f, cy + btnRect.height() * 0.13f, textPaint)
        } else {
            val capsuleRect = RectF(cx - micW / 2f, cy - micH * 0.50f, cx + micW / 2f, cy + micH * 0.15f)
            canvas.drawRoundRect(capsuleRect, micW / 2f, micW / 2f, micPaint)

            val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = micColor
                style = Paint.Style.STROKE
                strokeWidth = 1.5f * density
                strokeCap = Paint.Cap.ROUND
            }
            val arcRect = RectF(cx - micW * 0.85f, cy - micH * 0.20f, cx + micW * 0.85f, cy + micH * 0.32f)
            canvas.drawArc(arcRect, 0f, 180f, false, arcPaint)
            canvas.drawLine(cx, cy + micH * 0.32f, cx, cy + micH * 0.50f, arcPaint)
            canvas.drawLine(cx - micW * 0.6f, cy + micH * 0.50f, cx + micW * 0.6f, cy + micH * 0.50f, arcPaint)
        }
        paint.reset()
        paint.isAntiAlias = true
        paint.alpha = 255
    }

    private fun drawN64ToggleButton(canvas: Canvas, rect: RectF, isPressed: Boolean) {
        val density = resources.displayMetrics.density
        val cx = rect.centerX()
        val cy = rect.centerY()
        val radius = min(rect.width(), rect.height()) * 0.48f
        val pressOffset = if (isPressed) 2f * density else 0f

        paint.shader = null
        paint.style = Paint.Style.FILL

        paint.color = 0xFF0A0A0E.toInt()
        canvas.drawCircle(cx, cy, radius, paint)

        val innerRadius = radius - 2.5f * density
        val accentColor = if (isN64DpadActive) 0xFF00B0FF.toInt() else 0xFF00E676.toInt()
        val bgTop = if (isPressed) 0xFF1A1A22.toInt() else 0xFF32323E.toInt()
        val bgBottom = if (isPressed) 0xFF121218.toInt() else 0xFF202028.toInt()

        paint.shader = LinearGradient(
            cx, cy - innerRadius, cx, cy + innerRadius,
            bgTop, bgBottom, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy + pressOffset, innerRadius, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.8f * density
        paint.color = accentColor
        canvas.drawCircle(cx, cy + pressOffset, innerRadius - 1f * density, paint)
        paint.style = Paint.Style.FILL

        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        if (isN64DpadActive) {
            textPaint.textSize = innerRadius * 0.72f
            textPaint.color = accentColor
            val yOffset = (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText("3D", cx, cy + pressOffset - yOffset, textPaint)
        } else {
            // Vector D-Pad cross (font-independent, never corrupts)
            val cyP = cy + pressOffset
            val armHalf = innerRadius * 0.56f
            val thickHalf = innerRadius * 0.20f
            val cornerR = innerRadius * 0.08f
            paint.style = Paint.Style.FILL
            paint.color = accentColor
            canvas.drawRoundRect(
                cx - armHalf, cyP - thickHalf, cx + armHalf, cyP + thickHalf,
                cornerR, cornerR, paint
            )
            canvas.drawRoundRect(
                cx - thickHalf, cyP - armHalf, cx + thickHalf, cyP + armHalf,
                cornerR, cornerR, paint
            )
            paint.color = 0xFF1A1A22.toInt()
            canvas.drawCircle(cx, cyP, thickHalf * 0.52f, paint)
        }
    }

    // Realistic Analog Thumbstick (N64 with Octagonal Gate / PSX DualShock rubber dome)
    private fun rebuildStickBaseBitmap(rect: RectF, isPortrait: Boolean) {
        val w = rect.width().toInt().coerceAtLeast(1)
        val h = rect.height().toInt().coerceAtLeast(1)
        try {
            cachedStickBaseBitmap?.recycle()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val density = resources.displayMetrics.density
            val size = min(w.toFloat(), h.toFloat())
            val cx = w / 2f
            val cy = h / 2f
            val r = size * 0.48f

            val isPsx = (currentConsole == ConsoleType.PSX || currentConsole == ConsoleType.PSP)
            val isN64 = (currentConsole == ConsoleType.N64)
            val isCrystal = currentTheme.isCrystalSkin

            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

            if (isPsx) {
                val dishRadius = size * 0.46f
                drawControlDish(c, cx, cy, dishRadius, false, density)
            } else {
                drawControlDish(c, cx, cy, r, false, density)

                if (isN64) {
                    val octRadius = r * 0.86f
                    val octPath = Path()
                    for (i in 0 until 8) {
                        val angleRad = Math.toRadians((i * 45.0) - 22.5)
                        val px = cx + (octRadius * Math.cos(angleRad)).toFloat()
                        val py = cy + (octRadius * Math.sin(angleRad)).toFloat()
                        if (i == 0) octPath.moveTo(px, py) else octPath.lineTo(px, py)
                    }
                    octPath.close()

                    p.shader = RadialGradient(
                        cx - r * 0.20f, cy - r * 0.20f,
                        octRadius * 1.05f,
                        intArrayOf(0xFF222329.toInt(), 0xFF141418.toInt(), 0xFF09090C.toInt()),
                        floatArrayOf(0.0f, 0.65f, 1.0f),
                        Shader.TileMode.CLAMP
                    )
                    c.drawPath(octPath, p)
                    p.shader = null

                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 2.2f * density
                    p.color = Color.argb(190, 8, 8, 12)
                    c.drawPath(octPath, p)

                    p.strokeWidth = 1.1f * density
                    p.color = if (isCrystal) {
                        val rg = Color.parseColor(currentTheme.crystalPalette!!.rimGlowHex)
                        Color.argb(120, Color.red(rg), Color.green(rg), Color.blue(rg))
                    } else {
                        Color.argb(75, 255, 255, 255)
                    }
                    c.drawPath(octPath, p)
                }
            }

            cachedStickBaseBitmap = bmp
            cachedStickBaseWidth = w
            cachedStickBaseHeight = h
            cachedStickBaseTheme = currentTheme
            cachedStickBaseConsole = currentConsole
        } catch (_: Exception) {}
    }

    private fun drawRealisticStick(
        canvas: Canvas,
        rect: RectF,
        isPortrait: Boolean,
        stickX: Float,
        stickY: Float
    ) {
        val density = resources.displayMetrics.density
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val r = size * 0.48f
        val isN64 = (currentConsole == ConsoleType.N64)

        val wInt = rect.width().toInt()
        val hInt = rect.height().toInt()
        if (cachedStickBaseBitmap == null || cachedStickBaseBitmap!!.isRecycled ||
            cachedStickBaseWidth != wInt || cachedStickBaseHeight != hInt ||
            cachedStickBaseTheme != currentTheme || cachedStickBaseConsole != currentConsole) {
            rebuildStickBaseBitmap(rect, isPortrait)
        }
        cachedStickBaseBitmap?.let { bmp ->
            canvas.drawBitmap(bmp, rect.left, rect.top, null)
        }

        val isPsx = (currentConsole == ConsoleType.PSX || currentConsole == ConsoleType.PSP || currentConsole == ConsoleType.N3DS)
        val isCirclePad = (currentConsole == ConsoleType.N3DS)
        val maxTravel = if (isN64) size * 0.22f else if (isPsx) size * 0.15f else r * 0.40f
        val nubX = cx + stickX * maxTravel
        val nubY = cy + stickY * maxTravel
        val nubRadius = if (isN64) size * 0.19f else if (isCirclePad) size * 0.34f else if (isPsx) size * 0.28f else size * 0.35f

        val shadowDist = 3.5f * density
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(140, 0, 0, 0)
        canvas.drawCircle(nubX, nubY + shadowDist, nubRadius * 0.96f, paint)

        if (stickX != 0f || stickY != 0f || isN64) {
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor(if (isN64) "#70737B" else "#202025")
            canvas.drawCircle(cx, cy, nubRadius * 0.24f, paint)

            paint.color = Color.parseColor(if (isN64) "#B8BCC4" else "#424248")
            paint.strokeWidth = nubRadius * 0.36f
            paint.strokeCap = Paint.Cap.ROUND
            paint.style = Paint.Style.STROKE
            canvas.drawLine(cx, cy, nubX, nubY, paint)
            paint.strokeCap = Paint.Cap.BUTT
            paint.style = Paint.Style.FILL
        }

        // Cabeza volumétrica con el mismo modelo de iluminación cenital de la cruceta
        val topCol = if (isN64) 0xFFD4D8E2.toInt() else 0xFF4C515E.toInt()
        val midCol = if (isN64) 0xFFA2A7B4.toInt() else 0xFF343842.toInt()
        val botCol = if (isN64) 0xFF6E7380.toInt() else 0xFF1E2026.toInt()

        paint.shader = LinearGradient(
            nubX, nubY - nubRadius,
            nubX, nubY + nubRadius,
            intArrayOf(topCol, midCol, botCol),
            floatArrayOf(0.0f, 0.48f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(nubX, nubY, nubRadius, paint)
        paint.shader = null

        if (isN64) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.3f * density
            paint.color = Color.argb(95, 35, 38, 45)
            canvas.drawCircle(nubX, nubY, nubRadius * 0.72f, paint)
            canvas.drawCircle(nubX, nubY, nubRadius * 0.50f, paint)
            canvas.drawCircle(nubX, nubY, nubRadius * 0.28f, paint)

            paint.color = Color.argb(65, 255, 255, 255)
            canvas.drawCircle(nubX, nubY - 0.6f * density, nubRadius * 0.72f, paint)
            canvas.drawCircle(nubX, nubY - 0.6f * density, nubRadius * 0.50f, paint)
            canvas.drawCircle(nubX, nubY - 0.6f * density, nubRadius * 0.28f, paint)
            paint.style = Paint.Style.FILL
        } else {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.0f * density
            paint.color = Color.argb(90, 12, 14, 18)
            canvas.drawCircle(nubX, nubY, nubRadius * 0.78f, paint)

            paint.strokeWidth = 1.0f * density
            paint.color = Color.argb(70, 255, 255, 255)
            canvas.drawCircle(nubX, nubY - 0.6f * density, nubRadius * 0.78f, paint)

            paint.style = Paint.Style.FILL
            paint.color = Color.argb(65, 0, 0, 0)
            canvas.drawCircle(nubX, nubY, nubRadius * 0.45f, paint)
        }
    }

    /**
     * Compact New 3DS C-Stick nub (rubberized matte gray recessed dome, does not touch cachedStickBaseBitmap).
     */
    private fun drawN3dsCStick(
        canvas: Canvas,
        rect: RectF,
        stickX: Float,
        stickY: Float
    ) {
        val density = resources.displayMetrics.density
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val wellR = size * 0.46f
        val nubR = size * 0.30f
        val maxTravel = size * 0.14f
        val nubX = cx + stickX * maxTravel
        val nubY = cy + stickY * maxTravel

        drawControlDish(canvas, cx, cy, wellR, false, density)

        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(130, 0, 0, 0)
        canvas.drawCircle(nubX, nubY + 2.2f * density, nubR * 0.98f, paint)

        paint.shader = LinearGradient(
            nubX, nubY - nubR,
            nubX, nubY + nubR,
            intArrayOf(0xFF9EA4B0.toInt(), 0xFF6B717D.toInt(), 0xFF3E424A.toInt()),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(nubX, nubY, nubR, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f * density
        paint.color = if (currentTheme.isCrystalSkin) {
            val rg = Color.parseColor(currentTheme.crystalPalette!!.rimGlowHex)
            Color.argb(145, Color.red(rg), Color.green(rg), Color.blue(rg))
        } else {
            Color.argb(120, 225, 232, 245)
        }
        canvas.drawCircle(nubX, nubY, nubR * 0.86f, paint)

        paint.style = Paint.Style.FILL
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textPaint.textSize = nubR * 0.92f
        textPaint.color = Color.argb(220, 20, 22, 28)
        val yOff = (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText("C", nubX, nubY - yOff, textPaint)
    }

    // Botón direccional en cuña auténtico de PlayStation (PSX) armonizado con los botones de acción
    private fun drawPsxCuadraflecha(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        size: Float,
        density: Float,
        angleDeg: Float,
        isPressed: Boolean
    ) {
        val w = size * 0.225f
        val hw = w / 2f
        val hwShoulder = hw * 1.04f
        val pressOffset = if (isPressed) 2.6f * density else 0f

        // Puntas internas alargadas hacia el centro para que entren al círculo interior y queden juntas
        val yOuter = cy - size * 0.405f
        val yShoulder = cy - size * 0.165f
        val yInnerTip = cy - size * 0.022f

        val baseWedge = Path().apply {
            moveTo(cx - hw, yOuter)
            lineTo(cx + hw, yOuter)
            lineTo(cx + hwShoulder, yShoulder)
            lineTo(cx, yInnerTip)
            lineTo(cx - hwShoulder, yShoulder)
            close()
        }

        val rotMatrix = Matrix().apply { setRotate(angleDeg, cx, cy) }
        val wedgePath = Path(baseWedge).apply { transform(rotMatrix) }
        val bounds = RectF()
        wedgePath.computeBounds(bounds, true)

        val psxColor = 0xFF343843.toInt()
        val cornerEffect = CornerPathEffect(2.8f * density)
        paint.pathEffect = cornerEffect

        // 1. Cavidad / Pozo individual de inserción (Socket Rim) idéntico a los botones de acción PSX
        val socketExpand = Matrix().apply {
            setScale(1.09f, 1.09f, bounds.centerX(), bounds.centerY())
        }
        val socketPath = Path(wedgePath).apply { transform(socketExpand) }

        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = 0xFF07080B.toInt()
        canvas.save()
        canvas.translate(0f, 1.6f * density)
        canvas.drawPath(socketPath, paint)
        canvas.restore()

        paint.color = 0xFF12141A.toInt()
        canvas.drawPath(socketPath, paint)

        // 2. Sombra proyectada y pared lateral de extrusión 3D vertical (misma gravedad y color que △, ○, ✕, □)
        val shadowOffsetY = if (isPressed) 1.4f * density else 3.8f * density
        paint.color = Color.argb(195, 0, 0, 0)
        canvas.save()
        canvas.translate(0f, shadowOffsetY)
        canvas.drawPath(wedgePath, paint)
        canvas.restore()

        val wallThickness = if (isPressed) 1.1f * density else 3.2f * density
        paint.color = darkenColor(psxColor, 0.52f)
        canvas.save()
        canvas.translate(0f, pressOffset + wallThickness)
        canvas.drawPath(wedgePath, paint)
        canvas.restore()

        paint.color = darkenColor(psxColor, 0.68f)
        canvas.save()
        canvas.translate(0f, pressOffset + wallThickness + 0.8f * density)
        canvas.drawPath(wedgePath, paint)
        canvas.restore()

        // 3. Cuerpo plástico gris carbón (0xFF343843) con iluminación cenital vertical unificada
        val topCol = if (isPressed) lightenColor(psxColor, 0.14f) else lightenColor(psxColor, 0.28f)
        val midCol = if (isPressed) darkenColor(psxColor, 0.10f) else psxColor
        val botCol = if (isPressed) darkenColor(psxColor, 0.42f) else darkenColor(psxColor, 0.32f)

        canvas.save()
        canvas.translate(0f, pressOffset)

        paint.shader = LinearGradient(
            bounds.centerX(), bounds.top,
            bounds.centerX(), bounds.bottom,
            intArrayOf(topCol, midCol, botCol),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.style = Paint.Style.FILL
        canvas.drawPath(wedgePath, paint)
        paint.shader = null

        // Reflejo de cúpula suave idéntico a drawSingleButton
        val domeR = max(bounds.width(), bounds.height()) * 0.65f
        paint.shader = RadialGradient(
            bounds.centerX() - bounds.width() * 0.12f,
            bounds.top + bounds.height() * 0.24f,
            domeR.coerceAtLeast(4f),
            intArrayOf(Color.argb(if (isPressed) 35 else 68, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(wedgePath, paint)
        paint.shader = null

        // 4. Bisel de luz direccional superior idéntico a los botones de acción
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.15f * density
        paint.shader = LinearGradient(
            bounds.centerX(), bounds.top,
            bounds.centerX(), bounds.bottom,
            intArrayOf(
                Color.argb(if (isPressed) 80 else 155, 255, 255, 255),
                Color.argb(30, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.42f, 0.85f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(wedgePath, paint)
        paint.shader = null
        paint.pathEffect = null
        paint.style = Paint.Style.FILL

        // 5. Flecha moldeada en bajorrelieve
        canvas.rotate(angleDeg, cx, cy)
        val arrowTipY = yOuter + size * 0.048f
        val arrowBaseY = yShoulder - size * 0.028f
        val arrowHW = hw * 0.42f

        val innerArrow = Path().apply {
            moveTo(cx, arrowTipY)
            lineTo(cx + arrowHW, arrowBaseY)
            lineTo(cx - arrowHW, arrowBaseY)
            close()
        }

        paint.color = Color.argb(135, 0, 0, 0)
        canvas.save()
        canvas.translate(0f, 1.1f * density)
        canvas.drawPath(innerArrow, paint)
        canvas.restore()

        paint.color = if (isPressed) Color.WHITE else 0xFF9EA4B4.toInt()
        canvas.drawPath(innerArrow, paint)

        canvas.restore()
    }

    private fun drawPsxDpad(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        size: Float,
        density: Float,
        isUp: Boolean,
        isDown: Boolean,
        isLeft: Boolean,
        isRight: Boolean
    ) {
        val baseR = size * 0.48f
        drawControlDish(canvas, cx, cy, baseR, false, density)

        // Cavidad central discreta en el fondo donde convergen las 4 puntas alargadas
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = 0xFF0B0C10.toInt()
        canvas.drawCircle(cx, cy, size * 0.055f, paint)

        drawPsxCuadraflecha(canvas, cx, cy, size, density, 0f, isUp)
        drawPsxCuadraflecha(canvas, cx, cy, size, density, 90f, isRight)
        drawPsxCuadraflecha(canvas, cx, cy, size, density, 180f, isDown)
        drawPsxCuadraflecha(canvas, cx, cy, size, density, 270f, isLeft)
    }

    private fun drawControlPillPod(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        podW: Float,
        podH: Float,
        angleDeg: Float,
        isWhiteSkin: Boolean,
        density: Float
    ) {
        val podRadius = podH / 2f
        val isCrystal = currentTheme.isCrystalSkin
        canvas.save()
        canvas.rotate(angleDeg, cx, cy)

        val shadowRect = RectF(
            cx - podW / 2f,
            cy - podH / 2f + 2.2f * density,
            cx + podW / 2f,
            cy + podH / 2f + 2.2f * density
        )
        val podRect = RectF(
            cx - podW / 2f,
            cy - podH / 2f,
            cx + podW / 2f,
            cy + podH / 2f
        )

        paint.shader = null
        paint.style = Paint.Style.FILL

        if (isCrystal) {
            val palette = currentTheme.crystalPalette!!
            val subCol = Color.parseColor(palette.pcbSubstrateHex)
            val secCol = Color.parseColor(palette.shellSecondaryHex)
            val rimGlow = Color.parseColor(palette.rimGlowHex)
            val brightRim = lightenColor(rimGlow, 0.22f)

            // Cavidad translúcida de policarbonato (permite ver el cristal y chips desenfocados debajo)
            paint.shader = LinearGradient(
                cx, podRect.top,
                cx, podRect.bottom,
                intArrayOf(
                    Color.argb(105, Color.red(subCol), Color.green(subCol), Color.blue(subCol)),
                    Color.argb(65, Color.red(secCol), Color.green(secCol), Color.blue(secCol)),
                    Color.argb(95, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
                ),
                floatArrayOf(0f, 0.55f, 1.0f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(podRect, podRadius, podRadius, paint)
            paint.shader = null

            // Bisel fluorescente difuso del borde de la cavidad
            paint.style = Paint.Style.STROKE
            paint.maskFilter = BlurMaskFilter(3.0f * density, BlurMaskFilter.Blur.NORMAL)
            paint.strokeWidth = 3.2f * density
            paint.color = Color.argb(140, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
            canvas.drawRoundRect(podRect, podRadius, podRadius, paint)

            paint.maskFilter = null
            paint.strokeWidth = 1.4f * density
            paint.color = Color.argb(185, Color.red(brightRim), Color.green(brightRim), Color.blue(brightRim))
            canvas.drawRoundRect(podRect, podRadius, podRadius, paint)
            paint.style = Paint.Style.FILL
        } else {
            // Cuenca cóncava esculpida en el mismo plástico ABS de la carcasa clásica
            val bodyCol = currentTheme.secondaryColorInt
            val bowlTop = darkenColor(bodyCol, 0.34f)
            val bowlMid = darkenColor(bodyCol, 0.16f)
            val bowlBot = lightenColor(bodyCol, 0.10f)

            // Labio de luz inferior del bajorrelieve
            paint.color = Color.argb(115, 255, 255, 255)
            canvas.drawRoundRect(shadowRect, podRadius, podRadius, paint)

            paint.shader = LinearGradient(
                cx, podRect.top,
                cx, podRect.bottom,
                intArrayOf(bowlTop, bowlMid, bowlBot),
                floatArrayOf(0f, 0.55f, 1.0f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(podRect, podRadius, podRadius, paint)
            paint.shader = null

            // Sombra interior superior de la cavidad moldeada
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f * density
            paint.shader = LinearGradient(
                cx, podRect.top,
                cx, podRect.bottom,
                intArrayOf(Color.argb(135, 0, 0, 0), Color.TRANSPARENT, Color.argb(95, 255, 255, 255)),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(podRect, podRadius, podRadius, paint)
            paint.shader = null
            paint.style = Paint.Style.FILL
        }

        canvas.restore()
    }

    private fun drawControlDish(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        isWhiteSkin: Boolean,
        density: Float
    ) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        val isCrystal = currentTheme.isCrystalSkin

        if (isCrystal) {
            val palette = currentTheme.crystalPalette!!
            val subCol = Color.parseColor(palette.pcbSubstrateHex)
            val secCol = Color.parseColor(palette.shellSecondaryHex)
            val rimGlow = Color.parseColor(palette.rimGlowHex)
            val brightRim = lightenColor(rimGlow, 0.22f)

            // Pozo cóncavo translúcido (NO opaco, dejando ver el cristal fluorescente y los chips desenfocados)
            paint.shader = RadialGradient(
                cx, cy - radius * 0.15f, radius * 1.02f,
                intArrayOf(
                    Color.argb(55, Color.red(secCol), Color.green(secCol), Color.blue(secCol)),
                    Color.argb(85, Color.red(subCol), Color.green(subCol), Color.blue(subCol)),
                    Color.argb(115, Color.red(subCol) / 2, Color.green(subCol) / 2, Color.blue(subCol) / 2)
                ),
                floatArrayOf(0f, 0.72f, 1.0f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius, paint)
            paint.shader = null

            // Halo fluorescente difuso del anillo de cavidad en el policarbonato
            paint.style = Paint.Style.STROKE
            paint.maskFilter = BlurMaskFilter(3.2f * density, BlurMaskFilter.Blur.NORMAL)
            paint.strokeWidth = 3.4f * density
            paint.color = Color.argb(145, Color.red(rimGlow), Color.green(rimGlow), Color.blue(rimGlow))
            canvas.drawCircle(cx, cy, radius, paint)

            // Arista especular del bisel de la cavidad
            paint.maskFilter = null
            paint.strokeWidth = 1.4f * density
            paint.color = Color.argb(190, Color.red(brightRim), Color.green(brightRim), Color.blue(brightRim))
            canvas.drawCircle(cx, cy, radius, paint)
            paint.style = Paint.Style.FILL
        } else {
            // Cuenca cóncava esculpida con profundidad 3D en el plástico de la carcasa clásica
            val bodyCol = currentTheme.secondaryColorInt
            val bowlTop = darkenColor(bodyCol, 0.35f)
            val bowlMid = darkenColor(bodyCol, 0.16f)
            val bowlBot = lightenColor(bodyCol, 0.12f)

            // Reflejo de luz en el labio inferior externo de la cuenca
            paint.color = Color.argb(110, 255, 255, 255)
            canvas.drawCircle(cx, cy + 1.8f * density, radius * 1.01f, paint)

            paint.shader = LinearGradient(
                cx, cy - radius,
                cx, cy + radius,
                intArrayOf(bowlTop, bowlMid, bowlBot),
                floatArrayOf(0f, 0.55f, 1.0f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius, paint)
            paint.shader = null

            // Sombra interior superior y bisel inferior de la cavidad
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.8f * density
            paint.shader = LinearGradient(
                cx, cy - radius,
                cx, cy + radius,
                intArrayOf(Color.argb(145, 0, 0, 0), Color.TRANSPARENT, Color.argb(105, 255, 255, 255)),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius, paint)
            paint.shader = null
            paint.style = Paint.Style.FILL
        }
    }

    private fun drawRealisticDpad(canvas: Canvas, rect: RectF, isPortrait: Boolean) {
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val r = size * 0.48f
        val density = resources.displayMetrics.density

        if (currentConsole == ConsoleType.PSX) {
            val isSuppressed = (isPsxDualAnalogActive && (stickNormalizedX != 0f || stickNormalizedY != 0f))
            val isUp = !isSuppressed && (currentPadMask and SNESButton.UP) != 0
            val isDown = !isSuppressed && (currentPadMask and SNESButton.DOWN) != 0
            val isLeft = !isSuppressed && (currentPadMask and SNESButton.LEFT) != 0
            val isRight = !isSuppressed && (currentPadMask and SNESButton.RIGHT) != 0
            drawPsxDpad(canvas, cx, cy, size, density, isUp, isDown, isLeft, isRight)
            return
        }

        val isNdsClassic = currentTheme.isNdsClassic
        val isGbaClassic = (currentConsole == ConsoleType.GBA && !currentTheme.isCrystalSkin)
        val isWhiteSkin = (currentConsole == ConsoleType.NDS && isNdsClassic)

        // 1. Pozo circular cóncavo armonizado
        drawControlDish(canvas, cx, cy, r, isWhiteSkin, density)

        // En Sega Genesis: anillo interior octogonal/circular escalonado característico de Mega Drive
        if (currentConsole == ConsoleType.GENESIS) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.4f * density
            paint.color = Color.argb(55, 255, 255, 255)
            canvas.drawCircle(cx, cy, r * 0.86f, paint)
            paint.style = Paint.Style.FILL
        }

        val isUp = (currentPadMask and SNESButton.UP) != 0
        val isDown = (currentPadMask and SNESButton.DOWN) != 0
        val isLeft = (currentPadMask and SNESButton.LEFT) != 0
        val isRight = (currentPadMask and SNESButton.RIGHT) != 0

        val pressShift = 2.8f * density
        val tiltX = (if (isRight) pressShift else 0f) - (if (isLeft) pressShift else 0f)
        val tiltY = (if (isDown) pressShift else 0f) - (if (isUp) pressShift else 0f)

        val armW = size * 0.28f
        val halfW = armW / 2f
        val armL = r * 0.86f
        val cr = armW * 0.16f

        val dpadPath = Path().apply {
            val vRect = RectF(cx - halfW, cy - armL, cx + halfW, cy + armL)
            val hRect = RectF(cx - armL, cy - halfW, cx + armL, cy + halfW)
            addRoundRect(vRect, cr, cr, Path.Direction.CW)
            val hPath = Path().apply { addRoundRect(hRect, cr, cr, Path.Direction.CW) }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.KITKAT) {
                op(hPath, Path.Op.UNION)
            } else {
                addRoundRect(hRect, cr, cr, Path.Direction.CW)
            }
        }

        // Sombra proyectada de la cruceta
        val shadowOffsetX = -tiltX * 0.35f
        val shadowOffsetY = 3.8f * density - tiltY * 0.35f
        paint.color = if (isWhiteSkin) Color.argb(75, 0, 0, 0) else Color.argb(195, 0, 0, 0)
        canvas.save()
        canvas.translate(shadowOffsetX, shadowOffsetY)
        canvas.drawPath(dpadPath, paint)
        canvas.restore()

        // 2. Extrusión 3D de pared lateral sólida
        canvas.save()
        canvas.translate(tiltX, tiltY)

        val wallThickness = 3.5f * density
        paint.color = when {
            isWhiteSkin -> 0xFF858A96.toInt()
            isGbaClassic -> 0xFF6B7080.toInt()
            else -> 0xFF101115.toInt()
        }
        canvas.save()
        canvas.translate(0f, wallThickness)
        canvas.drawPath(dpadPath, paint)
        canvas.restore()

        paint.color = when {
            isWhiteSkin -> 0xFF6F7480.toInt()
            isGbaClassic -> 0xFF525766.toInt()
            else -> 0xFF08090C.toInt()
        }
        canvas.save()
        canvas.translate(0f, wallThickness + 1.0f * density)
        canvas.drawPath(dpadPath, paint)
        canvas.restore()

        // 3. Superficie superior con degradado volumétrico cenital
        val dpadTop: Int
        val dpadMid: Int
        val dpadBot: Int
        when {
            isWhiteSkin -> {
                dpadTop = 0xFFFFFFFF.toInt()
                dpadMid = 0xFFEFF2F7.toInt()
                dpadBot = 0xFFD0D5E0.toInt()
            }
            isGbaClassic -> {
                dpadTop = 0xFFD6DBE6.toInt()
                dpadMid = 0xFFBCC2CE.toInt()
                dpadBot = 0xFF989FAD.toInt()
            }
            else -> {
                dpadTop = 0xFF505663.toInt()
                dpadMid = 0xFF383D47.toInt()
                dpadBot = 0xFF22242B.toInt()
            }
        }
        paint.shader = LinearGradient(
            cx, cy - armL, cx, cy + armL,
            intArrayOf(dpadTop, dpadMid, dpadBot),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(dpadPath, paint)
        paint.shader = null

        // En NES Clásico: filete interior gris platino característico del mando de 8-bit
        if (currentConsole == ConsoleType.NES) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f * density
            paint.color = Color.argb(95, 210, 214, 224)
            canvas.drawPath(dpadPath, paint)
            paint.style = Paint.Style.FILL
        }

        // Bisel de luz direccional superior
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f * density
        paint.shader = LinearGradient(
            cx, cy - armL, cx, cy + armL,
            intArrayOf(
                if (isWhiteSkin || isGbaClassic) Color.argb(220, 255, 255, 255) else Color.argb(110, 255, 255, 255),
                if (isWhiteSkin || isGbaClassic) Color.argb(55, 255, 255, 255) else Color.argb(25, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.40f, 0.85f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(dpadPath, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL

        // En Game Boy (GB): las 3 estrías táctiles clásicas por cada brazo de la cruceta
        if (currentConsole == ConsoleType.GB) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.2f * density
            paint.color = Color.argb(75, 10, 12, 16)
            val ribSpan = halfW * 0.55f
            for (rIdx in -1..1) {
                val rOff = rIdx * (armL * 0.08f)
                canvas.drawLine(cx - ribSpan, cy - armL * 0.46f + rOff, cx + ribSpan, cy - armL * 0.46f + rOff, paint)
                canvas.drawLine(cx - ribSpan, cy + armL * 0.46f + rOff, cx + ribSpan, cy + armL * 0.46f + rOff, paint)
                canvas.drawLine(cx - armL * 0.46f + rOff, cy - ribSpan, cx - armL * 0.46f + rOff, cy + ribSpan, paint)
                canvas.drawLine(cx + armL * 0.46f + rOff, cy - ribSpan, cx + armL * 0.46f + rOff, cy + ribSpan, paint)
            }
            paint.style = Paint.Style.FILL
        }

        // 4. Plato central hundido (Thumb dimple cóncavo)
        val centerR = armW * 0.38f
        val dimpleTopCol = if (isWhiteSkin || isGbaClassic) 0xFF9EA4B2.toInt() else 0xFF141519.toInt()
        val dimpleMidCol = if (isWhiteSkin || isGbaClassic) 0xFFC2C8D6.toInt() else 0xFF242730.toInt()
        val dimpleBotCol = if (isWhiteSkin || isGbaClassic) 0xFFF2F5FA.toInt() else 0xFF4A505E.toInt()

        paint.shader = LinearGradient(
            cx - centerR * 0.7f, cy - centerR * 0.7f,
            cx + centerR * 0.7f, cy + centerR * 0.7f,
            intArrayOf(dimpleTopCol, dimpleMidCol, dimpleBotCol),
            floatArrayOf(0f, 0.45f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, centerR, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 0.9f * density
        paint.shader = LinearGradient(
            cx, cy - centerR, cx, cy + centerR,
            intArrayOf(
                if (isWhiteSkin || isGbaClassic) Color.argb(90, 0, 0, 0) else Color.argb(130, 0, 0, 0),
                Color.TRANSPARENT,
                if (isWhiteSkin || isGbaClassic) Color.argb(170, 255, 255, 255) else Color.argb(80, 255, 255, 255)
            ),
            floatArrayOf(0f, 0.50f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, centerR, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL

        // 5. Flechas direccionales moldeadas (En Sega Genesis son rojo carmesí como el mando original)
        val arrowSz = size * 0.052f
        val arrowCol = when {
            currentConsole == ConsoleType.GENESIS -> 0xFFE53935.toInt()
            isWhiteSkin || isGbaClassic -> 0xFF525866.toInt()
            else -> 0xFF6A7080.toInt()
        }
        val arrowDist = armL * 0.65f

        drawMoldedArrow(canvas, cx, cy - arrowDist, arrowSz, 0, isUp, arrowCol, density)
        drawMoldedArrow(canvas, cx + arrowDist, cy, arrowSz, 90, isRight, arrowCol, density)
        drawMoldedArrow(canvas, cx, cy + arrowDist, arrowSz, 180, isDown, arrowCol, density)
        drawMoldedArrow(canvas, cx - arrowDist, cy, arrowSz, 270, isLeft, arrowCol, density)

        canvas.restore()
    }

    private fun drawMoldedArrow(
        canvas: Canvas,
        x: Float,
        y: Float,
        sz: Float,
        rotDeg: Int,
        isPressed: Boolean,
        baseColor: Int,
        density: Float
    ) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(rotDeg.toFloat())

        val p = Path().apply {
            moveTo(0f, -sz * 0.5f)
            lineTo(sz * 0.5f, sz * 0.35f)
            lineTo(-sz * 0.5f, sz * 0.35f)
            close()
        }

        if (isPressed) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.6f * density
            paint.color = Color.argb(140, 255, 255, 255)
            canvas.drawPath(p, paint)

            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            canvas.drawPath(p, paint)
        } else {
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(85, 0, 0, 0)
            canvas.save()
            canvas.translate(0f, 0.9f * density)
            canvas.drawPath(p, paint)
            canvas.restore()

            paint.color = baseColor
            canvas.drawPath(p, paint)
        }
        canvas.restore()
    }

    // SNES y NDS: Conjunto de 4 Botones ABXY
    private fun drawRealisticABXY(canvas: Canvas, rect: RectF, isPortrait: Boolean) {
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val offset = size * 0.25f
        val btnRadius = size * 0.14f
        val density = resources.displayMetrics.density

        val isNdsClassic = currentTheme.isNdsClassic
        val isWhiteSkin = (currentConsole == ConsoleType.NDS && isNdsClassic)

        // 1. Plato circular cóncavo idéntico al de la cruceta
        val baseR = size * 0.48f
        drawControlDish(canvas, cx, cy, baseR, isWhiteSkin, density)

        // 2. En SNES: dibujar las dos cápsulas diagonales en relieve (-32°) que agrupan (X, Y) y (A, B)
        if (currentConsole == ConsoleType.SNES) {
            val dx = offset
            val dy = offset
            val trackLen = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            val trackW = trackLen + btnRadius * 2.30f
            val trackH = btnRadius * 2.25f

            val xyMidX = cx - offset * 0.5f
            val xyMidY = cy - offset * 0.5f
            val abMidX = cx + offset * 0.5f
            val abMidY = cy + offset * 0.5f

            for (pairIdx in 0..1) {
                val mx = if (pairIdx == 0) xyMidX else abMidX
                val my = if (pairIdx == 0) xyMidY else abMidY
                canvas.save()
                canvas.rotate(-45f, mx, my)
                val tr = RectF(mx - trackW * 0.5f, my - trackH * 0.5f, mx + trackW * 0.5f, my + trackH * 0.5f)
                paint.style = Paint.Style.FILL
                paint.color = if (currentTheme.isCrystalSkin) Color.argb(55, 255, 255, 255) else Color.argb(42, 220, 224, 235)
                canvas.drawRoundRect(tr, trackH * 0.5f, trackH * 0.5f, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.0f * density
                paint.color = Color.argb(65, 0, 0, 0)
                canvas.drawRoundRect(tr, trackH * 0.5f, trackH * 0.5f, paint)
                paint.style = Paint.Style.FILL
                canvas.restore()
            }
        }

        val colA = currentTheme.buttonAColorInt
        val colB = currentTheme.buttonBColorInt
        val colX = currentTheme.buttonXColorInt
        val colY = currentTheme.buttonYColorInt
        val isSnesUsaConcave = (currentConsole == ConsoleType.SNES && currentTheme == SkinTheme.SNES_USA)

        drawSingleButton(canvas, cx + offset, cy, btnRadius, "A", colA, (currentPadMask and SNESButton.A) != 0, isConcave = false)
        drawSingleButton(canvas, cx, cy + offset, btnRadius, "B", colB, (currentPadMask and SNESButton.B) != 0, isConcave = false)
        drawSingleButton(canvas, cx, cy - offset, btnRadius, "X", colX, (currentPadMask and SNESButton.X) != 0, isConcave = isSnesUsaConcave)
        drawSingleButton(canvas, cx - offset, cy, btnRadius, "Y", colY, (currentPadMask and SNESButton.Y) != 0, isConcave = isSnesUsaConcave)
    }

    // Sega Genesis (SG): Hilera ergonómica inclinada de 3 botones A, B, C en negro azabache brillante
    private fun drawRealisticGenesisABC(canvas: Canvas, rect: RectF, isPortrait: Boolean) {
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val density = resources.displayMetrics.density

        val genesisAngleDeg = -25.0f
        val btnRadius = size * 0.138f
        val spacing = size * 0.335f

        val podW = spacing * 2f + btnRadius * 2.80f
        val podH = btnRadius * 2.70f
        drawControlPillPod(canvas, cx, cy, podW, podH, genesisAngleDeg, false, density)

        val colA = currentTheme.buttonAColorInt
        val colB = currentTheme.buttonBColorInt
        val colC = currentTheme.buttonXColorInt

        val angleRad = Math.toRadians(genesisAngleDeg.toDouble()).toFloat()
        val cosA = kotlin.math.cos(angleRad)
        val sinA = kotlin.math.sin(angleRad)

        val aX = cx - spacing * cosA
        val aY = cy - spacing * sinA
        val bX = cx
        val bY = cy
        val cX = cx + spacing * cosA
        val cY = cy + spacing * sinA

        drawSingleButton(canvas, aX, aY, btnRadius, "A", colA, (currentPadMask and SNESButton.Y) != 0, isConcave = false)
        drawSingleButton(canvas, bX, bY, btnRadius, "B", colB, (currentPadMask and SNESButton.B) != 0, isConcave = false)
        drawSingleButton(canvas, cX, cY, btnRadius, "C", colC, (currentPadMask and SNESButton.A) != 0, isConcave = false)
    }

    // PlayStation (PSX): 4 Botones en gris carbón oscuro con símbolos geométricos vectoriales a color
    private fun drawRealisticPSX(canvas: Canvas, rect: RectF, isPortrait: Boolean) {
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val offset = size * 0.25f
        val btnRadius = size * 0.14f
        val density = resources.displayMetrics.density

        val baseR = size * 0.48f
        drawControlDish(canvas, cx, cy, baseR, false, density)

        // El cuerpo del botón en PlayStation es gris carbón oscuro idéntico a la cruceta;
        // los colores de SkinTheme se aplican al trazo geométrico de (○, ✕, △, □)
        val psxBodyColor = 0xFF343843.toInt()
        drawSingleButton(canvas, cx + offset, cy, btnRadius, "○", psxBodyColor, (currentPadMask and SNESButton.A) != 0)
        drawSingleButton(canvas, cx, cy + offset, btnRadius, "✕", psxBodyColor, (currentPadMask and SNESButton.B) != 0)
        drawSingleButton(canvas, cx, cy - offset, btnRadius, "△", psxBodyColor, (currentPadMask and SNESButton.X) != 0)
        drawSingleButton(canvas, cx - offset, cy, btnRadius, "□", psxBodyColor, (currentPadMask and SNESButton.Y) != 0)
    }

    // Nintendo 64: Cluster derecho con A (Azul), B (Verde) y C-Pad (4 amarillos grabados)
    private fun drawRealisticN64(canvas: Canvas, rect: RectF, isPortrait: Boolean) {
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val density = resources.displayMetrics.density

        // 1. Base circular cóncava armonizada con el pozo del stick/cruceta
        drawControlDish(canvas, cx, cy, size * 0.48f, false, density)

        // 2. Sub-placa circular elevada para los 4 botones C en la esquina superior derecha
        val cPadCenterX = cx + size * 0.18f
        val cPadCenterY = cy - size * 0.13f
        val cPadRadius = size * 0.25f

        paint.style = Paint.Style.FILL
        paint.color = if (currentTheme.isCrystalSkin) {
            val sub = Color.parseColor(currentTheme.crystalPalette!!.pcbSubstrateHex)
            Color.argb(180, Color.red(sub), Color.green(sub), Color.blue(sub))
        } else {
            0xFF181A22.toInt()
        }
        canvas.drawCircle(cPadCenterX, cPadCenterY, cPadRadius, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f * density
        paint.color = Color.argb(55, 255, 255, 255)
        canvas.drawCircle(cPadCenterX, cPadCenterY, cPadRadius, paint)
        paint.style = Paint.Style.FILL

        // 3. Botones B (Verde) y A (Azul) en diagonal inferior izquierda
        val btnRadius = size * 0.135f
        val bX = cx - size * 0.25f
        val bY = cy + size * 0.02f
        val aX = cx - size * 0.08f
        val aY = cy + size * 0.28f

        val n64Green = currentTheme.buttonBColorInt
        val n64Blue = currentTheme.buttonAColorInt
        val n64Yellow = currentTheme.buttonXColorInt

        drawSingleButton(canvas, bX, bY, btnRadius, "B", n64Green, (currentPadMask and SNESButton.B) != 0)
        drawSingleButton(canvas, aX, aY, btnRadius, "A", n64Blue, (currentPadMask and SNESButton.A) != 0)

        // 4. Los 4 Botones C amarillos con flechas direccionales grabadas
        val cBtnRadius = size * 0.088f
        val cDist = size * 0.145f

        drawSingleCButton(canvas, cPadCenterX, cPadCenterY - cDist, cBtnRadius, 0, n64Yellow, (currentPadMask and SNESButton.X) != 0)
        drawSingleCButton(canvas, cPadCenterX, cPadCenterY + cDist, cBtnRadius, 180, n64Yellow, (currentPadMask and SNESButton.L3) != 0)
        drawSingleCButton(canvas, cPadCenterX - cDist, cPadCenterY, cBtnRadius, 270, n64Yellow, (currentPadMask and SNESButton.Y) != 0)
        drawSingleCButton(canvas, cPadCenterX + cDist, cPadCenterY, cBtnRadius, 90, n64Yellow, (currentPadMask and SNESButton.R2) != 0)

        // Emblema central "C"
        textPaint.textSize = size * 0.082f
        textPaint.color = 0xFFE6B800.toInt()
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        canvas.drawText("C", cPadCenterX, cPadCenterY + size * 0.03f, textPaint)
    }

    private fun drawSingleCButton(
        canvas: Canvas,
        x: Float,
        y: Float,
        radius: Float,
        rotDeg: Int,
        color: Int,
        isPressed: Boolean
    ) {
        val density = resources.displayMetrics.density
        val pressOffset = if (isPressed) 2.2f * density else 0f
        val currentRadius = if (isPressed) radius * 0.95f else radius

        // 1. Pozo individual y sombra proyectada
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = 0xFF08090C.toInt()
        canvas.drawCircle(x, y + 2.0f * density, radius * 1.12f, paint)

        // 2. Pared lateral 3D
        val wallH = if (isPressed) 1.2f * density else 2.8f * density
        paint.color = darkenColor(color, 0.48f)
        canvas.drawCircle(x, y + pressOffset + wallH, currentRadius, paint)

        // 3. Superficie superior con degradado cenital
        val topCol = lightenColor(color, 0.32f)
        val botCol = darkenColor(color, 0.25f)
        paint.shader = LinearGradient(
            x, y + pressOffset - currentRadius,
            x, y + pressOffset + currentRadius,
            intArrayOf(topCol, color, botCol),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y + pressOffset, currentRadius, paint)
        paint.shader = null

        // Bisel superior de luz
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.0f * density
        paint.shader = LinearGradient(
            x, y + pressOffset - currentRadius,
            x, y + pressOffset + currentRadius,
            intArrayOf(Color.argb(140, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 0.75f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y + pressOffset, currentRadius - 0.5f * density, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL

        // 4. Flecha direccional moldeada en bajorrelieve
        val engraveCol = darkenColor(color, 0.52f)
        drawMoldedArrow(canvas, x, y + pressOffset, currentRadius * 0.85f, rotDeg, isPressed, engraveCol, density)
    }

    // NES / GB / GBA: Conjunto de 2 Botones B y A
    private fun drawRealisticAB(canvas: Canvas, rect: RectF, isPortrait: Boolean) {
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val density = resources.displayMetrics.density

        val isDiagonal = (currentConsole == ConsoleType.GB || currentConsole == ConsoleType.GBA)

        if (isDiagonal) {
            val offset = size * 0.23f
            val btnRadius = size * 0.17f
            val bPos = PointF(cx - offset, cy + offset * 0.60f)
            val aPos = PointF(cx + offset, cy - offset * 0.60f)

            val podW = size * 0.88f
            val podH = size * 0.44f
            drawControlPillPod(canvas, cx, cy, podW, podH, -26f, false, density)

            drawSingleButton(canvas, bPos.x, bPos.y, btnRadius, "B", currentTheme.buttonBColorInt, (currentPadMask and SNESButton.B) != 0, isConcave = false)
            drawSingleButton(canvas, aPos.x, aPos.y, btnRadius, "A", currentTheme.buttonAColorInt, (currentPadMask and SNESButton.A) != 0, isConcave = false)
        } else {
            // NES: Placa rectangular con los 2 recuadros cuadrados blancos/platinos individuales alrededor de B y A
            val pMargin = 2.5f * density
            val nesPlate = RectF(rect.left + pMargin, rect.top + pMargin, rect.right - pMargin, rect.bottom - pMargin)
            val dropRect = RectF(nesPlate.left, nesPlate.top + 2.5f * density, nesPlate.right, nesPlate.bottom + 2.5f * density)

            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = 0xFF08090C.toInt()
            canvas.drawRoundRect(dropRect, 14f * density, 14f * density, paint)

            paint.shader = LinearGradient(
                cx, nesPlate.top, cx, nesPlate.bottom,
                intArrayOf(0xFF22242C.toInt(), 0xFF16171D.toInt(), 0xFF0D0E12.toInt()),
                floatArrayOf(0f, 0.70f, 1.0f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(nesPlate, 14f * density, 14f * density, paint)
            paint.shader = null

            val btnRadius = min(nesPlate.width() * 0.175f, nesPlate.height() * 0.36f)
            val offset = nesPlate.width() * 0.24f
            val bPos = PointF(cx - offset, cy)
            val aPos = PointF(cx + offset, cy)

            // Recuadros cuadrados redondeados clásicos de NES alrededor de cada botón rojo
            val boxHalf = btnRadius * 1.24f
            for (pos in arrayOf(bPos, aPos)) {
                val boxRect = RectF(pos.x - boxHalf, pos.y - boxHalf, pos.x + boxHalf, pos.y + boxHalf)
                paint.style = Paint.Style.FILL
                paint.color = if (currentTheme.isCrystalSkin) Color.argb(65, 255, 255, 255) else 0xFFD4D7E0.toInt()
                canvas.drawRoundRect(boxRect, 6f * density, 6f * density, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.0f * density
                paint.color = Color.argb(80, 0, 0, 0)
                canvas.drawRoundRect(boxRect, 6f * density, 6f * density, paint)
            }
            paint.style = Paint.Style.FILL

            // En el mando real de NES, los botones B y A tienen un suave cuenco cóncavo
            drawSingleButton(canvas, bPos.x, bPos.y, btnRadius, "B", currentTheme.buttonBColorInt, (currentPadMask and SNESButton.B) != 0, isConcave = true)
            drawSingleButton(canvas, aPos.x, aPos.y, btnRadius, "A", currentTheme.buttonAColorInt, (currentPadMask and SNESButton.A) != 0, isConcave = true)
        }
    }

    // Botón individual reconstruido con la misma física 3D, pared lateral y luz cenital que la cruceta
    private fun drawSingleButton(
        canvas: Canvas,
        x: Float,
        y: Float,
        radius: Float,
        label: String,
        color: Int,
        isPressed: Boolean,
        isConcave: Boolean = false
    ) {
        val density = resources.displayMetrics.density
        val pressOffset = if (isPressed) 3.0f * density else 0f
        val currentRadius = if (isPressed) radius * 0.96f else radius

        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        val luma = 0.299f * r + 0.587f * g + 0.114f * b
        val isLightPlastic = luma > 175f

        // 1. Cavidad / Pozo individual de inserción en el plato (Socket Rim)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = if (isLightPlastic) Color.argb(55, 0, 0, 0) else 0xFF07080B.toInt()
        canvas.drawCircle(x, y + 1.8f * density, radius * 1.13f, paint)

        paint.color = if (isLightPlastic) 0xFF9EA4B2.toInt() else 0xFF12141A.toInt()
        canvas.drawCircle(x, y, radius * 1.07f, paint)

        // 2. Sombra proyectada y pared lateral de extrusión 3D (idéntica a la cruceta)
        val shadowOffsetY = if (isPressed) 1.5f * density else 4.2f * density
        paint.color = if (isLightPlastic) Color.argb(85, 0, 0, 0) else Color.argb(195, 0, 0, 0)
        canvas.drawCircle(x, y + shadowOffsetY, currentRadius * 0.99f, paint)

        val wallThickness = if (isPressed) 1.2f * density else 3.4f * density
        val wallColor = if (isLightPlastic) darkenColor(color, 0.34f) else darkenColor(color, 0.52f)
        paint.color = wallColor
        canvas.drawCircle(x, y + pressOffset + wallThickness, currentRadius, paint)

        val deepWallColor = if (isLightPlastic) darkenColor(color, 0.45f) else darkenColor(color, 0.68f)
        paint.color = deepWallColor
        canvas.drawCircle(x, y + pressOffset + wallThickness + 0.9f * density, currentRadius, paint)

        if (isConcave) {
            // =================================================================
            // BOTÓN CÓNCAVO HUNDIDO (SNES USA X/Y y NES B/A)
            // =================================================================
            val lipTop = lightenColor(color, 0.22f)
            val lipBot = darkenColor(color, 0.22f)
            paint.shader = LinearGradient(
                x, y + pressOffset - currentRadius,
                x, y + pressOffset + currentRadius,
                lipTop, lipBot, Shader.TileMode.CLAMP
            )
            canvas.drawCircle(x, y + pressOffset, currentRadius, paint)
            paint.shader = null

            // Cuenco central hundido: sombreado arriba-izquierda e iluminado abajo-derecha
            val dishRadius = currentRadius * 0.82f
            val bowlTop = darkenColor(color, 0.34f)
            val bowlMid = color
            val bowlBot = lightenColor(color, 0.32f)
            paint.shader = LinearGradient(
                x - dishRadius * 0.6f, y + pressOffset - dishRadius * 0.6f,
                x + dishRadius * 0.6f, y + pressOffset + dishRadius * 0.6f,
                intArrayOf(bowlTop, bowlMid, bowlBot),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(x, y + pressOffset, dishRadius, paint)
            paint.shader = null

            // Labio del cuenco cóncavo
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.1f * density
            paint.shader = LinearGradient(
                x, y + pressOffset - dishRadius,
                x, y + pressOffset + dishRadius,
                intArrayOf(Color.argb(120, 0, 0, 0), Color.TRANSPARENT, Color.argb(110, 255, 255, 255)),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(x, y + pressOffset, dishRadius, paint)
            paint.shader = null
            paint.style = Paint.Style.FILL
        } else {
            // =================================================================
            // BOTÓN CONVEXO ABOMBADO CON LUZ CENITAL Y BISEL ANULAR
            // =================================================================
            val topCol = if (isLightPlastic) lightenColor(color, 0.45f) else lightenColor(color, 0.28f)
            val midCol = color
            val botCol = if (isLightPlastic) darkenColor(color, 0.18f) else darkenColor(color, 0.32f)

            paint.shader = LinearGradient(
                x, y + pressOffset - currentRadius,
                x, y + pressOffset + currentRadius,
                intArrayOf(topCol, midCol, botCol),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(x, y + pressOffset, currentRadius, paint)
            paint.shader = null

            // Reflejo de cúpula suave (sin el punto blanco plano falso)
            val domeGrad = RadialGradient(
                x - currentRadius * 0.22f,
                y + pressOffset - currentRadius * 0.28f,
                currentRadius * 0.95f,
                intArrayOf(
                    Color.argb(if (isPressed) 35 else 68, 255, 255, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            paint.shader = domeGrad
            canvas.drawCircle(x, y + pressOffset, currentRadius, paint)
            paint.shader = null

            // En NDS: Efecto de capuchón acrílico transparente de doble capa (Dual-Shot Acrylic Cap)
            if (currentConsole == ConsoleType.NDS) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.0f * density
                paint.color = Color.argb(95, 255, 255, 255)
                canvas.drawCircle(x, y + pressOffset, currentRadius - 1.0f * density, paint)
                paint.style = Paint.Style.FILL
            }
        }

        // 3. Bisel de luz direccional superior en la arista del botón (idéntico al de la cruceta)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.15f * density
        paint.shader = LinearGradient(
            x, y + pressOffset - currentRadius,
            x, y + pressOffset + currentRadius,
            intArrayOf(
                Color.argb(if (isPressed) 80 else 155, 255, 255, 255),
                Color.argb(30, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.42f, 0.85f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y + pressOffset, currentRadius - 0.5f * density, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL

        // 4. Símbolos geométricos vectoriales (PlayStation) o Letras grabadas en bajorrelieve
        if (currentConsole == ConsoleType.PSX && (label == "△" || label == "○" || label == "✕" || label == "□")) {
            drawPsxVectorSymbol(canvas, x, y + pressOffset, currentRadius, label, density)
        } else {
            textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textPaint.textSize = currentRadius * 0.96f
            val textY = y + pressOffset - (textPaint.descent() + textPaint.ascent()) * 0.5f

            if (isLightPlastic) {
                // Letra grabada oscura sobre botón claro (GBA Clásico / NDS Clásico)
                textPaint.color = Color.argb(150, 255, 255, 255)
                canvas.drawText(label, x, textY + 1.0f * density, textPaint)
                textPaint.color = 0xFF343846.toInt()
                canvas.drawText(label, x, textY, textPaint)
            } else {
                // Sombra interior del grabado + letra blanca marfil nítida
                textPaint.color = Color.argb(135, 0, 0, 0)
                canvas.drawText(label, x, textY + 1.3f * density, textPaint)
                textPaint.color = if (isPressed) Color.WHITE else 0xFFF2F4F8.toInt()
                canvas.drawText(label, x, textY, textPaint)
            }
        }

        paint.reset()
        paint.isAntiAlias = true
        paint.alpha = 255
    }

    // Símbolos geométricos vectoriales exactos de PlayStation (Triángulo Verde, Círculo Rojo, Cruz Azul, Cuadrado Rosa)
    private fun drawPsxVectorSymbol(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        btnRadius: Float,
        symbol: String,
        density: Float
    ) {
        val symR = btnRadius * 0.48f
        val strokeW = (btnRadius * 0.16f).coerceAtLeast(2.0f * density)

        val symColor = when (symbol) {
            "○" -> currentTheme.buttonAColorInt // Rojo Coral (#FF4757)
            "✕" -> currentTheme.buttonBColorInt // Azul Celeste (#3B82F6)
            "△" -> currentTheme.buttonXColorInt // Verde Esmeralda (#2ECC71)
            else -> currentTheme.buttonYColorInt // Rosa Magenta (#EC4899)
        }

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = strokeW
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.ROUND

        // Sombra de relieve del símbolo
        for (pass in 0..1) {
            val dy = if (pass == 0) 1.2f * density else 0f
            paint.color = if (pass == 0) Color.argb(125, 0, 0, 0) else symColor

            when (symbol) {
                "○" -> {
                    canvas.drawCircle(cx, cy + dy, symR * 0.88f, paint)
                }
                "✕" -> {
                    val d = symR * 0.76f
                    canvas.drawLine(cx - d, cy - d + dy, cx + d, cy + d + dy, paint)
                    canvas.drawLine(cx + d, cy - d + dy, cx - d, cy + d + dy, paint)
                }
                "△" -> {
                    val triPath = Path().apply {
                        moveTo(cx, cy - symR * 0.92f + dy)
                        lineTo(cx + symR * 0.88f, cy + symR * 0.68f + dy)
                        lineTo(cx - symR * 0.88f, cy + symR * 0.68f + dy)
                        close()
                    }
                    canvas.drawPath(triPath, paint)
                }
                "□" -> {
                    val s = symR * 0.78f
                    val sqRect = RectF(cx - s, cy - s + dy, cx + s, cy + s + dy)
                    canvas.drawRoundRect(sqRect, 1.5f * density, 1.5f * density, paint)
                }
            }
        }

        paint.strokeJoin = Paint.Join.MITER
        paint.strokeCap = Paint.Cap.BUTT
        paint.style = Paint.Style.FILL
    }

    private fun drawRealisticShoulder(canvas: Canvas, rect: RectF, label: String, isPressed: Boolean) {
        val density = resources.displayMetrics.density
        val pressOffset = if (isPressed) 2.8f * density else 0f
        val isNdsClassic = currentTheme.isNdsClassic
        val isGbaClassic = (currentConsole == ConsoleType.GBA && !currentTheme.isCrystalSkin)
        val isLightShoulder = isNdsClassic || isGbaClassic
        val isCrystal = currentTheme.isCrystalSkin
        val corner = min(rect.height() * 0.42f, 10f * density)

        // 1. Pozo / Cavidad del gatillo
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = if (isLightShoulder) Color.argb(55, 0, 0, 0) else 0xFF090A0E.toInt()
        canvas.drawRoundRect(rect, corner, corner, paint)

        // 2. Pared inferior 3D del gatillo
        val wallH = if (isPressed) 1.2f * density else 3.2f * density
        val pad = 1.8f * density
        val wallRect = RectF(rect.left + pad, rect.top + pad + pressOffset + wallH, rect.right - pad, rect.bottom - pad + pressOffset + wallH)
        paint.color = if (isLightShoulder) 0xFF7E8492.toInt() else 0xFF14161C.toInt()
        canvas.drawRoundRect(wallRect, corner * 0.88f, corner * 0.88f, paint)

        // 3. Cuerpo superior del gatillo con luz cenital
        val btnRect = RectF(rect.left + pad, rect.top + pad + pressOffset, rect.right - pad, rect.bottom - pad + pressOffset)
        val shTop: Int
        val shMid: Int
        val shBot: Int
        when {
            isNdsClassic -> {
                shTop = 0xFFFFFFFF.toInt()
                shMid = 0xFFEAEEF5.toInt()
                shBot = 0xFFCFD5E2.toInt()
            }
            isGbaClassic -> {
                shTop = 0xFFD6DBE6.toInt()
                shMid = 0xFFBCC2CE.toInt()
                shBot = 0xFF989FAD.toInt()
            }
            else -> {
                shTop = 0xFF525866.toInt()
                shMid = 0xFF383D47.toInt()
                shBot = 0xFF22242B.toInt()
            }
        }
        paint.shader = LinearGradient(
            btnRect.left, btnRect.top,
            btnRect.left, btnRect.bottom,
            intArrayOf(shTop, shMid, shBot),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(btnRect, corner * 0.88f, corner * 0.88f, paint)
        paint.shader = null

        // Bisel superior iluminado
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f * density
        paint.color = if (isCrystal) {
            val rg = Color.parseColor(currentTheme.crystalPalette!!.rimGlowHex)
            Color.argb(120, Color.red(rg), Color.green(rg), Color.blue(rg))
        } else if (isLightShoulder) {
            Color.argb(170, 255, 255, 255)
        } else {
            Color.argb(95, 255, 255, 255)
        }
        canvas.drawRoundRect(btnRect, corner * 0.88f, corner * 0.88f, paint)
        paint.style = Paint.Style.FILL

        // Letra grabada (L, R, L1, R1, L2, R2, Z)
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textPaint.textSize = btnRect.height() * 0.50f
        val ty = btnRect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f

        if (isLightShoulder) {
            textPaint.color = Color.argb(150, 255, 255, 255)
            canvas.drawText(label, btnRect.centerX(), ty + 1.0f * density, textPaint)
            textPaint.color = 0xFF383C4A.toInt()
            canvas.drawText(label, btnRect.centerX(), ty, textPaint)
        } else {
            textPaint.color = Color.argb(120, 0, 0, 0)
            canvas.drawText(label, btnRect.centerX(), ty + 1.2f * density, textPaint)
            textPaint.color = if (isPressed) Color.WHITE else 0xFFEAECEF.toInt()
            canvas.drawText(label, btnRect.centerX(), ty, textPaint)
        }
    }

    private fun drawRubberPill(canvas: Canvas, rect: RectF, label: String, isPressed: Boolean) {
        val density = resources.displayMetrics.density
        val pressOffset = if (isPressed) 2.2f * density else 0f
        val isN64Start = (currentConsole == ConsoleType.N64 && label.contains("START"))
        val isGenesisStart = (currentConsole == ConsoleType.GENESIS && label.contains("START"))
        val isPsxStart = (currentConsole == ConsoleType.PSX && label.contains("START"))
        val isAngledPill = (currentConsole == ConsoleType.SNES || currentConsole == ConsoleType.GB)
        val isNdsClassic = currentTheme.isNdsClassic

        // 1. N64 START: Botón domo circular rojo clásico en cavidad profunda
        if (isN64Start) {
            val cx = rect.centerX()
            val cy = rect.centerY()
            val r = min(rect.width(), rect.height()) * 0.44f
            drawSingleButton(canvas, cx, cy, r, "START", 0xFFE53935.toInt(), isPressed, isConcave = false)
            return
        }

        // 2. SEGA GENESIS START: Pastilla ovalada gris pizarra con arco superior en rojo carmesí
        if (isGenesisStart) {
            val cx = rect.centerX()
            val cy = rect.centerY()
            val pillW = rect.width() * 0.92f
            val pillH = rect.height() * 0.82f
            val pr = pillH * 0.5f

            // Pozo exterior con ribete carmesí clásico de Genesis
            val wellRect = RectF(cx - pillW * 0.52f, cy - pillH * 0.54f, cx + pillW * 0.52f, cy + pillH * 0.54f)
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = 0xFF08090C.toInt()
            canvas.drawRoundRect(wellRect, pr * 1.1f, pr * 1.1f, paint)

            // Arco rojo carmesí característico sobre el botón START de Genesis
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.4f * density
            paint.color = 0xFFE53935.toInt()
            canvas.drawRoundRect(wellRect, pr * 1.1f, pr * 1.1f, paint)
            paint.style = Paint.Style.FILL

            // Pared 3D e iluminación cenital de la pastilla
            val wallH = if (isPressed) 1.0f * density else 2.8f * density
            val bodyRect = RectF(cx - pillW * 0.46f, cy - pillH * 0.44f + pressOffset, cx + pillW * 0.46f, cy + pillH * 0.44f + pressOffset)
            paint.color = 0xFF12141A.toInt()
            canvas.drawRoundRect(
                RectF(bodyRect.left, bodyRect.top + wallH, bodyRect.right, bodyRect.bottom + wallH),
                pr, pr, paint
            )

            paint.shader = LinearGradient(
                bodyRect.left, bodyRect.top,
                bodyRect.left, bodyRect.bottom,
                intArrayOf(0xFF5A6070.toInt(), 0xFF3C414D.toInt(), 0xFF252830.toInt()),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(bodyRect, pr, pr, paint)
            paint.shader = null

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.0f * density
            paint.color = Color.argb(110, 255, 255, 255)
            canvas.drawRoundRect(bodyRect, pr, pr, paint)
            paint.style = Paint.Style.FILL

            textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textPaint.textSize = bodyRect.height() * 0.46f
            val ty = bodyRect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
            textPaint.color = Color.argb(130, 0, 0, 0)
            canvas.drawText("START", cx, ty + 1.0f * density, textPaint)
            textPaint.color = Color.WHITE
            canvas.drawText("START", cx, ty, textPaint)
            return
        }

        // 3. PLAYSTATION START: Cuña triangular redondeada 3D auténtica con serigrafía inferior
        if (isPsxStart) {
            val cx = rect.centerX()
            val cy = rect.centerY()
            val w = rect.width() * 0.64f
            val h = rect.height() * 0.56f
            val left = cx - w * 0.46f
            val right = cx + w * 0.52f
            val top = cy - h * 0.50f
            val bot = cy + h * 0.50f

            // Cavidad exterior triangular redondeada hundida en el chasis
            val wellPad = 3.2f * density
            val wellPath = Path().apply {
                moveTo(left - wellPad, top - wellPad * 0.85f)
                lineTo(right + wellPad * 1.15f, cy)
                lineTo(left - wellPad, bot + wellPad * 0.85f)
                close()
            }
            val bodyPath = Path().apply {
                moveTo(left, top + pressOffset)
                lineTo(right, cy + pressOffset)
                lineTo(left, bot + pressOffset)
                close()
            }

            val wellCornerEffect = CornerPathEffect(5.5f * density)
            val bodyCornerEffect = CornerPathEffect(4.2f * density)

            // 3A. Pozo hundido y bisel de cavidad
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.pathEffect = wellCornerEffect
            paint.color = 0xFF090A0E.toInt()
            canvas.drawPath(wellPath, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.2f * density
            paint.color = if (currentTheme.isCrystalSkin) {
                val rg = Color.parseColor(currentTheme.crystalPalette!!.rimGlowHex)
                Color.argb(130, Color.red(rg), Color.green(rg), Color.blue(rg))
            } else {
                Color.argb(75, 255, 255, 255)
            }
            canvas.drawPath(wellPath, paint)

            // 3B. Pared lateral 3D inferior de la goma triangular
            val wallH = if (isPressed) 0.9f * density else 2.6f * density
            paint.style = Paint.Style.FILL
            paint.pathEffect = bodyCornerEffect
            paint.color = 0xFF12141A.toInt()
            canvas.save()
            canvas.translate(0f, wallH)
            canvas.drawPath(bodyPath, paint)
            canvas.restore()

            // 3C. Cuerpo volumétrico cenital del botón triangular
            paint.shader = LinearGradient(
                left, top + pressOffset,
                left, bot + pressOffset,
                intArrayOf(0xFF5A6070.toInt(), 0xFF3A3F4B.toInt(), 0xFF22252D.toInt()),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(bodyPath, paint)
            paint.shader = null

            // 3D. Bisel superior especular
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.1f * density
            paint.shader = LinearGradient(
                left, top + pressOffset,
                left, bot + pressOffset,
                intArrayOf(Color.argb(145, 255, 255, 255), Color.argb(30, 255, 255, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(bodyPath, paint)
            paint.shader = null
            paint.pathEffect = null
            paint.style = Paint.Style.FILL

            // 3E. Serigrafía "START" impresa limpiamente debajo de la cavidad (como en el mando PS1 original)
            textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textPaint.textSize = (rect.height() * 0.30f).coerceIn(7.5f * density, 10.5f * density)
            val labelY = bot + wellPad + textPaint.textSize * 1.05f
            textPaint.color = Color.argb(135, 0, 0, 0)
            canvas.drawText("START", cx, labelY + 1.0f * density, textPaint)
            textPaint.color = if (currentTheme.isCrystalSkin) 0xFFEAECEF.toInt() else 0xFF2E323D.toInt()
            canvas.drawText("START", cx, labelY, textPaint)
            return
        }

        // 4. Pastillas de goma para SNES / GB (inclinadas a -22°) y NES / GBA / NDS / PSX Select (horizontales)
        val cx = rect.centerX()
        val cy = rect.centerY()
        val isPsxSelect = (currentConsole == ConsoleType.PSX)
        val pillW = if (isAngledPill) rect.width() * 0.76f else if (isPsxSelect) rect.width() * 0.68f else rect.width() * 0.88f
        val pillH = if (isAngledPill) rect.height() * 0.46f else if (isPsxSelect) rect.height() * 0.52f else rect.height() * 0.68f
        val pr = if (isPsxSelect) pillH * 0.28f else pillH * 0.5f

        canvas.save()
        if (isAngledPill) {
            canvas.rotate(-22f, cx, cy)
        }

        val wellRect = RectF(cx - pillW * 0.54f, cy - pillH * 0.58f, cx + pillW * 0.54f, cy + pillH * 0.58f)
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = if (isNdsClassic) 0xFFAEB4C0.toInt() else 0xFF090A0E.toInt()
        canvas.drawRoundRect(wellRect, pr * 1.15f, pr * 1.15f, paint)

        val wallH = if (isPressed) 0.9f * density else 2.4f * density
        val bodyRect = RectF(cx - pillW * 0.48f, cy - pillH * 0.46f + pressOffset, cx + pillW * 0.48f, cy + pillH * 0.46f + pressOffset)

        paint.color = if (isNdsClassic) 0xFF888E9C.toInt() else 0xFF12141A.toInt()
        canvas.drawRoundRect(
            RectF(bodyRect.left, bodyRect.top + wallH, bodyRect.right, bodyRect.bottom + wallH),
            pr, pr, paint
        )

        val pTop = if (isNdsClassic) 0xFFFFFFFF.toInt() else 0xFF525866.toInt()
        val pMid = if (isNdsClassic) 0xFFEAEEF5.toInt() else 0xFF383D47.toInt()
        val pBot = if (isNdsClassic) 0xFFCFD5E2.toInt() else 0xFF22242B.toInt()
        paint.shader = LinearGradient(
            bodyRect.left, bodyRect.top,
            bodyRect.left, bodyRect.bottom,
            intArrayOf(pTop, pMid, pBot),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(bodyRect, pr, pr, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.0f * density
        paint.color = if (isNdsClassic) Color.argb(170, 255, 255, 255) else Color.argb(95, 255, 255, 255)
        canvas.drawRoundRect(bodyRect, pr, pr, paint)
        paint.style = Paint.Style.FILL

        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textPaint.textSize = (rect.height() * 0.30f).coerceIn(7.5f * density, 11.0f * density)

        if (isAngledPill || isPsxSelect) {
            // En SNES, GB y PSX la serigrafía SELECT / START va impresa justo debajo de la cavidad
            val labelY = wellRect.bottom + textPaint.textSize * 1.05f
            textPaint.color = Color.argb(120, 0, 0, 0)
            canvas.drawText(label, cx, labelY + 1.0f * density, textPaint)
            textPaint.color = if (currentTheme.isCrystalSkin) 0xFFEAECEF.toInt() else if (currentConsole == ConsoleType.GB) 0xFF283593.toInt() else 0xFF2E323D.toInt()
            canvas.drawText(label, cx, labelY, textPaint)
        } else {
            val ty = bodyRect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
            if (isNdsClassic) {
                textPaint.color = 0xFF383C4A.toInt()
                canvas.drawText(label, cx, ty, textPaint)
            } else {
                textPaint.color = Color.argb(120, 0, 0, 0)
                canvas.drawText(label, cx, ty + 1.0f * density, textPaint)
                textPaint.color = 0xFFEAECEF.toInt()
                canvas.drawText(label, cx, ty, textPaint)
            }
        }
        canvas.restore()
    }

    // ---------------------------------------------------------------------------
    // Multi-Touch Input Handling
    // ---------------------------------------------------------------------------

    fun resetTouches() {
        activePointers.clear()
        pointerLockedControl.clear()
        genesisHeldMaskByPointer.clear()
        updateInputMask()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            resetTouches()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE && isMonitoringActive) {
            deviceMonitor.start()
        } else {
            deviceMonitor.stop()
            resetTouches()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isMonitoringActive && windowVisibility == View.VISIBLE) {
            deviceMonitor.start()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        deviceMonitor.stop()
        resetTouches()
        invalidateChassisCache()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isEditMode) {
            return handleEditTouch(event)
        }

        tamagotchiWidget.engine.notifyAnyScreenTouch()
        val action = event.actionMasked
        val index = event.actionIndex
        val pointerId = event.getPointerId(index)
        val tx = event.getX(index)
        val ty = event.getY(index)

        // Botón directo para alternar visibilidad de controles virtuales
        val hideBtn = controls["btn_hide_controls"]
        if (hideBtn != null) {
            val w = width.toFloat()
            val h = height.toFloat()
            val density = resources.displayMetrics.density
            val margin = 10f * density
            val hRect = RectF(
                hideBtn.xPercent * w - margin,
                hideBtn.yPercent * h - margin,
                (hideBtn.xPercent + hideBtn.widthPercent) * w + margin,
                (hideBtn.yPercent + hideBtn.heightPercent) * h + margin
            )
            if (hRect.contains(tx, ty)) {
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                    val now = System.currentTimeMillis()
                    if (now - lastHideToggleTime > 320L) {
                        lastHideToggleTime = now
                        isManualHidden = !isManualHidden
                        if (isHapticsOn) triggerHaptic(HapticProfile.UI_TOGGLE)
                        invalidate()
                    }
                }
                return true
            }
        }

        // Modo Nintendo 3DS Touchscreen / Stylus Pass-through
        if (currentConsole == ConsoleType.N3DS) {
            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (!isTouchOnAnyButton(tx, ty)) {
                        val rects = com.retrosnes.emulator.core.AzaharRfEngine.computeScreenRects(
                            width, height, currentFormFactor, n3dsSwapScreens, resources.displayMetrics.density
                        )
                        val touchRect = rects.bottom
                        if (touchRect.contains(tx.toInt(), ty.toInt())) {
                            n3dsTouchPointerId = pointerId
                            on3dsTouchListener?.invoke(tx, ty, MotionEvent.ACTION_DOWN)
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (n3dsTouchPointerId != -1) {
                        val pIdx = event.findPointerIndex(n3dsTouchPointerId)
                        if (pIdx != -1) {
                            on3dsTouchListener?.invoke(event.getX(pIdx), event.getY(pIdx), MotionEvent.ACTION_MOVE)
                            if (event.pointerCount <= 1) return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    if (pointerId == n3dsTouchPointerId || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        if (n3dsTouchPointerId != -1) {
                            n3dsTouchPointerId = -1
                            on3dsTouchListener?.invoke(tx, ty, MotionEvent.ACTION_UP)
                            if (!isTouchOnAnyButton(tx, ty)) return true
                        }
                    }
                }
            }
        }

        // Modo Nintendo DS Touchscreen / Stylus Pass-through (incluso con controles ocultos)
        if (currentConsole == ConsoleType.NDS) {
            val pid = pointerId
            val isLink = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode

            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    // Si toca las insignias P1 o P2 en horizontal, cambiar jugador de botones
                    if (isLink && currentFormFactor.isLandscape) {
                        if (p1BadgeRect.width() > 0 && p1BadgeRect.contains(tx, ty)) {
                            onPlayerBadgeClicked?.invoke(1)
                            if (isHapticsOn) triggerHaptic()
                            return true
                        }
                        if (p2BadgeRect.width() > 0 && p2BadgeRect.contains(tx, ty)) {
                            onPlayerBadgeClicked?.invoke(2)
                            if (isHapticsOn) triggerHaptic()
                            return true
                        }
                    }

                    if (!isTouchOnAnyButton(tx, ty)) {
                        if (isLink && secondaryViewportRect.width() > 0 && secondaryViewportRect.contains(tx, ty)) {
                            dsP2TouchPointerId = pid
                            val normX = (((tx - secondaryViewportRect.left) / secondaryViewportRect.width()) * 2f - 1f) * 32767f
                            val normY = (((ty - secondaryViewportRect.top) / secondaryViewportRect.height()) * 2f - 1f) * 32767f
                            onDsTouchPlayer?.invoke(1, normX.toInt().coerceIn(-32767, 32767), normY.toInt().coerceIn(-32767, 32767), true)
                            return true
                        } else if (gameViewportRect.width() > 0 && gameViewportRect.contains(tx, ty)) {
                            dsP1TouchPointerId = pid
                            val normX = (((tx - gameViewportRect.left) / gameViewportRect.width()) * 2f - 1f) * 32767f
                            val normY = (((ty - gameViewportRect.top) / gameViewportRect.height()) * 2f - 1f) * 32767f
                            val targetPlayer = if (isWirelessLinkMode && activeTouchPlayer == 2) 1 else 0
                            onDsTouchPlayer?.invoke(targetPlayer, normX.toInt().coerceIn(-32767, 32767), normY.toInt().coerceIn(-32767, 32767), true)
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    var handled = false
                    if (dsP1TouchPointerId != -1) {
                        val pIdx = event.findPointerIndex(dsP1TouchPointerId)
                        if (pIdx != -1) {
                            val mx = event.getX(pIdx)
                            val my = event.getY(pIdx)
                            val normX = (((mx - gameViewportRect.left) / gameViewportRect.width()) * 2f - 1f) * 32767f
                            val normY = (((my - gameViewportRect.top) / gameViewportRect.height()) * 2f - 1f) * 32767f
                            val targetPlayer = if (isWirelessLinkMode && activeTouchPlayer == 2) 1 else 0
                            onDsTouchPlayer?.invoke(targetPlayer, normX.toInt().coerceIn(-32767, 32767), normY.toInt().coerceIn(-32767, 32767), true)
                            handled = true
                        }
                    }
                    if (dsP2TouchPointerId != -1 && isLink && secondaryViewportRect.width() > 0) {
                        val pIdx = event.findPointerIndex(dsP2TouchPointerId)
                        if (pIdx != -1) {
                            val mx = event.getX(pIdx)
                            val my = event.getY(pIdx)
                            val normX = (((mx - secondaryViewportRect.left) / secondaryViewportRect.width()) * 2f - 1f) * 32767f
                            val normY = (((my - secondaryViewportRect.top) / secondaryViewportRect.height()) * 2f - 1f) * 32767f
                            onDsTouchPlayer?.invoke(1, normX.toInt().coerceIn(-32767, 32767), normY.toInt().coerceIn(-32767, 32767), true)
                            handled = true
                        }
                    }
                    if (handled && event.pointerCount <= 2) return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    var consumed = false
                    if (pid == dsP1TouchPointerId || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        if (dsP1TouchPointerId != -1) {
                            dsP1TouchPointerId = -1
                            val targetPlayer = if (isWirelessLinkMode && activeTouchPlayer == 2) 1 else 0
                            onDsTouchPlayer?.invoke(targetPlayer, 0, 0, false)
                            consumed = true
                        }
                    }
                    if (pid == dsP2TouchPointerId || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        if (dsP2TouchPointerId != -1) {
                            dsP2TouchPointerId = -1
                            onDsTouchPlayer?.invoke(1, 0, 0, false)
                            consumed = true
                        }
                    }
                    if (consumed && !isTouchOnAnyButton(tx, ty)) {
                        return true
                    }
                }
            }
        }

        if (isManualHidden && !isEditMode) {
            if (action == MotionEvent.ACTION_DOWN) {
                if (gameViewportRect.contains(tx, ty)) {
                    primaryTapStartX = tx
                    primaryTapStartY = ty
                    primaryTapStartTime = System.currentTimeMillis()
                } else {
                    primaryTapStartTime = 0L
                }
                val isPortraitNow = currentFormFactor.isPortraitLike
                val isLinkTouch = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode && (currentConsole == ConsoleType.GB || currentConsole == ConsoleType.GBA)
                if (isLinkTouch) {
                    val is4P = (currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4)
                    if (is4P) {
                        if (isPortraitNow) {
                            val effectiveMainPlayer = if (activeTouchPlayer == 0) 1 else activeTouchPlayer
                            val miniPlayers = (1..4).filter { it != effectiveMainPlayer }
                            for (i in 0..2) {
                                val mRect = miniViewportRects[i]
                                val mBezel = RectF(mRect.left - 6f, mRect.top - 6f, mRect.right + 6f, mRect.bottom + 6f)
                                if (mRect.width() > 0 && mBezel.contains(tx, ty)) {
                                    if (isHapticsOn) triggerHaptic()
                                    onMiniScreenClicked?.invoke(miniPlayers[i])
                                    return true
                                }
                            }
                        } else {
                            if (gameViewportRect.width() > 0 && gameViewportRect.contains(tx, ty) && !isTouchOnAnyButton(tx, ty)) {
                                val cx = gameViewportRect.centerX()
                                val cy = gameViewportRect.centerY()
                                val tapped = if (ty < cy) {
                                    if (tx < cx) 1 else 2
                                } else {
                                    if (tx < cx) 3 else 4
                                }
                                if (isHapticsOn) triggerHaptic()
                                onMiniScreenClicked?.invoke(tapped)
                                return true
                            }
                        }
                    } else if (secondaryBezelRect.width() > 0 && secondaryBezelRect.contains(tx, ty)) {
                        if (isHapticsOn) triggerHaptic()
                        onSecondaryScreenClicked?.invoke()
                        return true
                    }
                }
            } else if (action == MotionEvent.ACTION_UP) {
                if (primaryTapStartTime > 0L) {
                    val elapsed = System.currentTimeMillis() - primaryTapStartTime
                    val dist = kotlin.math.hypot((tx - primaryTapStartX).toDouble(), (ty - primaryTapStartY).toDouble())
                    primaryTapStartTime = 0L
                    if (elapsed < 350 && dist < 24f * resources.displayMetrics.density) {
                        if (gameViewportRect.contains(tx, ty)) {
                            onPrimaryScreenTapAt?.invoke(tx, ty, gameViewportRect)
                            if (currentConsole == ConsoleType.GB) {
                                if (isHapticsOn) triggerHaptic()
                                onPrimaryScreenClicked?.invoke()
                            }
                        }
                    }
                }
            }
            return true
        }

        if (isGamepadActive && !isEditMode) {
            isGamepadActive = false
        }

        // Modo Zapper (Pistola NES)
        if (isZapperMode && gameViewportRect.width() > 0 && gameViewportRect.height() > 0) {
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                if (gameViewportRect.contains(tx, ty) && !isTouchOnAnyButton(tx, ty)) {
                    val normX = (((tx - gameViewportRect.left) / gameViewportRect.width()) * 2f - 1f) * 32767f
                    val normY = (((ty - gameViewportRect.top) / gameViewportRect.height()) * 2f - 1f) * 32767f
                    onLightgunShot?.invoke(normX.toInt().coerceIn(-32767, 32767), normY.toInt().coerceIn(-32767, 32767))
                    if (isHapticsOn) triggerHaptic()
                    return true
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
                if (gameViewportRect.contains(tx, ty) && !isTouchOnAnyButton(tx, ty)) {
                    return true
                }
            }
        }

        // Modo Mouse SNES con Multi-Touch simultáneo, Trackpad 1:1 subpíxel y Doble Toque + Arrastrar (Click Sostenido)
        if (isMouseMode) {
            val pid = pointerId
            val px = event.getX(index)
            val py = event.getY(index)
            val density = resources.displayMetrics.density

            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (mouseLeftBtnRect.contains(px, py)) {
                        removeCallbacks(pendingTapReleaseRunnable)
                        mouseLeftPointerId = pid
                        isMouseLeftDown = true
                        onMouseButton?.invoke(0, true)
                        if (isHapticsOn) triggerHaptic()
                        invalidate()
                        return true
                    }
                    if (mouseRightBtnRect.contains(px, py)) {
                        mouseRightPointerId = pid
                        isMouseRightDown = true
                        onMouseButton?.invoke(1, true)
                        if (isHapticsOn) triggerHaptic()
                        invalidate()
                        return true
                    }
                    if (gameViewportRect.contains(px, py) || (mouseTrackpadRect.width() > 0 && mouseTrackpadRect.contains(px, py))) {
                        if (mouseDragPointerId == -1) {
                            val now = System.currentTimeMillis()
                            mouseDragPointerId = pid
                            lastMouseTouchX = px
                            lastMouseTouchY = py
                            mouseDragStartX = px
                            mouseDragStartY = py
                            mouseDragStartTime = now
                            mouseAccumX = 0f
                            mouseAccumY = 0f

                            // Gesto de touchpad de laptop: Doble toque y mantener en el segundo toque = Click Izquierdo Sostenido para arrastrar/pintar
                            val tapDelta = now - lastTrackpadTapTime
                            val tapDist = kotlin.math.hypot((px - lastTrackpadTapX).toDouble(), (py - lastTrackpadTapY).toDouble())
                            if (tapDelta in 15L..360L && tapDist < 42f * density) {
                                removeCallbacks(pendingTapReleaseRunnable)
                                isTrackpadDragLocked = true
                                isMouseLeftDown = true
                                onMouseButton?.invoke(0, true)
                                if (isHapticsOn) triggerHaptic()
                            }
                            invalidate()
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (mouseDragPointerId != -1) {
                        val dIdx = event.findPointerIndex(mouseDragPointerId)
                        if (dIdx >= 0) {
                            val cx = event.getX(dIdx)
                            val cy = event.getY(dIdx)
                            val rawDx = cx - lastMouseTouchX
                            val rawDy = cy - lastMouseTouchY
                            lastMouseTouchX = cx
                            lastMouseTouchY = cy

                            // Compensación geométrica 1:1 para que trazar un círculo perfecto en el área táctil
                            // produzca un círculo perfecto en la pantalla del juego sin deformación de aspecto ni truncamiento entero
                            val yAspectScale = if (gameViewportRect.width() > 0f && gameViewportRect.height() > 0f) {
                                ((gameViewportRect.width() / 256f) / (gameViewportRect.height() / 224f)).coerceIn(0.75f, 1.45f)
                            } else {
                                1.0f
                            }

                            mouseAccumX += rawDx * mouseSensitivity
                            mouseAccumY += rawDy * mouseSensitivity * yAspectScale

                            val sendDx = mouseAccumX.toInt()
                            val sendDy = mouseAccumY.toInt()
                            if (sendDx != 0 || sendDy != 0) {
                                mouseAccumX -= sendDx
                                mouseAccumY -= sendDy
                                onMouseMove?.invoke(sendDx, sendDy)
                            }
                            invalidate()
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    if (pid == mouseLeftPointerId) {
                        mouseLeftPointerId = -1
                        if (!isTrackpadDragLocked) {
                            isMouseLeftDown = false
                            onMouseButton?.invoke(0, false)
                        }
                        invalidate()
                        return true
                    }
                    if (pid == mouseRightPointerId) {
                        mouseRightPointerId = -1
                        isMouseRightDown = false
                        onMouseButton?.invoke(1, false)
                        invalidate()
                        return true
                    }
                    if (pid == mouseDragPointerId) {
                        mouseDragPointerId = -1
                        mouseAccumX = 0f
                        mouseAccumY = 0f
                        val now = System.currentTimeMillis()
                        val elapsed = now - mouseDragStartTime
                        val dist = kotlin.math.hypot((px - mouseDragStartX).toDouble(), (py - mouseDragStartY).toDouble())

                        if (isTrackpadDragLocked) {
                            isTrackpadDragLocked = false
                            lastTrackpadTapTime = 0L
                            if (mouseLeftPointerId == -1) {
                                if (elapsed < 60L) {
                                    postDelayed({
                                        if (!isTrackpadDragLocked && mouseLeftPointerId == -1) {
                                            isMouseLeftDown = false
                                            onMouseButton?.invoke(0, false)
                                            invalidate()
                                        }
                                    }, 60L - elapsed)
                                } else {
                                    isMouseLeftDown = false
                                    onMouseButton?.invoke(0, false)
                                }
                            }
                            invalidate()
                            return true
                        }

                        if (elapsed < 240L && dist < 16f * density) {
                            lastTrackpadTapTime = now
                            lastTrackpadTapX = px
                            lastTrackpadTapY = py
                            removeCallbacks(pendingTapReleaseRunnable)
                            isMouseLeftDown = true
                            onMouseButton?.invoke(0, true)
                            postDelayed(pendingTapReleaseRunnable, 65L)
                            if (isHapticsOn) triggerHaptic()
                        }
                        invalidate()
                        return true
                    }
                }
            }
        }

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            val tx = event.getX(index)
            val ty = event.getY(index)
            if (action == MotionEvent.ACTION_DOWN) {
                if (gameViewportRect.contains(tx, ty) && !isTouchOnAnyButton(tx, ty)) {
                    primaryTapStartX = tx
                    primaryTapStartY = ty
                    primaryTapStartTime = System.currentTimeMillis()
                } else {
                    primaryTapStartTime = 0L
                }
            }
            val isPortraitNow2 = currentFormFactor.isPortraitLike
            val isLinkTouch = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode && (currentConsole == ConsoleType.GB || currentConsole == ConsoleType.GBA)
            if (isLinkTouch && !isTouchOnAnyButton(tx, ty)) {
                val is4P = (currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4)
                if (is4P) {
                    if (isPortraitNow2) {
                        val effectiveMainPlayer = if (activeTouchPlayer == 0) 1 else activeTouchPlayer
                        val miniPlayers = (1..4).filter { it != effectiveMainPlayer }
                        for (i in 0..2) {
                            val mRect = miniViewportRects[i]
                            val mBezel = RectF(mRect.left - 6f, mRect.top - 6f, mRect.right + 6f, mRect.bottom + 6f)
                            if (mRect.width() > 0 && mBezel.contains(tx, ty)) {
                                if (isHapticsOn) triggerHaptic()
                                onMiniScreenClicked?.invoke(miniPlayers[i])
                                return true
                            }
                        }
                    } else {
                        if (gameViewportRect.width() > 0 && gameViewportRect.contains(tx, ty)) {
                            val cx = gameViewportRect.centerX()
                            val cy = gameViewportRect.centerY()
                            val tapped = if (ty < cy) {
                                if (tx < cx) 1 else 2
                            } else {
                                if (tx < cx) 3 else 4
                            }
                            if (isHapticsOn) triggerHaptic()
                            onMiniScreenClicked?.invoke(tapped)
                            return true
                        }
                    }
                } else if (secondaryBezelRect.width() > 0 && secondaryBezelRect.contains(tx, ty)) {
                    if (isHapticsOn) triggerHaptic()
                    onSecondaryScreenClicked?.invoke()
                    return true
                }
            }
            // Acceso directo en estado de mantenimiento o caricias normales sobre la Mascota Virtual (Mini-VMU)
            val vmuCtrl = controls["vmu_screen"]
            val isMaintenanceAlert = tamagotchiWidget.engine.isMaintenanceAlertActive()
            val shouldReceiveTouch = (!isPetHidden || isEditMode)
            if (isTamagotchiVisible && shouldReceiveTouch && vmuCtrl != null && !isManualHidden && !isTouchOnAnyButton(tx, ty)) {
                val w = width.toFloat()
                val h = height.toFloat()
                val vmuRect = RectF(
                    vmuCtrl.xPercent * w,
                    vmuCtrl.yPercent * h,
                    (vmuCtrl.xPercent + vmuCtrl.widthPercent) * w,
                    (vmuCtrl.yPercent + vmuCtrl.heightPercent) * h
                )
                if (vmuRect.contains(tx, ty)) {
                    if (isMaintenanceAlert) {
                        vmuPetTouchPointerId = -1
                        if (isHapticsOn) triggerHaptic(HapticProfile.UI_TOGGLE)
                        resetTouches()
                        onTamagotchiShortcutClicked?.invoke()
                        return true
                    } else {
                        vmuPetTouchStartX = tx
                        vmuPetTouchStartY = ty
                        vmuPetTouchPointerId = pointerId
                        tamagotchiWidget.engine.notifyPetTouched(isSwipe = false)
                        invalidate()
                    }
                }
            }
        }

        if (action == MotionEvent.ACTION_MOVE && vmuPetTouchPointerId != -1) {
            val moveIdx = event.findPointerIndex(vmuPetTouchPointerId)
            if (moveIdx >= 0) {
                val mx = event.getX(moveIdx)
                val my = event.getY(moveIdx)
                val dist = hypot((mx - vmuPetTouchStartX).toDouble(), (my - vmuPetTouchStartY).toDouble()).toFloat()
                if (dist >= 18f * resources.displayMetrics.density) {
                    tamagotchiWidget.engine.notifyPetTouched(isSwipe = true)
                    if (isHapticsOn) triggerHaptic(HapticProfile.PET_SWIPE)
                    vmuPetTouchStartX = mx
                    vmuPetTouchStartY = my
                    invalidate()
                }
            }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL ||
            (action == MotionEvent.ACTION_POINTER_UP && pointerId == vmuPetTouchPointerId)
        ) {
            vmuPetTouchPointerId = -1
        }

        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pt = PointF(event.getX(index), event.getY(index))
                activePointers[pointerId] = pt
                val lock = determineInitialControlLock(pt.x, pt.y)
                if (lock != null) {
                    pointerLockedControl[pointerId] = lock
                }
                updateInputMask()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val iter = activePointers.entries.iterator()
                while (iter.hasNext()) {
                    val pid = iter.next().key
                    if (event.findPointerIndex(pid) < 0) {
                        iter.remove()
                        pointerLockedControl.remove(pid)
                    }
                }
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    val pt = activePointers[id]
                    if (pt != null) {
                        pt.set(event.getX(i), event.getY(i))
                    } else {
                        val newPt = PointF(event.getX(i), event.getY(i))
                        activePointers[id] = newPt
                        val lock = determineInitialControlLock(newPt.x, newPt.y)
                        if (lock != null) {
                            pointerLockedControl[id] = lock
                        }
                    }
                }
                updateInputMask()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                activePointers.remove(pointerId)
                pointerLockedControl.remove(pointerId)
                genesisHeldMaskByPointer.remove(pointerId)
                val iter = activePointers.entries.iterator()
                while (iter.hasNext()) {
                    val pid = iter.next().key
                    if (pid == pointerId || event.findPointerIndex(pid) < 0) {
                        iter.remove()
                        pointerLockedControl.remove(pid)
                        genesisHeldMaskByPointer.remove(pid)
                    }
                }
                updateInputMask()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (action == MotionEvent.ACTION_UP && primaryTapStartTime > 0L) {
                    val upX = event.getX(index)
                    val upY = event.getY(index)
                    val elapsed = System.currentTimeMillis() - primaryTapStartTime
                    val dist = kotlin.math.hypot((upX - primaryTapStartX).toDouble(), (upY - primaryTapStartY).toDouble())
                    primaryTapStartTime = 0L
                    if (elapsed < 350 && dist < 24f * resources.displayMetrics.density) {
                        if (gameViewportRect.contains(upX, upY) && !isTouchOnAnyButton(upX, upY)) {
                            onPrimaryScreenTapAt?.invoke(upX, upY, gameViewportRect)
                            if (currentConsole == ConsoleType.GB) {
                                if (isHapticsOn) triggerHaptic()
                                onPrimaryScreenClicked?.invoke()
                            }
                        }
                    }
                }
                activePointers.clear()
                pointerLockedControl.clear()
                genesisHeldMaskByPointer.clear()
                updateInputMask()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun determineInitialControlLock(x: Float, y: Float): String? {
        val w = width.toFloat()
        val h = height.toFloat()
        val density = resources.displayMetrics.density
        val margin = 10f * density

        for ((name, c) in controls) {
            if (name == "vmu_screen") continue
            val rect = RectF(
                c.xPercent * w,
                c.yPercent * h,
                (c.xPercent + c.widthPercent) * w,
                (c.yPercent + c.heightPercent) * h
            )
            val size = min(rect.width(), rect.height())
            val cx = rect.centerX()
            val cy = rect.centerY()
            val dist = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()

            if (name == "stick") {
                if (dist <= size * 0.65f) return "stick"
            } else if (name == "stick_r") {
                if (dist <= size * 0.65f) return "stick_r"
            } else if (name == "dpad") {
                if (calculateDpadMask(rect, x, y) != 0 || dist <= size * 0.70f) return "dpad"
            } else if (name == "abxy" || name == "ab") {
                if (calculateAbxyMask(rect, x, y) != 0 || calculateAbMask(rect, x, y) != 0 || dist <= size * 0.70f) return "action"
            } else if (name == "btn_toggle" || name == "btn_analog" || name == "btn_hide_controls" || name == "btn_mic") {
                val hitPad = 22f * density
                val expanded = RectF(rect.left - hitPad, rect.top - hitPad, rect.right + hitPad, rect.bottom + hitPad)
                if (expanded.contains(x, y)) return "action"
            } else {
                val expanded = RectF(rect.left - margin, rect.top - margin, rect.right + margin, rect.bottom + margin)
                if (expanded.contains(x, y)) return "action"
            }
        }
        return null
    }

    private fun isTouchOnAnyButton(x: Float, y: Float): Boolean {
        if (isMouseMode) return false
        val w = width.toFloat()
        val h = height.toFloat()
        val density = resources.displayMetrics.density
        val margin = 8f * density

        if (isManualHidden) {
            val hideBounds = controls["btn_hide_controls"] ?: return false
            val rect = RectF(
                hideBounds.xPercent * w,
                hideBounds.yPercent * h,
                (hideBounds.xPercent + hideBounds.widthPercent) * w,
                (hideBounds.yPercent + hideBounds.heightPercent) * h
            )
            val expanded = RectF(rect.left - margin, rect.top - margin, rect.right + margin, rect.bottom + margin)
            return expanded.contains(x, y)
        }

        for ((name, c) in controls) {
            if (name == "vmu_screen") continue
            val rect = RectF(
                c.xPercent * w,
                c.yPercent * h,
                (c.xPercent + c.widthPercent) * w,
                (c.yPercent + c.heightPercent) * h
            )
            val size = min(rect.width(), rect.height())
            val cx = rect.centerX()
            val cy = rect.centerY()
            val dist = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()

            if (name == "stick" || name == "stick_r") {
                if (dist <= size * 0.65f) {
                    return true
                }
            } else if (name == "dpad") {
                if (calculateDpadMask(rect, x, y) != 0 || dist <= size * 0.70f) {
                    return true
                }
            } else if (name == "abxy" || name == "ab") {
                if (calculateAbxyMask(rect, x, y) != 0 || calculateAbMask(rect, x, y) != 0 || dist <= size * 0.70f) {
                    return true
                }
            } else {
                val expanded = RectF(rect.left - margin, rect.top - margin, rect.right + margin, rect.bottom + margin)
                if (expanded.contains(x, y)) {
                    return true
                }
            }
        }
        return false
    }

    private fun updateInputMask() {
        if (isMouseMode) return
        val w = width.toFloat()
        val h = height.toFloat()
        var newMask = 0
        var stickActive = false
        var targetStickX = 0f
        var targetStickY = 0f
        var rightStickActive = false
        var targetRightStickX = 0f
        var targetRightStickY = 0f

        for ((pid, pt) in activePointers) {
            val lockedControl = pointerLockedControl[pid]
            for ((name, c) in controls) {
                // Aislamiento absoluto por control:
                // Si el puntero empezó sobre "stick", SOLO procesa "stick" (y nunca salta a dpad ni a botones).
                // Si el puntero empezó sobre "stick_r", SOLO procesa "stick_r".
                // Si el puntero empezó sobre "dpad", SOLO procesa "dpad" (y nunca salta a un stick).
                // Si el puntero empezó sobre botones ("action"), solo procesa botones de acción/sistema.
                if (lockedControl != null) {
                    if (lockedControl == "stick" && name != "stick") continue
                    if (lockedControl == "stick_r" && name != "stick_r") continue
                    if (lockedControl == "dpad" && name != "dpad") continue
                    if (lockedControl == "action" && (name == "stick" || name == "stick_r" || name == "dpad")) continue
                }

                val rect = RectF(
                    c.xPercent * w,
                    c.yPercent * h,
                    (c.xPercent + c.widthPercent) * w,
                    (c.yPercent + c.heightPercent) * h
                )

                if (name == "btn_analog") {
                    val density = resources.displayMetrics.density
                    val margin = 8f * density
                    val expanded = RectF(rect.left - margin, rect.top - margin, rect.right + margin, rect.bottom + margin)
                    if (expanded.contains(pt.x, pt.y)) {
                        val now = System.currentTimeMillis()
                        if (now - lastPsxAnalogToggleTime > 320L) {
                            lastPsxAnalogToggleTime = now
                            isPsxDualAnalogActive = !isPsxDualAnalogActive
                            onPsxAnalogModeChanged?.invoke(isPsxDualAnalogActive)
                            if (isHapticsOn) triggerHaptic(HapticProfile.UI_TOGGLE)
                            postInvalidate()
                        }
                    }
                } else if (name == "btn_hide_controls") {
                    val density = resources.displayMetrics.density
                    val margin = 8f * density
                    val expanded = RectF(rect.left - margin, rect.top - margin, rect.right + margin, rect.bottom + margin)
                    if (expanded.contains(pt.x, pt.y)) {
                        val now = System.currentTimeMillis()
                        if (now - lastHideToggleTime > 320L) {
                            lastHideToggleTime = now
                            isManualHidden = !isManualHidden
                            if (isHapticsOn) triggerHaptic()
                            postInvalidate()
                        }
                    }
                } else if (name == "btn_toggle") {
                    val density = resources.displayMetrics.density
                    val margin = 20f * density
                    val expanded = RectF(rect.left - margin, rect.top - margin, rect.right + margin, rect.bottom + margin)
                    if (expanded.contains(pt.x, pt.y)) {
                        val now = System.currentTimeMillis()
                        if (now - lastN64ToggleTime > 110L) {
                            lastN64ToggleTime = now
                            isN64DpadActive = !isN64DpadActive
                            stickNormalizedX = 0f
                            stickNormalizedY = 0f
                            if (isHapticsOn) triggerHaptic(HapticProfile.UI_TOGGLE)
                            postInvalidate()
                        }
                    }
                } else if (name == "stick") {
                    if (currentConsole == ConsoleType.N64 && isN64DpadActive) {
                        val dpadMask = calculateDpadMask(rect, pt.x, pt.y)
                        newMask = newMask or dpadMask
                        if (dpadMask != 0) {
                            stickActive = true
                            var ax = 0f
                            var ay = 0f
                            if ((dpadMask and SNESButton.LEFT) != 0) ax -= 1.0f
                            if ((dpadMask and SNESButton.RIGHT) != 0) ax += 1.0f
                            if ((dpadMask and SNESButton.UP) != 0) ay -= 1.0f
                            if ((dpadMask and SNESButton.DOWN) != 0) ay += 1.0f
                            val len = hypot(ax.toDouble(), ay.toDouble()).toFloat()
                            if (len > 1.0f) {
                                ax /= len
                                ay /= len
                            }
                            targetStickX = ax
                            targetStickY = ay
                        }
                    } else {
                        val size = min(rect.width(), rect.height())
                        val cx = rect.centerX()
                        val cy = rect.centerY()
                        val dx = pt.x - cx
                        val dy = pt.y - cy
                        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        val isLockedToStick = (lockedControl == "stick")
                        val activeRadius = size * 0.65f
                        if (isLockedToStick || dist <= activeRadius) {
                            stickActive = true
                            val maxTravel = size * 0.40f
                            var nx = (dx / maxTravel).coerceIn(-1f, 1f)
                            var ny = (dy / maxTravel).coerceIn(-1f, 1f)
                            val mag = hypot(nx.toDouble(), ny.toDouble()).toFloat()
                            if (mag > 1f) {
                                nx /= mag
                                ny /= mag
                            }
                            targetStickX = nx
                            targetStickY = ny

                            val hasDedicatedAnalog = currentConsole == ConsoleType.N64 ||
                                currentConsole == ConsoleType.PSP ||
                                currentConsole == ConsoleType.N3DS
                            if (!hasDedicatedAnalog && mag > 0.35f) {
                                val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                                when {
                                    angle in -30.0f..30.0f -> newMask = newMask or SNESButton.RIGHT
                                    angle in 30.0f..60.0f -> newMask = newMask or SNESButton.RIGHT or SNESButton.DOWN
                                    angle in 60.0f..120.0f -> newMask = newMask or SNESButton.DOWN
                                    angle in 120.0f..150.0f -> newMask = newMask or SNESButton.DOWN or SNESButton.LEFT
                                    angle > 150.0f || angle < -150.0f -> newMask = newMask or SNESButton.LEFT
                                    angle in -150.0f..-120.0f -> newMask = newMask or SNESButton.LEFT or SNESButton.UP
                                    angle in -120.0f..-60.0f -> newMask = newMask or SNESButton.UP
                                    angle in -60.0f..-30.0f -> newMask = newMask or SNESButton.UP or SNESButton.RIGHT
                                }
                            }
                        }
                    }
                } else if (name == "stick_r") {
                    val size = min(rect.width(), rect.height())
                    val cx = rect.centerX()
                    val cy = rect.centerY()
                    val dx = pt.x - cx
                    val dy = pt.y - cy
                    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    val isLockedToRightStick = (lockedControl == "stick_r")
                    val activeRadius = size * 0.65f
                    if (isLockedToRightStick || dist <= activeRadius) {
                        rightStickActive = true
                        val maxTravel = size * 0.40f
                        var nx = (dx / maxTravel).coerceIn(-1f, 1f)
                        var ny = (dy / maxTravel).coerceIn(-1f, 1f)
                        val mag = hypot(nx.toDouble(), ny.toDouble()).toFloat()
                        if (mag > 1f) {
                            nx /= mag
                            ny /= mag
                        }
                        targetRightStickX = nx
                        targetRightStickY = ny
                    }
                } else if (name == "dpad") {
                    // Si se está usando el análogo en PSX, suprimir toques accidentales sobre la cruceta
                    if (!(currentConsole == ConsoleType.PSX && isPsxDualAnalogActive && stickActive)) {
                        newMask = newMask or calculateDpadMask(rect, pt.x, pt.y)
                    }
                } else if (name == "abxy") {
                    newMask = newMask or calculateAbxyMask(rect, pt.x, pt.y, pid)
                } else if (name == "ab") {
                    newMask = newMask or calculateAbMask(rect, pt.x, pt.y)
                } else {
                    val density = resources.displayMetrics.density
                    val margin = 10f * density
                    val expanded = RectF(rect.left - margin, rect.top - margin, rect.right + margin, rect.bottom + margin)
                    if (expanded.contains(pt.x, pt.y)) {
                        when (name) {
                            "btn_l" -> newMask = newMask or SNESButton.L
                            "btn_r" -> newMask = newMask or SNESButton.R
                            "btn_l2" -> newMask = newMask or SNESButton.L2
                            "btn_z" -> newMask = newMask or SNESButton.L2
                            "btn_r2" -> newMask = newMask or SNESButton.R2
                            "select" -> newMask = newMask or SNESButton.SELECT
                            "start" -> newMask = newMask or SNESButton.START
                            "btn_mic" -> newMask = newMask or SNESButton.L2
                        }
                    }
                }
            }
        }

        val targetPlayer = if (activeTouchPlayer in 1..4) (activeTouchPlayer - 1) else 0
        val stickMoved = (stickNormalizedX != targetStickX || stickNormalizedY != targetStickY)
        if (stickActive) {
            stickNormalizedX = targetStickX
            stickNormalizedY = targetStickY
            val stickMag = hypot(targetStickX.toDouble(), targetStickY.toDouble()).toFloat()
            if (stickMag >= 0.93f) {
                if (!wasStickAtEdge) {
                    wasStickAtEdge = true
                    if (isHapticsOn && (currentConsole == ConsoleType.N64 ||
                            currentConsole == ConsoleType.PSX ||
                            currentConsole == ConsoleType.PSP ||
                            currentConsole == ConsoleType.N3DS)
                    ) {
                        triggerHaptic(HapticProfile.STICK_GATE)
                    }
                }
            } else if (stickMag < 0.72f) {
                wasStickAtEdge = false
            }
            if (stickMoved) {
                val listener = onAnalogStickChangedListener
                if (listener != null) {
                    listener.invoke(stickNormalizedX, stickNormalizedY)
                } else {
                    NativeCoreBridge.setAnalogStick(targetPlayer, stickNormalizedX, stickNormalizedY)
                }
                invalidate()
            }
        } else if (stickNormalizedX != 0f || stickNormalizedY != 0f) {
            stickNormalizedX = 0f
            stickNormalizedY = 0f
            val listener = onAnalogStickChangedListener
            if (listener != null) {
                listener.invoke(0f, 0f)
            } else {
                NativeCoreBridge.setAnalogStick(targetPlayer, 0f, 0f)
            }
            invalidate()
        }

        val rightStickMoved = (rightStickNormalizedX != targetRightStickX || rightStickNormalizedY != targetRightStickY)
        if (rightStickActive) {
            rightStickNormalizedX = targetRightStickX
            rightStickNormalizedY = targetRightStickY
            val rMag = hypot(targetRightStickX.toDouble(), targetRightStickY.toDouble()).toFloat()
            if (rMag >= 0.93f) {
                if (!wasRightStickAtEdge) {
                    wasRightStickAtEdge = true
                    if (isHapticsOn) triggerHaptic(HapticProfile.STICK_GATE)
                }
            } else if (rMag < 0.72f) {
                wasRightStickAtEdge = false
            }
            if (rightStickMoved) {
                val listener = onRightAnalogStickChangedListener
                if (listener != null) {
                    listener.invoke(rightStickNormalizedX, rightStickNormalizedY)
                } else {
                    NativeCoreBridge.setRightAnalogStick(targetPlayer, rightStickNormalizedX, rightStickNormalizedY)
                }
                invalidate()
            }
        } else if (rightStickNormalizedX != 0f || rightStickNormalizedY != 0f) {
            rightStickNormalizedX = 0f
            rightStickNormalizedY = 0f
            val listener = onRightAnalogStickChangedListener
            if (listener != null) {
                listener.invoke(0f, 0f)
            } else {
                NativeCoreBridge.setRightAnalogStick(targetPlayer, 0f, 0f)
            }
            invalidate()
        }

        if (newMask != currentPadMask) {
            val newlyPressed = newMask and currentPadMask.inv()
            if (isHapticsOn && newlyPressed != 0) {
                val dpadMaskAll = SNESButton.UP or SNESButton.DOWN or SNESButton.LEFT or SNESButton.RIGHT
                val oldDpad = currentPadMask and dpadMaskAll
                val newDpad = newMask and dpadMaskAll
                val isDpadEvent = (newlyPressed and dpadMaskAll) != 0

                // Cero zumbido en diagonales: solo vibrar si se entra a la cruceta o se cambia de dirección cardinal limpia
                val shouldTriggerDpad = if (isDpadEvent) {
                    (oldDpad and newDpad) == 0
                } else false

                val profile = when {
                    (newlyPressed and (SNESButton.L or SNESButton.R or SNESButton.L2 or SNESButton.R2)) != 0 -> {
                        if (currentConsole == ConsoleType.N64 && (newlyPressed and SNESButton.L2) != 0) {
                            HapticProfile.Z_TRIGGER
                        } else {
                            HapticProfile.SHOULDER_TRIGGER
                        }
                    }
                    (newlyPressed and (SNESButton.START or SNESButton.SELECT)) != 0 -> HapticProfile.RUBBER_PILL
                    isDpadEvent -> if (shouldTriggerDpad) HapticProfile.DPAD else null
                    else -> HapticProfile.FACE_BUTTON
                }
                if (profile != null) {
                    triggerHaptic(profile)
                }
            }
            val dpadBits = SNESButton.UP or SNESButton.DOWN or SNESButton.LEFT or SNESButton.RIGHT
            val actionNewlyPressed = newlyPressed and dpadBits.inv()
            if (actionNewlyPressed != 0) {
                // Solo notificar botones de acción reales (ignorando giros de cruceta/stick)
                // y pasando el ID del botón para que solo cuente machaque sobre UN MISMO botón
                tamagotchiWidget.engine.notifyGamepadButtonDown(
                    nowMs = System.currentTimeMillis(),
                    buttonId = actionNewlyPressed
                )
            } else if ((newlyPressed and dpadBits) != 0) {
                tamagotchiWidget.engine.notifyAnyScreenTouch()
            }
            currentPadMask = newMask
            onInputChangedListener?.invoke(currentPadMask)
            invalidate()
        }

        // Notificar dirección continua al Tamagotchi para la carrera (> 10s)
        val dirX = when {
            (newMask and SNESButton.LEFT) != 0 || stickNormalizedX < -0.35f -> -1
            (newMask and SNESButton.RIGHT) != 0 || stickNormalizedX > 0.35f -> 1
            else -> 0
        }
        tamagotchiWidget.engine.notifyDirectionInput(dirX)
    }

    private fun calculateDpadMask(rect: RectF, x: Float, y: Float): Int {
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val dx = x - cx
        val dy = y - cy
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()

        // Zona muerta central generosa (0.13) para evitar drift involuntario,
        // y margen exterior amplio (0.75) para que no se corte al deslizar
        if (dist < size * 0.13f || dist > size * 0.75f) return 0

        var mask = 0
        val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        // Zonas cardinales amplias de 60° y diagonales cómodas de 30° para evitar drift diagonal en GB/GBC
        when {
            angle in -30.0f..30.0f -> mask = mask or SNESButton.RIGHT
            angle in 30.0f..60.0f -> mask = mask or SNESButton.RIGHT or SNESButton.DOWN
            angle in 60.0f..120.0f -> mask = mask or SNESButton.DOWN
            angle in 120.0f..150.0f -> mask = mask or SNESButton.DOWN or SNESButton.LEFT
            angle > 150.0f || angle < -150.0f -> mask = mask or SNESButton.LEFT
            angle in -150.0f..-120.0f -> mask = mask or SNESButton.LEFT or SNESButton.UP
            angle in -120.0f..-60.0f -> mask = mask or SNESButton.UP
            angle in -60.0f..-30.0f -> mask = mask or SNESButton.UP or SNESButton.RIGHT
        }
        return mask
    }

    private fun calculateGenesisMask(rect: RectF, x: Float, y: Float, pointerId: Int = -1): Int {
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val btnRadius = size * 0.138f
        val spacing = size * 0.335f
        val genesisAngleDeg = -25.0f
        val angleRad = Math.toRadians(genesisAngleDeg.toDouble()).toFloat()
        val cosA = kotlin.math.cos(angleRad)
        val sinA = kotlin.math.sin(angleRad)

        val aX = cx - spacing * cosA
        val aY = cy - spacing * sinA
        val bX = cx
        val bY = cy
        val cX = cx + spacing * cosA
        val cY = cy + spacing * sinA

        val distA = hypot((x - aX).toDouble(), (y - aY).toDouble()).toFloat()
        val distB = hypot((x - bX).toDouble(), (y - bY).toDouble()).toFloat()
        val distC = hypot((x - cX).toDouble(), (y - cY).toDouble()).toFloat()

        val hitRadius = btnRadius * 1.35f
        var newlyTouched = 0

        // Asignación precisa de toque único con prioridad central para B (área de colisión generosa)
        // Al tocar en el centro, el botón B absorbe la pulsación sin pisar A ni C por accidente.
        val weightedDistB = distB * 0.88f
        val minDist = minOf(distA, minOf(weightedDistB, distC))
        if (minOf(distA, minOf(distB, distC)) <= hitRadius) {
            when (minDist) {
                weightedDistB -> newlyTouched = SNESButton.B // Genesis B
                distA -> newlyTouched = newlyTouched or SNESButton.Y // Genesis A
                else -> newlyTouched = newlyTouched or SNESButton.A // Genesis C
            }
        }

        // Regla exclusiva Genesis: Sticky Drag-Hold Accumulator por dedo
        // Los combos (A+B, B+C, A+C, A+B+C) se logran mediante arrastre sin necesidad de dobles pulsaciones accidentales.
        if (pointerId >= 0) {
            val prevHeld = genesisHeldMaskByPointer[pointerId] ?: 0
            if (newlyTouched != 0) {
                val combined = prevHeld or newlyTouched
                genesisHeldMaskByPointer[pointerId] = combined
                return combined
            } else {
                return prevHeld
            }
        }

        return newlyTouched
    }

    private fun calculateN64Mask(rect: RectF, x: Float, y: Float): Int {
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()

        val btnRadius = size * 0.135f
        val bX = cx - size * 0.25f
        val bY = cy + size * 0.02f
        val aX = cx - size * 0.08f
        val aY = cy + size * 0.28f

        val cPadCenterX = cx + size * 0.18f
        val cPadCenterY = cy - size * 0.13f
        val cBtnRadius = size * 0.088f
        val cDist = size * 0.145f

        val cUpX = cPadCenterX
        val cUpY = cPadCenterY - cDist
        val cDownX = cPadCenterX
        val cDownY = cPadCenterY + cDist
        val cLeftX = cPadCenterX - cDist
        val cLeftY = cPadCenterY
        val cRightX = cPadCenterX + cDist
        val cRightY = cPadCenterY

        val hitThresholdA_B = btnRadius * 1.35f
        val hitThresholdC = cBtnRadius * 1.35f

        var mask = 0
        val distB = hypot((x - bX).toDouble(), (y - bY).toDouble()).toFloat()
        val distA = hypot((x - aX).toDouble(), (y - aY).toDouble()).toFloat()

        if (distB <= hitThresholdA_B) mask = mask or SNESButton.B
        if (distA <= hitThresholdA_B) mask = mask or SNESButton.A
        // Deslizar entre A y B para activar ambos
        if (mask == 0 && distB <= hitThresholdA_B * 1.30f && distA <= hitThresholdA_B * 1.30f) {
            mask = SNESButton.B or SNESButton.A
        }

        // Botones C
        val distCUp = hypot((x - cUpX).toDouble(), (y - cUpY).toDouble()).toFloat()
        val distCDown = hypot((x - cDownX).toDouble(), (y - cDownY).toDouble()).toFloat()
        val distCLeft = hypot((x - cLeftX).toDouble(), (y - cLeftY).toDouble()).toFloat()
        val distCRight = hypot((x - cRightX).toDouble(), (y - cRightY).toDouble()).toFloat()

        if (distCUp <= hitThresholdC) mask = mask or SNESButton.X
        if (distCDown <= hitThresholdC) mask = mask or SNESButton.L3
        if (distCLeft <= hitThresholdC) mask = mask or SNESButton.Y
        if (distCRight <= hitThresholdC) mask = mask or SNESButton.R2

        // Si se toca dentro del C-pad en zonas diagonales o intermedias
        if (mask == 0) {
            val distCenterC = hypot((x - cPadCenterX).toDouble(), (y - cPadCenterY).toDouble()).toFloat()
            if (distCenterC <= size * 0.28f && distCenterC >= size * 0.04f) {
                val dx = x - cPadCenterX
                val dy = y - cPadCenterY
                val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                when {
                    angle in -45.0f..45.0f -> mask = mask or SNESButton.R2 // C-Right
                    angle in 45.0f..135.0f -> mask = mask or SNESButton.L3 // C-Down
                    angle in -135.0f..-45.0f -> mask = mask or SNESButton.X // C-Up
                    else -> mask = mask or SNESButton.Y // C-Left
                }
            }
        }

        return mask
    }

    private fun calculateAbxyMask(rect: RectF, x: Float, y: Float, pointerId: Int = -1): Int {
        if (currentConsole == ConsoleType.GENESIS) {
            return calculateGenesisMask(rect, x, y, pointerId)
        }
        if (currentConsole == ConsoleType.N64) {
            return calculateN64Mask(rect, x, y)
        }

        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val offset = size * 0.25f
        val btnRadius = size * 0.14f

        val dx = x - cx
        val dy = y - cy
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()

        if (dist > size * 0.70f || dist < size * 0.05f) return 0

        var mask = 0
        val directRadius = btnRadius * 1.35f
        if (hypot((x - cx).toDouble(), (y - (cy - offset)).toDouble()) <= directRadius) mask = mask or SNESButton.X
        if (hypot((x - (cx + offset)).toDouble(), (y - cy).toDouble()) <= directRadius) mask = mask or SNESButton.A
        if (hypot((x - cx).toDouble(), (y - (cy + offset)).toDouble()) <= directRadius) mask = mask or SNESButton.B
        if (hypot((x - (cx - offset)).toDouble(), (y - cy).toDouble()) <= directRadius) mask = mask or SNESButton.Y

        val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        if (dist >= offset * 0.55f) {
            when {
                angle in 20.0f..70.0f -> mask = mask or SNESButton.A or SNESButton.B
                angle in 110.0f..160.0f -> mask = mask or SNESButton.B or SNESButton.Y
                angle in -160.0f..-110.0f -> mask = mask or SNESButton.Y or SNESButton.X
                angle in -70.0f..-20.0f -> mask = mask or SNESButton.X or SNESButton.A
                angle in -20.0f..20.0f -> mask = mask or SNESButton.A
                angle in 70.0f..110.0f -> mask = mask or SNESButton.B
                angle > 160.0f || angle < -160.0f -> mask = mask or SNESButton.Y
                angle in -110.0f..-70.0f -> mask = mask or SNESButton.X
            }
        }
        return mask
    }

    private fun calculateAbMask(rect: RectF, x: Float, y: Float): Int {
        val size = min(rect.width(), rect.height())
        val cx = rect.centerX()
        val cy = rect.centerY()
        val isDiagonal = (currentConsole == ConsoleType.GB || currentConsole == ConsoleType.GBA)

        if (isDiagonal) {
            val dx = x - cx
            val dy = y - cy
            val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (dist > size * 0.75f) return 0

            val offset = size * 0.23f
            val btnRadius = size * 0.17f
            val bPos = PointF(cx - offset, cy + offset * 0.60f)
            val aPos = PointF(cx + offset, cy - offset * 0.60f)
            val directRadius = btnRadius * 1.45f
            val distB = hypot((x - bPos.x).toDouble(), (y - bPos.y).toDouble()).toFloat()
            val distA = hypot((x - aPos.x).toDouble(), (y - aPos.y).toDouble()).toFloat()

            var mask = 0
            if (distB <= directRadius) mask = mask or SNESButton.B
            if (distA <= directRadius) mask = mask or SNESButton.A
            if (mask == 0 && distB <= directRadius * 1.35f && distA <= directRadius * 1.35f) {
                mask = SNESButton.B or SNESButton.A
            }
            return mask
        } else {
            // NES: Detección exacta alineada a los botones en la placa
            val offset = rect.width() * 0.25f
            val btnRadius = min(rect.width() * 0.18f, rect.height() * 0.38f)
            val bPos = PointF(cx - offset, cy)
            val aPos = PointF(cx + offset, cy)
            val directRadius = btnRadius * 1.45f
            val distB = hypot((x - bPos.x).toDouble(), (y - bPos.y).toDouble()).toFloat()
            val distA = hypot((x - aPos.x).toDouble(), (y - aPos.y).toDouble()).toFloat()

            var mask = 0
            if (distB <= directRadius) mask = mask or SNESButton.B
            if (distA <= directRadius) mask = mask or SNESButton.A
            if (mask == 0 && distB <= directRadius * 1.35f && distA <= directRadius * 1.35f) {
                mask = SNESButton.B or SNESButton.A
            }
            return mask
        }
    }

    private fun handleEditTouch(event: MotionEvent): Boolean {
        val w = width.toFloat()
        val h = height.toFloat()

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                val touchX = event.x
                val touchY = event.y
                selectedControl = null

                val density = resources.displayMetrics.density
                for (c in controls.values.reversed()) {
                    val rect = RectF(
                        c.xPercent * w,
                        c.yPercent * h,
                        (c.xPercent + c.widthPercent) * w,
                        (c.yPercent + c.heightPercent) * h
                    )

                    // Para botones pequeños como btn_hide_controls o btn_mic, proveer una zona táctil generosa de selección
                    val isSmallBtn = (c.name == "btn_hide_controls" || c.name == "btn_mic" || c.name == "btn_toggle" || c.name == "btn_analog")
                    val hitPadding = if (isSmallBtn) 28f * density else 0f
                    val expandedRect = if (hitPadding > 0f) {
                        RectF(rect.left - hitPadding, rect.top - hitPadding, rect.right + hitPadding, rect.bottom + hitPadding)
                    } else rect

                    val isHit = if (c.name == "btn_hide_controls") {
                        // Detección circular centrada y generosa para el botón de ocultar controles
                        val r = max(rect.width(), rect.height()) * 0.5f + hitPadding
                        hypot((touchX - rect.centerX()).toDouble(), (touchY - rect.centerY()).toDouble()) <= r
                    } else if (c.name == "stick" || c.name == "stick_r" || c.name == "dpad" || c.name == "abxy" || (c.name == "ab" && (currentConsole == ConsoleType.GB || currentConsole == ConsoleType.GBA))) {
                        val size = min(rect.width(), rect.height())
                        hypot((touchX - rect.centerX()).toDouble(), (touchY - rect.centerY()).toDouble()) <= (size * 0.50f)
                    } else {
                        expandedRect.contains(touchX, touchY)
                    }

                    if (isHit) {
                        selectedControl = c
                        dragStartTouchX = touchX
                        dragStartTouchY = touchY
                        dragInitialX = c.xPercent
                        dragInitialY = c.yPercent
                        notifySelectionChanged(c)
                        break
                    }
                }

                if (selectedControl == null) {
                    notifySelectionChanged(null)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                selectedControl?.let { c ->
                    val dx = (event.x - dragStartTouchX) / w
                    val dy = (event.y - dragStartTouchY) / h
                    val maxX = if (c.name == "abxy" && currentConsole == ConsoleType.GENESIS) 1.04f - c.widthPercent else 1f - c.widthPercent
                    val newX = (dragInitialX + dx).coerceIn(0f, maxX)
                    val newY = (dragInitialY + dy).coerceIn(0f, 1f - c.heightPercent)
                    c.xPercent = newX
                    c.yPercent = newY
                    invalidate()
                }
                return true
            }
        }
        return false
    }

    fun triggerHaptic(profile: HapticProfile = HapticProfile.FACE_BUTTON) {
        if (!isHapticsOn) return
        // Do not let touch/stick micro-clicks cancel an active N64/GB Rumble Pak motor pulse
        if (NativeCoreBridge.getActiveRumbleStrength() > 0) return
        val v = vibrator ?: return

        try {
            // 1. Notificación táctil directa del sistema en la vista según el componente
            if (profile != HapticProfile.STICK_GATE) {
                val viewFeedback = when (profile) {
                    HapticProfile.STYLUS_TAP -> HapticFeedbackConstants.CLOCK_TICK
                    HapticProfile.SHOULDER_TRIGGER, HapticProfile.Z_TRIGGER -> HapticFeedbackConstants.KEYBOARD_TAP
                    HapticProfile.RUBBER_PILL -> HapticFeedbackConstants.KEYBOARD_TAP
                    else -> HapticFeedbackConstants.VIRTUAL_KEY
                }
                performHapticFeedback(viewFeedback, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
            }
        } catch (_: Exception) {}

        try {
            // 2. Perfil de motor háptico adaptado al material físico del mando y consola
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val hasAmp = v.hasAmplitudeControl()
                val effect = when (profile) {
                    HapticProfile.STICK_GATE -> {
                        // Micro-clic sutil y suave exclusivo del tope del joystick (3ms sutil, sin sacudida)
                        if (hasAmp) {
                            VibrationEffect.createOneShot(3, 30)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                        } else {
                            VibrationEffect.createOneShot(3, VibrationEffect.DEFAULT_AMPLITUDE)
                        }
                    }
                    HapticProfile.STYLUS_TAP -> {
                        // Micro-toque sutil de lápiz de plástico sobre pantalla (6ms sutil)
                        VibrationEffect.createOneShot(6, if (hasAmp) 75 else VibrationEffect.DEFAULT_AMPLITUDE)
                    }
                    HapticProfile.RUBBER_PILL -> {
                        // Píldora de goma suave y amortiguada (Start/Select) (10ms suave)
                        VibrationEffect.createOneShot(10, if (hasAmp) 100 else VibrationEffect.DEFAULT_AMPLITUDE)
                    }
                    HapticProfile.SHOULDER_TRIGGER -> {
                        // Gatillo L/R: clic elástico ligero y nítido (9ms, sin temblor excesivo)
                        VibrationEffect.createOneShot(9, if (hasAmp) 95 else VibrationEffect.DEFAULT_AMPLITUDE)
                    }
                    HapticProfile.Z_TRIGGER -> {
                        // Gatillo Z de N64: clic mecánico firme pero seco y contenido (11ms, sin temblor)
                        VibrationEffect.createOneShot(11, if (hasAmp) 120 else VibrationEffect.DEFAULT_AMPLITUDE)
                    }
                    HapticProfile.DPAD -> {
                        // Cruceta direccional (14ms a amplitud equilibrada según consola)
                        val amp = when (currentConsole) {
                            ConsoleType.GB, ConsoleType.NES -> if (hasAmp) 140 else VibrationEffect.DEFAULT_AMPLITUDE
                            else -> if (hasAmp) 175 else VibrationEffect.DEFAULT_AMPLITUDE
                        }
                        VibrationEffect.createOneShot(14, amp)
                    }
                    HapticProfile.FACE_BUTTON -> {
                        // Botones frontales A/B/X/Y
                        val duration = when (currentConsole) {
                            ConsoleType.GB, ConsoleType.GBA -> 13L
                            ConsoleType.N64 -> 12L
                            else -> 16L
                        }
                        val amp = when (currentConsole) {
                            ConsoleType.GB, ConsoleType.GBA -> if (hasAmp) 150 else VibrationEffect.DEFAULT_AMPLITUDE
                            ConsoleType.N64 -> if (hasAmp) 180 else VibrationEffect.DEFAULT_AMPLITUDE
                            else -> if (hasAmp) 205 else VibrationEffect.DEFAULT_AMPLITUDE
                        }
                        VibrationEffect.createOneShot(duration, amp)
                    }
                    HapticProfile.PET_PET -> {
                        // Cosquillas / Caricia al bicho: pulso doble cariñoso
                        if (hasAmp) {
                            VibrationEffect.createWaveform(longArrayOf(0, 10, 25, 12), intArrayOf(0, 160, 0, 130), -1)
                        } else {
                            VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE)
                        }
                    }
                    HapticProfile.PET_SWIPE -> {
                        // Deslizar sobre el bicho: doble vibración ágil
                        if (hasAmp) {
                            VibrationEffect.createWaveform(longArrayOf(0, 8, 18, 10), intArrayOf(0, 180, 0, 140), -1)
                        } else {
                            VibrationEffect.createOneShot(10, VibrationEffect.DEFAULT_AMPLITUDE)
                        }
                    }
                    HapticProfile.UI_TOGGLE -> {
                        // Botones de interfaz
                        VibrationEffect.createOneShot(14, if (hasAmp) 150 else VibrationEffect.DEFAULT_AMPLITUDE)
                    }
                }
                val audioAttrs = AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .build()
                hapticExecutor.execute {
                    try {
                        v.vibrate(effect, audioAttrs)
                    } catch (_: Exception) {}
                }
            } else {
                @Suppress("DEPRECATION")
                val ms = when (profile) {
                    HapticProfile.STICK_GATE, HapticProfile.STYLUS_TAP -> 8L
                    HapticProfile.RUBBER_PILL -> 12L
                    HapticProfile.SHOULDER_TRIGGER, HapticProfile.Z_TRIGGER -> 22L
                    else -> 16L
                }
                @Suppress("DEPRECATION")
                v.vibrate(ms)
            }
        } catch (_: Exception) {
            try {
                @Suppress("DEPRECATION")
                v.vibrate(15)
            } catch (_: Exception) {}
        }
    }

    private fun drawGameSubtitles(canvas: Canvas, w: Float, h: Float, isPortrait: Boolean, speech: String) {
        val density = resources.displayMetrics.density

        if (isPortrait) {
            // El área de la burbuja es EXACTAMENTE el área de la chapita SF-EMU
            if (!brandBadgeRect.isEmpty) {
                subtitlePillRect.set(brandBadgeRect)
            } else {
                val screenRect = if (gameViewportRect.width() > 0 && gameViewportRect.height() > 0) {
                    gameViewportRect
                } else {
                    val defaultBottom = min(h * 0.44f, w * (1.0f / currentConsole.defaultAspect) + (h * 0.06f))
                    RectF(w * 0.035f, h * 0.06f, w * 0.965f, defaultBottom)
                }
                val bezelMargin = if (currentFormFactor.isSquare) 4f * density else 6f * density
                val outerBezelBottom = screenRect.bottom + bezelMargin
                val badgeTop = outerBezelBottom + 3.0f * density
                val badgeH = 17f * density
                val badgeW = ((screenRect.width() + bezelMargin * 2f) * 0.58f).coerceIn(160f * density, 250f * density)
                val badgeLeft = screenRect.centerX() - badgeW / 2f
                subtitlePillRect.set(badgeLeft, badgeTop, badgeLeft + badgeW, badgeTop + badgeH)
            }
        } else {
            // Posicionamiento en modo horizontal
            val pillH = 17.5f * density
            val pillBottom = h - 6f * density
            val pillTop = pillBottom - pillH
            val maxW = (w * 0.94f).coerceAtMost(520f * density)
            val pillW = maxW * 0.65f
            val pillLeft = (w - pillW) / 2f
            subtitlePillRect.set(pillLeft, pillTop, pillLeft + pillW, pillBottom)
        }

        subtitleTextPaint.textSize = 10f * density
        subtitleBorderPaint.strokeWidth = 1.2f * density
        subtitleBorderPaint.color = 0x6600E5FF.toInt()

        val rawTextW = subtitleTextPaint.measureText(speech)
        val iconW = 12f * density
        val padH = 8f * density

        // 1. Fondo a juego exacto con la chapita (Color.rgb(22, 24, 30)) y marco ciber-cian
        val corner = 5.5f * density
        subtitlePillPaint.color = Color.rgb(22, 24, 30)
        canvas.drawRoundRect(subtitlePillRect, corner, corner, subtitlePillPaint)
        canvas.drawRoundRect(subtitlePillRect, corner, corner, subtitleBorderPaint)

        // 2. Icono miniatura de la mascota
        val iconCx = subtitlePillRect.left + padH + iconW * 0.5f
        val iconCy = subtitlePillRect.centerY()
        drawMiniAvatarIcon(canvas, iconCx, iconCy, iconW * 0.45f, density)

        // 3. Texto del diálogo (centrado si cabe, marquesina fluida de EXACTAMENTE 3 pasadas si excede el ancho)
        val textLeft = iconCx + iconW * 0.65f + 3f * density
        val textRight = subtitlePillRect.right - padH
        val textMaxAreaW = (textRight - textLeft).coerceAtLeast(10f)
        val textY = subtitlePillRect.centerY() + (subtitleTextPaint.textSize * 0.35f)

        val eng = tamagotchiWidget.engine
        val isAlert = eng.isAchievementAlertActive()
        val animElapsed = if (isAlert) eng.achievementAnimElapsedMs else eng.speechAnimElapsedMs

        if (rawTextW <= textMaxAreaW) {
            // Frase corta que cabe completa: visible por 4 segundos y desaparece
            if (!isAlert && animElapsed >= 4000L) {
                eng.clearCurrentSpeech()
                return
            }
            val startX = textLeft + (textMaxAreaW - rawTextW) / 2f
            canvas.drawText(speech, startX, textY, subtitleTextPaint)
        } else {
            // Frase larga: marquesina fluida con LÍMITE ESTRICTO DE 3 PASADAS COMPLETAS
            val totalTravel = rawTextW + textMaxAreaW
            val speedPxPerSec = 42f * density
            val singleLoopMs = ((totalTravel / speedPxPerSec) * 1000f).toLong().coerceAtLeast(3500L)
            val maxDurationMs = singleLoopMs * 3L

            if (!isAlert && animElapsed >= maxDurationMs) {
                eng.clearCurrentSpeech()
                return
            }

            val elapsedInLoop = (animElapsed % singleLoopMs)
            val progress = (elapsedInLoop.toFloat() / singleLoopMs.toFloat()).coerceIn(0f, 1f)
            val scrollX = textMaxAreaW - progress * totalTravel

            val saveCount = canvas.save()
            subtitleClipRect.set(textLeft, subtitlePillRect.top, textRight, subtitlePillRect.bottom)
            canvas.clipRect(subtitleClipRect)
            canvas.drawText(speech, textLeft + scrollX, textY, subtitleTextPaint)
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawMiniAvatarIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, density: Float) {
        subtitleIconPaint.style = Paint.Style.FILL
        subtitleIconPaint.color = 0xFF00E5FF.toInt()
        val rBox = RectF(cx - r, cy - r * 0.82f, cx + r, cy + r * 0.82f)
        canvas.drawRoundRect(rBox, 2f * density, 2f * density, subtitleIconPaint)

        subtitleIconPaint.color = 0xFF0B0E14.toInt()
        val eyeW = r * 0.32f
        val eyeH = r * 0.32f
        canvas.drawRect(cx - r * 0.65f, cy - eyeH * 0.5f, cx - r * 0.65f + eyeW, cy + eyeH * 0.5f, subtitleIconPaint)
        canvas.drawRect(cx + r * 0.65f - eyeW, cy - eyeH * 0.5f, cx + r * 0.65f, cy + eyeH * 0.5f, subtitleIconPaint)

        subtitleIconPaint.color = 0xFF00E5FF.toInt()
        subtitleIconPaint.style = Paint.Style.STROKE
        subtitleIconPaint.strokeWidth = 1.2f * density
        canvas.drawLine(cx, cy - r * 0.82f, cx, cy - r * 1.35f, subtitleIconPaint)
        subtitleIconPaint.style = Paint.Style.FILL
        canvas.drawCircle(cx, cy - r * 1.35f, 1.2f * density, subtitleIconPaint)
    }





    // Soporte para Stickers PNG personalizados en Mandos (Con trazo blanco Die-Cut y modo interno en Cristal)
    private val stickerBitmapCache = mutableMapOf<String, Bitmap>()
    private val stickerDieCutCache = mutableMapOf<String, Bitmap>()
    private val stickerCrystalCache = mutableMapOf<String, Bitmap>()

    private fun buildDieCutStickerBitmap(rawBmp: Bitmap): Bitmap {
        val maxDim = 220
        val srcW = rawBmp.width.coerceAtLeast(1)
        val srcH = rawBmp.height.coerceAtLeast(1)
        val scale = min(maxDim.toFloat() / srcW.toFloat(), maxDim.toFloat() / srcH.toFloat()).coerceAtMost(1.5f)
        val w = (srcW * scale).toInt().coerceAtLeast(24)
        val h = (srcH * scale).toInt().coerceAtLeast(24)
        val pad = 16
        val outW = w + pad * 2
        val outH = h + pad * 2

        val scaled = if (srcW == w && srcH == h) rawBmp else Bitmap.createScaledBitmap(rawBmp, w, h, true)
        val alphaBmp = scaled.extractAlpha()

        val outBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val c = Canvas(outBmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // 1. Sombra exterior suave del papel adhesivo del sticker
        val strokeR = max(w, h) * 0.052f
        p.color = Color.argb(95, 0, 0, 0)
        for (i in 0 until 12) {
            val ang = (i * 30.0) * Math.PI / 180.0
            val dx = (cos(ang) * (strokeR + 1.2f)).toFloat()
            val dy = (sin(ang) * (strokeR + 1.2f)).toFloat() + 2.2f
            c.drawBitmap(alphaBmp, pad + dx, pad + dy, p)
        }

        // 2. Trazo blanco troquelado continuo (Die-Cut White Outline) alrededor de toda la silueta
        p.color = 0xFFF9FAFE.toInt()
        val steps = 16
        val rings = floatArrayOf(strokeR * 0.35f, strokeR * 0.68f, strokeR)
        for (r in rings) {
            for (i in 0 until steps) {
                val ang = (i * (360.0 / steps)) * Math.PI / 180.0
                val dx = (cos(ang) * r).toFloat()
                val dy = (sin(ang) * r).toFloat()
                c.drawBitmap(alphaBmp, pad + dx, pad + dy, p)
            }
        }

        // 3. Arte original del sticker centrado sobre su base blanca troquelada
        p.reset()
        p.isAntiAlias = true
        p.isFilterBitmap = true
        c.drawBitmap(scaled, pad.toFloat(), pad.toFloat(), p)

        alphaBmp.recycle()
        if (scaled !== rawBmp) scaled.recycle()
        return outBmp
    }

    private fun buildCrystalInternalStickerBitmap(dieCutBmp: Bitmap, palette: CrystalPalette): Bitmap {
        val w = dieCutBmp.width
        val h = dieCutBmp.height
        val outBmp = dieCutBmp.copy(Bitmap.Config.ARGB_8888, true)

        val shellPrimary = Color.parseColor(palette.shellPrimaryHex)
        val shellSecondary = Color.parseColor(palette.shellSecondaryHex)
        val rimGlow = Color.parseColor(palette.rimGlowHex)
        val tintR = (Color.red(shellPrimary) * 0.65f + Color.red(rimGlow) * 0.35f).toInt()
        val tintG = (Color.green(shellPrimary) * 0.65f + Color.green(rimGlow) * 0.35f).toInt()
        val tintB = (Color.blue(shellPrimary) * 0.65f + Color.blue(rimGlow) * 0.35f).toInt()

        val pix = IntArray(w * h)
        val tmp = IntArray(w * h)
        outBmp.getPixels(pix, 0, w, 0, 0, w, h)

        // 1. Desenfoque óptico con canal Alpha (Frosted Blur) para simular que el sticker está debajo del acrílico
        val radius = 3
        val div = radius * 2 + 1
        for (pass in 0 until 2) {
            // Horizontal
            for (y in 0 until h) {
                var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
                val rowOff = y * w
                for (i in -radius..radius) {
                    val c = pix[rowOff + i.coerceIn(0, w - 1)]
                    val a = (c ushr 24) and 0xFF
                    aSum += a
                    rSum += ((c shr 16) and 0xFF) * a / 255
                    gSum += ((c shr 8) and 0xFF) * a / 255
                    bSum += (c and 0xFF) * a / 255
                }
                for (x in 0 until w) {
                    val avgA = aSum / div
                    if (avgA > 2) {
                        val avgR = ((rSum / div) * 255 / avgA).coerceIn(0, 255)
                        val avgG = ((gSum / div) * 255 / avgA).coerceIn(0, 255)
                        val avgB = ((bSum / div) * 255 / avgA).coerceIn(0, 255)
                        tmp[rowOff + x] = (avgA shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
                    } else {
                        tmp[rowOff + x] = 0
                    }
                    val outIdx = (x - radius).coerceIn(0, w - 1)
                    val inIdx = (x + radius + 1).coerceIn(0, w - 1)
                    val cOut = pix[rowOff + outIdx]; val aOut = (cOut ushr 24) and 0xFF
                    val cIn = pix[rowOff + inIdx]; val aIn = (cIn ushr 24) and 0xFF
                    aSum += aIn - aOut
                    rSum += (((cIn shr 16) and 0xFF) * aIn / 255) - (((cOut shr 16) and 0xFF) * aOut / 255)
                    gSum += (((cIn shr 8) and 0xFF) * aIn / 255) - (((cOut shr 8) and 0xFF) * aOut / 255)
                    bSum += ((cIn and 0xFF) * aIn / 255) - ((cOut and 0xFF) * aOut / 255)
                }
            }
            // Vertical
            for (x in 0 until w) {
                var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
                for (i in -radius..radius) {
                    val c = tmp[i.coerceIn(0, h - 1) * w + x]
                    val a = (c ushr 24) and 0xFF
                    aSum += a
                    rSum += ((c shr 16) and 0xFF) * a / 255
                    gSum += ((c shr 8) and 0xFF) * a / 255
                    bSum += (c and 0xFF) * a / 255
                }
                for (y in 0 until h) {
                    val avgA = aSum / div
                    if (avgA > 2) {
                        val avgR = ((rSum / div) * 255 / avgA).coerceIn(0, 255)
                        val avgG = ((gSum / div) * 255 / avgA).coerceIn(0, 255)
                        val avgB = ((bSum / div) * 255 / avgA).coerceIn(0, 255)
                        pix[y * w + x] = (avgA shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
                    } else {
                        pix[y * w + x] = 0
                    }
                    val outIdx = (y - radius).coerceIn(0, h - 1)
                    val inIdx = (y + radius + 1).coerceIn(0, h - 1)
                    val cOut = tmp[outIdx * w + x]; val aOut = (cOut ushr 24) and 0xFF
                    val cIn = tmp[inIdx * w + x]; val aIn = (cIn ushr 24) and 0xFF
                    aSum += aIn - aOut
                    rSum += (((cIn shr 16) and 0xFF) * aIn / 255) - (((cOut shr 16) and 0xFF) * aOut / 255)
                    gSum += (((cIn shr 8) and 0xFF) * aIn / 255) - (((cOut shr 8) and 0xFF) * aOut / 255)
                    bSum += ((cIn and 0xFF) * aIn / 255) - ((cOut and 0xFF) * aOut / 255)
                }
            }
        }

        // 2. Teñir tanto el sticker como su trazo blanco con el color y la fluorescencia de la carcasa Cristal
        val secR = Color.red(shellSecondary)
        val secG = Color.green(shellSecondary)
        val secB = Color.blue(shellSecondary)
        for (i in pix.indices) {
            val c = pix[i]
            val a = (c ushr 24) and 0xFF
            if (a > 0) {
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                // Mezclar el color del sticker con el tinte del policarbonato translúcido
                val nr = ((r * 0.52f) + (tintR * 0.36f) + (secR * 0.12f)).toInt().coerceIn(0, 255)
                val ng = ((g * 0.52f) + (tintG * 0.36f) + (secG * 0.12f)).toInt().coerceIn(0, 255)
                val nb = ((b * 0.52f) + (tintB * 0.36f) + (secB * 0.12f)).toInt().coerceIn(0, 255)
                val na = (a * 0.84f).toInt().coerceIn(0, 255)
                pix[i] = (na shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }

        outBmp.setPixels(pix, 0, w, 0, 0, w, h)
        return outBmp
    }

    private fun drawCustomSticker(canvas: Canvas, rect: RectF, name: String, alpha: Float) {
        var rawBmp = stickerBitmapCache[name]
        if (rawBmp == null || rawBmp.isRecycled) {
            val file = File(context.filesDir, "gamepad_stickers/$name.png")
            if (file.exists()) {
                rawBmp = BitmapFactory.decodeFile(file.absolutePath)
                if (rawBmp != null) stickerBitmapCache[name] = rawBmp
            }
        }
        if (rawBmp == null) return

        var dieCutBmp = stickerDieCutCache[name]
        if (dieCutBmp == null || dieCutBmp.isRecycled) {
            dieCutBmp = buildDieCutStickerBitmap(rawBmp)
            stickerDieCutCache[name] = dieCutBmp
        }

        val palette = currentTheme.crystalPalette
        val bmpToDraw: Bitmap = if (palette != null) {
            // Modo Cristal: El sticker (con su borde blanco) está DENTRO del control,
            // afectado por el desenfoque y el color del policarbonato.
            val cacheKey = "${name}_${palette.suffix}"
            var cryBmp = stickerCrystalCache[cacheKey]
            if (cryBmp == null || cryBmp.isRecycled) {
                cryBmp = buildCrystalInternalStickerBitmap(dieCutBmp, palette)
                stickerCrystalCache[cacheKey] = cryBmp
            }
            cryBmp
        } else {
            // Modo Clásico: El sticker (con su borde blanco) está POR FUERA pegado sobre la carcasa.
            dieCutBmp
        }

        paint.reset()
        paint.isAntiAlias = true
        paint.isFilterBitmap = true
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.alpha = (alpha.coerceIn(0.1f, 1.0f) * 255).toInt()
        canvas.drawBitmap(bmpToDraw, null, rect, paint)
        paint.alpha = 255
    }

    fun addSticker(name: String, bitmap: Bitmap) {
        val dir = File(context.filesDir, "gamepad_stickers")
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "$name.png")
        try {
            FileOutputStream(file).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
        } catch (_: Exception) {}
        stickerBitmapCache[name] = bitmap
        stickerDieCutCache.remove(name)?.recycle()
        val keysToRemove = stickerCrystalCache.keys.filter { it.startsWith("${name}_") }
        for (k in keysToRemove) {
            stickerCrystalCache.remove(k)?.recycle()
        }

        val w = if (width > 0) width.toFloat() else 1080f
        val h = if (height > 0) height.toFloat() else 1920f
        val wPct = 0.16f
        val hPct = (wPct * w) / h

        val cb = ControlBounds(name, 0.42f, 0.46f, wPct, hPct, 0.90f)
        controls[name] = cb
        selectedControl = cb
        onControlSelectionChanged?.invoke(name, 100, 90)
        invalidate()
    }

}
