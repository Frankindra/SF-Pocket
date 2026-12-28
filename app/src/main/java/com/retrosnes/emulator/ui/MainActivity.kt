package com.retrosnes.emulator.ui
import org.json.JSONObject
import androidx.recyclerview.widget.ItemTouchHelper
import com.retrosnes.emulator.library.HomeNoteManager
import com.retrosnes.emulator.library.CheatsDatabase
import android.widget.ScrollView
import android.graphics.BitmapFactory

import com.retrosnes.emulator.library.HomeCaptureManager
import com.retrosnes.emulator.library.HomePinnedManager
import android.app.Dialog
import android.view.WindowManager

import android.content.Context
import android.content.SharedPreferences
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.media.AudioAttributes
import android.media.SoundPool
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.retrosnes.emulator.R
import com.retrosnes.emulator.audio.AudioDriver
import com.retrosnes.emulator.core.CoreManager
import com.retrosnes.emulator.core.NativeCoreBridge
import com.retrosnes.emulator.databinding.ActivityMainBinding
import com.retrosnes.emulator.gl.AspectRatio
import com.retrosnes.emulator.gl.ShaderType
import com.retrosnes.emulator.input.GamepadManager
import com.retrosnes.emulator.input.SkinTheme
import com.retrosnes.emulator.input.SNESButton
import com.retrosnes.emulator.db.LayoutDB
import android.content.res.ColorStateList
import android.text.InputType
import com.retrosnes.emulator.library.CartridgeManager
import com.retrosnes.emulator.library.CheatsManager
import com.retrosnes.emulator.library.CheatItem
import com.retrosnes.emulator.library.ConsoleType
import com.retrosnes.emulator.library.GameCartridge
import com.retrosnes.emulator.library.PlaytimeManager
import com.retrosnes.emulator.library.RetroAchievementsManager
import com.retrosnes.emulator.library.OfflineVaultManager
import com.retrosnes.emulator.library.CheatsVaultManager
import com.superfrank.pocketbuddy.TamagotchiInteractiveView
import com.retrosnes.emulator.netplay.NetplayManager
import com.retrosnes.emulator.ui.compose.ComposeOverlayHost
import com.retrosnes.emulator.ui.compose.ComposeOverlayRoute
import com.retrosnes.emulator.ui.compose.ComposeUiState
import com.retrosnes.emulator.ui.compose.QuickMenuCallbacks
import com.retrosnes.emulator.ui.compose.QuickMenuSnapshot
import com.retrosnes.emulator.ui.compose.SF_POCKET_GITHUB_URL
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.activity.OnBackPressedCallback
import android.os.StrictMode
import android.os.Vibrator
import android.os.VibratorManager
import android.os.VibrationEffect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private val composeState = ComposeUiState()
    private val coverScrapeCancel = AtomicBoolean(false)
    private var pendingActionAfterScrapeCancel: (() -> Unit)? = null
    private var returnRouteAfterModal: ComposeOverlayRoute = ComposeOverlayRoute.NONE

    private var isHomeLauncherOpen = false
    private var pendingMediaSpanX = 2
    private var pendingMediaSpanY = 2
    private var onMediaSelectedCallback: ((android.net.Uri, Boolean) -> Unit)? = null

    private val selectHomeMediaLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri: android.net.Uri? ->
        if (uri != null) {
            val mime = contentResolver.getType(uri) ?: ""
            val isGif = mime.contains("gif", ignoreCase = true) || uri.toString().contains(".gif", ignoreCase = true)
            onMediaSelectedCallback?.invoke(uri, isGif)
        }
    }

    private val selectGamepadStickerLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri: android.net.Uri? ->
        if (uri != null) {
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val bmp = BitmapFactory.decodeStream(stream)
                    if (bmp != null) {
                        val stickerId = "sticker_${System.currentTimeMillis()}"
                        binding.touchOverlay.addSticker(stickerId, bmp)
                        showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Sticker added. Drag it and tap Save.", "Sticker añadido. Arrástralo y pulsa Guardar."))
                    }
                }
            } catch (e: Exception) {
                showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Failed to load sticker image", "Error al cargar imagen del sticker"))
            }
        }
    }


    private lateinit var binding: ActivityMainBinding
    fun getTamagotchiEngine(): com.superfrank.pocketbuddy.TamagotchiEngine? = if (::binding.isInitialized) binding.touchOverlay.tamagotchiWidget.engine else null
    fun getTamagotchiWidget(): com.superfrank.pocketbuddy.TamagotchiOverlayWidget? = if (::binding.isInitialized) binding.touchOverlay.tamagotchiWidget else null
    private val audioDriver = AudioDriver()
    private data class SuspendedGameSession(
        val uri: Uri,
        val title: String,
        val console: ConsoleType,
        val crc32: Long,
        val rawFilename: String,
        val tempStatePath: String?,
        val tid3ds: Long = 0L
    )

    @Volatile
    private var suspendedSession: SuspendedGameSession? = null
    @Volatile
    private var pendingSuspendLatch: java.util.concurrent.CountDownLatch? = null
    @Volatile
    private var pendingTempResume: SuspendedGameSession? = null
    private var lastUsedHwLibretroConsole: ConsoleType? = null
    @Volatile
    private var launchGeneration: Long = 0L

    private fun discardAllTempResumeState(exceptUri: Uri? = null, exceptConsole: ConsoleType? = null) {
        val curSusp = suspendedSession
        if (curSusp != null && (curSusp.uri != exceptUri || curSusp.console != exceptConsole)) {
            curSusp.tempStatePath?.let { runCatching { File(it).delete() } }
            if (curSusp.tid3ds != 0L) {
                com.retrosnes.emulator.core.AzaharRfEngine.clearTempResumeState(this, curSusp.tid3ds)
            }
            suspendedSession = null
        }
        val curPend = pendingTempResume
        if (curPend != null && (curPend.uri != exceptUri || curPend.console != exceptConsole)) {
            curPend.tempStatePath?.let { runCatching { File(it).delete() } }
            if (curPend.tid3ds != 0L) {
                com.retrosnes.emulator.core.AzaharRfEngine.clearTempResumeState(this, curPend.tid3ds)
            }
            pendingTempResume = null
            binding.glSurface.renderer.clearPostBootStateLoad()
        } else if (curPend == null && exceptUri == null) {
            binding.glSurface.renderer.clearPostBootStateLoad()
        }
    }

    private fun purgeStaleN64TextureCache(): Int {
        var deleted = 0
        runCatching {
            val dirs = listOf(
                File(filesDir, "Mupen64plus/cache"),
                File(filesDir, "Mupen64plus/shaders"),
                File(filesDir, "Mupen64plus")
            )
            for (dir in dirs) {
                if (!dir.isDirectory) continue
                dir.listFiles()?.forEach { f ->
                    val ext = f.extension.lowercase(Locale.US)
                    if (f.isFile && (ext == "htc" || ext == "hts" || ext == "shaders")) {
                        if (runCatching { f.delete() }.getOrDefault(false)) deleted++
                    }
                }
            }
        }
        return deleted
    }

    private var currentRomCRC32 = 0L
    @Volatile
    private var currentRomRawFilename: String = ""
    @Volatile
    private var currentRomPkVaultCompatible: Boolean = false
    @Volatile
    private var current3dsProgramId: Long = 0L
    private var currentRomUri: Uri? = null
    private var currentRomTitle: String = ""
    private var currentRomFileName: String = ""
    private var activeConsole: ConsoleType = ConsoleType.SNES
    private var runningRomConsole: ConsoleType? = null

    // Multijugador Inalámbrico (Wi-Fi P2P)
    private var isWirelessMultiplayer = false
    private var wirelessRemotePadMask = 0
    private var hostSendBitmap: Bitmap? = null
    private var hostFrameIndex = 0
    private var p2AudioThread: Thread? = null
    private val isP2AudioRunning = AtomicBoolean(false)
    private val isSendingVideo = AtomicBoolean(false)
    private val videoStreamingExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    private lateinit var gamepadManager: GamepadManager
    private var touchPadMask = 0
    private var gamepadPad1Mask = 0
    private var gamepadPad2Mask = 0
    private var gamepadPad3Mask = 0
    private var gamepadPad4Mask = 0
    private var activeTouchPlayer = 1
    private var showAdvancedHud = false
    private var interceptNextKeyForSnesButton: Int? = null

    // Efectos de sonido para la inserción física del cartucho
    private var soundPool: SoundPool? = null
    private var cartridgeClickSoundId: Int = 0

    // Periféricos y Sensores
    private var isCartridgeRumbleEnabled = true
    private var isGbPrinterEnabled = false
    private var isGbUsingMgbaCore = false
    private var currentGbNeedsMgbaHardware = false
    private var isTiltSensorEnabled = false

    @Volatile private var isContinuousRumbleActive = false
    @Volatile private var lastRumbleAmp = 0
    @Volatile private var lastContinuousRumbleTime = 0L
    @Volatile private var lastNonZeroRumbleTime = 0L
    @Volatile private var currentN64EffectivePak = N64_PAK_RUMBLE
    @Volatile private var currentN64IsStadium = false
    private var pendingN64PakEffective: Int = N64_PAK_RUMBLE

    private val cartridgeRumbleAudioAttrs by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }

    private val vibrator by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as? SensorManager }
    private val accelerometerSensor by lazy { sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) }

    private val tiltSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            if (event == null || !isTiltSensorEnabled) return
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            NativeCoreBridge.setAccelerometerData(x, y, z)
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun enableTiltSensor(enable: Boolean) {
        isTiltSensorEnabled = enable
        if (enable && accelerometerSensor != null) {
            sensorManager?.registerListener(tiltSensorListener, accelerometerSensor, SensorManager.SENSOR_DELAY_GAME)
        } else {
            sensorManager?.unregisterListener(tiltSensorListener)
        }
    }

    private fun cancelContinuousRumble() {
        if (isContinuousRumbleActive) {
            try { vibrator?.cancel() } catch (_: Exception) {}
            isContinuousRumbleActive = false
            lastContinuousRumbleTime = 0L
            lastRumbleAmp = 0
        }
    }

    private fun triggerCartridgeRumble(strength: Int) {
        // Cartridge Rumble Pak (N64/GB) works independently of touch-button click haptics
        if (!isCartridgeRumbleEnabled) {
            cancelContinuousRumble()
            return
        }
        val now = System.currentTimeMillis()
        if (strength <= 0) {
            // Shorter damping for GB PWM speeds (Jayro's Test Cart v3.0.1); 55ms for N64 pulses
            val dampingMs = if (activeConsole == ConsoleType.GB) 22L else 55L
            if (isContinuousRumbleActive && (now - lastNonZeroRumbleTime >= dampingMs)) {
                cancelContinuousRumble()
            }
            return
        }
        lastNonZeroRumbleTime = now
        val hasAmp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && (vibrator?.hasAmplitudeControl() == true)
        val amp = (strength.toFloat() / 65535f * 255f).toInt().coerceIn(22, 255)
        val durationMs = if (hasAmp) 55L else (18 + (strength.toFloat() / 65535f * 47f).toInt()).coerceIn(18, 65).toLong()
        // Allow immediate retrigger whenever amplitude changes noticeably between rumble speeds
        if (isContinuousRumbleActive &&
            (now - lastContinuousRumbleTime < 35L) &&
            kotlin.math.abs(amp - lastRumbleAmp) < 16
        ) {
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(VibrationEffect.createOneShot(durationMs, amp), cartridgeRumbleAudioAttrs)
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(durationMs)
            }
            isContinuousRumbleActive = true
            lastContinuousRumbleTime = now
            lastRumbleAmp = amp
        } catch (_: Exception) {}
    }

    // Selector de carpeta completa de juegos por consola
    @Volatile
    private var pending3dsLaunch: (() -> Unit)? = null
    private var activeAzaharSurface: android.view.SurfaceView? = null
    private var last3dsDisplayRotation: Int = -1
    private var azaharRecreateRunnable: Runnable? = null
    private var pendingAzaharResumeAfterRecreate: Boolean = false
    private val raBadgeExecutor = java.util.concurrent.Executors.newFixedThreadPool(4)
    private var pendingFolderConsole: ConsoleType = ConsoleType.SNES
    private val openFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {}
            CartridgeManager.setSavedFolderUri(this, pendingFolderConsole, treeUri)
            activeConsole = pendingFolderConsole
            showCartridgeLibrary(showShelfDirectly = true)
        } else {
            showCartridgeLibrary(showShelfDirectly = true)
        }
    }

    // Selector de carpeta general de ROMs para clasificar todas las consolas
    private val openMasterFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {}
            CartridgeManager.setMasterFolderUri(this, treeUri)
            scanMasterFolderAndRefresh(treeUri)
        } else {
            showCartridgeLibrary(showShelfDirectly = false)
        }
    }

    private fun scanMasterFolderAndRefresh(masterUri: Uri) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(60, 45, 60, 45)
            gravity = Gravity.CENTER_VERTICAL
            val bar = ProgressBar(this@MainActivity).apply { isIndeterminate = true }
            val tv = TextView(this@MainActivity).apply {
                text = "  Buscando y clasificando juegos..."
                setTextColor(Color.WHITE)
                textSize = 14f
            }
            addView(bar)
            addView(tv)
        }
        val loadingDialog = AlertDialog.Builder(this)
            .setCancelable(false)
            .setView(layout)
            .create()
        loadingDialog.window?.setBackgroundDrawable(ColorDrawable(Color.parseColor("#1C1C28")))
        loadingDialog.show()

        Thread {
            val games = CartridgeManager.scanMasterFolderForRoms(this@MainActivity, masterUri)
            CartridgeManager.setLibraryGames(this@MainActivity, games)
            runOnUiThread {
                try {
                    if (loadingDialog.isShowing) loadingDialog.dismiss()
                } catch (_: Exception) {}
                showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Done! Found and sorted ${games.size} games.", "¡Listo! Se encontraron y clasificaron ${games.size} juegos."))
                openComposeLibrary(null)
            }
        }.start()
    }

    // Selector individual de archivo de juego
    private val openRomLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            try {
                contentResolver.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}
            val rawFilename = getFileNameFromUri(it)
            val console = ConsoleType.fromExtension(rawFilename)
            loadRomFromUri(it, preferredConsole = console)
        }
    }

    // Selector individual de archivo de CD / Disco (PSX Disc Swap)
    private val openDiscFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            handleSwapDiscUri(uri)
        } else {
            resumeEmulation()
        }
    }

    // Selector de ROM para Jugador 2 (Cable Link GB / GBA)
    private var p2RomCRC32 = 0L
    private var p2RomTitle: String = ""
    private var p2RomFileName: String = ""
    private var p2RomUri: Uri? = null
    private var isP2SameGameClone = false
    private var shouldResumeEmulationOnMenuDismiss = true
    private var gbaCloneFallbackRunnable: Runnable? = null
    private val openRomForP2Launcher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            try {
                contentResolver.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}
            startLinkWithUri(it, isSameGameClone = false)
        }
    }

    private fun getAppPreferences(): SharedPreferences {
        val newPrefs = getSharedPreferences("sfemu_prefs", Context.MODE_PRIVATE)
        val oldPrefs = getSharedPreferences("sftendo_prefs", Context.MODE_PRIVATE)
        if (oldPrefs.all.isNotEmpty() && newPrefs.all.isEmpty()) {
            val editor = newPrefs.edit()
            for ((k, v) in oldPrefs.all) {
                when (v) {
                    is Boolean -> editor.putBoolean(k, v)
                    is Float -> editor.putFloat(k, v)
                    is Int -> editor.putInt(k, v)
                    is Long -> editor.putLong(k, v)
                    is String -> editor.putString(k, v)
                    is Set<*> -> @Suppress("UNCHECKED_CAST") editor.putStringSet(k, v as Set<String>)
                }
            }
            editor.apply()
        }
        return newPrefs
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val defaultUncaughtHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e("SF-EMU", "Uncaught exception in thread ${thread.name}", throwable)
            try {
                if (currentRomCRC32 != 0L && currentRomTitle.isNotBlank() && NativeCoreBridge.isRomLoaded()) {
                    val file = CartridgeManager.getSaveFile(this@MainActivity, currentRomTitle, currentRomCRC32, currentRomFileName)
                    NativeCoreBridge.saveSRAM(file.absolutePath)
                }
            } catch (_: Throwable) {}
            if (isFinishing || isDestroyed) {
                defaultUncaughtHandler?.uncaughtException(thread, throwable)
                return@setDefaultUncaughtExceptionHandler
            }
            if (thread != android.os.Looper.getMainLooper().thread) {
                // Hilo secundario: recuperar sin matar ni congelar el proceso
                try {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("A secondary process recovered.", "Se recuperó un proceso secundario."))
                        }
                    }
                } catch (_: Throwable) {}
            } else {
                defaultUncaughtHandler?.uncaughtException(thread, throwable)
            }
        }
        try {
            val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
            StrictMode.setThreadPolicy(policy)
        } catch (_: Exception) {}
        AppLanguageManager.restoreSavedLocale(this)
        composeState.currentLanguageMode = AppLanguageManager.getCurrentMode(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Notch / camera cutout seguro en GAMEPLAY:
        // Desplaza únicamente `gameplayStage` con el margen físico del cutout (sin mover
        // pantallas/controles entre sí) y deja `gameplayCutoutBackdrop` detrás como fondo temático.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val lp = binding.gameplayStage.layoutParams as? android.view.ViewGroup.MarginLayoutParams
            if (lp != null && (lp.leftMargin != cutout.left || lp.topMargin != cutout.top ||
                    lp.rightMargin != cutout.right || lp.bottomMargin != cutout.bottom)
            ) {
                lp.setMargins(cutout.left, cutout.top, cutout.right, cutout.bottom)
                binding.gameplayStage.layoutParams = lp
            }
            insets
        }
        updateGameplayCutoutBackdrop()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                window.setSustainedPerformanceMode(true)
            } catch (_: Exception) {}
        }

        enableImmersiveFullscreen()
        NativeCoreBridge.initCore()
        NativeCoreBridge.setSystemDir(filesDir.absolutePath)
        CartridgeManager.clearCache()
        cleanupUnusedTempDiscs()

        val prefs = getAppPreferences()
        val savedNdsLang = prefs.getString("nds_language", "Spanish") ?: "Spanish"
        NativeCoreBridge.setNdsLanguage(savedNdsLang)
        showAdvancedHud = prefs.getBoolean("show_advanced_hud", false)
        applyAdvancedHudVisibility()
        val savedVolume = prefs.getInt("app_volume_percent", 100)
        audioDriver.setVolume(savedVolume / 100f)
        val savedHaptics = prefs.getBoolean("haptic_feedback_enabled", true)
        binding.touchOverlay.isHapticsOn = savedHaptics
        val savedManualHidden = prefs.getBoolean("hide_virtual_controls_manual", false)
        binding.touchOverlay.isManualHidden = savedManualHidden
        val savedPetHidden = prefs.getBoolean("tamagotchi_pet_hidden", true)
        binding.touchOverlay.isPetHidden = savedPetHidden
        binding.btnPlayerSwitch.visibility = View.GONE

        // Inicializar SoundPool para el sonido físico de inserción de cartuchos con baja latencia
        try {
            val soundAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        setFlags(AudioAttributes.FLAG_LOW_LATENCY)
                    }
                }
                .build()
            soundPool = SoundPool.Builder()
                .setMaxStreams(2)
                .setAudioAttributes(soundAttrs)
                .build()
            soundPool?.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0) {
                    cartridgeClickSoundId = sampleId
                }
            }
            cartridgeClickSoundId = soundPool?.load(this, R.raw.cartridge_click, 1) ?: 0
        } catch (_: Exception) {}

        setupControls()
        setupTopBar()
        setupEditorBanner()
        setupComposeOverlay()

        binding.glSurface.renderer.onViewportChanged = { mainRect, secRect, miniRects ->
            runOnUiThread {
                binding.touchOverlay.updateGameScreenRect(mainRect, secRect, miniRects)
            }
        }
        binding.glSurface.renderer.onRumbleTriggered = { strength ->
            triggerCartridgeRumble(strength)
        }
        binding.touchOverlay.onSecondaryScreenClicked = {
            runOnUiThread {
                activeTouchPlayer = if (activeTouchPlayer == 2) 1 else 2
                binding.touchOverlay.activeTouchPlayer = activeTouchPlayer
                if (activeConsole == ConsoleType.GB || activeConsole == ConsoleType.GBA) {
                    NativeCoreBridge.setLinkFocusedPlayer(activeTouchPlayer - 1)
                    NativeCoreBridge.setActiveScreen(if (activeTouchPlayer == 2) 1 else 0)
                }
                updatePlayerSwitchBadgeAppearance()
                syncInputsToCore()
            }
        }
        binding.touchOverlay.onMiniScreenClicked = { targetPlayer ->
            runOnUiThread {
                activeTouchPlayer = targetPlayer
                binding.touchOverlay.activeTouchPlayer = activeTouchPlayer
                NativeCoreBridge.setLinkFocusedPlayer(targetPlayer - 1)
                NativeCoreBridge.setActiveScreen(targetPlayer - 1)
                updatePlayerSwitchBadgeAppearance()
                syncInputsToCore()
                binding.touchOverlay.invalidate()
            }
        }
        updateTopBarAppearance(resources.configuration.orientation)

        // Inicializar base de datos local de RetroAchievements en segundo plano (Zero Latency)
        OfflineVaultManager.ensureDatabaseReadyAsync(this)

        // Check GitHub Releases silently (max every 12h) for discrete Library header update badge
        com.retrosnes.emulator.library.UpdateChecker.checkForUpdate(this) { info ->
            composeState.availableUpdateTag = info?.versionTag
            composeState.availableUpdateUrl = info?.releaseUrl
        }
        CheatsVaultManager.ensureDatabaseReadyAsync(this)

        RetroAchievementsManager.onAchievementUnlockedListener = { title, points ->
            runOnUiThread {
                binding.touchOverlay.tamagotchiWidget.engine.triggerAchievementAlert(title, points)
                binding.touchOverlay.tamagotchiWidget.engine.notifyVictoryDance()
                binding.touchOverlay.invalidate()
            }
        }

        // Periféricos: NES Zapper, NDS Stylus/Touch, SNES Mouse y Sensor Solar GBA
        binding.touchOverlay.onLightgunShot = { x, y ->
            NativeCoreBridge.setLightgunState(x, y, true)
        }
        binding.touchOverlay.onDsTouch = { x, y, pressed ->
            NativeCoreBridge.setPointerState(x, y, pressed)
        }
        binding.touchOverlay.onDsTouchPlayer = { player, x, y, pressed ->
            if (isWirelessMultiplayer && NetplayManager.currentRole == NetplayManager.Role.CLIENT) {
                NetplayManager.sendPointer(x, y, pressed)
            } else {
                NativeCoreBridge.setPointerStateForPlayer(player, x, y, pressed)
            }
        }
        binding.touchOverlay.onPlayerBadgeClicked = { player ->
            runOnUiThread {
                activeTouchPlayer = player
                binding.touchOverlay.activeTouchPlayer = activeTouchPlayer
                updatePlayerSwitchBadgeAppearance()
                syncInputsToCore()
            }
        }
        binding.touchOverlay.onMouseMove = { dx, dy ->
            NativeCoreBridge.setMousePositionDelta(dx, dy)
        }
        binding.touchOverlay.onMouseButton = { button, isDown ->
            NativeCoreBridge.setMouseButtonState(button, isDown)
        }

        var isUserDraggingSolar = false
        binding.seekSolarLevel.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.txtSolarLevel.text = "$progress/10"
                NativeCoreBridge.setSolarSensorLevel(progress)
                binding.touchOverlay.tamagotchiWidget.engine.notifySolarLevel(progress, activeConsole == ConsoleType.GBA)
                if (fromUser || isUserDraggingSolar) {
                    val ratio = (progress / 10f).coerceIn(0f, 1f)
                    val lp = window.attributes
                    lp.screenBrightness = ratio.coerceIn(0.02f, 1.0f)
                    window.attributes = lp
                    binding.touchOverlay.setManualBrightnessRatio(ratio)
                    runCatching {
                        if (android.provider.Settings.System.canWrite(this@MainActivity)) {
                            android.provider.Settings.System.putInt(
                                contentResolver,
                                android.provider.Settings.System.SCREEN_BRIGHTNESS,
                                (progress * 255 / 10).coerceIn(5, 255)
                            )
                        }
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserDraggingSolar = true
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserDraggingSolar = false
            }
        })

        binding.btnCloseSolarHud.setOnClickListener {
            binding.layoutSolarHud.visibility = View.GONE
        }

        binding.touchOverlay.onBrightnessChanged = { brightnessRatio ->
            if (activeConsole == ConsoleType.GBA) {
                val solarLevel = (brightnessRatio * 10f).roundToInt().coerceIn(0, 10)
                NativeCoreBridge.setSolarSensorLevel(solarLevel)
                binding.seekSolarLevel.post {
                    if (!isUserDraggingSolar) {
                        val lp = window.attributes
                        if (lp.screenBrightness != android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
                            lp.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                            window.attributes = lp
                        }
                        if (binding.seekSolarLevel.progress != solarLevel) {
                        binding.seekSolarLevel.progress = solarLevel
                        binding.txtSolarLevel.text = "$solarLevel/10"
                    }
                    }
                }
            }
        }

        binding.seekMouseSensitivity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val p = progress.coerceIn(1, 10)
                binding.txtMouseSensitivity.text = "$p/10"
                binding.touchOverlay.mouseSensitivity = 0.12f + (p * 0.08f)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.btnCloseMouseHud.setOnClickListener {
            binding.layoutMouseHud.visibility = View.GONE
        }

        // Auto-lanzar último juego o abrir selector de sistemas directamente
        checkAutoLaunchOrWelcome()
    }

    private fun checkAutoLaunchOrWelcome() {
        binding.layoutWelcome.visibility = View.GONE
        binding.touchOverlay.visibility = View.GONE

        // Always prioritize a home-screen cartridge shortcut
        if (handleShortcutIntent(intent)) return

        // Always open the Library on normal app launch (no auto-launch of last played ROM)
        showCartridgeLibrary(showShelfDirectly = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShortcutIntent(intent)
    }

    private fun handleShortcutIntent(intent: Intent?): Boolean {
        val uriStr = intent?.getStringExtra(EXTRA_SHORTCUT_URI) ?: return false
        val title = intent.getStringExtra(EXTRA_SHORTCUT_TITLE) ?: return false
        val consoleId = intent.getStringExtra(EXTRA_SHORTCUT_CONSOLE)
        val crc = intent.getLongExtra(EXTRA_SHORTCUT_CRC32, 0L)
        val console = ConsoleType.fromId(consoleId)
        intent.removeExtra(EXTRA_SHORTCUT_URI)
        return try {
            val uri = Uri.parse(uriStr)
            activeConsole = console
            runningRomConsole = console
            currentRomTitle = title
            currentRomUri = uri
            binding.touchOverlay.currentConsole = console
            binding.glSurface.renderer.currentConsole = console
            closeComposeOverlay(resumeGame = false)
            loadRomFromUri(uri, title, console, crc)
            true
        } catch (e: Exception) {
            showToast("${e.message ?: "Error"}")
            false
        }
    }

    private fun pinCartridgeShortcutToHomeScreen(game: GameCartridge) {
        if (!androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
            showToast(getString(R.string.shortcut_unsupported))
            return
        }
        try {
            val cartBmp = CartridgeManager.getCartridgeBitmap(this, game.crc32, game.title, game.console, 240)
            val iconSize = 256
            val square = Bitmap.createBitmap(iconSize, iconSize, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(square)
            val scale = minOf((iconSize - 16f) / cartBmp.width.coerceAtLeast(1), (iconSize - 16f) / cartBmp.height.coerceAtLeast(1))
            val dw = cartBmp.width * scale
            val dh = cartBmp.height * scale
            val dst = android.graphics.RectF((iconSize - dw) * 0.5f, (iconSize - dh) * 0.5f, (iconSize + dw) * 0.5f, (iconSize + dh) * 0.5f)
            canvas.drawBitmap(cartBmp, null, dst, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG))

            val launchIntent = Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SHORTCUT_URI, game.uriString)
                putExtra(EXTRA_SHORTCUT_TITLE, game.title)
                putExtra(EXTRA_SHORTCUT_CONSOLE, game.console.id)
                putExtra(EXTRA_SHORTCUT_CRC32, game.crc32)
            }
            val shortcutId = "sfpocket_${game.console.id}_${game.crc32}_${game.title.hashCode()}"
            val info = androidx.core.content.pm.ShortcutInfoCompat.Builder(this, shortcutId)
                .setShortLabel(game.title.take(24))
                .setLongLabel(game.title)
                .setIcon(androidx.core.graphics.drawable.IconCompat.createWithBitmap(square))
                .setIntent(launchIntent)
                .build()
            androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(this, info, null)
            showToast(getString(R.string.shortcut_added))
        } catch (e: Exception) {
            showToast(e.message ?: getString(R.string.shortcut_unsupported))
        }
    }

    companion object {
        private const val EXTRA_SHORTCUT_URI = "sf_shortcut_uri"
        private const val EXTRA_SHORTCUT_TITLE = "sf_shortcut_title"
        private const val EXTRA_SHORTCUT_CONSOLE = "sf_shortcut_console"
        private const val EXTRA_SHORTCUT_CRC32 = "sf_shortcut_crc32"

        private const val N64_PAK_NONE = 0
        private const val N64_PAK_MEMORY = 1
        private const val N64_PAK_RUMBLE = 2
        private const val N64_PAK_TRANSFER = 3

        private const val PREF_N64_PAK = "n64_pak1_mode"
        private const val N64_PREF_AUTO = "auto"
        private const val N64_PREF_RUMBLE = "rumble"
        private const val N64_PREF_MEMORY = "memory"
        private const val N64_PREF_TRANSFER = "transfer"
        private const val N64_PREF_NONE = "none"

        private const val PREF_TP_TITLE = "transferpak_gb_title"
        private const val PREF_TP_SAV_PATH = "transferpak_gb_sav_path"
        private const val PREF_TP_ORIG_SAV = "transferpak_gb_orig_sav"
        private const val PREF_TP_RAM_SIZE = "transferpak_gb_ram_size"
        private const val PREF_TP_SYNC_TIME = "transferpak_gb_sync_time"
        private const val TP_ROM_FILE = "transferpak_active_gb.gb"
        private const val TP_SAV_FILE = "transferpak_active_gb.sav"
    }

    // ── N64 Controller Pak (Rumble / Memory / Transfer Pak GB/GBC) ──────────
    private fun getN64PakPref(): String {
        val p = getAppPreferences()
        p.getString(PREF_N64_PAK, null)?.let { return it }
        return if (p.getBoolean("n64_rumble_enabled", true)) N64_PREF_AUTO else N64_PREF_MEMORY
    }

    private fun n64PakDisplayName(mode: Int): String = when (mode) {
        N64_PAK_NONE -> getString(R.string.qm_n64_pak_none)
        N64_PAK_MEMORY -> getString(R.string.qm_n64_pak_memory)
        N64_PAK_TRANSFER -> getString(R.string.qm_n64_pak_transfer)
        else -> getString(R.string.qm_n64_pak_rumble)
    }

    private fun isTransferPakCartLinked(): Boolean {
        val p = getAppPreferences()
        val title = p.getString(PREF_TP_TITLE, null)
        val sav = p.getString(PREF_TP_SAV_PATH, null)
        val rom = File(filesDir, TP_ROM_FILE)
        return !title.isNullOrBlank() && !sav.isNullOrBlank() &&
            rom.exists() && rom.length() > 0 && File(sav).exists()
    }

    private fun readN64HeaderTitle(rom: ByteArray?): String {
        if (rom == null || rom.size < 0x40) return ""
        val b0 = rom[0].toInt() and 0xFF
        val hdr = ByteArray(0x40)
        for (i in 0 until 0x40) {
            val src = when (b0) {
                0x37 -> i xor 1
                0x40 -> (i and 3.inv()) or (3 - (i and 3))
                else -> i
            }
            hdr[i] = rom[src]
        }
        return try { String(hdr, 0x20, 20, Charsets.US_ASCII).trim { it <= ' ' } } catch (_: Exception) { "" }
    }

    private fun isPokemonStadiumName(name: String): Boolean {
        val t = name.uppercase(Locale.ROOT)
        return (t.contains("POKEMON") || t.contains("POKÉMON")) && t.contains("STAD")
    }

    private fun resolveEffectiveN64Pak(pref: String, isStadium: Boolean, cartLinked: Boolean): Int = when (pref) {
        N64_PREF_RUMBLE -> N64_PAK_RUMBLE
        N64_PREF_MEMORY -> N64_PAK_MEMORY
        N64_PREF_NONE -> N64_PAK_NONE
        N64_PREF_TRANSFER -> if (cartLinked) N64_PAK_TRANSFER else N64_PAK_RUMBLE
        else -> if (isStadium && cartLinked) N64_PAK_TRANSFER else N64_PAK_RUMBLE
    }

    private fun pushN64PakToCore(effective: Int) {
        if (effective == N64_PAK_TRANSFER) {
            NativeCoreBridge.setTransferPakGbRom(
                File(filesDir, TP_ROM_FILE).absolutePath,
                getAppPreferences().getString(PREF_TP_SAV_PATH, null)
            )
        } else {
            NativeCoreBridge.setTransferPakGbRom(null, null)
        }
        NativeCoreBridge.setN64PakMode(effective)
        currentN64EffectivePak = effective
        isCartridgeRumbleEnabled = (effective == N64_PAK_RUMBLE)
        if (!isCartridgeRumbleEnabled) {
            cancelContinuousRumble()
        }
    }

    private fun prepareN64PaksBeforeLoad(romBytes: ByteArray?, nameHint: String?) {
        try {
            syncTransferPakSaveBack()
            val header = readN64HeaderTitle(romBytes)
            currentN64IsStadium = isPokemonStadiumName(header) || isPokemonStadiumName(nameHint ?: "")
            val linked = isTransferPakCartLinked()
            val effective = resolveEffectiveN64Pak(getN64PakPref(), currentN64IsStadium, linked)
            pushN64PakToCore(effective)
            Log.i("N64Pak", "Header='$header' stadium=$currentN64IsStadium linked=$linked -> ${n64PakDisplayName(effective)}")
        } catch (e: Exception) {
            Log.w("N64Pak", "prepareN64PaksBeforeLoad: ${e.message}")
        }
    }

    private fun gbHeaderRamSize(rom: ByteArray): Int {
        if (rom.size < 0x150) return -1
        val cartType = rom[0x147].toInt() and 0xFF
        if (cartType == 0x05 || cartType == 0x06) return -1 // MBC2 internal RAM
        return when (rom[0x149].toInt() and 0xFF) {
            0 -> 0
            1 -> 2 * 1024
            2 -> 8 * 1024
            3 -> 32 * 1024
            4 -> 128 * 1024
            5 -> 64 * 1024
            else -> -1
        }
    }

    private fun syncTransferPakSaveBack() {
        val p = getAppPreferences()
        val origPath = p.getString(PREF_TP_ORIG_SAV, null) ?: return
        val ramSize = p.getInt(PREF_TP_RAM_SIZE, 0)
        if (ramSize <= 0) return
        val orig = File(origPath)
        val trimmed = File(filesDir, TP_SAV_FILE)
        try {
            val lastSync = p.getLong(PREF_TP_SYNC_TIME, 0L)
            if (trimmed.exists() && trimmed.length() == ramSize.toLong() && trimmed.lastModified() > lastSync && orig.exists()) {
                val o = orig.readBytes()
                val t = trimmed.readBytes()
                if (o.size >= ramSize) {
                    System.arraycopy(t, 0, o, 0, ramSize)
                    orig.writeBytes(o)
                    val linkedTitle = p.getString(PREF_TP_TITLE, null)
                    if (!linkedTitle.isNullOrBlank()) {
                        CartridgeManager.syncSaveToExternalStorageAsync(this, ConsoleType.GB, linkedTitle, orig)
                    }
                }
            }
            if (orig.exists() && orig.length() >= ramSize) {
                trimmed.writeBytes(orig.readBytes().copyOf(ramSize))
                p.edit().putLong(PREF_TP_SYNC_TIME, trimmed.lastModified()).apply()
            }
        } catch (e: Exception) {
            Log.w("N64Pak", "syncTransferPakSaveBack: ${e.message}")
        }
    }

    private fun unlinkTransferPakCart() {
        syncTransferPakSaveBack()
        getAppPreferences().edit()
            .remove(PREF_TP_TITLE).remove(PREF_TP_SAV_PATH).remove(PREF_TP_ORIG_SAV)
            .remove(PREF_TP_RAM_SIZE).remove(PREF_TP_SYNC_TIME)
            .apply()
        File(filesDir, TP_SAV_FILE).delete()
        composeState.n64TransferPakLinkedTitle = null
    }

    private fun openN64TransferPakPicker() {
        composeState.n64TransferPakLinkedTitle = if (isTransferPakCartLinked()) {
            getAppPreferences().getString(PREF_TP_TITLE, null)
        } else null
        if (composeState.games.none { !it.isSpacer && it.console == ConsoleType.GB }) {
            backgroundIoExecutor.execute {
                val loaded = try { CartridgeManager.getSavedGames(this@MainActivity) } catch (_: Exception) { emptyList() }
                runOnUiThread {
                    composeState.games = loaded
                    composeState.n64TransferPakPickerVisible = true
                }
            }
        } else {
            composeState.n64TransferPakPickerVisible = true
        }
    }

    private fun applyN64PakChange(message: String) {
        val activeCons = runningRomConsole ?: activeConsole
        val newEff = resolveEffectiveN64Pak(getN64PakPref(), currentN64IsStadium, isTransferPakCartLinked())
        if (activeCons != ConsoleType.N64 || !NativeCoreBridge.isRomLoaded()) {
            currentN64EffectivePak = newEff
            if (message.isNotBlank()) showToast(message)
            composeState.menuSnapshot = buildQuickMenuSnapshot()
            return
        }
        // Many N64 games detect Controller Port 1 accessories (Rumble, Controller, Transfer Pak) on boot
        if (newEff == currentN64EffectivePak) {
            if (message.isNotBlank()) showToast(message)
            composeState.menuSnapshot = buildQuickMenuSnapshot()
            return
        }
        pendingN64PakEffective = newEff
        composeState.n64TransferPakRestartPrompt = message to newEff
    }

    private fun connectGbCartridgeToTransferPak(cart: GameCartridge) {
        backgroundIoExecutor.execute {
            try {
                val uri = Uri.parse(cart.uriString)
                val rawBytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (rawBytes == null || rawBytes.isEmpty()) {
                    runOnUiThread { showToast(getString(R.string.n64_tpak_notice_read_err)) }
                    return@execute
                }
                val rawName = try { getFileNameFromUri(uri) } catch (_: Exception) { cart.title }
                val (romBytes, realName) = extractRomBytesAndName(rawBytes, rawName)
                if (romBytes.size < 0x150) {
                    runOnUiThread { showToast(getString(R.string.n64_tpak_notice_invalid)) }
                    return@execute
                }
                val romBase = realName.substringBeforeLast(".")
                val expectedRam = gbHeaderRamSize(romBytes)
                syncTransferPakSaveBack()

                var savFile = CartridgeManager.getSaveFile(this@MainActivity, cart.title, cart.crc32, romBase)
                try {
                    CartridgeManager.syncSaveFromExternalStorage(this@MainActivity, ConsoleType.GB, cart.title, savFile, romBase)
                } catch (_: Exception) {}
                if (!savFile.exists() || savFile.length() == 0L) {
                    val byTitle = CartridgeManager.getSaveFile(this@MainActivity, cart.title, cart.crc32)
                    if (byTitle.exists() && byTitle.length() > 0) savFile = byTitle
                }

                val minSize = if (expectedRam > 0) expectedRam.toLong() else 64L
                if (expectedRam != 0 && (!savFile.exists() || savFile.length() < minSize)) {
                    val found = if (savFile.exists()) "${savFile.length()} B" else "missing"
                    val expectedTxt = if (expectedRam > 0) "$found / $expectedRam B" else found
                    runOnUiThread {
                        composeState.n64TransferPakNoSaveDialog = getString(R.string.n64_tpak_nosav_body, cart.title, expectedTxt)
                    }
                    return@execute
                }

                File(filesDir, TP_ROM_FILE).writeBytes(romBytes)
                val edit = getAppPreferences().edit()
                if (expectedRam > 0 && savFile.length() != expectedRam.toLong()) {
                    val trimmed = File(filesDir, TP_SAV_FILE)
                    trimmed.writeBytes(savFile.readBytes().copyOf(expectedRam))
                    edit.putString(PREF_TP_SAV_PATH, trimmed.absolutePath)
                        .putString(PREF_TP_ORIG_SAV, savFile.absolutePath)
                        .putInt(PREF_TP_RAM_SIZE, expectedRam)
                        .putLong(PREF_TP_SYNC_TIME, trimmed.lastModified())
                } else {
                    edit.putString(PREF_TP_SAV_PATH, savFile.absolutePath)
                        .remove(PREF_TP_ORIG_SAV).remove(PREF_TP_RAM_SIZE).remove(PREF_TP_SYNC_TIME)
                    File(filesDir, TP_SAV_FILE).delete()
                }
                edit.putString(PREF_TP_TITLE, cart.title).apply()

                runOnUiThread {
                    composeState.n64TransferPakLinkedTitle = cart.title
                    val pref = getN64PakPref()
                    if (pref != N64_PREF_TRANSFER && pref != N64_PREF_AUTO) {
                        getAppPreferences().edit().putString(PREF_N64_PAK, N64_PREF_AUTO).apply()
                    }
                    applyN64PakChange(getString(R.string.n64_tpak_notice_linked, cart.title))
                    composeState.menuSnapshot = buildQuickMenuSnapshot()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    showToast(e.message ?: getString(R.string.n64_tpak_notice_read_err))
                }
            }
        }
    }

    private fun updateMiniCartridgeIcon() {
        val isGold = if (currentRomCRC32 != 0L || currentRomTitle.isNotBlank()) {
            CartridgeManager.isFavoriteGame(this, activeConsole, currentRomCRC32, currentRomTitle)
        } else false
        if (currentRomCRC32 != 0L) {
            val bmp = CartridgeManager.getCartridgeBitmap(this, currentRomCRC32, currentRomTitle, activeConsole, 140, forceGold = isGold)
            binding.btnLibrary.setImageBitmap(bmp)
        } else {
            val defRes = if (isGold) activeConsole.cartridgeGoldDefaultDrawable else activeConsole.cartridgeDefaultDrawable
            binding.btnLibrary.setImageResource(defRes)
        }
    }

    private fun applyAdvancedHudVisibility() {
        val vis = if (showAdvancedHud) View.VISIBLE else View.GONE
        binding.txtFps.visibility = vis
        binding.btnFastForward.visibility = vis
        binding.btnQuickSave.visibility = vis
        binding.btnQuickLoad.visibility = vis

        // Ubicación dinámica de botón ajustes: a la derecha si no hay HUD, a la izquierda si el HUD está activo
        binding.topBar.removeView(binding.btnMenu)
        if (showAdvancedHud) {
            binding.topBar.addView(binding.btnMenu, 0)
        } else {
            binding.topBar.addView(binding.btnMenu)
        }
    }

    private fun updatePlayerSwitchBadgeAppearance() {
        val supportsLocalLink = NativeCoreBridge.isLinkActive() &&
            (activeConsole == ConsoleType.GB || activeConsole == ConsoleType.GBA || activeConsole == ConsoleType.NDS)
        val supportsMultiplayer = (activeConsole == ConsoleType.SNES ||
            activeConsole == ConsoleType.NES ||
            activeConsole == ConsoleType.GENESIS ||
            activeConsole == ConsoleType.PSX ||
            activeConsole == ConsoleType.N64 ||
            supportsLocalLink)
        binding.btnPlayerSwitch.visibility = if (supportsMultiplayer && !isWirelessMultiplayer) View.VISIBLE else View.GONE
        if (!supportsMultiplayer || isWirelessMultiplayer) return

        val is4P = (NativeCoreBridge.isLinkActive() && NativeCoreBridge.getLinkPlayerCount() == 4) || (activeConsole == ConsoleType.N64)

        val text = when (activeTouchPlayer) {
            0 -> if (is4P) "1a4" else "1+2"
            1 -> "P1"
            2 -> "P2"
            3 -> "P3"
            4 -> "P4"
            else -> "P1"
        }
        val (colorHex, bgHex) = when (activeTouchPlayer) {
            0 -> Pair("#FFD700", "#443E3800")
            1 -> Pair("#00E5FF", "#44002B36")
            2 -> Pair("#FF3D00", "#443B1008")
            3 -> Pair("#00E676", "#44003615")
            4 -> Pair("#E040FB", "#443A0038")
            else -> Pair("#00E5FF", "#44002B36")
        }

        binding.btnPlayerSwitch.text = text
        binding.btnPlayerSwitch.setTextColor(Color.parseColor(colorHex))

        val density = resources.displayMetrics.density
        val shape = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 13f * density
            setColor(Color.parseColor(bgHex))
            setStroke(
                (1.5f * density).toInt(),
                Color.parseColor(colorHex)
            )
        }
        binding.btnPlayerSwitch.background = shape

        binding.btnPlayerSwitch.animate()
            .scaleX(1.18f)
            .scaleY(1.18f)
            .setDuration(110)
            .withEndAction {
                binding.btnPlayerSwitch.animate().scaleX(1.0f).scaleY(1.0f).setDuration(110).start()
            }
            .start()
    }

    private fun setupWelcomeScreen() {}

    private var isActivityResumed = false
    private val backgroundIoExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "SFEMU-BackgroundIO").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        com.superfrank.pocketbuddy.PocketBuddyLocale.isSpanishOverride =
            com.retrosnes.emulator.ui.AppLanguageManager.isSpanishActive(this)
        binding.touchOverlay.startMonitoring()
        binding.touchOverlay.refreshHardwareState()
        PlaytimeManager.onGameResumed()
        val inLibraryIdle = (composeState.route == ComposeOverlayRoute.LIBRARY && !NativeCoreBridge.isRomLoaded() && !is3dsActive())
        binding.glSurface.onResume()
        if (is3dsActive()) {
            binding.glSurface.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
            com.retrosnes.emulator.core.AzaharRfEngine.resume()
        } else if (inLibraryIdle) {
            binding.glSurface.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
        } else {
            binding.glSurface.renderMode = android.opengl.GLSurfaceView.RENDERMODE_CONTINUOUSLY
            val rate = NativeCoreBridge.getAudioSampleRate()
            val effectiveRate = if (rate in 8000..96000) rate else activeConsole.defaultSampleRate
            audioDriver.restart(effectiveRate)
        }
        enableImmersiveFullscreen()
        updateMiniCartridgeIcon()
        if (isTiltSensorEnabled) {
            enableTiltSensor(true)
        }
        startFpsUpdater()
        startPeripheralPollingTimer()
        startAutoSaveTimer()
        if (currentRomCRC32 != 0L && currentRomTitle.isNotBlank() && NativeCoreBridge.isRomLoaded()) {
            RetroAchievementsManager.startActiveGameSession(this, activeConsole, currentRomTitle, currentRomUri)
        }
    }

    override fun onPause() {
        isActivityResumed = false
        stopPeriodicTimers()
        binding.touchOverlay.stopMonitoring()
        cancelContinuousRumble()
        syncTransferPakSaveBack()
        super.onPause()
        PlaytimeManager.onGamePaused(this)
        captureCoverIfMissing()
        binding.glSurface.onPause()
        if (is3dsActive()) {
            com.retrosnes.emulator.core.AzaharRfEngine.pause()
            CartridgeManager.sync3dsSavesToExternalAsync(this)
        }
        if (activeConsole == ConsoleType.PSP) {
            CartridgeManager.syncPspSavesToExternalAsync(this)
        }
        audioDriver.stop()
        enableTiltSensor(false)
        if (currentRomCRC32 != 0L && currentRomTitle.isNotBlank()) {
            CartridgeManager.autoSaveSRAM(this, activeConsole, currentRomTitle, currentRomCRC32, currentRomFileName)
        }
        RetroAchievementsManager.stopActiveGameSession()
        if (NativeCoreBridge.isLinkActive()) {
            if (isP2SameGameClone) {
                val tempP2 = CartridgeManager.getPlayerTempSaveFile(this, currentRomTitle, currentRomFileName, 2)
                NativeCoreBridge.saveP2SRAM(tempP2.absolutePath)
                val tempP3 = CartridgeManager.getPlayerTempSaveFile(this, currentRomTitle, currentRomFileName, 3)
                NativeCoreBridge.saveP3SRAM(tempP3.absolutePath)
                val tempP4 = CartridgeManager.getPlayerTempSaveFile(this, currentRomTitle, currentRomFileName, 4)
                NativeCoreBridge.saveP4SRAM(tempP4.absolutePath)
            } else if (p2RomTitle.isNotBlank()) {
                val p2File = CartridgeManager.getSaveFile(this, p2RomTitle, p2RomCRC32, p2RomFileName)
                NativeCoreBridge.saveP2SRAM(p2File.absolutePath)
                CartridgeManager.syncSaveToExternalStorageAsync(this, activeConsole, p2RomTitle, p2File, p2RomFileName)
            }
        }
    }

    override fun onDestroy() {
        isActivityResumed = false
        stopPeriodicTimers()
        binding.touchOverlay.stopMonitoring()
        cancelContinuousRumble()
        syncTransferPakSaveBack()
        enableTiltSensor(false)
        stopP2AudioWorker()
        if (isWirelessMultiplayer) {
            stopWirelessSession()
        }
        if (NativeCoreBridge.isLinkActive()) {
            stopLinkCableSessionInternal()
        }
        stop3dsIfRunning()
        if (currentRomCRC32 != 0L && currentRomTitle.isNotBlank() && NativeCoreBridge.isRomLoaded()) {
            CartridgeManager.autoSaveSRAM(this, activeConsole, currentRomTitle, currentRomCRC32, currentRomFileName)
        }
        RetroAchievementsManager.stopActiveGameSession()
        try { NetplayManager.disconnect() } catch (_: Exception) {}
        try { audioDriver.stop() } catch (_: Exception) {}
        try { soundPool?.release(); soundPool = null } catch (_: Exception) {}
        try { videoStreamingExecutor.shutdownNow() } catch (_: Exception) {}
        try { backgroundIoExecutor.shutdownNow() } catch (_: Exception) {}
        super.onDestroy()
    }


    private val hideNoticeRunnable = Runnable {
        binding.txtInAppNotice.animate()
            .alpha(0f)
            .setDuration(220L)
            .withEndAction { binding.txtInAppNotice.visibility = View.GONE }
            .start()
    }

    /**
     * Custom Obsidian & Crystal in-app floating notice (ZERO Android system Toasts).
     */
    private fun showToast(msg: String) {
        if (msg.isBlank() || isFinishing || isDestroyed) return
        runOnUiThread {
            if (!::binding.isInitialized) return@runOnUiThread
            val pill = binding.txtInAppNotice
            pill.removeCallbacks(hideNoticeRunnable)
            pill.animate().cancel()
            pill.text = msg
            pill.bringToFront()
            pill.visibility = View.VISIBLE
            pill.alpha = 0f
            pill.animate().alpha(1f).setDuration(160L).start()
            pill.postDelayed(hideNoticeRunnable, 1900L)
        }
    }

    private fun handleSwapDiscUri(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {}

        Thread({
            try {
                val rawFilename = getFileNameFromUri(uri)
                val cleanExt = if (rawFilename.contains('.')) "." + rawFilename.substringAfterLast('.').lowercase() else ".bin"
                val discFile: File
                if (cleanExt == ".bin" || cleanExt == ".img") {
                    val targetBin = File(filesDir, "swapped_disc.bin")
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(targetBin).use { output ->
                            val buf = ByteArray(256 * 1024)
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                            }
                        }
                    }
                    val targetCue = File(filesDir, "swapped_disc.cue")
                    targetCue.writeText("FILE \"swapped_disc.bin\" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\n")
                    discFile = targetCue
                } else {
                    val targetFile = File(filesDir, "swapped_disc$cleanExt")
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(targetFile).use { output ->
                            val buf = ByteArray(256 * 1024)
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                            }
                        }
                    }
                    discFile = targetFile
                }

                // 1-toque automático: diskAddImageIndex abre bandeja, agrega el disco, lo activa y cierra la bandeja
                val ok = NativeCoreBridge.diskAddImageIndex(discFile.absolutePath)
                if (ok && currentRomTitle.isNotBlank()) {
                    val newIndex = NativeCoreBridge.diskGetImageIndex()
                    getAppPreferences().edit().putInt("psx_last_disc_" + currentRomTitle, newIndex).apply()
                }
                runOnUiThread {
                    if (ok) {
                        showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Disc inserted automatically: $rawFilename", "Disco insertado automáticamente: $rawFilename"))
                    } else {
                        showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Failed to insert the new disc", "Error al insertar el nuevo disco"))
                    }
                    resumeEmulation()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Failed to process disc: ${e.message}", "Error al procesar disco: ${e.message}"))
                    resumeEmulation()
                }
            }
        }, "DiscSwapWorker").start()
    }

    private fun cleanupUnusedTempDiscs() {
        try {
            File(filesDir, "swapped_disc.bin").delete()
            File(filesDir, "swapped_disc.cue").delete()
            File(filesDir, "swapped_disc.iso").delete()
            if (activeConsole != ConsoleType.PSX && runningRomConsole != ConsoleType.PSX) {
                File(filesDir, "running_disc.bin").delete()
                File(filesDir, "running_disc.cue").delete()
                File(filesDir, "running_disc.tag").delete()
                File(filesDir, "running_disc.iso").delete()
            }
        } catch (_: Exception) {}
    }

    private fun showPsxDiscControlDialog() {
        val numImages = NativeCoreBridge.diskGetNumImages()
        val currentIndex = NativeCoreBridge.diskGetImageIndex()

        val discItems = mutableListOf<String>()
        if (numImages > 0) {
            for (i in 0 until numImages) {
                val label = NativeCoreBridge.diskGetImageLabel(i)
                val statusStr = if (i == currentIndex) "  [EN BANDEJA]" else ""
                discItems.add(com.retrosnes.emulator.ui.AppLanguageManager.tr("💿 Disc ${i + 1}: $label$statusStr", "💿 Disco ${i + 1}: $label$statusStr"))
            }
        }

        val builder = AlertDialog.Builder(this)
        builder.setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("💿 PSX DISC SWAP", "💿 CAMBIO DE DISCO PSX"))

        val message = StringBuilder()
        if (numImages > 1) {
            message.append(com.retrosnes.emulator.ui.AppLanguageManager.tr("Current disc: Disc ", "Disco actual: Disco ")).append(currentIndex + 1).append(com.retrosnes.emulator.ui.AppLanguageManager.tr(" of ", " de ")).append(numImages).append("\n\n")
            message.append(com.retrosnes.emulator.ui.AppLanguageManager.tr("Tap any disc to insert it automatically in 1 tap:", "Toca cualquier disco para insertarlo automáticamente en 1 toque:"))
        } else if (numImages == 1) {
            val label = NativeCoreBridge.diskGetImageLabel(0)
            message.append(com.retrosnes.emulator.ui.AppLanguageManager.tr("Loaded disc: $label\n\n", "Disco cargado: $label\n\n"))
            message.append(com.retrosnes.emulator.ui.AppLanguageManager.tr("Tap 'LOAD ANOTHER CD' to pick the next disc file (.chd, .bin, .cue, .iso):", "Pulsa 'CARGAR OTRO CD' para seleccionar el archivo de continuación (.chd, .bin, .cue, .iso):"))
        } else {
            message.append(com.retrosnes.emulator.ui.AppLanguageManager.tr("No discs registered.\nYou can load a new CD file below:", "Sin discos registrados.\nPuedes cargar un nuevo archivo de CD a continuación:"))
        }
        builder.setMessage(message.toString())

        if (discItems.size > 1) {
            builder.setSingleChoiceItems(discItems.toTypedArray(), currentIndex) { d, which ->
                d.dismiss()
                Thread {
                    if (!NativeCoreBridge.diskGetEjectState()) {
                        NativeCoreBridge.diskSetEjectState(true)
                        Thread.sleep(120)
                    }
                    NativeCoreBridge.diskSetImageIndex(which)
                    Thread.sleep(120)
                    NativeCoreBridge.diskSetEjectState(false)

                    if (currentRomTitle.isNotBlank()) {
                        getAppPreferences().edit().putInt("psx_last_disc_" + currentRomTitle, which).apply()
                    }

                    runOnUiThread {
                        showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Disc ${which + 1} inserted automatically", "Disco ${which + 1} insertado automáticamente"))
                        resumeEmulation()
                    }
                }.start()
            }
        }

        builder.setPositiveButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("LOAD ANOTHER CD", "CARGAR OTRO CD")) { _, _ ->
            try {
                openDiscFileLauncher.launch(arrayOf(
                    "application/octet-stream",
                    "application/x-iso9660-image",
                    "*/*"
                ))
            } catch (e: Exception) {
                showToast("No se pudo abrir el explorador: ${e.message}")
                resumeEmulation()
            }
        }

        builder.setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("CANCEL", "CANCELAR")) { _, _ ->
            resumeEmulation()
        }

        builder.setOnCancelListener {
            resumeEmulation()
        }

        builder.show()
    }

    private fun showCheatsDialog() {
        if (currentRomCRC32 == 0L) {
            showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Load a game first to manage cheats", "Debes cargar un juego para gestionar sus trucos"))
            return
        }

        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_cheats, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setWindowAnimations(R.style.RetroDialogAnimation)

        val txtGameTitle = dialogView.findViewById<TextView>(R.id.txtCheatsGameTitle)
        val txtSubtitle = dialogView.findViewById<TextView>(R.id.txtCheatsSubtitle)
        val btnClose = dialogView.findViewById<TextView>(R.id.btnCloseCheats)
        val layoutList = dialogView.findViewById<LinearLayout>(R.id.layoutCheatsList)
        val txtNoCheats = dialogView.findViewById<TextView>(R.id.txtNoCheats)
        val btnBrowse = dialogView.findViewById<Button>(R.id.btnBrowsePresets)
        val btnAdd = dialogView.findViewById<Button>(R.id.btnAddCheat)
        val btnDone = dialogView.findViewById<Button>(R.id.btnDoneCheats)

        txtGameTitle.text = currentRomTitle.ifBlank { "Juego Actual" }
        txtSubtitle.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Cheats for ${activeConsole.displayName} (Game Genie / Action Replay / GameShark)", "Trucos para ${activeConsole.displayName} (Game Genie / Action Replay / GameShark)")

        btnClose.setOnClickListener { dialog.dismiss() }
        btnDone.setOnClickListener { dialog.dismiss() }

        fun refreshList() {
            val cheats = CheatsManager.getCheats(this, activeConsole, currentRomCRC32)
            layoutList.removeAllViews()
            if (cheats.isEmpty()) {
                layoutList.addView(txtNoCheats)
                txtNoCheats.visibility = View.VISIBLE
            } else {
                txtNoCheats.visibility = View.GONE
                val density = resources.displayMetrics.density

                for (cheat in cheats) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
                        val bg = android.graphics.drawable.GradientDrawable().apply {
                            setColor(Color.parseColor("#1C2530"))
                            cornerRadius = 6 * density
                            setStroke((1 * density).toInt(), Color.parseColor("#33FFFFFF"))
                        }
                        background = bg
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            setMargins(0, 0, 0, (8 * density).toInt())
                        }
                    }

                    val infoLayout = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        isClickable = true
                        isFocusable = true
                    }

                    val nameText = TextView(this).apply {
                        text = cheat.name
                        setTextColor(Color.WHITE)
                        textSize = 13.5f
                        typeface = Typeface.MONOSPACE
                        setTypeface(typeface, Typeface.BOLD)
                    }

                    val codePreview = TextView(this).apply {
                        val first = cheat.code.lines().firstOrNull { it.isNotBlank() } ?: ""
                        text = com.retrosnes.emulator.ui.AppLanguageManager.tr("$first (Tap to view/edit)", "$first (Toca para ver/editar)")
                        setTextColor(Color.parseColor("#00E5FF"))
                        textSize = 10.5f
                        typeface = Typeface.MONOSPACE
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }

                    infoLayout.addView(nameText)
                    infoLayout.addView(codePreview)

                    // Al pulsar sobre el texto se abre el visor y editor de código
                    infoLayout.setOnClickListener {
                        showEditCheatDialog(cheat) {
                            CheatsManager.saveCheats(this@MainActivity, activeConsole, currentRomCRC32, cheats)
                            refreshList()
                        }
                    }

                    row.addView(infoLayout)

                    val toggleSwitch = Switch(this).apply {
                        isChecked = cheat.isEnabled
                        setOnCheckedChangeListener { _, isChecked ->
                            cheat.isEnabled = isChecked
                            CheatsManager.saveCheats(this@MainActivity, activeConsole, currentRomCRC32, cheats)
                        }
                    }
                    row.addView(toggleSwitch)

                    val btnDelete = ImageView(this).apply {
                        setImageResource(android.R.drawable.ic_menu_delete)
                        setColorFilter(Color.parseColor("#FF5252"))
                        setPadding((10 * density).toInt(), (6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt())
                        setOnClickListener {
                            cheats.remove(cheat)
                            CheatsManager.saveCheats(this@MainActivity, activeConsole, currentRomCRC32, cheats)
                            refreshList()
                        }
                    }
                    row.addView(btnDelete)

                    layoutList.addView(row)
                }
            }
        }

        btnAdd.setOnClickListener {
            showAddCheatDialog { name, code ->
                val cheats = CheatsManager.getCheats(this, activeConsole, currentRomCRC32)
                val newId = System.currentTimeMillis().toString()
                cheats.add(CheatItem(newId, name, code, true))
                CheatsManager.saveCheats(this, activeConsole, currentRomCRC32, cheats)
                refreshList()
                showToast("Truco guardado: $name")
            }
        }

        btnBrowse?.setOnClickListener {
            showBrowsePresetsDialog { cheatItem ->
                val cheats = CheatsManager.getCheats(this, activeConsole, currentRomCRC32)
                cheats.add(cheatItem)
                CheatsManager.saveCheats(this, activeConsole, currentRomCRC32, cheats)
                refreshList()
                showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cheat added: ${cheatItem.name}", "Truco añadido: ${cheatItem.name}"))
            }
        }

        refreshList()
        dialog.setOnDismissListener {
            if (NativeCoreBridge.isRomLoaded() && !isHomeLauncherOpen && composeState.route == ComposeOverlayRoute.NONE) {
                resumeEmulation()
            }
        }
        dialog.show()
    }

    private fun showEditCheatDialog(cheat: CheatItem, onSave: () -> Unit) {
        val density = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * density).toInt(), (14 * density).toInt(), (18 * density).toInt(), (14 * density).toInt())
            setBackgroundColor(Color.parseColor("#181C22"))
        }

        val txtTitle = TextView(this).apply {
            text = "Detalles del Truco"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, (6 * density).toInt())
        }
        container.addView(txtTitle)

        val txtNotice = TextView(this).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Note: Always enable cheats inside gameplay, not on the title screen, to avoid freezes.", "Nota: Activa los trucos siempre dentro de la partida, no en la pantalla de inicio para evitar congelamientos.")
            setTextColor(Color.parseColor("#FFD54F"))
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setPadding(0, 0, 0, (10 * density).toInt())
        }
        container.addView(txtNotice)

        val editName = EditText(this).apply {
            hint = "Nombre del truco"
            setText(cheat.name)
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setBackgroundColor(Color.parseColor("#222834"))
            val pad = (8 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val nameParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, (10 * density).toInt())
        }
        container.addView(editName, nameParams)

        val editCode = EditText(this).apply {
            hint = com.retrosnes.emulator.ui.AppLanguageManager.tr("Hex code", "Código hexadecimal")
            setText(cheat.code)
            setHintTextColor(Color.GRAY)
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(Color.parseColor("#222834"))
            val pad = (8 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        container.addView(editCode)

        AlertDialog.Builder(this)
            .setView(container)
            .setPositiveButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("SAVE", "GUARDAR")) { _, _ ->
                val newName = editName.text.toString().trim()
                val newCode = editCode.text.toString().trim()
                if (newName.isNotBlank() && newCode.isNotBlank()) {
                    cheat.name = newName
                    cheat.code = newCode
                    onSave()
                    showToast("Truco actualizado")
                }
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("CANCEL", "CANCELAR"), null)
            .show()
    }

    private fun showAddCheatDialog(onSave: (String, String) -> Unit) {
        val density = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * density).toInt(), (14 * density).toInt(), (18 * density).toInt(), (14 * density).toInt())
            setBackgroundColor(Color.parseColor("#181C22"))
        }

        val txtTitle = TextView(this).apply {
            text = "Nuevo Truco (${activeConsole.displayName})"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        container.addView(txtTitle)

        val txtHint = TextView(this).apply {
            text = CheatsManager.getCheatSyntaxHint(activeConsole)
            setTextColor(Color.parseColor("#80D8FF"))
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setBackgroundColor(Color.parseColor("#15222D"))
            val pad = (8 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val hintParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, (10 * density).toInt())
        }
        container.addView(txtHint, hintParams)

        val editName = EditText(this).apply {
            hint = "Nombre del truco (ej: Master Balls x999)"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setBackgroundColor(Color.parseColor("#222834"))
            val pad = (8 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val nameParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, (10 * density).toInt())
        }
        container.addView(editName, nameParams)

        val editCode = EditText(this).apply {
            hint = com.retrosnes.emulator.ui.AppLanguageManager.tr("Hex code (one instruction per line)", "Código hexadecimal (una línea por instrucción)")
            setHintTextColor(Color.GRAY)
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(Color.parseColor("#222834"))
            val pad = (8 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        container.addView(editCode)

        AlertDialog.Builder(this)
            .setView(container)
            .setPositiveButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("SAVE", "GUARDAR")) { _, _ ->
                val name = editName.text.toString().trim()
                val code = editCode.text.toString().trim()
                if (name.isNotBlank() && code.isNotBlank()) {
                    onSave(name, code)
                } else {
                    showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Please enter a name and code", "Debes ingresar nombre y código"))
                }
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("CANCEL", "CANCELAR"), null)
            .show()
    }

    private fun showBrowsePresetsDialog(onAdd: (CheatItem) -> Unit) {
        val density = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (14 * density).toInt(), (16 * density).toInt(), (14 * density).toInt())
            setBackgroundColor(Color.parseColor("#141920"))
        }

        val titleTv = TextView(this).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Cheat Catalog: ${activeConsole.displayName}", "Catálogo de Trucos: ${activeConsole.displayName}")
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, (4 * density).toInt())
        }
        root.addView(titleTv)

        val subTv = TextView(this).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Search by game or tap a cheat to add it:", "Busca por juego o selecciona un truco para añadirlo:")
            setTextColor(Color.parseColor("#90CAF9"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        root.addView(subTv)

        // Barra de búsqueda por nombre de juego o palabra clave
        val searchBox = EditText(this).apply {
            hint = com.retrosnes.emulator.ui.AppLanguageManager.tr("🔍 Search game (e.g. Pokemon, Mario, Zelda)...", "🔍 Buscar juego (ej: Pokemon, Mario, Zelda)...")
            setHintTextColor(Color.parseColor("#8090A0"))
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setSingleLine(true)
            val pad = (8 * density).toInt()
            setPadding(pad, pad, pad, pad)
            val bg = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#1C2532"))
                cornerRadius = 6 * density
                setStroke((1 * density).toInt(), Color.parseColor("#44FFFFFF"))
            }
            background = bg
        }
        val searchParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, (10 * density).toInt())
        }
        root.addView(searchBox, searchParams)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (340 * density).toInt())
        }
        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        var bDialog: AlertDialog? = null

        fun renderPresets(query: String) {
            listContainer.removeAllViews()
            val groups = CheatsDatabase.searchPresets(this@MainActivity, query, activeConsole)
            val finalGroups = if (groups.isEmpty() && query.isNotBlank()) {
                // Si no hay en esta consola, buscar en todas las consolas
                CheatsDatabase.searchPresets(this@MainActivity, query, null)
            } else groups

            if (finalGroups.isEmpty()) {
                val emptyTv = TextView(this).apply {
                    text = com.retrosnes.emulator.ui.AppLanguageManager.tr("No cheats found for that search.\nYou can add any code with '+ MANUAL'.", "No se encontraron trucos para esa búsqueda.\nPuedes añadir cualquier código con el botón '+ MANUAL'.")
                    setTextColor(Color.parseColor("#88FFFFFF"))
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    gravity = Gravity.CENTER
                    setPadding((16 * density).toInt(), (32 * density).toInt(), (16 * density).toInt(), (32 * density).toInt())
                }
                listContainer.addView(emptyTv)
                return
            }

            for (group in finalGroups) {
                val groupHeader = TextView(this).apply {
                    text = "${group.gameDisplayName} [${group.console.displayName}]"
                    setTextColor(Color.parseColor("#38BDF8"))
                    textSize = 12.5f
                    typeface = Typeface.MONOSPACE
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding((4 * density).toInt(), (10 * density).toInt(), 0, (4 * density).toInt())
                }
                listContainer.addView(groupHeader)

                for (preset in group.cheats) {
                    val itemCard = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
                        val bg = android.graphics.drawable.GradientDrawable().apply {
                            setColor(Color.parseColor("#1E2632"))
                            cornerRadius = 6 * density
                            setStroke((1 * density).toInt(), Color.parseColor("#2A3B4D"))
                        }
                        background = bg
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            setMargins(0, 0, 0, (6 * density).toInt())
                        }
                    }

                    val col = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }

                    val pTitle = TextView(this).apply {
                        text = "${preset.category}: ${preset.title}"
                        setTextColor(Color.parseColor("#FFD700"))
                        textSize = 12.5f
                        typeface = Typeface.MONOSPACE
                        setTypeface(typeface, Typeface.BOLD)
                    }
                    val pDesc = TextView(this).apply {
                        text = preset.description
                        setTextColor(Color.parseColor("#CBD5E1"))
                        textSize = 11f
                        typeface = Typeface.MONOSPACE
                    }
                    val pCode = TextView(this).apply {
                        val firstLine = preset.code.lines().firstOrNull { it.isNotBlank() } ?: ""
                        text = if (preset.code.contains("\n")) "$firstLine (...)" else firstLine
                        setTextColor(Color.parseColor("#00E5FF"))
                        textSize = 10f
                        typeface = Typeface.MONOSPACE
                    }

                    col.addView(pTitle)
                    col.addView(pDesc)
                    col.addView(pCode)
                    itemCard.addView(col)

                    val btnAddThis = Button(this).apply {
                        text = com.retrosnes.emulator.ui.AppLanguageManager.tr("+ ADD", "+ AÑADIR")
                        setTextColor(Color.WHITE)
                        textSize = 10.5f
                        typeface = Typeface.MONOSPACE
                        setTypeface(typeface, Typeface.BOLD)
                        backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00C853"))
                        setOnClickListener {
                            val newId = System.currentTimeMillis().toString() + "_" + preset.title.hashCode()
                            onAdd(CheatItem(newId, "${preset.title} (${preset.description})", preset.code, true))
                            bDialog?.dismiss()
                        }
                    }
                    itemCard.addView(btnAddThis)
                    listContainer.addView(itemCard)
                }
            }
        }

        // Si el título del juego coincide con algún preset, buscar por su título inicial
        val initialQuery = currentRomTitle.trim().let { title ->
            val clean = title.split("(", "[", "_", "-").firstOrNull()?.trim() ?: title
            if (clean.length >= 3) clean else ""
        }
        renderPresets(initialQuery)

        searchBox.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderPresets(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        scroll.addView(listContainer)
        root.addView(scroll)

        bDialog = AlertDialog.Builder(this)
            .setView(root)
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("CLOSE", "CERRAR"), null)
            .create()
        bDialog?.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        bDialog?.show()
    }

        private fun showRetroAchievementsDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_retroachievements, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setWindowAnimations(R.style.RetroDialogAnimation)

        val btnClose = dialogView.findViewById<TextView>(R.id.btnCloseRa)
        val btnTabOffline = dialogView.findViewById<Button>(R.id.btnTabOffline)
        val btnTabOnline = dialogView.findViewById<Button>(R.id.btnTabOnline)
        val layoutRaAccount = dialogView.findViewById<View>(R.id.layoutRaAccount)
        val layoutRaSearch = dialogView.findViewById<View>(R.id.layoutRaSearch)
        val txtUserStatus = dialogView.findViewById<TextView>(R.id.txtRaUserStatus)
        val btnAccountAction = dialogView.findViewById<Button>(R.id.btnRaAccountAction)
        val layoutProgress = dialogView.findViewById<View>(R.id.layoutRaGameProgress)
        val txtGameName = dialogView.findViewById<TextView>(R.id.txtRaGameName)
        val txtProgressStats = dialogView.findViewById<TextView>(R.id.txtRaProgressStats)
        val progressBar = dialogView.findViewById<ProgressBar>(R.id.progressRaBar)
        val progressLoading = dialogView.findViewById<ProgressBar>(R.id.progressRaLoading)
        val txtNoAchievements = dialogView.findViewById<TextView>(R.id.txtRaNoAchievements)
        val container = dialogView.findViewById<LinearLayout>(R.id.layoutAchievementsContainer)
        val editSearch = dialogView.findViewById<EditText>(R.id.editRaSearchQuery)
        val btnSearch = dialogView.findViewById<Button>(R.id.btnRaSearch)

        var isOnlineTabActive = false

        btnClose.setOnClickListener { dialog.dismiss() }

        fun loadAchievements(customQuery: String? = null) {
            val targetTitle = customQuery ?: currentRomTitle
            if (targetTitle.isBlank() && currentRomUri == null) {
                txtNoAchievements.visibility = View.VISIBLE
                txtNoAchievements.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Load a game or search by name to see its achievements.", "Carga un juego o busca por nombre para ver sus logros.")
                return
            }

            txtGameName.text = targetTitle
            progressLoading.visibility = View.VISIBLE
            txtNoAchievements.visibility = View.GONE
            container.removeAllViews()

            RetroAchievementsManager.fetchGameAchievements(
                this,
                activeConsole,
                currentRomTitle,
                currentRomUri,
                customSearchQuery = customQuery
            ) { info ->
                runOnUiThread {
                    progressLoading.visibility = View.GONE
                    container.removeAllViews()
                    if (info == null || info.achievements.isEmpty()) {
                        txtNoAchievements.visibility = View.VISIBLE
                        txtNoAchievements.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("No achievements found for '$targetTitle' on RetroAchievements.\nTry typing the title in the search box above.", "No se encontraron logros para '$targetTitle' en RetroAchievements.\nPrueba escribiendo el nombre en el buscador de arriba.")
                        layoutProgress.visibility = View.GONE
                    } else {
                        layoutProgress.visibility = View.VISIBLE
                        txtNoAchievements.visibility = View.GONE
                        txtGameName.text = info.gameTitle
                        txtProgressStats.text = "${info.unlockedCount}/${info.totalAchievements} (${info.earnedPoints}/${info.totalPoints} PTS)"
                        progressBar.max = info.totalAchievements
                        progressBar.progress = info.unlockedCount

                        for (ach in info.achievements) {
                            val row = LayoutInflater.from(this).inflate(R.layout.item_achievement, container, false)
                            val imgBadge = row.findViewById<ImageView>(R.id.imgAchBadge)
                            val txtTitle = row.findViewById<TextView>(R.id.txtAchTitle)
                            val txtDesc = row.findViewById<TextView>(R.id.txtAchDescription)
                            val txtPts = row.findViewById<TextView>(R.id.txtAchPoints)
                            val txtStatus = row.findViewById<TextView>(R.id.txtAchStatus)

                            txtTitle.text = ach.title
                            txtDesc.text = ach.description
                            txtPts.text = "+${ach.points} PTS"

                            if (ach.isUnlocked) {
                                txtTitle.setTextColor(Color.parseColor("#FFD700"))
                                txtStatus.setTextColor(Color.parseColor("#00E5FF"))
                                val dateStr = ach.dateUnlocked?.substringBefore(" ") ?: ""
                                txtStatus.text = if (dateStr.isNotBlank()) "✓ DESBLOQUEADO ($dateStr)" else "✓ DESBLOQUEADO"
                                row.setBackgroundColor(Color.parseColor("#1B232E"))
                            } else {
                                txtTitle.setTextColor(Color.WHITE)
                                txtStatus.setTextColor(Color.parseColor("#78909C"))
                                txtStatus.text = "BLOQUEADO"
                                row.setBackgroundColor(Color.parseColor("#14181F"))
                            }

                                                        // Medalla predeterminada inmediata (Zero-Wait sin pantalla negra)
                            val defaultBmp = RetroAchievementsManager.getDefaultBadgeBitmap(ach.isUnlocked)
                            imgBadge.setImageBitmap(defaultBmp)

                            raBadgeExecutor.execute {
                                val bmp = RetroAchievementsManager.getBadgeBitmap(this@MainActivity, ach.badgeName, ach.isUnlocked)
                                if (bmp != null) {
                                    imgBadge.post { imgBadge.setImageBitmap(bmp) }
                                }
                            }

                            row.setOnLongClickListener {
                                if (!ach.isUnlocked) {
                                    AlertDialog.Builder(this@MainActivity)
                                        .setTitle("Desbloqueo Local")
                                        .setMessage(com.retrosnes.emulator.ui.AppLanguageManager.tr("Do you want to mark '${ach.title}' as unlocked offline?", "¿Deseas registrar '${ach.title}' como desbloqueado en modo offline?"))
                                        .setPositiveButton("DESBLOQUEAR") { _, _ ->
                                            RetroAchievementsManager.unlockAchievementOffline(this@MainActivity, info.gameId, ach.id)
                                            binding.touchOverlay.tamagotchiWidget.engine.triggerAchievementAlert(ach.title, ach.points)
                                            binding.touchOverlay.tamagotchiWidget.engine.notifyVictoryDance()
                                            binding.touchOverlay.invalidate()
                                            loadAchievements(customQuery)
                                        }
                                        .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("CANCEL", "CANCELAR"), null)
                                        .show()
                                }
                                true
                            }

                            container.addView(row)
                        }

                        // Botón para reiniciar logros locales (offline) de este juego
                        val density = resources.displayMetrics.density
                        val btnResetOffline = Button(this).apply {
                            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("↺ RESET OFFLINE ACHIEVEMENTS", "↺ REINICIAR LOGROS OFFLINE")
                            setTextColor(Color.parseColor("#FFA726"))
                            textSize = 11.5f
                            typeface = Typeface.MONOSPACE
                            setTypeface(typeface, Typeface.BOLD)
                            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#261D15"))
                            val lp = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply {
                                setMargins(0, (14 * density).toInt(), 0, (8 * density).toInt())
                            }
                            layoutParams = lp
                            setOnClickListener {
                                AlertDialog.Builder(this@MainActivity)
                                    .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Reset Local Achievements", "Reiniciar Logros Locales"))
                                    .setMessage(com.retrosnes.emulator.ui.AppLanguageManager.tr("Are you sure you want to reset offline achievements for this game?\n\nThis clears local progress so you can earn them again.", "¿Estás seguro de que quieres reiniciar los logros offline de este juego?\n\nEsta acción borrará el registro local para que puedas volver a conseguirlos desde cero."))
                                    .setPositiveButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("RESET", "REINICIAR")) { _, _ ->
                                        RetroAchievementsManager.resetOfflineUnlocks(this@MainActivity, info.gameId)
                                        loadAchievements(customQuery)
                                        showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Offline achievements reset for this game", "Logros offline reiniciados para este juego"))
                                    }
                                    .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("CANCEL", "CANCELAR"), null)
                                    .show()
                            }
                        }
                        container.addView(btnResetOffline)
                    }
                }
            }
        }

        fun switchTab(online: Boolean) {
            isOnlineTabActive = online
            if (online) {
                btnTabOnline?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00E5FF"))
                btnTabOnline?.setTextColor(Color.BLACK)
                btnTabOffline?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1F2833"))
                btnTabOffline?.setTextColor(Color.parseColor("#9E9E9E"))
                layoutRaAccount?.visibility = View.VISIBLE
                layoutRaSearch?.visibility = View.VISIBLE
            } else {
                btnTabOffline?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00E5FF"))
                btnTabOffline?.setTextColor(Color.BLACK)
                btnTabOnline?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1F2833"))
                btnTabOnline?.setTextColor(Color.parseColor("#9E9E9E"))
                layoutRaAccount?.visibility = View.GONE
                layoutRaSearch?.visibility = View.GONE
            }
            loadAchievements()
        }

        btnTabOffline?.setOnClickListener { switchTab(false) }
        btnTabOnline?.setOnClickListener { switchTab(true) }

        if (currentRomTitle.isNotBlank()) {
            val cleanDefault = currentRomTitle.replace(Regex("\\(.*\\)|\\[.*\\]"), "").trim()
            editSearch?.setText(cleanDefault)
        }

        btnSearch?.setOnClickListener {
            val query = editSearch?.text?.toString()?.trim() ?: ""
            loadAchievements(customQuery = if (query.isNotBlank()) query else null)
        }

        fun updateAccountHeader() {
            if (RetroAchievementsManager.isConfigured(this)) {
                val user = RetroAchievementsManager.getUsername(this)
                txtUserStatus.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Signed in as: $user", "Conectado como: $user")
                btnAccountAction.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("SIGN OUT", "SALIR")
                btnAccountAction.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EF5350"))
                btnAccountAction.setTextColor(Color.WHITE)
                btnAccountAction.setOnClickListener {
                    AlertDialog.Builder(this)
                        .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Sign Out", "Cerrar sesión"))
                        .setMessage(com.retrosnes.emulator.ui.AppLanguageManager.tr("Are you sure you want to sign out of RetroAchievements?", "¿Estás seguro de que deseas cerrar sesión de RetroAchievements?"))
                        .setPositiveButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("SIGN OUT", "CERRAR SESIÓN")) { _, _ ->
                            RetroAchievementsManager.logout(this)
                            updateAccountHeader()
                            showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Signed out of RetroAchievements", "Sesión cerrada de RetroAchievements"))
                        }
                        .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("CANCEL", "CANCELAR"), null)
                        .show()
                }
            } else {
                txtUserStatus.text = "Conecta tu cuenta para ver tu progreso"
                btnAccountAction.text = "CONECTAR"
                btnAccountAction.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00E5FF"))
                btnAccountAction.setTextColor(Color.BLACK)
                btnAccountAction.setOnClickListener {
                    showRaLoginDialog {
                        updateAccountHeader()
                        loadAchievements()
                    }
                }
            }
        }

        updateAccountHeader()
        loadAchievements()
        dialog.show()
    }

    private fun showRaLoginDialog(onSuccess: () -> Unit) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val density = resources.displayMetrics.density
            setPadding((20 * density).toInt(), (16 * density).toInt(), (20 * density).toInt(), (16 * density).toInt())
            setBackgroundColor(Color.parseColor("#141820"))
        }

        val density = resources.displayMetrics.density
        val txtTitle = TextView(this).apply {
            text = "Conectar a RetroAchievements"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        container.addView(txtTitle)

        val txtDesc = TextView(this).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Enter your username and password (or Web API key) from retroachievements.org to view your achievements:", "Ingresa tu usuario y contraseña (o clave Web API) de retroachievements.org para ver tus logros:")
            setTextColor(Color.parseColor("#9E9E9E"))
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setPadding(0, 0, 0, (14 * density).toInt())
        }
        container.addView(txtDesc)

        val editUser = EditText(this).apply {
            hint = "Usuario (ej: RetroPlayer)"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setSingleLine(true)
            setText(RetroAchievementsManager.getUsername(this@MainActivity))
        }
        container.addView(editUser)

        val editPass = EditText(this).apply {
            hint = com.retrosnes.emulator.ui.AppLanguageManager.tr("Password or Web API Token", "Contraseña o Web API Token")
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        container.addView(editPass)

        AlertDialog.Builder(this)
            .setView(container)
            .setPositiveButton("CONECTAR") { _, _ ->
                val u = editUser.text.toString().trim()
                val p = editPass.text.toString().trim()
                if (u.isNotBlank() && p.isNotBlank()) {
                    showToast("Conectando con RetroAchievements...")
                    RetroAchievementsManager.login(this, u, p) { ok, msg ->
                        runOnUiThread {
                            showToast(msg)
                            if (ok) {
                                onSuccess()
                            }
                        }
                    }
                } else {
                    showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Please enter username and password", "Por favor completa usuario y contraseña"))
                }
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("CANCEL", "CANCELAR"), null)
            .show()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableImmersiveFullscreen()
        val isLand = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        NativeCoreBridge.setIsLandscape(isLand)
        binding.touchOverlay.onOrientationChanged(newConfig.orientation)
        binding.touchOverlay.post {
            binding.touchOverlay.loadLayout()
            binding.touchOverlay.invalidateChassisCache()
            binding.touchOverlay.invalidate()
        }
        binding.glSurface.post {
            binding.glSurface.renderer.updateProjection()
        }
        if (is3dsActive()) {
            scheduleAzaharSurfaceRecreate()
        }
        updateTopBarAppearance(newConfig.orientation)
    }

    private fun updateTopBarAppearance(orientation: Int) {
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            binding.topBar.setBackgroundColor(Color.TRANSPARENT)
            binding.txtGameTitle.visibility = View.GONE
        } else {
            binding.topBar.setBackgroundColor(Color.parseColor("#44101018"))
            binding.txtGameTitle.visibility = View.VISIBLE
        }
        applyAdvancedHudVisibility()
    }

    private fun updateGameplayCutoutBackdrop() {
        val baseDark = Color.parseColor("#0B0E14")
        val themeTint = try {
            binding.touchOverlay.currentTheme.primaryColorInt
        } catch (_: Throwable) {
            baseDark
        }
        val blendedTop = Color.rgb(
            ((Color.red(baseDark) * 0.72f) + (Color.red(themeTint) * 0.28f)).toInt().coerceIn(0, 255),
            ((Color.green(baseDark) * 0.72f) + (Color.green(themeTint) * 0.28f)).toInt().coerceIn(0, 255),
            ((Color.blue(baseDark) * 0.72f) + (Color.blue(themeTint) * 0.28f)).toInt().coerceIn(0, 255)
        )
        val gradient = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(blendedTop, baseDark, baseDark)
        )
        binding.gameplayCutoutBackdrop.background = gradient
    }

    private fun enableImmersiveFullscreen() {
        window.decorView.setBackgroundColor(Color.parseColor("#0B0E14"))
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            val params = window.attributes
            params.layoutInDisplayCutoutMode =
                android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                params.preferredRefreshRate = 60.0f
            }
            window.attributes = params
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun setupControls() {
        gamepadManager = GamepadManager(this)
        gamepadManager.onGamepadStateChanged = { connected ->
            binding.touchOverlay.isGamepadActive = connected
            binding.glSurface.queueEvent {
                binding.glSurface.renderer.isGamepadConnected = connected
            }
        }
        gamepadManager.on4PlayerInputMaskChanged = { p1, p2, p3, p4 ->
            gamepadPad1Mask = p1
            gamepadPad2Mask = p2
            gamepadPad3Mask = p3
            gamepadPad4Mask = p4
            syncInputsToCore()
        }
        gamepadManager.onMultiplayerInputMaskChanged = { p1, p2 ->
            gamepadPad1Mask = p1
            gamepadPad2Mask = p2
            syncInputsToCore()
        }
        gamepadManager.onPlayerAssigned = { playerIndex, deviceName ->
            runOnUiThread {
                showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("$deviceName connected as Player $playerIndex", "$deviceName conectado como Jugador $playerIndex"))
            }
        }
        binding.touchOverlay.onPrimaryScreenTapAt = { _, _, _ -> }
        binding.touchOverlay.onInputChangedListener = { padMask ->
            touchPadMask = padMask
            syncInputsToCore()
        }
        activeAzaharSurface = binding.azaharSurface
        attachAzaharSurfaceCallback(binding.azaharSurface)
        binding.touchOverlay.on3dsTouchListener = { x, y, action ->
            if (activeConsole == ConsoleType.N3DS) {
                com.retrosnes.emulator.core.AzaharRfEngine.sendTouch(x, y, action)
            }
        }
        org.citra.citra_emu.NativeLibrary.onCoreErrorCallback = { error, details ->
            runOnUiThread {
                showToast(getString(R.string.qm_3ds_core_error, details.ifBlank { error?.name ?: "Error" }))
            }
            true
        }
        org.citra.citra_emu.NativeLibrary.onEmulationExitedCallback = { resultCode ->
            if (resultCode != org.citra.citra_emu.NativeLibrary.CoreError.ShutdownRequested.value &&
                resultCode != org.citra.citra_emu.NativeLibrary.CoreError.Success.value
            ) {
                val coreErr = org.citra.citra_emu.NativeLibrary.CoreError.fromInt(resultCode)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        val msg = if (coreErr == org.citra.citra_emu.NativeLibrary.CoreError.ErrorLoaderErrorEncrypted) {
                            getString(R.string.qm_3ds_encrypted_error)
                        } else {
                            getString(R.string.qm_3ds_core_error, coreErr.name)
                        }
                        showToast(msg)
                        azaharRecreateRunnable?.let { binding.gameplayStage.removeCallbacks(it) }
                        azaharRecreateRunnable = null
                        pendingAzaharResumeAfterRecreate = false
                        activeAzaharSurface?.visibility = View.GONE
                        binding.azaharSurface.visibility = View.GONE
                        openComposeLibrary(ConsoleType.N3DS)
                    }
                }
            }
        }
        org.citra.citra_emu.NativeLibrary.onSoftwareKeyboardCallback = { config ->
            show3dsSwkbdBlocking(config)
        }
        binding.touchOverlay.onAnalogStickChangedListener = { x, y ->
            if (activeConsole == ConsoleType.N3DS) {
                com.retrosnes.emulator.core.AzaharRfEngine.sendCirclePad(x, y)
            } else if (activeTouchPlayer == 0) {
                for (p in 0 until 4) NativeCoreBridge.setAnalogStick(p, x, y)
            } else {
                val targetPlayer = (activeTouchPlayer - 1).coerceIn(0, 3)
                NativeCoreBridge.setAnalogStick(targetPlayer, x, y)
            }
        }
        binding.touchOverlay.onRightAnalogStickChangedListener = { x, y ->
            if (activeConsole == ConsoleType.N3DS) {
                com.retrosnes.emulator.core.AzaharRfEngine.sendCStick(x, y)
            } else if (activeTouchPlayer == 0) {
                for (p in 0 until 4) NativeCoreBridge.setRightAnalogStick(p, x, y)
            } else {
                val targetPlayer = (activeTouchPlayer - 1).coerceIn(0, 3)
                NativeCoreBridge.setRightAnalogStick(targetPlayer, x, y)
            }
        }
        binding.touchOverlay.onPsxAnalogModeChanged = { enabled ->
            getAppPreferences().edit().putBoolean("psx_dual_analog", enabled).apply()
            applyPsxControllerDevice(enabled)
            if (composeState.route == ComposeOverlayRoute.QUICK_MENU) {
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            }
        }
        binding.touchOverlay.onPrimaryScreenClicked = {
            if (activeConsole == ConsoleType.GB) {
                NativeCoreBridge.cycleGBPalette()
            }
        }
        binding.touchOverlay.onTamagotchiShortcutClicked = {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    showTamagotchiDialog()
                }
            }
        }
    }

    private var lastSentClientMask = -1

    private fun syncInputsToCore() {
        if (activeConsole == ConsoleType.N3DS) {
            val mask = touchPadMask or gamepadPad1Mask
            com.retrosnes.emulator.core.AzaharRfEngine.sendPadMask(mask)
            return
        }
        if (isWirelessMultiplayer && activeConsole != ConsoleType.GB) {
            if (NetplayManager.currentRole == NetplayManager.Role.CLIENT) {
                val mask = (if (activeTouchPlayer == 2 || activeTouchPlayer == 0) touchPadMask else 0) or gamepadPad1Mask or gamepadPad2Mask
                if (mask != lastSentClientMask) {
                    lastSentClientMask = mask
                    NetplayManager.sendInputMask(mask)
                }
                return
            }
        }

        val touchOrPad1 = if (activeTouchPlayer == 0) (touchPadMask or gamepadPad1Mask) else 0
        val p1 = (if (activeTouchPlayer == 1) touchPadMask else 0) or gamepadPad1Mask or touchOrPad1
        val p2 = if (isWirelessMultiplayer && NetplayManager.currentRole == NetplayManager.Role.HOST && activeConsole != ConsoleType.GB) {
            wirelessRemotePadMask
        } else {
            (if (activeTouchPlayer == 2) touchPadMask else 0) or gamepadPad2Mask or touchOrPad1
        }
        val p3 = (if (activeTouchPlayer == 3) touchPadMask else 0) or gamepadPad3Mask or touchOrPad1
        val p4 = (if (activeTouchPlayer == 4) touchPadMask else 0) or gamepadPad4Mask or touchOrPad1

        NativeCoreBridge.stepFrame(p1, p2, p3, p4)
        val activeRumble = NativeCoreBridge.getActiveRumbleStrength()
        val pendingRumble = NativeCoreBridge.pullRumbleStrength()
        triggerCartridgeRumble(if (activeRumble > 0) activeRumble else pendingRumble)
    }

    private fun setupTopBar() {
        binding.btnMenu.setOnClickListener { openComposeQuickMenu() }
        binding.btnLibrary.setOnClickListener {
            openComposeLibrary(null)
        }

        binding.btnPlayerSwitch.setOnClickListener {
            val isLink = NativeCoreBridge.isLinkActive()
            val linkCount = if (isLink) NativeCoreBridge.getLinkPlayerCount() else 2
            val is4PConsole = (activeConsole == ConsoleType.N64 )

            if (isLink && linkCount == 4 && activeConsole == ConsoleType.GBA) {
                activeTouchPlayer = when (activeTouchPlayer) {
                    1 -> 2
                    2 -> 3
                    3 -> 4
                    4 -> 0
                    else -> 1
                }
                val targetIndex = if (activeTouchPlayer == 0) 0 else activeTouchPlayer - 1
                NativeCoreBridge.setLinkFocusedPlayer(targetIndex)
                NativeCoreBridge.setActiveScreen(targetIndex)
            } else if (isLink) {
                activeTouchPlayer = when (activeTouchPlayer) {
                    1 -> 2
                    2 -> 0
                    else -> 1
                }
            } else if (is4PConsole) {
                activeTouchPlayer = when (activeTouchPlayer) {
                    1 -> 2
                    2 -> 3
                    3 -> 4
                    4 -> 0
                    else -> 1
                }
            } else {
                activeTouchPlayer = if (activeTouchPlayer == 1) 2 else 1
            }
            binding.touchOverlay.activeTouchPlayer = activeTouchPlayer
            if (activeConsole == ConsoleType.GB || (activeConsole == ConsoleType.GBA && linkCount != 4)) {
                val screenIdx = if (activeTouchPlayer == 2) 1 else 0
                NativeCoreBridge.setActiveScreen(screenIdx)
                NativeCoreBridge.setLinkFocusedPlayer(screenIdx)
            }
            if (binding.touchOverlay.isHapticsOn) {
                binding.touchOverlay.triggerHaptic()
            }
            updatePlayerSwitchBadgeAppearance()
            syncInputsToCore()
        }
        updatePlayerSwitchBadgeAppearance()

        binding.btnFastForward.setOnClickListener {
            cycleFastForwardMultiplier()
        }
        binding.txtSpeedBadge.setOnClickListener {
            cycleFastForwardMultiplier()
        }

        binding.btnQuickSave.setOnClickListener {
            if (is3dsActive()) {
                com.retrosnes.emulator.core.AzaharRfEngine.saveState(0)
                binding.touchOverlay.tamagotchiWidget.engine.notifySaveState()
                showToast(getString(R.string.notice_state_saved_slot, 1))
            } else if (currentRomCRC32 != 0L && NativeCoreBridge.isRomLoaded()) {
                CartridgeManager.quickSaveState(this, currentRomCRC32, 0)
                binding.touchOverlay.tamagotchiWidget.engine.notifySaveState()
                binding.touchOverlay.invalidate()
            }
        }

        binding.btnQuickLoad.setOnClickListener {
            if (is3dsActive()) {
                com.retrosnes.emulator.core.AzaharRfEngine.loadState(0)
                binding.touchOverlay.tamagotchiWidget.engine.notifyLoadState()
                showToast(getString(R.string.notice_state_loaded_slot, 1))
            } else if (currentRomCRC32 != 0L && NativeCoreBridge.isRomLoaded()) {
                CartridgeManager.quickLoadState(this, currentRomCRC32, 0)
                binding.touchOverlay.tamagotchiWidget.engine.notifyLoadState()
                binding.touchOverlay.invalidate()
            }
        }
    }

    private fun setupEditorBanner() {
        binding.touchOverlay.onControlSelectionChanged = { name, scale, alpha ->
            if (name != null) {
                binding.txtSelectedControl.text = "$name ($scale%)"
            } else {
                binding.txtSelectedControl.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Tap a button to edit it", "Toca un botón para editarlo")
            }
        }

        binding.btnSizeMinus.setOnClickListener { binding.touchOverlay.adjustSelectedSize(-0.06f) }
        binding.btnSizePlus.setOnClickListener { binding.touchOverlay.adjustSelectedSize(0.06f) }
        binding.btnAlphaMinus.setOnClickListener { binding.touchOverlay.adjustSelectedAlpha(-0.10f) }
        binding.btnAlphaPlus.setOnClickListener { binding.touchOverlay.adjustSelectedAlpha(0.10f) }

        binding.btnToggleAnalogEditor.setOnClickListener {
            binding.touchOverlay.saveLayout()
            binding.touchOverlay.isPsxDualAnalogActive = !binding.touchOverlay.isPsxDualAnalogActive
            updateAnalogEditorButtonState()
            val modeName = if (binding.touchOverlay.isPsxDualAnalogActive) com.retrosnes.emulator.ui.AppLanguageManager.tr("DualShock Analog (Sticks + D-Pad)", "DualShock Analógico (Sticks + Cruceta)") else com.retrosnes.emulator.ui.AppLanguageManager.tr("Classic Digital (D-Pad)", "Digital Clásico (Cruceta)")
            showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Editing layout: $modeName", "Editando diseño: $modeName"))
        }

        binding.btnResetLayout.setOnClickListener {
            binding.touchOverlay.resetLayout()
        }

        val btnAddSticker = binding.root.findViewById<View>(R.id.btnAddStickerToLayout)
        btnAddSticker?.visibility = View.VISIBLE
        btnAddSticker?.setOnClickListener {
            selectGamepadStickerLauncher.launch("image/*")
        }

        binding.btnSaveLayout.setOnClickListener {
            binding.touchOverlay.saveLayout()
            binding.touchOverlay.isEditMode = false
            binding.editorBanner.visibility = View.GONE
            binding.topBar.visibility = View.VISIBLE
            resumeEmulation()
            enableImmersiveFullscreen()
        }
    }

    private fun updateAnalogEditorButtonState() {
        val isPsx = (activeConsole == ConsoleType.PSX)
        binding.btnToggleAnalogEditor.visibility = if (isPsx) View.VISIBLE else View.GONE
        if (isPsx) {
            val isAnalog = binding.touchOverlay.isPsxDualAnalogActive
            binding.btnToggleAnalogEditor.text = if (isAnalog) "DUALSHOCK" else "DIGITAL"
            binding.btnToggleAnalogEditor.backgroundTintList = ColorStateList.valueOf(
                if (isAnalog) Color.parseColor("#FF1744") else Color.parseColor("#424242")
            )
        }
    }

    private fun captureCoverIfMissing() {
        val crc = currentRomCRC32
        val title = currentRomTitle
        val console = runningRomConsole ?: activeConsole
        if (crc == 0L && title.isBlank()) return
        if (!NativeCoreBridge.isRomLoaded()) return

        backgroundIoExecutor.execute {
            try {
                val isN64 = console == ConsoleType.N64
                val prefs = getAppPreferences()
                val n64Key = if (crc != 0L) "n64_cover_captured_${crc}" else "n64_cover_captured_${CartridgeManager.sanitizeKey(title)}"
                val alreadyCapturedN64 = prefs.getBoolean(n64Key, false)

                val shouldCapture = if (isN64) {
                    !alreadyCapturedN64
                } else {
                    !CartridgeManager.hasCover(this@MainActivity, crc, title)
                }

                if (shouldCapture) {
                    val cw = NativeCoreBridge.getVideoWidth().coerceIn(160, 1024)
                    val ch = NativeCoreBridge.getVideoHeight().coerceIn(144, 1024)
                    val pixels = IntArray(cw * ch)
                    if (NativeCoreBridge.getFramePixels(pixels) && NativeCoreBridge.hasVisualContent()) {
                        val quality = CartridgeManager.evaluateFrameQuality(pixels, cw, ch)
                        if (quality > 0.05f) {
                            val saved = CartridgeManager.saveCoverFromPixels(this@MainActivity, crc, title, pixels, cw, ch)
                            if (saved && isN64) {
                                prefs.edit().putBoolean(n64Key, true).apply()
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        updateMiniCartridgeIcon()
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    private fun pauseEmulation() {
        PlaytimeManager.onGamePaused(this)
        captureCoverIfMissing()
        cancelContinuousRumble()
        if (is3dsActive()) {
            com.retrosnes.emulator.core.AzaharRfEngine.pause()
            CartridgeManager.sync3dsSavesToExternalAsync(this)
        }
        if (activeConsole == ConsoleType.PSP) {
            CartridgeManager.syncPspSavesToExternalAsync(this)
        }
        binding.glSurface.renderer.isEmulationPaused = true
        audioDriver.pause()
        if (NativeCoreBridge.isLinkActive()) {
            NativeCoreBridge.setLinkEmulationPaused(true)
        }
        binding.touchOverlay.tamagotchiWidget.engine.notifyGamePaused(true)
        binding.touchOverlay.invalidate()
    }

    private fun resumeEmulation() {
        PlaytimeManager.onGameResumed()
        if (is3dsActive()) {
            binding.glSurface.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
            com.retrosnes.emulator.core.AzaharRfEngine.resume()
            binding.touchOverlay.tamagotchiWidget.engine.notifyGamePaused(false)
            binding.touchOverlay.invalidate()
            return
        }
        if (NativeCoreBridge.isLinkActive()) {
            NativeCoreBridge.setLinkEmulationPaused(false)
        }
        audioDriver.resume()
        binding.glSurface.renderer.isEmulationPaused = false
        binding.glSurface.renderMode = android.opengl.GLSurfaceView.RENDERMODE_CONTINUOUSLY
        binding.touchOverlay.tamagotchiWidget.engine.notifyGamePaused(false)
        binding.touchOverlay.invalidate()
    }

    private fun resetCurrentGame() {
        if (is3dsActive()) {
            com.retrosnes.emulator.core.AzaharRfEngine.restartCurrentGame(this)
            binding.touchOverlay.tamagotchiWidget.engine.notifyGameReset()
            binding.touchOverlay.invalidate()
            return
        }
        if (currentRomCRC32 == 0L || !NativeCoreBridge.isRomLoaded()) {
            return
        }
        pauseEmulation()
        if (NativeCoreBridge.isLinkActive()) {
            stopLinkCableSession(silent = true, andResume = false)
        }
        NativeCoreBridge.resetCore()
        CheatsManager.applyCheats(this, activeConsole, currentRomCRC32)
        val rate = NativeCoreBridge.getAudioSampleRate()
        val effectiveRate = if (rate in 8000..96000) rate else activeConsole.defaultSampleRate
        audioDriver.restart(effectiveRate)
        resumeEmulation()
        binding.touchOverlay.tamagotchiWidget.engine.notifyGameReset()
        binding.touchOverlay.invalidate()
    }

    private fun toggleLinkCableSession() {
        if (isWirelessMultiplayer) {
            stopWirelessSession(com.retrosnes.emulator.ui.AppLanguageManager.tr("Wireless Link Cable ended.", "Cable Link Inalámbrico finalizado."))
        } else if (NativeCoreBridge.isLinkActive()) {
            stopLinkCableSession()
        } else {
            showLinkCableSelectionDialog()
        }
    }

    private fun showLinkCableSelectionDialog() {
        if (currentRomUri == null || currentRomCRC32 == 0L || !NativeCoreBridge.isRomLoaded()) {
            return
        }

        val dialogView = layoutInflater.inflate(R.layout.dialog_link_selection, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setWindowAnimations(R.style.RetroDialogAnimation)

        dialogView.findViewById<TextView>(R.id.txtLinkDialogTitle)?.text =
            com.retrosnes.emulator.ui.AppLanguageManager.tr("Link Cable (${activeConsole.displayName})", "Conexión Cable Link (${activeConsole.displayName})")

        val imgCartridge = dialogView.findViewById<ImageView>(R.id.imgLinkSameGameCartridge)
        if (activeConsole == ConsoleType.GBA) {
            imgCartridge?.setImageResource(R.drawable.cartridge_gba_default)
        } else if (activeConsole == ConsoleType.NDS) {
            imgCartridge?.setImageResource(R.drawable.cartridge_nds_default)
        } else {
            imgCartridge?.setImageResource(R.drawable.cartridge_gb_default)
        }



        dialogView.findViewById<View>(R.id.cardLinkSameGame)?.setOnClickListener {
            dialog.dismiss()
            if (activeConsole == ConsoleType.NDS) {
                NativeCoreBridge.setMpProfile(1)
            }
            if (activeConsole == ConsoleType.GBA) {
                val opts = if (com.retrosnes.emulator.ui.AppLanguageManager.isSpanishActive()) arrayOf("2 Jugadores (1 Pantalla Principal + 1 Mini Pantalla)", "4 Jugadores (1 Pantalla Principal + 3 Mini Pantallas)") else arrayOf("2 Players (1 Main Screen + 1 Mini Screen)", "4 Players (1 Main Screen + 3 Mini Screens)")
                AlertDialog.Builder(this)
                    .setTitle("Modalidad Cable Link GBA")
                    .setItems(opts) { _, which ->
                        val count = if (which == 1) 4 else 2
                        NativeCoreBridge.setLinkPlayerCount(count)
                        NativeCoreBridge.setLinkFocusedPlayer(0)
                        activeTouchPlayer = 1
                        binding.touchOverlay.activeTouchPlayer = 1
                        startLinkSameGame()
                    }
                    .show()
            } else {
                NativeCoreBridge.setLinkPlayerCount(2)
                startLinkSameGame()
            }
        }

        dialogView.findViewById<View>(R.id.cardLinkOtherGame)?.setOnClickListener {
            dialog.dismiss()
            if (activeConsole == ConsoleType.NDS) {
                NativeCoreBridge.setMpProfile(1)
            }
            showCartridgeLibrary(showShelfDirectly = true, isPlayer2SelectionMode = true)
        }

        dialogView.findViewById<View>(R.id.cardLinkWireless)?.setOnClickListener {
            dialog.dismiss()
            showNetplayRoomDialog(activeConsole)
        }

        dialogView.findViewById<View>(R.id.btnCancelLinkDialog)?.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun startLinkSameGame() {
        val uri = currentRomUri ?: return
        startLinkWithUri(uri, isSameGameClone = true)
    }

    private fun ensureGambatteCoreForGbLinkSync() {
        if (activeConsole != ConsoleType.GB || !isGbUsingMgbaCore) return
        val uri = currentRomUri ?: return
        try {
            if (currentRomCRC32 != 0L && currentRomTitle.isNotBlank() && NativeCoreBridge.isRomLoaded()) {
                CartridgeManager.autoSaveSRAM(this, ConsoleType.GB, currentRomTitle, currentRomCRC32, currentRomFileName)
            }
            val rawBytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return
            val rawFilename = getFileNameFromUri(uri)
            val (romBytes, effName) = extractRomBytesAndName(rawBytes, rawFilename)
            if (CoreManager.prepareGbCore(this, useMgba = false)) {
                if (NativeCoreBridge.loadRom(romBytes, effName, ConsoleType.GB.id)) {
                    val saveFile = CartridgeManager.getSaveFile(this, currentRomTitle, currentRomCRC32, currentRomFileName)
                    CartridgeManager.autoLoadSRAM(this, ConsoleType.GB, currentRomTitle, currentRomCRC32, currentRomFileName)
                    NativeCoreBridge.setSramSavePath(saveFile.absolutePath)
                    isGbUsingMgbaCore = false
                    Log.i("MainActivity", "Switched GB core from mGBA to Gambatte for Link Cable multiplayer")
                }
            }
        } catch (e: Exception) {
            Log.e("MainActivity", "ensureGambatteCoreForGbLinkSync failed: ${e.message}")
        }
    }

    private fun ensureGambatteCoreForGbLinkAsync(onReady: () -> Unit) {
        if (activeConsole != ConsoleType.GB || !isGbUsingMgbaCore) {
            onReady()
            return
        }
        backgroundIoExecutor.execute {
            ensureGambatteCoreForGbLinkSync()
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    onReady()
                }
            }
        }
    }

    private fun startLinkWithUri(uri: Uri, isSameGameClone: Boolean, preferredTitle: String? = null) {
        if (activeConsole == ConsoleType.GB && isGbPrinterEnabled) {
            isGbPrinterEnabled = false
            getAppPreferences().edit().putBoolean("gb_printer_enabled", false).apply()
            NativeCoreBridge.setGbPrinterEnabled(false)
        }
        pauseEmulation()
        NativeCoreBridge.setIsLandscape(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        if (activeConsole == ConsoleType.NDS) {
            NativeCoreBridge.setMpProfile(1)
        }
        showToast("Conectando Cable Link...")
        Thread({
            try {
                if (NativeCoreBridge.isLinkActive()) {
                    stopLinkCableSessionInternal()
                }
                if (currentRomCRC32 != 0L && currentRomTitle.isNotBlank()) {
                    CartridgeManager.autoSaveSRAM(this, activeConsole, currentRomTitle, currentRomCRC32, currentRomFileName)
                }

                val rawFilename = getFileNameFromUri(uri)
                val inputStream: InputStream? = contentResolver.openInputStream(uri)
                val rawBytes = inputStream?.readBytes()
                inputStream?.close()

                if (rawBytes == null || rawBytes.isEmpty()) {
                    runOnUiThread { resumeEmulation() }
                    return@Thread
                }

                val (romBytes, effectiveFilename) = extractRomBytesAndName(rawBytes, rawFilename)
                val p2CorePath = if (activeConsole == ConsoleType.GBA) {
                    if (!CoreManager.hasSplitscreenCore(this)) {
                        runOnUiThread {
                            showToast(getString(R.string.gba_link_64bit_only))
                            resumeEmulation()
                        }
                        return@Thread
                    }
                    CoreManager.getSplitscreenCorePath(this)
                } else {
                    if (activeConsole == ConsoleType.GB) {
                        ensureGambatteCoreForGbLinkSync()
                    }
                    CoreManager.getLinkP2CorePath(this, activeConsole)
                }

                val p2RomBaseName = effectiveFilename.substringBeforeLast(".")
                val p2Title = if (!preferredTitle.isNullOrBlank()) preferredTitle else {
                    p2RomBaseName
                        .replace("_", " ")
                        .replace(Regex("\\[.*?\\]|\\(.*?\\)"), "")
                        .trim()
                }
                val crcCalc = java.util.zip.CRC32()
                crcCalc.update(romBytes)
                val p2Crc = crcCalc.value

                val p1SaveFile = CartridgeManager.getSaveFile(this, currentRomTitle, currentRomCRC32, currentRomFileName)
                CartridgeManager.syncSaveFromExternalStorage(this, activeConsole, currentRomTitle, p1SaveFile, currentRomFileName)
                val p1SavePath = p1SaveFile.absolutePath

                val candidateP2Save = CartridgeManager.getSaveFile(this, p2Title, p2Crc, p2RomBaseName)

                val isLiterallySameGame = isSameGameClone ||
                        (currentRomUri != null && uri == currentRomUri) ||
                        (p1SaveFile.absolutePath == candidateP2Save.absolutePath)

                val p2SavePath: String
                val p3SavePath: String
                val p4SavePath: String
                if (isLiterallySameGame) {
                    p2SavePath = CartridgeManager.preparePlayerClonedSave(this, activeConsole, currentRomTitle, currentRomCRC32, currentRomFileName, 2).absolutePath
                    p3SavePath = CartridgeManager.preparePlayerClonedSave(this, activeConsole, currentRomTitle, currentRomCRC32, currentRomFileName, 3).absolutePath
                    p4SavePath = CartridgeManager.preparePlayerClonedSave(this, activeConsole, currentRomTitle, currentRomCRC32, currentRomFileName, 4).absolutePath
                } else {
                    CartridgeManager.syncSaveFromExternalStorage(this, activeConsole, p2Title, candidateP2Save, p2RomBaseName)
                    p2SavePath = candidateP2Save.absolutePath
                    p3SavePath = ""
                    p4SavePath = ""
                }

                val success = NativeCoreBridge.startLinkSession(
                    p2CoreLibPath = p2CorePath,
                    p2RomBytes = romBytes,
                    filename = effectiveFilename,
                    systemName = activeConsole.id,
                    p1SavePath = p1SavePath,
                    p2SavePath = p2SavePath,
                    p3SavePath = p3SavePath,
                    p4SavePath = p4SavePath
                )

                runOnUiThread {
                    if (success) {
                        applyFastForwardMultiplier(1)
                        this.isP2SameGameClone = isLiterallySameGame
                        this.p2RomUri = uri
                        if (isLiterallySameGame) {
                            this.p2RomTitle = currentRomTitle
                            this.p2RomFileName = currentRomFileName
                            this.p2RomCRC32 = currentRomCRC32
                        } else {
                            this.p2RomTitle = p2Title
                            this.p2RomFileName = p2RomBaseName
                            this.p2RomCRC32 = p2Crc
                        }

                        isWirelessMultiplayer = false
                        binding.glSurface.renderer.isWirelessLinkMode = false
                        binding.glSurface.renderer.isRemoteClientMode = false
                        binding.touchOverlay.isWirelessLinkMode = false
                        NativeCoreBridge.setWirelessMode(false)

                        activeTouchPlayer = if (activeConsole == ConsoleType.NDS) 0 else 1
                        binding.touchOverlay.activeTouchPlayer = activeTouchPlayer
                        if (activeConsole != ConsoleType.NDS) {
                            NativeCoreBridge.setActiveScreen(0)
                        }
                        updatePlayerSwitchBadgeAppearance()
                        syncInputsToCore()
                        binding.touchOverlay.tamagotchiWidget.engine.notifyLinkCable(true)
                        resumeEmulation()

                        binding.glSurface.queueEvent {
                            binding.glSurface.renderer.updateProjection()
                        }
                    } else {
                        resumeEmulation()
                    }
                }
            } catch (e: Exception) {
                Log.e("MainActivity", "Error starting link session", e)
                runOnUiThread { resumeEmulation() }
            }
        }, "SFEMU-LinkLoader").start()
    }

    private fun stopLinkCableSessionInternal() {
        if (!NativeCoreBridge.isLinkActive()) return
        try {
            if (currentRomCRC32 != 0L && currentRomTitle.isNotBlank()) {
                CartridgeManager.autoSaveSRAM(this, activeConsole, currentRomTitle, currentRomCRC32, currentRomFileName)
            }
            if (!isP2SameGameClone && p2RomTitle.isNotBlank()) {
                val p2File = CartridgeManager.getSaveFile(this, p2RomTitle, p2RomCRC32, p2RomFileName)
                val ok = NativeCoreBridge.saveP2SRAM(p2File.absolutePath)
                if (ok && CartridgeManager.isMeaningfulSaveFile(p2File)) {
                    CartridgeManager.syncSaveToExternalStorageAsync(this, activeConsole, p2RomTitle, p2File, p2RomFileName)
                }
            }
            NativeCoreBridge.stopLinkSession()
            if (isP2SameGameClone) {
                CartridgeManager.cleanupPlayerTempSaves(this, currentRomTitle, currentRomFileName)
            }
            runOnUiThread {
                binding.touchOverlay.tamagotchiWidget.engine.notifyLinkCable(false)
            }
            if (currentRomCRC32 != 0L && currentRomTitle.isNotBlank()) {
                val p1File = CartridgeManager.getSaveFile(this, currentRomTitle, currentRomCRC32, currentRomFileName)
                if (p1File.exists() && p1File.length() > 0) {
                    NativeCoreBridge.loadSRAM(p1File.absolutePath)
                }
                NativeCoreBridge.setSramSavePath(p1File.absolutePath)
            }
        } catch (e: Exception) {
            Log.e("MainActivity", "Error in stopLinkCableSessionInternal", e)
        }
    }

    private fun stopLinkCableSession(silent: Boolean = false, andResume: Boolean = true) {
        if (!NativeCoreBridge.isLinkActive()) return
        pauseEmulation()
        Thread({
            stopLinkCableSessionInternal()
            runOnUiThread {
                isP2SameGameClone = false
                p2RomCRC32 = 0L
                p2RomTitle = ""
                p2RomFileName = ""
                p2RomUri = null
                activeTouchPlayer = 1
                binding.touchOverlay.activeTouchPlayer = 1
                NativeCoreBridge.setActiveScreen(0)
                updatePlayerSwitchBadgeAppearance()
                syncInputsToCore()
                binding.touchOverlay.tamagotchiWidget.engine.notifyLinkCable(false)
                binding.glSurface.queueEvent {
                    binding.glSurface.renderer.updateProjection()
                }
                val rate = NativeCoreBridge.getAudioSampleRate()
                val effectiveRate = if (rate in 8000..96000) rate else activeConsole.defaultSampleRate
                audioDriver.restart(effectiveRate)
                if (andResume) {
                    resumeEmulation()
                }
            }
        }, "SFEMU-LinkStop").start()
    }

    private fun showNetplayRoomDialog(console: ConsoleType) {
        pauseEmulation()
        val dialogView = layoutInflater.inflate(R.layout.dialog_netplay_room, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setWindowAnimations(R.style.RetroDialogAnimation)

        val tabCreate = dialogView.findViewById<TextView>(R.id.tabCreateRoom)
        val tabJoin = dialogView.findViewById<TextView>(R.id.tabJoinRoom)
        val panelCreate = dialogView.findViewById<View>(R.id.panelCreateRoom)
        val panelJoin = dialogView.findViewById<View>(R.id.panelJoinRoom)

        val txtPin = dialogView.findViewById<TextView>(R.id.txtHostPinCode)
        val txtHostStatus = dialogView.findViewById<TextView>(R.id.txtHostStatus)
        val btnCancelHost = dialogView.findViewById<View>(R.id.btnCancelHost)

        val editPin = dialogView.findViewById<EditText>(R.id.editClientPin)
        val txtClientStatus = dialogView.findViewById<TextView>(R.id.txtClientStatus)
        val btnConnectClient = dialogView.findViewById<Button>(R.id.btnConnectClient)
        val btnCancelClient = dialogView.findViewById<View>(R.id.btnCancelClient)
        val btnClose = dialogView.findViewById<View>(R.id.btnNetplayClose)

        val generatedPin = NetplayManager.generatePin()
        val formattedPin = "${generatedPin[0]}  ${generatedPin[1]}  ${generatedPin[2]}  ${generatedPin[3]}"
        txtPin.text = formattedPin

        fun selectTab(isCreate: Boolean) {
            if (isCreate) {
                tabCreate.setBackgroundResource(R.drawable.bg_link_option_card)
                tabCreate.setTextColor(Color.parseColor("#00E5FF"))
                tabJoin.setBackgroundColor(Color.TRANSPARENT)
                tabJoin.setTextColor(Color.parseColor("#88FFFFFF"))
                panelCreate.visibility = View.VISIBLE
                panelJoin.visibility = View.GONE

                if (!NativeCoreBridge.isRomLoaded()) {
                    NetplayManager.disconnect()
                    txtHostStatus.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Load a game first to host a room, or tap 'Join Room' to play as a guest without a ROM.", "Carga un juego primero para crear sala como Anfitrión, o toca 'Unirse a Sala' para jugar como Invitado sin ROM.")
                    txtHostStatus.setTextColor(Color.parseColor("#FFD740"))
                    return
                }

                val romTitle = if (currentRomTitle.isNotBlank()) currentRomTitle else "Juego"
                NetplayManager.createRoom(
                    pin = generatedPin,
                    console = console.name,
                    romTitle = romTitle,
                    onWaiting = {
                        txtHostStatus.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("● Waiting for Player 2 on Wi-Fi (PIN: $generatedPin)...", "● Esperando al Jugador 2 en la red Wi-Fi (PIN: $generatedPin)...")
                        txtHostStatus.setTextColor(Color.parseColor("#00E676"))
                    },
                    onError = { err ->
                        txtHostStatus.text = err
                        txtHostStatus.setTextColor(Color.parseColor("#FF5252"))
                    }
                )
            } else {
                tabJoin.setBackgroundResource(R.drawable.bg_link_option_card)
                tabJoin.setTextColor(Color.parseColor("#00E5FF"))
                tabCreate.setBackgroundColor(Color.TRANSPARENT)
                tabCreate.setTextColor(Color.parseColor("#88FFFFFF"))
                panelCreate.visibility = View.GONE
                panelJoin.visibility = View.VISIBLE

                NetplayManager.disconnect()
            }
        }

        tabCreate.setOnClickListener { selectTab(true) }
        tabJoin.setOnClickListener { selectTab(false) }

        btnCancelHost.setOnClickListener {
            NetplayManager.disconnect()
            dialog.dismiss()
        }

        btnConnectClient.setOnClickListener {
            val pin = editPin.text.toString().trim()
            if (pin.length != 4) {
                txtClientStatus.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Please enter a valid 4-digit PIN.", "Por favor ingresa un PIN válido de 4 dígitos.")
                txtClientStatus.setTextColor(Color.parseColor("#FF5252"))
                return@setOnClickListener
            }

            if (console == ConsoleType.GB && currentRomUri == null) {
                txtClientStatus.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Select your ${console.displayName} cartridge first to link.", "Selecciona primero tu cartucho de ${console.displayName} para enlazar.")
                txtClientStatus.setTextColor(Color.parseColor("#FF5252"))
                dialog.dismiss()
                showCartridgeLibrary(showShelfDirectly = true, isPlayer2SelectionMode = false)
                return@setOnClickListener
            }

            btnConnectClient.isEnabled = false
            txtClientStatus.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Searching for host with PIN $pin on local network...", "Buscando anfitrión con PIN $pin en la red local...")
            txtClientStatus.setTextColor(Color.parseColor("#00E5FF"))

            NetplayManager.joinRoom(
                pin = pin,
                onConnecting = {
                    txtClientStatus.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Connecting to Host...", "Conectando al Anfitrión...")
                },
                onConnected = { hostInfo ->
                    runOnUiThread {
                        val targetConsole = NetplayManager.discoveredHostConsole?.let {
                            runCatching { ConsoleType.valueOf(it) }.getOrNull()
                        } ?: console
                        if (targetConsole == ConsoleType.GB && currentRomUri == null) {
                            NetplayManager.disconnect()
                            dialog.dismiss()
                            showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Select your ${targetConsole.displayName} cartridge first to link.", "Selecciona primero tu cartucho de ${targetConsole.displayName} para enlazar."))
                            activeConsole = targetConsole
                            showCartridgeLibrary(showShelfDirectly = true, isPlayer2SelectionMode = false)
                        } else {
                            dialog.dismiss()
                            startWirelessClientSession(targetConsole)
                        }
                    }
                },
                onError = { err ->
                    runOnUiThread {
                        btnConnectClient.isEnabled = true
                        txtClientStatus.text = err
                        txtClientStatus.setTextColor(Color.parseColor("#FF5252"))
                    }
                }
            )
        }

        btnCancelClient.setOnClickListener {
            NetplayManager.disconnect()
            dialog.dismiss()
        }

        btnClose.setOnClickListener {
            NetplayManager.disconnect()
            dialog.dismiss()
        }

        dialog.setOnDismissListener {
            if (!isWirelessMultiplayer) {
                resumeEmulation()
            }
        }

        NetplayManager.onClientJoined = { clientInfo ->
            runOnUiThread {
                dialog.dismiss()
                startWirelessHostSession(console)
            }
        }

        dialog.show()
        ResponsiveDialogHelper.applyWindowBounds(dialog, this, maxWidthDp = 460f, maxHeightRatio = 0.90f)
        selectTab(NativeCoreBridge.isRomLoaded())
    }

    private fun getWirelessIsolatedP2SaveFile(): java.io.File {
        return java.io.File(cacheDir, "wireless_p2_isolated.sav")
    }

    private fun startWirelessHostSession(console: ConsoleType) {
        isWirelessMultiplayer = true
        binding.touchOverlay.visibility = View.VISIBLE
        binding.glSurface.renderer.isWirelessLinkMode = true
        binding.touchOverlay.isWirelessLinkMode = true
        activeTouchPlayer = 1
        binding.touchOverlay.activeTouchPlayer = 1
        NativeCoreBridge.setActiveScreen(0)
        updatePlayerSwitchBadgeAppearance()

        if (console == ConsoleType.GB) {
            isGbPrinterEnabled = false
            getAppPreferences().edit().putBoolean("gb_printer_enabled", false).apply()
            NativeCoreBridge.setGbPrinterEnabled(false)
            ensureGambatteCoreForGbLinkAsync {
                // GB: P2P nativo sobre Wi-Fi en puerto 56400 (ambos teléfonos corren su propia ROM y su propio save aislado)
                NativeCoreBridge.reloadGbCoreForWireless(1, "")
                val localIp = NetplayManager.getLocalWifiIp()
                NetplayManager.sendGbReady(localIp)

                NetplayManager.onSessionEnded = { reason ->
                    runOnUiThread {
                        stopWirelessSession(reason)
                    }
                }

                resumeEmulation()
                showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Player 2 connected! GB Link Cable synced in real time at 60 FPS.", "¡Jugador 2 conectado! Cable Link GB enlazado en tiempo real a 60 FPS."))
            }
            return
        }

        // Aislar por completo el archivo .sav de P2 en el Host para que NUNCA use ni sobrescriba el save de P1
        val isolatedP2Save = getWirelessIsolatedP2SaveFile()
        if (isolatedP2Save.exists()) {
            isolatedP2Save.delete()
        }

        setupHostStreaming(console)

        NetplayManager.onRemoteInputReceived = { p2Mask ->
            wirelessRemotePadMask = p2Mask
            syncInputsToCore()
        }

        NetplayManager.onSaveDataReceived = { saveBytes ->
            runOnUiThread {
                gbaCloneFallbackRunnable?.let {
                    binding.root.removeCallbacks(it)
                    gbaCloneFallbackRunnable = null
                }
                try {
                    isolatedP2Save.parentFile?.mkdirs()
                    isolatedP2Save.writeBytes(saveBytes)
                    if (NativeCoreBridge.isLinkActive()) {
                        NativeCoreBridge.loadP2SRAM(isolatedP2Save.absolutePath)
                    }
                    Log.i("MainActivity", "Host loaded isolated P2 save from Client (${saveBytes.size} bytes)")
                } catch (e: Exception) {
                    Log.e("MainActivity", "Error applying Client P2 save on Host: ${e.message}")
                }
            }
        }

        NetplayManager.onRomDataReceived = { romName, romBytes ->
            runOnUiThread {
                gbaCloneFallbackRunnable?.let {
                    binding.root.removeCallbacks(it)
                    gbaCloneFallbackRunnable = null
                }
            }
            Log.i("MainActivity", "Host received ROM from Client: $romName (${romBytes.size} bytes)")
            val existingClientSave = if (isolatedP2Save.exists() && isolatedP2Save.length() > 0) isolatedP2Save.readBytes() else null
            startLinkWithBytes(romBytes, romName, p2SaveBytes = existingClientSave, keepWirelessFlags = true)
        }

        // Si es GBA o NDS y no ha llegado la ROM del cliente tras una breve espera, iniciar como clon
        if ((console == ConsoleType.GBA || console == ConsoleType.NDS) && !NativeCoreBridge.isLinkActive()) {
            val fallback = Runnable {
                if (isWirelessMultiplayer && !NativeCoreBridge.isLinkActive()) {
                    val uri = currentRomUri
                    if (uri != null) {
                        Thread({
                            try {
                                if (!isWirelessMultiplayer || NativeCoreBridge.isLinkActive()) return@Thread
                                val rawName = getFileNameFromUri(uri)
                                val stream = contentResolver.openInputStream(uri)
                                val rawBytes = stream?.readBytes()
                                stream?.close()
                                if (rawBytes != null && rawBytes.isNotEmpty()) {
                                    val (romBytes, effectiveName) = extractRomBytesAndName(rawBytes, rawName)
                                    startLinkWithBytes(romBytes, effectiveName, p2SaveBytes = null, keepWirelessFlags = true)
                                }
                            } catch (_: Exception) {}
                        }, "SFEMU-WirelessFallback").start()
                    }
                }
            }
            gbaCloneFallbackRunnable = fallback
            binding.root.postDelayed(fallback, 2500)
        }

        NetplayManager.onSessionEnded = { reason ->
            runOnUiThread {
                stopWirelessSession(reason)
            }
        }

        resumeEmulation()
        showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Player 2 connected! Fullscreen wireless session started.", "¡Jugador 2 conectado! Partida inalámbrica iniciada a pantalla completa."))
    }

    private fun startWirelessClientSession(console: ConsoleType) {
        isWirelessMultiplayer = true
        activeConsole = console
        binding.glSurface.renderer.currentConsole = console
        binding.touchOverlay.currentConsole = console
        val prefs = getAppPreferences()
        val savedThemeId = prefs.getString("theme_${console.id}", null)
        binding.touchOverlay.currentTheme = SkinTheme.fromId(savedThemeId, console)
        binding.touchOverlay.visibility = View.VISIBLE
        binding.glSurface.renderer.isWirelessLinkMode = true
        binding.touchOverlay.isWirelessLinkMode = true
        updatePlayerSwitchBadgeAppearance()

        if (console == ConsoleType.GB) {
            // GB: Cada teléfono ejecuta su propia ROM y su propio .sav localmente en pantalla completa a 60 FPS
            binding.glSurface.renderer.isRemoteClientMode = false
            audioDriver.isRemotePlaybackMode = false
            activeTouchPlayer = 1
            binding.touchOverlay.activeTouchPlayer = 1
            NativeCoreBridge.setActiveScreen(0)

            val connectGbClient = { serverIp: String ->
                runOnUiThread {
                    isGbPrinterEnabled = false
                    getAppPreferences().edit().putBoolean("gb_printer_enabled", false).apply()
                    NativeCoreBridge.setGbPrinterEnabled(false)
                    ensureGambatteCoreForGbLinkAsync {
                        Log.i("MainActivity", "Connecting Wireless Client to Host at $serverIp:56400")
                        NativeCoreBridge.reloadGbCoreForWireless(2, serverIp)
                    }
                }
            }

            NetplayManager.onGbServerReady = { serverIp ->
                connectGbClient(serverIp)
            }

            NetplayManager.discoveredHostIp?.let { hostIp ->
                if (NetplayManager.lastGbServerIp == null) {
                    connectGbClient(hostIp)
                }
            }

            NetplayManager.onSessionEnded = { reason ->
                runOnUiThread {
                    stopWirelessSession(reason)
                }
            }

            resumeEmulation()
            showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Connected as Player 2! GB Link Cable active with your local save.", "¡Conectado como Jugador 2! Cable Link GB activo con tu juego y partida local."))
            return
        }

        binding.glSurface.renderer.isRemoteClientMode = true
        binding.touchOverlay.activeTouchPlayer = 2
        activeTouchPlayer = 2
        audioDriver.isRemotePlaybackMode = true

        // Enviar handshake inicial
        try {
            val hs = org.json.JSONObject().apply {
                put("role", "CLIENT")
                put("console", console.name)
                put("romTitle", currentRomTitle)
                put("romCrc", currentRomCRC32)
            }
            NetplayManager.sendHandshake(hs)

            // Si el cliente tiene una ROM cargada en GBA o NDS, enviar primero su save aislado y luego su ROM al Host en segundo plano
            val clientRomUri = currentRomUri
            val clientTitle = currentRomTitle
            val clientCrc = currentRomCRC32
            val clientFileName = currentRomFileName
            if ((console == ConsoleType.GBA || console == ConsoleType.NDS) && clientRomUri != null) {
                Thread({
                    try {
                        val p2SaveFile = CartridgeManager.getSaveFile(this@MainActivity, clientTitle, clientCrc, clientFileName)
                        CartridgeManager.syncSaveFromExternalStorage(this@MainActivity, console, clientTitle, p2SaveFile, clientFileName)
                        if (p2SaveFile.exists() && p2SaveFile.length() > 0) {
                            NetplayManager.sendSaveData(p2SaveFile.readBytes())
                        }

                        val inputStream = contentResolver.openInputStream(clientRomUri)
                        val rawBytes = inputStream?.readBytes()
                        inputStream?.close()
                        if (rawBytes != null && rawBytes.isNotEmpty()) {
                            val rawFilename = getFileNameFromUri(clientRomUri)
                            val (romBytes, effectiveFilename) = extractRomBytesAndName(rawBytes, rawFilename)
                            NetplayManager.sendRomData(effectiveFilename, romBytes)
                        }
                    } catch (e: Exception) {
                        Log.e("MainActivity", "Error sending client ROM/save in background: ${e.message}")
                    }
                }, "SFEMU-ClientRomSender").start()
            }
        } catch (e: Exception) {
            Log.e("MainActivity", "Error sending client handshake: ${e.message}")
        }

        NetplayManager.onRemoteFrameReceived = { bmp ->
            binding.glSurface.renderer.updateRemoteBitmap(bmp)
        }

        NetplayManager.onRemoteAudioReceived = { samples ->
            audioDriver.writeRemoteSamples(samples)
        }

        NetplayManager.onSaveDataReceived = { saveBytes ->
            saveClientP2Sram(saveBytes)
        }

        NetplayManager.onSessionEnded = { reason ->
            runOnUiThread {
                stopWirelessSession(reason)
            }
        }

        resumeEmulation()
        showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Connected as Player 2! Controlling P2 fullscreen.", "¡Conectado como Jugador 2! Controlando P2 a pantalla completa."))
    }

    private fun setupHostStreaming(console: ConsoleType) {
        if (console == ConsoleType.GB) return

        NativeCoreBridge.setWirelessMode(true)

        binding.glSurface.renderer.onWirelessFrameReady = { directBuf, w, h ->
            if (NetplayManager.canAcceptVideoFrame() && NetplayManager.currentRole == NetplayManager.Role.HOST) {
                var bmp = hostSendBitmap
                if (bmp == null || bmp.width != w || bmp.height != h) {
                    bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    hostSendBitmap = bmp
                }
                directBuf.position(0)
                bmp.copyPixelsFromBuffer(directBuf)
                val frameIndex = hostFrameIndex++
                NetplayManager.sendVideoFrame(bmp, frameIndex)
            }
        }

        if (console == ConsoleType.GBA || console == ConsoleType.NDS) {
            startP2AudioWorker()
        } else {
            audioDriver.onAudioChunkPulled = { buffer, read ->
                if (NetplayManager.isSessionActive && NetplayManager.currentRole == NetplayManager.Role.HOST) {
                    NetplayManager.sendAudioChunk(buffer, read)
                }
            }
        }

        NetplayManager.onRemotePointerReceived = { x, y, pressed ->
            NativeCoreBridge.setPointerStateForPlayer(1, x, y, pressed)
        }
    }

    private fun startP2AudioWorker() {
        if (isP2AudioRunning.get()) return
        isP2AudioRunning.set(true)
        p2AudioThread = Thread({
            val buf = ShortArray(1024)
            while (isP2AudioRunning.get()) {
                val read = NativeCoreBridge.pullAudioP2(buf, buf.size)
                if (read > 0 && NetplayManager.isSessionActive && NetplayManager.currentRole == NetplayManager.Role.HOST) {
                    NetplayManager.sendAudioChunk(buf, read)
                } else {
                    try {
                        Thread.sleep(2)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }, "SFEMU-P2AudioThread").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun stopP2AudioWorker() {
        isP2AudioRunning.set(false)
        p2AudioThread?.interrupt()
        p2AudioThread = null
    }

    private fun stopWirelessSession(reason: String? = null) {
        if (!isWirelessMultiplayer && !NetplayManager.isSessionActive) return

        // Si somos el Host en GBA, enviar la última versión del save aislado de P2 al Cliente antes de cerrar
        try {
            if ((activeConsole == ConsoleType.GBA || activeConsole == ConsoleType.NDS) && NetplayManager.currentRole == NetplayManager.Role.HOST && NativeCoreBridge.isLinkActive()) {
                val isolatedP2 = getWirelessIsolatedP2SaveFile()
                if (NativeCoreBridge.saveP2SRAM(isolatedP2.absolutePath) && isolatedP2.exists() && isolatedP2.length() > 0) {
                    NetplayManager.sendSaveData(isolatedP2.readBytes())
                }
            }
        } catch (_: Exception) {}

        isWirelessMultiplayer = false
        stopP2AudioWorker()
        NetplayManager.disconnect()

        binding.glSurface.renderer.isWirelessLinkMode = false
        binding.glSurface.renderer.isRemoteClientMode = false
        binding.glSurface.renderer.onWirelessFrameReady = null
        binding.touchOverlay.isWirelessLinkMode = false
        audioDriver.isRemotePlaybackMode = false
        audioDriver.onAudioChunkPulled = null
        NativeCoreBridge.setWirelessMode(false)

        if (activeConsole == ConsoleType.GB) {
            NativeCoreBridge.reloadGbCoreForWireless(0, "")
        }

        wirelessRemotePadMask = 0
        activeTouchPlayer = 1
        binding.touchOverlay.activeTouchPlayer = 1
        updatePlayerSwitchBadgeAppearance()
        syncInputsToCore()

        binding.glSurface.queueEvent {
            binding.glSurface.renderer.updateProjection()
        }

        if (NativeCoreBridge.isLinkActive()) {
            if (isWirelessMultiplayer && NetplayManager.isSessionActive && NetplayManager.currentRole == NetplayManager.Role.HOST) {
                val isolatedP2 = getWirelessIsolatedP2SaveFile()
                if (NativeCoreBridge.saveP2SRAM(isolatedP2.absolutePath) && isolatedP2.exists() && isolatedP2.length() > 0) {
                    try {
                        NetplayManager.sendSaveData(isolatedP2.readBytes())
                    } catch (_: Exception) {}
                }
            }
            stopLinkCableSession(silent = true)
        }
        try {
            val isolatedP2 = getWirelessIsolatedP2SaveFile()
            if (isolatedP2.exists()) isolatedP2.delete()
        } catch (_: Exception) {}

        if (!reason.isNullOrBlank()) {
            showToast(reason)
        }
    }

    private fun saveClientP2Sram(sramBytes: ByteArray) {
        try {
            val title = if (currentRomTitle.isNotBlank()) currentRomTitle else "P2_Game"
            val crc = if (currentRomCRC32 != 0L) currentRomCRC32 else 12345L
            val p2SaveFile = CartridgeManager.getSaveFile(this, title, crc, currentRomFileName)
            p2SaveFile.parentFile?.mkdirs()
            p2SaveFile.writeBytes(sramBytes)
            CartridgeManager.syncSaveToExternalStorageAsync(this, activeConsole, title, p2SaveFile, currentRomFileName)
            if (NativeCoreBridge.isRomLoaded()) {
                CartridgeManager.autoLoadSRAM(this, activeConsole, title, crc, currentRomFileName)
            }
            Log.i("MainActivity", "Saved P2 .sav from host: ${p2SaveFile.absolutePath} (${sramBytes.size} bytes)")
        } catch (e: Exception) {
            Log.e("MainActivity", "Error saving client P2 SRAM: ${e.message}")
        }
    }

    private fun startLinkWithBytes(
        romBytes: ByteArray,
        filename: String,
        p2SaveBytes: ByteArray? = null,
        keepWirelessFlags: Boolean = false
    ) {
        runOnUiThread { pauseEmulation() }
        val consoleSnap = activeConsole
        val p1TitleSnap = currentRomTitle
        val p1CrcSnap = currentRomCRC32
        val p1FileSnap = currentRomFileName

        Thread({
            try {
                if (p1CrcSnap != 0L && p1TitleSnap.isNotBlank()) {
                    CartridgeManager.autoSaveSRAM(this@MainActivity, consoleSnap, p1TitleSnap, p1CrcSnap, p1FileSnap)
                }
                val p2CorePath = if (consoleSnap == ConsoleType.GBA) {
                    if (!CoreManager.hasSplitscreenCore(this@MainActivity)) {
                        runOnUiThread {
                            showToast(getString(R.string.gba_link_64bit_only))
                            resumeEmulation()
                        }
                        return@Thread
                    }
                    CoreManager.getSplitscreenCorePath(this@MainActivity)
                } else {
                    CoreManager.getLinkP2CorePath(this@MainActivity, consoleSnap)
                }

                val p2RomBaseName = filename.substringBeforeLast(".")
                val p2Title = p2RomBaseName
                    .replace("_", " ")
                    .replace(Regex("\\[.*?\\]|\\(.*?\\)"), "")
                    .trim()
                val crcCalc = java.util.zip.CRC32()
                crcCalc.update(romBytes)
                val p2Crc = crcCalc.value

                val p1SaveFile = CartridgeManager.getSaveFile(this@MainActivity, p1TitleSnap, p1CrcSnap, p1FileSnap)
                CartridgeManager.syncSaveFromExternalStorage(this@MainActivity, consoleSnap, p1TitleSnap, p1SaveFile, p1FileSnap)
                val p1SavePath = p1SaveFile.absolutePath

                // En modo inalámbrico Wi-Fi, usar siempre un archivo .sav aislado para P2 en el Host
                // para no pisar jamás la partida guardada de P1 ni enviar el save de P1 al teléfono de P2.
                val p2SaveFile = if (keepWirelessFlags || isWirelessMultiplayer) {
                    getWirelessIsolatedP2SaveFile()
                } else {
                    CartridgeManager.getSaveFile(this@MainActivity, p2Title, p2Crc, p2RomBaseName)
                }
                if (p2SaveBytes != null && p2SaveBytes.isNotEmpty()) {
                    p2SaveFile.parentFile?.mkdirs()
                    p2SaveFile.writeBytes(p2SaveBytes)
                }
                val p2SavePath = p2SaveFile.absolutePath

                val success = NativeCoreBridge.startLinkSession(
                    p2CoreLibPath = p2CorePath,
                    p2RomBytes = romBytes,
                    filename = filename,
                    systemName = consoleSnap.id,
                    p1SavePath = p1SavePath,
                    p2SavePath = p2SavePath
                )

                runOnUiThread {
                    if (success) {
                        applyFastForwardMultiplier(1)
                        this.isP2SameGameClone = (keepWirelessFlags || isWirelessMultiplayer)
                        this.p2RomTitle = p2Title
                        this.p2RomFileName = p2RomBaseName
                        this.p2RomCRC32 = p2Crc
                        this.p2RomUri = null

                        if (!keepWirelessFlags && !isWirelessMultiplayer) {
                            isWirelessMultiplayer = false
                            binding.glSurface.renderer.isWirelessLinkMode = false
                            binding.glSurface.renderer.isRemoteClientMode = false
                            binding.touchOverlay.isWirelessLinkMode = false
                            NativeCoreBridge.setWirelessMode(false)
                        } else {
                            NativeCoreBridge.setWirelessMode(true)
                        }

                        activeTouchPlayer = 1
                        binding.touchOverlay.activeTouchPlayer = 1
                        NativeCoreBridge.setActiveScreen(0)
                        updatePlayerSwitchBadgeAppearance()
                        syncInputsToCore()
                        binding.glSurface.queueEvent {
                            binding.glSurface.renderer.updateProjection()
                        }
                        resumeEmulation()
                    } else {
                        resumeEmulation()
                    }
                }
            } catch (e: Exception) {
                Log.e("MainActivity", "Error in startLinkWithBytes: ${e.message}", e)
                runOnUiThread { resumeEmulation() }
            }
        }, "SFEMU-WirelessLinkLoader").start()
    }

    private fun showGamepadRemapDialog() {
        pauseEmulation()
        val buttons = mutableListOf(
            "Cruz Arriba (UP)" to SNESButton.UP,
            "Cruz Abajo (DOWN)" to SNESButton.DOWN,
            "Cruz Izquierda (LEFT)" to SNESButton.LEFT,
            "Cruz Derecha (RIGHT)" to SNESButton.RIGHT,
            com.retrosnes.emulator.ui.AppLanguageManager.tr("Button A", "Botón A") to SNESButton.A,
            com.retrosnes.emulator.ui.AppLanguageManager.tr("Button B", "Botón B") to SNESButton.B,
            com.retrosnes.emulator.ui.AppLanguageManager.tr("Button X", "Botón X") to SNESButton.X,
            com.retrosnes.emulator.ui.AppLanguageManager.tr("Button Y", "Botón Y") to SNESButton.Y,
            "Gatillo L" to SNESButton.L,
            "Gatillo R" to SNESButton.R,
            "SELECT" to SNESButton.SELECT,
            "START" to SNESButton.START
        )
        if (activeConsole == ConsoleType.NDS) {
            buttons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr("NDS Microphone (Blow)", "Micrófono NDS (Soplar)") to SNESButton.L2)
        }

        val names = buttons.map { (name, snesBtn) ->
            val code = gamepadManager.getMapping(snesBtn)
            val keyStr = if (code != 0) KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_") else com.retrosnes.emulator.ui.AppLanguageManager.tr("Unassigned", "Sin asignar")
            "$name:  [$keyStr]"
        }.toTypedArray()

        val dialog = AlertDialog.Builder(this)
            .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Physical Gamepad Mapping", "Mapeo de Mando Físico"))
            .setItems(names) { _, which ->
                val (name, snesBtn) = buttons[which]
                promptRemapKey(name, snesBtn)
            }
            .setPositiveButton("Restablecer") { _, _ ->
                gamepadManager.resetToDefault()
                resumeEmulation()
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Close", "Cerrar"), null)
            .create()

        dialog.setOnDismissListener {
            if (shouldResumeEmulationOnMenuDismiss) {
                resumeEmulation()
            }
        }
        dialog.show()
    }

    private fun promptRemapKey(name: String, snesBtn: Int) {
        val promptDialog = AlertDialog.Builder(this)
            .setTitle("Asignar $name")
            .setMessage(com.retrosnes.emulator.ui.AppLanguageManager.tr("Press the button on your physical gamepad now...", "Presiona el botón en tu mando físico ahora..."))
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cancel", "Cancelar")) { _, _ ->
                interceptNextKeyForSnesButton = null
            }
            .create()

        interceptNextKeyForSnesButton = snesBtn
        promptDialog.show()
    }

    private fun captureCoverScreenshot() {
        if (currentRomCRC32 == 0L || !NativeCoreBridge.isRomLoaded()) {
            return
        }
        val currentConsole = runningRomConsole ?: activeConsole
        if (currentConsole == ConsoleType.NDS) {
            return
        }
        val effectiveTitle = if (currentRomTitle.isNotBlank()) currentRomTitle else NativeCoreBridge.getRomTitle()
        if (CartridgeManager.captureCurrentGameCover(this, currentRomCRC32, effectiveTitle)) {
            currentRomUri?.let { uri ->
                CartridgeManager.addGameToLibrary(
                    this,
                    GameCartridge(uri.toString(), effectiveTitle, currentRomCRC32, currentConsole)
                )
            }
            updateMiniCartridgeIcon()
            showToast("Portada de gameplay actualizada")
        }
    }

    // ---------------------------------------------------------------------------
    // Estantería Retro: Galería de Consolas -> Estantería de Juegos
    // ---------------------------------------------------------------------------

    // ---------------------------------------------------------------------------
    // Estantería Retro: Galería de Consolas e iiSU Home Launcher con ViewPager2
    // ---------------------------------------------------------------------------

    // ---------------------------------------------------------------------------
    // Bloc de Notas Retro (Game Notes) Flotante para crear bocetos 2x2
    // ---------------------------------------------------------------------------

    private fun showGameNotesDialog(existingNoteId: String? = null, existingNotePath: String? = null, onNoteSaved: () -> Unit) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_retro_game_notes, null)
        val canvas = dialogView.findViewById<RetroCanvasView>(R.id.canvasDrawing)

        if (!existingNotePath.isNullOrBlank()) {
            val file = java.io.File(existingNotePath)
            if (file.exists()) {
                val existingBmp = BitmapFactory.decodeFile(file.absolutePath)
                if (existingBmp != null) {
                    canvas.loadExistingBitmap(existingBmp)
                }
            }
        }

        val colorBlack = dialogView.findViewById<View>(R.id.colorBlack)
        val colorBlue = dialogView.findViewById<View>(R.id.colorBlue)
        val colorRed = dialogView.findViewById<View>(R.id.colorRed)
        val colorYellow = dialogView.findViewById<View>(R.id.colorYellow)
        val colorGreen = dialogView.findViewById<View>(R.id.colorGreen)

        val sizeSmall = dialogView.findViewById<TextView>(R.id.sizeSmall)
        val sizeMedium = dialogView.findViewById<TextView>(R.id.sizeMedium)
        val sizeLarge = dialogView.findViewById<TextView>(R.id.sizeLarge)

        val btnToggleEraser = dialogView.findViewById<TextView>(R.id.btnToggleEraser)
        val btnClear = dialogView.findViewById<View>(R.id.btnNotesClear)
        val btnCancel = dialogView.findViewById<View>(R.id.btnNotesCancel)
        val btnSave = dialogView.findViewById<View>(R.id.btnNotesSave)

        val nDialog = Dialog(this, R.style.Theme_RetroDialog)
        nDialog.setContentView(dialogView)
        nDialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        nDialog.show()
        val dialogWidth = (resources.displayMetrics.widthPixels * 0.90f).toInt().coerceAtMost((400 * resources.displayMetrics.density).toInt())
        nDialog.window?.setLayout(dialogWidth, ViewGroup.LayoutParams.WRAP_CONTENT)

        colorBlack.setOnClickListener {
            canvas.currentColor = Color.parseColor("#0A0B0E")
            canvas.isEraserMode = false
            btnToggleEraser.text = "PINCEL"
        }
        colorBlue.setOnClickListener {
            canvas.currentColor = Color.parseColor("#1D4ED8")
            canvas.isEraserMode = false
            btnToggleEraser.text = "PINCEL"
        }
        colorRed.setOnClickListener {
            canvas.currentColor = Color.parseColor("#EF4444")
            canvas.isEraserMode = false
            btnToggleEraser.text = "PINCEL"
        }
        colorYellow?.setOnClickListener {
            canvas.currentColor = Color.parseColor("#FACC15")
            canvas.isEraserMode = false
            btnToggleEraser.text = "PINCEL"
        }
        colorGreen?.setOnClickListener {
            canvas.currentColor = Color.parseColor("#10B981")
            canvas.isEraserMode = false
            btnToggleEraser.text = "PINCEL"
        }

        sizeSmall.setOnClickListener {
            canvas.currentWidth = if (canvas.isEraserMode) 20f else 8f
            sizeSmall.setTextColor(Color.parseColor("#1D4ED8"))
            sizeMedium.setTextColor(Color.parseColor("#334155"))
            sizeLarge.setTextColor(Color.parseColor("#334155"))
        }
        sizeMedium.setOnClickListener {
            canvas.currentWidth = if (canvas.isEraserMode) 38f else 16f
            sizeSmall.setTextColor(Color.parseColor("#334155"))
            sizeMedium.setTextColor(Color.parseColor("#1D4ED8"))
            sizeLarge.setTextColor(Color.parseColor("#334155"))
        }
        sizeLarge.setOnClickListener {
            canvas.currentWidth = if (canvas.isEraserMode) 65f else 26f
            sizeSmall.setTextColor(Color.parseColor("#334155"))
            sizeMedium.setTextColor(Color.parseColor("#334155"))
            sizeLarge.setTextColor(Color.parseColor("#1D4ED8"))
        }

        btnToggleEraser.setOnClickListener {
            canvas.isEraserMode = !canvas.isEraserMode
            btnToggleEraser.text = if (canvas.isEraserMode) "BORRADOR" else "PINCEL"
            canvas.currentWidth = if (canvas.isEraserMode) 38f else 16f
        }

        btnClear.setOnClickListener {
            canvas.clear()
        }

        btnCancel.setOnClickListener {
            nDialog.dismiss()
        }

        btnSave.setOnClickListener {
            val bmp = canvas.exportBitmap(360)
            if (existingNoteId != null && existingNotePath != null) {
                // Sobrescribir nota existente
                try {
                    val file = java.io.File(existingNotePath)
                    java.io.FileOutputStream(file).use { out ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    showToast("Nota actualizada")
                    nDialog.dismiss()
                    onNoteSaved()
                } catch (_: Exception) {}
            } else {
                val saved = HomeNoteManager.saveNote(this@MainActivity, bmp)
                if (saved) {
                    showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("2x2 Note added to Home", "Nota 2x2 añadida al Home"))
                    nDialog.dismiss()
                    onNoteSaved()
                }
            }
        }

        nDialog.show()
    }

    // ---------------------------------------------------------------------------
    // Estantería Retro: Galería de Consolas e iiSU Home Launcher con ViewPager2
    // ---------------------------------------------------------------------------

    fun refreshHomeLauncherItemsHot() {}

    // =========================================================================
    // CAPA JETPACK COMPOSE UNIFICADA ("Obsidian & Crystal") — Etapa 2
    // =========================================================================

    private fun setupComposeOverlay() {
        binding.composeOverlay.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        )
        val callbacks = QuickMenuCallbacks(
            onDismiss = { closeComposeOverlay(resumeGame = true) },
            onSaveState = {
                if (currentRomCRC32 != 0L) {
                    val ok = CartridgeManager.quickSaveState(this, currentRomCRC32, 0)
                    if (ok) {
                        CartridgeManager.setStateSlotTimestamp(this, "lr_$currentRomCRC32", 0, System.currentTimeMillis())
                        if (!CartridgeManager.captureStateThumbnailFromCore(this, currentRomCRC32, 0)) {
                            captureStateThumbFromSurface(binding.glSurface, currentRomCRC32, 0, is3ds = false)
                        }
                    }
                    binding.touchOverlay.tamagotchiWidget.engine.notifySaveState()
                    showToast(getString(R.string.notice_state_saved_slot, 1))
                }
                closeComposeOverlay(resumeGame = true)
            },
            onLoadState = {
                if (currentRomCRC32 != 0L) {
                    CartridgeManager.quickLoadState(this, currentRomCRC32, 0)
                    binding.touchOverlay.tamagotchiWidget.engine.notifyLoadState()
                    showToast(getString(R.string.notice_state_loaded_slot, 1))
                }
                closeComposeOverlay(resumeGame = true)
            },
            onSaveStateSlot = { slot ->
                if (is3dsActive()) {
                    com.retrosnes.emulator.core.AzaharRfEngine.saveState(slot)
                    if (currentRomCRC32 != 0L) {
                        CartridgeManager.setStateSlotTimestamp(this, "3ds_$currentRomCRC32", slot, System.currentTimeMillis())
                        captureStateThumbFromSurface(activeAzaharSurface ?: binding.azaharSurface, currentRomCRC32, slot, is3ds = true)
                    }
                    binding.touchOverlay.tamagotchiWidget.engine.notifySaveState()
                    showToast(getString(R.string.notice_state_saved_slot, slot + 1))
                } else if (currentRomCRC32 != 0L) {
                    val ok = CartridgeManager.quickSaveState(this, currentRomCRC32, slot)
                    if (ok) {
                        CartridgeManager.setStateSlotTimestamp(this, "lr_$currentRomCRC32", slot, System.currentTimeMillis())
                        if (!CartridgeManager.captureStateThumbnailFromCore(this, currentRomCRC32, slot)) {
                            captureStateThumbFromSurface(binding.glSurface, currentRomCRC32, slot, is3ds = false)
                        }
                    }
                    binding.touchOverlay.tamagotchiWidget.engine.notifySaveState()
                    showToast(getString(R.string.notice_state_saved_slot, slot + 1))
                }
                closeComposeOverlay(resumeGame = true)
            },
            onLoadStateSlot = { slot ->
                if (is3dsActive()) {
                    com.retrosnes.emulator.core.AzaharRfEngine.loadState(slot)
                    binding.touchOverlay.tamagotchiWidget.engine.notifyLoadState()
                    showToast(getString(R.string.notice_state_loaded_slot, slot + 1))
                } else if (currentRomCRC32 != 0L) {
                    CartridgeManager.quickLoadState(this, currentRomCRC32, slot)
                    binding.touchOverlay.tamagotchiWidget.engine.notifyLoadState()
                    showToast(getString(R.string.notice_state_loaded_slot, slot + 1))
                }
                closeComposeOverlay(resumeGame = true)
            },
            onToggleFastForward = { enabled ->
                applyFastForwardMultiplier(if (enabled) 2 else 1)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onCycleFastForward = {
                cycleFastForwardMultiplier()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onResetGame = {
                closeComposeOverlay(resumeGame = false)
                resetCurrentGame()
            },
            onOpenLibrary = {
                openComposeLibrary(null)
            },
            onExitApp = {
                try {
                    val activeCons = runningRomConsole ?: activeConsole
                    if (is3dsActive()) {
                        com.retrosnes.emulator.core.AzaharRfEngine.stopGame()
                    } else if (NativeCoreBridge.isRomLoaded() && currentRomCRC32 != 0L && currentRomTitle.isNotBlank()) {
                        CartridgeManager.autoSaveSRAM(this, activeCons, currentRomTitle, currentRomCRC32, currentRomFileName)
                    }
                    syncTransferPakSaveBack()
                    pauseEmulation()
                    cancelContinuousRumble()
                    closeComposeOverlay(resumeGame = false)
                } catch (_: Exception) {}
                finishAffinity()
            },
            onOpenCheats = {
                closeComposeOverlay(resumeGame = false)
                showCheatsDialog()
            },
            onOpenAchievements = {
                returnRouteAfterModal = ComposeOverlayRoute.NONE
                val activeGame = if ((NativeCoreBridge.isRomLoaded() || is3dsActive()) && currentRomTitle.isNotBlank()) {
                    GameCartridge(
                        uriString = currentRomUri?.toString() ?: "",
                        title = currentRomTitle,
                        crc32 = currentRomCRC32,
                        console = runningRomConsole ?: activeConsole
                    )
                } else null
                openComposeAchievements(initialGame = activeGame)
            },
            onOpenPkVault = {
                closeComposeOverlay(resumeGame = false)
                try {
                    val activeCons = runningRomConsole ?: activeConsole
                    val activeSav = if (activeCons == ConsoleType.N3DS) {
                        val tid = com.retrosnes.emulator.core.AzaharRfEngine.getRunningTitleId().takeIf { it != 0L } ?: current3dsProgramId
                        val tidLow = String.format(java.util.Locale.US, "%08x", tid and 0xFFFFFFFFL)
                        val direct = com.retrosnes.emulator.core.AzaharRfEngine.getCurrentSaveFileForTitle(this, tid)
                        val resolved = if (direct != null) {
                            direct
                        } else {
                            val discovered = com.retrosnes.emulator.pkvault.Pk3dsSaveEngine.discover3dsPokemonSaves(this)
                            val lowerTitle = currentRomTitle.lowercase(java.util.Locale.ROOT)
                            val keywordTid = when {
                                lowerTitle.contains("ultra moon") || lowerTitle.contains("ultra luna") || lowerTitle.contains("ultraluna") -> "001b5100"
                                lowerTitle.contains("ultra sun") || lowerTitle.contains("ultra sol") || lowerTitle.contains("ultrasol") -> "001b5000"
                                lowerTitle.contains("moon") || lowerTitle.contains("luna") -> "00175e00"
                                lowerTitle.contains("sun") || lowerTitle.contains("sol") -> "00164800"
                                lowerTitle.contains("omega") -> "0011c400"
                                lowerTitle.contains("alpha") || lowerTitle.contains("alfa") || lowerTitle.contains("zafiro") -> "0011c500"
                                lowerTitle.contains("pokemon x") || lowerTitle.contains("pokémon x") -> "00055d00"
                                lowerTitle.contains("pokemon y") || lowerTitle.contains("pokémon y") -> "00055e00"
                                else -> null
                            }
                            discovered.firstOrNull { tid != 0L && it.titleIdLow.equals(tidLow, ignoreCase = true) }?.saveFile
                                ?: discovered.firstOrNull { keywordTid != null && it.titleIdLow.equals(keywordTid, ignoreCase = true) }?.saveFile
                                ?: discovered.singleOrNull()?.saveFile
                                ?: if (tid != 0L) {
                                    File(
                                        com.retrosnes.emulator.core.AzaharRfEngine.getUserDir(this),
                                        "sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000/title/00040000/$tidLow/data/00000001/main"
                                    )
                                } else null
                        }
                        Log.i(
                            "PkVault",
                            "3DS open tid=${String.format(java.util.Locale.US, "%016x", tid)} title='$currentRomTitle' activeSav='${resolved?.absolutePath}' exists=${resolved?.exists()} size=${resolved?.length() ?: -1}"
                        )
                        resolved
                    } else if (NativeCoreBridge.isRomLoaded() && currentRomTitle.isNotBlank()) {
                        // Flush live core SRAM (crucial for NDS melonDS saves) before inspecting
                        CartridgeManager.autoSaveSRAM(this, activeCons, currentRomTitle, currentRomCRC32, currentRomFileName)
                        val f = if (activeCons == ConsoleType.NDS) {
                            CartridgeManager.migrateLegacyNdsSaveIfNeeded(this, currentRomTitle, currentRomCRC32, currentRomFileName)
                        } else {
                            CartridgeManager.getSaveFile(this, currentRomTitle, currentRomCRC32, currentRomFileName)
                        }
                        if (!f.exists() || f.length() == 0L) {
                            runCatching {
                                CartridgeManager.syncSaveFromExternalStorage(this, activeCons, currentRomTitle, f, currentRomFileName)
                            }
                        }
                        val gen = if (f.exists() && f.length() > 0L) {
                            runCatching { com.retrosnes.emulator.pkvault.PkSaveEngine.detectGeneration(f).name }.getOrDefault("ERR")
                        } else "MISSING"
                        Log.i("PkVault", "Opening active game console=${activeCons.id} title='$currentRomTitle' sav='${f.absolutePath}' exists=${f.exists()} size=${f.length()} gen=$gen")
                        f
                    } else null
                    var activeGameSaveModified = false
                    runCatching { CartridgeManager.restorePkVaultDbFromExternalIfEmpty(this) }
                    if (is3dsActive()) {
                        runCatching { CartridgeManager.restore3dsSavesFromExternal(this) }
                    }
                    com.retrosnes.emulator.pkvault.PkVaultDialog(
                        context = this,
                        activeSaveFile = activeSav,
                        activeConsole = activeCons,
                        activeRomTitle = currentRomTitle.ifBlank { null },
                        onSaveModified = { modifiedFile ->
                            if (activeSav != null && modifiedFile.absolutePath == activeSav.absolutePath) {
                                activeGameSaveModified = true
                                if (!is3dsActive() && NativeCoreBridge.isRomLoaded()) {
                                    NativeCoreBridge.loadSRAM(modifiedFile.absolutePath)
                                }
                            }
                        },
                        onDismiss = {
                            if (activeGameSaveModified && activeSav != null) {
                                showToast(getString(R.string.pkv_restarting_game_notice))
                                if (is3dsActive()) {
                                    com.retrosnes.emulator.core.AzaharRfEngine.restartCurrentGame(this)
                                    binding.touchOverlay.tamagotchiWidget.engine.notifyGameReset()
                                    binding.touchOverlay.invalidate()
                                } else if (NativeCoreBridge.isRomLoaded()) {
                                    // Safe restart WITHOUT calling pauseEmulation()/autoSaveSRAM first,
                                    // so the freshly written .sav on disk can never be overwritten by stale core RAM.
                                    if (NativeCoreBridge.isLinkActive()) {
                                        stopLinkCableSession(silent = true, andResume = false)
                                    }
                                    NativeCoreBridge.loadSRAM(activeSav.absolutePath)
                                    NativeCoreBridge.resetCore()
                                    NativeCoreBridge.loadSRAM(activeSav.absolutePath)
                                    CheatsManager.applyCheats(this, activeConsole, currentRomCRC32)
                                    val rate = NativeCoreBridge.getAudioSampleRate()
                                    val effectiveRate = if (rate in 8000..96000) rate else activeConsole.defaultSampleRate
                                    audioDriver.restart(effectiveRate)
                                    resumeEmulation()
                                    binding.touchOverlay.tamagotchiWidget.engine.notifyGameReset()
                                    binding.touchOverlay.invalidate()
                                }
                            } else if (NativeCoreBridge.isRomLoaded() || is3dsActive()) {
                                resumeEmulation()
                            }
                        }
                    ).show()
                } catch (e: Exception) {
                    showToast("Error PK-Vault: ${e.message}")
                    if (NativeCoreBridge.isRomLoaded() || is3dsActive()) resumeEmulation()
                }
            },
            onOpenDiscControl = {
                closeComposeOverlay(resumeGame = false)
                showPsxDiscControlDialog()
            },
            onOpenTamagotchi = {
                returnRouteAfterModal = ComposeOverlayRoute.NONE
                closeComposeOverlay(resumeGame = false)
                showTamagotchiDialog()
            },
            onToggleTamagotchiOverlay = { visible ->
                binding.touchOverlay.isTamagotchiVisible = visible
                binding.touchOverlay.isPetHidden = !visible
                getAppPreferences().edit()
                    .putBoolean("tamagotchi_visible", visible)
                    .putBoolean("tamagotchi_pet_hidden", !visible)
                    .apply()
                binding.touchOverlay.invalidate()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onCaptureCover = {
                closeComposeOverlay(resumeGame = false)
                if (is3dsActive() && currentRomCRC32 != 0L) {
                    capture3dsCover(currentRomCRC32, currentRomTitle.ifBlank { "3DS" })
                } else if (NativeCoreBridge.isRomLoaded() && currentRomCRC32 != 0L) {
                    val ok = CartridgeManager.captureCurrentGameCover(this, currentRomCRC32, currentRomTitle.ifBlank { "Juego" })
                    if (ok) {
                        CartridgeManager.clearCache()
                        com.retrosnes.emulator.ui.compose.LibraryCoverCache.clear()
                        composeState.coverCacheVersion++
                    }
                    showToast(getString(if (ok) R.string.notice_cover_saved else R.string.notice_cover_failed))
                }
                resumeEmulation()
            },
            onEditLayout = {
                closeComposeOverlay(resumeGame = false)
                startLayoutEditorMode()
            },
            onResetLayout = {
                binding.touchOverlay.resetLayout()
                showToast(getString(R.string.notice_controls_reset))
            },
            onRemapGamepad = {
                closeComposeOverlay(resumeGame = false)
                showGamepadRemapDialog()
            },
            onToggleHideControls = { hide ->
                binding.touchOverlay.isManualHidden = hide
                getAppPreferences().edit().putBoolean("hide_virtual_controls_manual", hide).apply()
                binding.touchOverlay.invalidate()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onSelectTheme = { picked ->
                val targetConsole = runningRomConsole ?: activeConsole
                binding.touchOverlay.currentTheme = picked
                getAppPreferences().edit().putString("theme_${targetConsole.id}", picked.id).apply()
                CartridgeManager.clearCache()
                updateMiniCartridgeIcon()
                updateGameplayCutoutBackdrop()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onSelectShader = { picked ->
                val targetConsole = runningRomConsole ?: activeConsole
                binding.glSurface.renderer.setShader(picked)
                getAppPreferences().edit().putString("shader_${targetConsole.id}", picked.name).apply()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onSelectAspect = { ratio ->
                binding.glSurface.renderer.aspectRatio = ratio
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onOpenPsxResolution = {
                closeComposeOverlay(resumeGame = false)
                show3dResolutionDialog()
            },
            onSelectPsxResolution = { res ->
                val clamped = res.coerceIn(1, 3)
                getAppPreferences().edit().putInt("psx_resolution_factor", clamped).apply()
                NativeCoreBridge.setPsxResolution(clamped)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
                showToast(getString(R.string.notice_psx_res_applied, clamped))
            },
            onSelectN64Resolution = { res ->
                val clamped = res.coerceIn(1, 3)
                getAppPreferences().edit().putInt("n64_resolution", clamped).apply()
                NativeCoreBridge.setN64Resolution(clamped)
                purgeStaleN64TextureCache()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
                showToast(getString(R.string.notice_n64_res_applied, clamped))
            },
            onSelectNdsResolution = { res ->
                val clamped = res.coerceIn(1, 3)
                getAppPreferences().edit().putInt("nds_resolution", clamped).apply()
                binding.glSurface.renderer.ndsResolutionFactor = clamped
                composeState.menuSnapshot = buildQuickMenuSnapshot()
                showToast(getString(R.string.notice_nds_res_applied, clamped))
            },
            onOpenNdsLanguage = {
                closeComposeOverlay(resumeGame = false)
                showNdsLanguageDialog()
            },
            onSelectPspResolution = { res ->
                val clamped = res.coerceIn(1, 3)
                getAppPreferences().edit().putInt("psp_resolution", clamped).apply()
                NativeCoreBridge.setPspResolution(clamped)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
                showToast(getString(R.string.notice_psp_res_applied, clamped))
            },
            onTogglePspAutoFrameskip = { enabled ->
                getAppPreferences().edit().putBoolean("psp_auto_frameskip", enabled).apply()
                NativeCoreBridge.setPspAutoFrameskip(enabled)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
                showToast(getString(if (enabled) R.string.notice_psp_frameskip_on else R.string.notice_psp_frameskip_off))
            },
            onOpenPspLanguage = {
                closeComposeOverlay(resumeGame = false)
                showPspLanguageDialog()
            },
            onSelect3dsResolution = { res ->
                com.retrosnes.emulator.core.AzaharRfEngine.setResolutionFactor(this, res)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onOpen3dsRegion = {
                closeComposeOverlay(resumeGame = false)
                show3dsRegionDialog()
            },
            onOpen3dsLanguage = {
                closeComposeOverlay(resumeGame = false)
                show3dsLanguageDialog()
            },
            onOpen3dsMiiProfile = {
                closeComposeOverlay(resumeGame = false)
                show3dsMiiProfileDialog()
            },
            onSelect3dsDriverMode = { mode ->
                com.retrosnes.emulator.core.AzaharRfEngine.setDriverMode(this, mode)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onToggle3dsSwapScreens = { swap ->
                com.retrosnes.emulator.core.AzaharRfEngine.setSwapScreens(this, swap)
                binding.touchOverlay.n3dsSwapScreens = swap
                binding.touchOverlay.invalidateChassisCache()
                binding.touchOverlay.invalidate()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onClearN64ShaderCache = {
                val count = purgeStaleN64TextureCache()
                showToast(getString(R.string.notice_shader_cache_cleared, count))
            },
            onClear3dsShaderCache = {
                val count = com.retrosnes.emulator.core.AzaharRfEngine.clearShaderCache(this)
                showToast(getString(R.string.notice_shader_cache_cleared, count))
            },
            onToggleZapper = { enabled ->
                binding.touchOverlay.isZapperMode = enabled
                binding.touchOverlay.invalidate()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onToggleMouse = { enabled ->
                binding.touchOverlay.isMouseMode = enabled
                binding.layoutMouseHud.visibility = if (enabled) View.VISIBLE else View.GONE
                if (NativeCoreBridge.isRomLoaded()) {
                    NativeCoreBridge.setControllerPortDevice(0, if (enabled) 2 else 1)
                }
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onToggleSolar = { enabled ->
                binding.layoutSolarHud.visibility = if (enabled) View.VISIBLE else View.GONE
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onSolarLevelChange = { level ->
                val clamped = level.coerceIn(0, 10)
                NativeCoreBridge.setSolarSensorLevel(clamped)
                binding.seekSolarLevel.progress = clamped
                binding.txtSolarLevel.text = "$clamped/10"
                binding.touchOverlay.tamagotchiWidget.engine.notifySolarLevel(clamped, activeConsole == ConsoleType.GBA)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onToggleTilt = { enabled ->
                enableTiltSensor(enabled)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onToggleMic = { enabled ->
                binding.touchOverlay.updateNdsMicControl(enabled)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onCycleGbPalette = {
                if (activeConsole == ConsoleType.GB) {
                    NativeCoreBridge.cycleGBPalette()
                    val name = runCatching { NativeCoreBridge.getCurrentGBPaletteName() }.getOrDefault("")
                    showToast(if (name.isNotBlank()) getString(R.string.notice_gb_palette, name) else getString(R.string.notice_gb_palette_changed))
                    composeState.menuSnapshot = buildQuickMenuSnapshot()
                }
            },
            onSyncGbRtc = {
                val cal = java.util.Calendar.getInstance()
                val dow = (cal.get(java.util.Calendar.DAY_OF_WEEK) - 1).coerceIn(0, 6)
                val savPath = if (NativeCoreBridge.isRomLoaded() && currentRomTitle.isNotBlank()) {
                    CartridgeManager.getSaveFile(this, currentRomTitle, currentRomCRC32, currentRomFileName)?.absolutePath
                } else null
                val ok = NativeCoreBridge.syncGbRtcClock(
                    dow,
                    cal.get(java.util.Calendar.HOUR_OF_DAY),
                    cal.get(java.util.Calendar.MINUTE),
                    cal.get(java.util.Calendar.SECOND),
                    savPath
                )
                showToast(getString(if (ok) R.string.notice_rtc_synced else R.string.notice_rtc_unavailable))
            },
            onToggleGbRumble = { enabled ->
                val ed = getAppPreferences().edit().putBoolean("gb_rumble_enabled", enabled)
                if (enabled) {
                    isGbPrinterEnabled = false
                    ed.putBoolean("gb_printer_enabled", false)
                    NativeCoreBridge.setGbPrinterEnabled(false)
                }
                ed.apply()
                isCartridgeRumbleEnabled = enabled
                if (!enabled) cancelContinuousRumble()
                NativeCoreBridge.setGbRumbleEnabled(enabled)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onToggleGbPrinter = { enabled ->
                if (enabled && (NativeCoreBridge.isLinkActive() || NativeCoreBridge.getGbWirelessRole() != 0)) {
                    isGbPrinterEnabled = false
                    getAppPreferences().edit().putBoolean("gb_printer_enabled", false).apply()
                    showToast(getString(R.string.notice_gb_printer_link_conflict))
                    composeState.menuSnapshot = buildQuickMenuSnapshot()
                } else if (enabled) {
                    // Mutual exclusivity: enabling GB Printer turns off GB Rumble
                    isCartridgeRumbleEnabled = false
                    cancelContinuousRumble()
                    isGbPrinterEnabled = true
                    getAppPreferences().edit()
                        .putBoolean("gb_rumble_enabled", false)
                        .putBoolean("gb_printer_enabled", true)
                        .apply()
                    NativeCoreBridge.setGbRumbleEnabled(false)
                    if (activeConsole == ConsoleType.GB && !isGbUsingMgbaCore && currentRomUri != null) {
                        val reloadUri = currentRomUri!!
                        val reloadTitle = currentRomTitle
                        val reloadCrc = currentRomCRC32
                        if (reloadCrc != 0L && reloadTitle.isNotBlank() && NativeCoreBridge.isRomLoaded()) {
                            CartridgeManager.autoSaveSRAM(this, ConsoleType.GB, reloadTitle, reloadCrc, currentRomFileName)
                        }
                        closeComposeOverlay(resumeGame = false)
                        loadRomFromUri(reloadUri, reloadTitle, ConsoleType.GB, reloadCrc)
                    } else {
                        NativeCoreBridge.setGbPrinterEnabled(true)
                        composeState.menuSnapshot = buildQuickMenuSnapshot()
                    }
                } else {
                    isGbPrinterEnabled = false
                    getAppPreferences().edit().putBoolean("gb_printer_enabled", false).apply()
                    NativeCoreBridge.setGbPrinterEnabled(false)
                    composeState.menuSnapshot = buildQuickMenuSnapshot()
                }
            },
            onTogglePsxDualAnalog = { enabled ->
                binding.touchOverlay.isPsxDualAnalogActive = enabled
                getAppPreferences().edit().putBoolean("psx_dual_analog", enabled).apply()
                applyPsxControllerDevice(enabled)
                binding.touchOverlay.loadLayout()
                binding.touchOverlay.invalidate()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onToggleN64DpadMode = { dpadActive ->
                binding.touchOverlay.isN64DpadActive = dpadActive
                binding.touchOverlay.invalidate()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onSelectN64PakPref = { prefKey ->
                if (prefKey == N64_PREF_TRANSFER && !isTransferPakCartLinked()) {
                    openN64TransferPakPicker()
                } else {
                    getAppPreferences().edit().putString(PREF_N64_PAK, prefKey).apply()
                    applyN64PakChange("")
                }
            },
            onOpenN64TransferPakPicker = {
                openN64TransferPakPicker()
            },
            onSelectNdsMpProfile = { profileId ->
                getAppPreferences().edit().putInt("nds_mp_profile", profileId).apply()
                NativeCoreBridge.setMpProfile(profileId)
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onOpenLocalLink = {
                closeComposeOverlay(resumeGame = false)
                if (NativeCoreBridge.isLinkActive()) {
                    stopLinkCableSession()
                } else {
                    showLinkCableSelectionDialog()
                }
            },
            onOpenWifiPinRoom = {
                closeComposeOverlay(resumeGame = false)
                showNetplayRoomDialog(runningRomConsole ?: activeConsole)
            },
            onVolumeChange = { pct ->
                val clamped = pct.coerceIn(0, 100)
                audioDriver.setVolume(clamped / 100f)
                getAppPreferences().edit().putInt("app_volume_percent", clamped).apply()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onToggleHaptic = { enabled ->
                binding.touchOverlay.isHapticsOn = enabled
                getAppPreferences().edit().putBoolean("haptic_feedback_enabled", enabled).apply()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onCycleHud = {
                showAdvancedHud = !showAdvancedHud
                getAppPreferences().edit().putBoolean("show_advanced_hud", showAdvancedHud).apply()
                applyAdvancedHudVisibility()
                composeState.menuSnapshot = buildQuickMenuSnapshot()
            },
            onOpenAbout = {
                composeState.aboutModalVisible = true
            }
        )

        fun runGuardedAgainstScrape(action: () -> Unit) {
            if (composeState.coverScrapeRunning) {
                pendingActionAfterScrapeCancel = action
                composeState.scrapeCancelConfirmVisible = true
            } else {
                action()
            }
        }

        fun closeModalToOrigin() {
            val dest = returnRouteAfterModal
            returnRouteAfterModal = ComposeOverlayRoute.NONE
            composeState.achievementsInitialGame = null
            if (dest == ComposeOverlayRoute.LIBRARY) {
                openComposeLibrary(composeState.selectedConsole)
            } else {
                closeComposeOverlay(resumeGame = true)
            }
        }

        binding.composeOverlay.setContent {
            ComposeOverlayHost(
                state = composeState,
                tamagotchiWidget = binding.touchOverlay.tamagotchiWidget,
                onLaunchGame = { game ->
                    runGuardedAgainstScrape {
                        if (composeState.p2SelectionMode) {
                            composeState.p2SelectionMode = false
                            closeComposeOverlay(resumeGame = false)
                            startLinkWithUri(Uri.parse(game.uriString), isSameGameClone = false, preferredTitle = game.title)
                        } else {
                            // Explicit game selection from Library: NEVER carry over a temp resume state from another game/system
                            launchGeneration++
                            discardAllTempResumeState()
                            closeComposeOverlay(resumeGame = false)
                            try {
                                loadRomFromUri(Uri.parse(game.uriString), game.title, game.console, game.crc32)
                            } catch (e: Exception) {
                                showToast("Error abriendo juego: ${e.message}")
                                openComposeLibrary(game.console)
                            }
                        }
                    }
                },
                onPickFolder = {
                    runGuardedAgainstScrape {
                        openMasterFolderLauncher.launch(null)
                    }
                },
                onScrapeCovers = {
                    startCoverScrapeForCurrentFilter()
                },
                onCancelScrapeCovers = {
                    coverScrapeCancel.set(true)
                },
                onConfirmCancelScrapeAndContinue = {
                    composeState.scrapeCancelConfirmVisible = false
                    if (composeState.coverScrapeRunning) {
                        coverScrapeCancel.set(true)
                        showToast(getString(R.string.scrape_cancelling))
                    } else {
                        val pending = pendingActionAfterScrapeCancel
                        pendingActionAfterScrapeCancel = null
                        pending?.invoke()
                    }
                },
                onDismissCancelScrapeDialog = {
                    pendingActionAfterScrapeCancel = null
                    composeState.scrapeCancelConfirmVisible = false
                },
                onToggleFavoriteGame = { game ->
                    // Real-time visual gold/normal cartridge change; ZERO system popup!
                    CartridgeManager.toggleFavoriteGame(this, game.console, game.crc32, game.title)
                    CartridgeManager.clearCache()
                    com.retrosnes.emulator.ui.compose.LibraryCoverCache.clear()
                    composeState.coverCacheVersion++
                },
                onPinGameToHomeScreen = { game ->
                    pinCartridgeShortcutToHomeScreen(game)
                },
                onSelectLanguageMode = { mode ->
                    composeState.currentLanguageMode = mode
                    AppLanguageManager.applyMode(this, mode)
                },
                onOpenPkVault = {
                    try {
                        runCatching { CartridgeManager.restorePkVaultDbFromExternalIfEmpty(this) }
                        if (composeState.selectedConsole == ConsoleType.N3DS ||
                            com.retrosnes.emulator.core.AzaharRfEngine.isSupportedOnDevice(this)
                        ) {
                            runCatching { CartridgeManager.restore3dsSavesFromExternal(this) }
                        }
                        com.retrosnes.emulator.pkvault.PkVaultDialog(
                            context = this,
                            activeSaveFile = null,
                            activeConsole = composeState.selectedConsole ?: ConsoleType.NDS,
                            activeRomTitle = null,
                            onDismiss = {}
                        ).show()
                    } catch (e: Exception) {
                        showToast("Error abriendo PK-Vault: ${e.message}")
                    }
                },
                onOpenTamagotchi = {
                    returnRouteAfterModal = ComposeOverlayRoute.LIBRARY
                    showTamagotchiDialog()
                },
                onToggleBuddyOverlay = { visible ->
                    binding.touchOverlay.isTamagotchiVisible = visible
                    binding.touchOverlay.isPetHidden = !visible
                    composeState.buddyOverlayVisible = visible
                    getAppPreferences().edit()
                        .putBoolean("tamagotchi_visible", visible)
                        .putBoolean("tamagotchi_pet_hidden", !visible)
                        .apply()
                    binding.touchOverlay.invalidate()
                },
                onOpenAchievements = {
                    returnRouteAfterModal = ComposeOverlayRoute.LIBRARY
                    openComposeAchievements(initialGame = null)
                },
                onOpenRaAccountDialog = {
                    showRaLoginDialog {
                        showToast(getString(R.string.notice_ra_connected))
                        composeState.raSessionVersion++
                    }
                },
                onOpenAbout = {
                    composeState.aboutModalVisible = true
                },
                onOpenGithubUrl = {
                    if (SF_POCKET_GITHUB_URL.isNotBlank()) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SF_POCKET_GITHUB_URL)))
                        } catch (_: Exception) {
                            showToast(getString(R.string.about_github_coming_soon_notice))
                        }
                    } else {
                        showToast(getString(R.string.about_github_coming_soon_notice))
                    }
                },
                onOpenUpdateUrl = { url ->
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: Exception) {
                        showToast(getString(R.string.about_github_coming_soon_notice))
                    }
                },
                onSelectN64TransferPakGame = { cart ->
                    connectGbCartridgeToTransferPak(cart)
                },
                onUnlinkN64TransferPak = {
                    unlinkTransferPakCart()
                    applyN64PakChange(getString(R.string.n64_tpak_notice_unlinked))
                    composeState.menuSnapshot = buildQuickMenuSnapshot()
                },
                onConfirmN64RestartForPak = {
                    val uri = currentRomUri
                    if (uri != null) {
                        closeComposeOverlay(resumeGame = false)
                        loadRomFromUri(uri, currentRomTitle, runningRomConsole ?: activeConsole, currentRomCRC32)
                    } else {
                        pushN64PakToCore(pendingN64PakEffective)
                        composeState.menuSnapshot = buildQuickMenuSnapshot()
                    }
                },
                onApplyN64PakWithoutRestart = {
                    pushN64PakToCore(pendingN64PakEffective)
                    showToast(getString(R.string.n64_tpak_notice_slot, n64PakDisplayName(pendingN64PakEffective)))
                    composeState.menuSnapshot = buildQuickMenuSnapshot()
                },
                onBackToGame = {
                    runGuardedAgainstScrape {
                        if (composeState.p2SelectionMode) {
                            composeState.p2SelectionMode = false
                        }
                        val proceedResume = {
                            val snap = suspendedSession
                            if (!NativeCoreBridge.isRomLoaded() && !is3dsActive() && snap != null) {
                                suspendedSession = null
                                launchGeneration++
                                pendingTempResume = snap
                                if (snap.console == ConsoleType.N3DS) {
                                    closeComposeOverlay(resumeGame = false)
                                    launch3dsGame(snap.uri, snap.title, snap.crc32, snap.rawFilename)
                                } else {
                                    closeComposeOverlay(resumeGame = false)
                                    loadRomFromUri(snap.uri, snap.title, snap.console, snap.crc32)
                                }
                            } else {
                                closeComposeOverlay(resumeGame = true)
                            }
                        }
                        val inflight = pendingSuspendLatch
                        if (inflight != null && inflight.count > 0L) {
                            // Wait for in-flight SF-CoreSuspend to finish so it never kills the game right after resuming
                            Thread({
                                runCatching { inflight.await(4500L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                                runOnUiThread {
                                    if (!isFinishing && !isDestroyed) {
                                        proceedResume()
                                    }
                                }
                            }, "SF-ResumeWait").apply { isDaemon = true; start() }
                        } else {
                            proceedResume()
                        }
                    }
                },
                menuCallbacks = callbacks,
                onClosePocketBuddy = {
                    binding.touchOverlay.tamagotchiWidget.engine.reloadState()
                    binding.touchOverlay.invalidate()
                    closeModalToOrigin()
                },
                onCloseAchievements = {
                    closeModalToOrigin()
                }
            )
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (composeState.route) {
                    ComposeOverlayRoute.ACHIEVEMENTS -> {
                        closeModalToOrigin()
                    }
                    ComposeOverlayRoute.POCKET_BUDDY -> {
                        binding.touchOverlay.tamagotchiWidget.engine.reloadState()
                        binding.touchOverlay.invalidate()
                        closeModalToOrigin()
                    }
                    ComposeOverlayRoute.QUICK_MENU -> closeComposeOverlay(resumeGame = true)
                    ComposeOverlayRoute.LIBRARY -> {
                        runGuardedAgainstScrape {
                            if (composeState.p2SelectionMode) {
                                composeState.p2SelectionMode = false
                                closeComposeOverlay(resumeGame = NativeCoreBridge.isRomLoaded() || is3dsActive())
                            } else if (NativeCoreBridge.isRomLoaded() || is3dsActive()) {
                                closeComposeOverlay(resumeGame = true)
                            } else {
                                isEnabled = false
                                onBackPressedDispatcher.onBackPressed()
                            }
                        }
                    }
                    ComposeOverlayRoute.NONE -> {
                        if (NativeCoreBridge.isRomLoaded() || is3dsActive()) {
                            openComposeQuickMenu()
                        } else {
                            isEnabled = false
                            onBackPressedDispatcher.onBackPressed()
                        }
                    }
                }
            }
        })
    }

    private fun buildQuickMenuSnapshot(): QuickMenuSnapshot {
        val console = runningRomConsole ?: activeConsole
        val prefs = getAppPreferences()
        val shaderName = prefs.getString("shader_${console.id}", console.defaultShader.name)
        val shader = ShaderType.entries.firstOrNull { it.name == shaderName } ?: console.defaultShader
        val ff = ScreenFormFactor.fromDimensions(binding.touchOverlay.width, binding.touchOverlay.height)
        val totalDiscs = if (console == ConsoleType.PSX && NativeCoreBridge.isRomLoaded()) {
            runCatching { NativeCoreBridge.diskGetNumImages().coerceAtLeast(1) }.getOrDefault(1)
        } else 1
        val curDisc = if (console == ConsoleType.PSX && NativeCoreBridge.isRomLoaded()) {
            runCatching { (NativeCoreBridge.diskGetImageIndex() + 1).coerceIn(1, totalDiscs) }.getOrDefault(1)
        } else 1
        val gbPalName = if (console == ConsoleType.GB && NativeCoreBridge.isRomLoaded()) {
            runCatching { NativeCoreBridge.getCurrentGBPaletteName() }.getOrDefault("")
        } else ""
        val solarLvl = if (console == ConsoleType.GBA) {
            runCatching { NativeCoreBridge.getSolarSensorLevel().coerceIn(0, 10) }.getOrDefault(binding.seekSolarLevel.progress)
        } else binding.seekSolarLevel.progress

        val isPkVaultCompat = if (console == ConsoleType.N3DS &&
            (com.retrosnes.emulator.core.AzaharRfEngine.is3dsSessionActive() || currentRomTitle.isNotBlank())
        ) {
            val runningTid = com.retrosnes.emulator.core.AzaharRfEngine.getRunningTitleId()
            val tid = if (runningTid != 0L) runningTid else current3dsProgramId
            val tidLow = String.format(java.util.Locale.US, "%08x", tid and 0xFFFFFFFFL)
            (tid != 0L && com.retrosnes.emulator.pkvault.Pk3dsSaveEngine.POKEMON_TITLE_IDS.containsKey(tidLow)) ||
                currentRomPkVaultCompatible
        } else if (console in listOf(ConsoleType.GB, ConsoleType.GBA, ConsoleType.NDS) && NativeCoreBridge.isRomLoaded()) {
            currentRomPkVaultCompatible || run {
                val activeSav = runCatching {
                    CartridgeManager.getSaveFile(this, currentRomTitle, currentRomCRC32, currentRomFileName)
                }.getOrNull()
                activeSav != null && activeSav.exists() &&
                    runCatching {
                        com.retrosnes.emulator.pkvault.PkSaveEngine.detectGeneration(activeSav) !=
                            com.retrosnes.emulator.pkvault.PkSaveEngine.SaveGeneration.UNKNOWN
                    }.getOrDefault(false)
            }
        } else false

        val isAnyRomLoaded = if (console == ConsoleType.N3DS) com.retrosnes.emulator.core.AzaharRfEngine.is3dsSessionActive() else NativeCoreBridge.isRomLoaded()
        val curFf = if (console == ConsoleType.N3DS) com.retrosnes.emulator.core.AzaharRfEngine.getFastForwardMultiplier() else binding.glSurface.renderer.fastForwardMultiplier
        val reg3ds = com.retrosnes.emulator.core.AzaharRfEngine.getRegion(this)
        val lang3ds = com.retrosnes.emulator.core.AzaharRfEngine.getLanguage(this)

        val stateSlotsInfo = (0..2).map { slot ->
            val thumbFile = if (currentRomCRC32 != 0L) {
                CartridgeManager.getStateThumbFile(this, currentRomCRC32, slot)
            } else null
            if (console == ConsoleType.N3DS) {
                val runningTid = com.retrosnes.emulator.core.AzaharRfEngine.getRunningTitleId()
                val tid = if (runningTid != 0L) runningTid else current3dsProgramId
                val coreMap = com.retrosnes.emulator.core.AzaharRfEngine.getSaveStateSlotTimestamps(this, tid)
                val prefTs = if (currentRomCRC32 != 0L) {
                    CartridgeManager.getStateSlotTimestamp(this, "3ds_$currentRomCRC32", slot)
                } else 0L
                val ts = maxOf(coreMap[slot] ?: 0L, prefTs)
                val exists = ts > 0L
                com.retrosnes.emulator.ui.compose.SaveStateSlotInfo(
                    slot = slot,
                    exists = exists,
                    timestampMs = ts,
                    thumbnailPath = thumbFile?.takeIf { exists && it.exists() && it.length() > 0L }?.absolutePath
                )
            } else if (currentRomCRC32 != 0L) {
                val stateFile = CartridgeManager.getStateFile(this, currentRomCRC32, slot)
                val exists = stateFile.exists() && stateFile.length() > 0L
                val prefTs = CartridgeManager.getStateSlotTimestamp(this, "lr_$currentRomCRC32", slot)
                val ts = if (exists) maxOf(stateFile.lastModified(), prefTs) else 0L
                com.retrosnes.emulator.ui.compose.SaveStateSlotInfo(
                    slot = slot,
                    exists = exists,
                    timestampMs = ts,
                    thumbnailPath = thumbFile?.takeIf { exists && it.exists() && it.length() > 0L }?.absolutePath
                )
            } else {
                com.retrosnes.emulator.ui.compose.SaveStateSlotInfo(slot = slot, exists = false)
            }
        }

        return QuickMenuSnapshot(
            console = console,
            gameTitle = currentRomTitle,
            formFactorLabel = ff.label,
            isRomLoaded = isAnyRomLoaded,
            isFastForward = curFf > 1,
            fastForwardMultiplier = curFf,
            isPkVaultCompatible = isPkVaultCompat,
            currentThemeId = binding.touchOverlay.currentTheme.id,
            currentShader = shader,
            currentAspect = binding.glSurface.renderer.aspectRatio,
            controlsHidden = binding.touchOverlay.isManualHidden,
            tamagotchiVisible = binding.touchOverlay.isTamagotchiVisible && !binding.touchOverlay.isPetHidden,
            zapperActive = binding.touchOverlay.isZapperMode,
            mouseActive = binding.touchOverlay.isMouseMode,
            solarActive = binding.layoutSolarHud.visibility == View.VISIBLE,
            solarLevel = solarLvl,
            tiltActive = isTiltSensorEnabled,
            micActive = binding.touchOverlay.isNdsMicActive,
            gbPaletteName = gbPalName,
            gbRumbleEnabled = run {
                val pOn = prefs.getBoolean("gb_printer_enabled", false) &&
                    !NativeCoreBridge.isLinkActive() && NativeCoreBridge.getGbWirelessRole() == 0
                if (pOn) false else prefs.getBoolean("gb_rumble_enabled", true)
            },
            gbPrinterEnabled = prefs.getBoolean("gb_printer_enabled", false) &&
                !NativeCoreBridge.isLinkActive() && NativeCoreBridge.getGbWirelessRole() == 0,
            psxDualAnalogActive = binding.touchOverlay.isPsxDualAnalogActive,
            psxCurrentDisc = curDisc,
            psxTotalDiscs = totalDiscs,
            n64DpadActive = binding.touchOverlay.isN64DpadActive,
            n64PakPref = getN64PakPref(),
            n64EffectivePak = if (console == ConsoleType.N64) currentN64EffectivePak else N64_PAK_RUMBLE,
            n64TransferPakTitle = if (isTransferPakCartLinked()) prefs.getString(PREF_TP_TITLE, null) else null,
            n64TransferPakInUse = (console == ConsoleType.N64 && currentN64EffectivePak == N64_PAK_TRANSFER),
            ndsMpProfile = prefs.getInt("nds_mp_profile", 0),
            n64Resolution = prefs.getInt("n64_resolution", 1).coerceIn(1, 3),
            psxResolution = prefs.getInt("psx_resolution_factor", 1).coerceIn(1, 3),
            ndsResolution = prefs.getInt("nds_resolution", 1).coerceIn(1, 3),
            pspResolution = prefs.getInt("psp_resolution", 1).coerceIn(1, 3),
            pspAutoFrameskip = prefs.getBoolean("psp_auto_frameskip", false),
            pspLanguage = prefs.getString("psp_language", "automatic") ?: "automatic",
            n3dsResolution = com.retrosnes.emulator.core.AzaharRfEngine.getResolutionFactor(this),
            n3dsRegionLabel = regionLabelFor3ds(reg3ds),
            n3dsLanguageLabel = languageLabelFor3ds(lang3ds),
            n3dsMiiName = com.retrosnes.emulator.core.AzaharRfEngine.getMiiProfile(this).name,
            n3dsDriverMode = com.retrosnes.emulator.core.AzaharRfEngine.getDriverMode(this),
            n3dsActiveDriverLabel = com.retrosnes.emulator.core.AzaharRfEngine.activeGpuDriverLabel,
            n3dsSwapScreens = com.retrosnes.emulator.core.AzaharRfEngine.isSwapScreens(this),
            volumePercent = prefs.getInt("app_volume_percent", 100),
            hapticEnabled = prefs.getBoolean("haptic_feedback_enabled", true),
            hudVisible = showAdvancedHud,
            isLinkActive = NativeCoreBridge.isLinkActive(),
            stateSlots = stateSlotsInfo
        )
    }

    private fun openComposeLibrary(console: ConsoleType? = null, p2SelectionMode: Boolean = false) {
        if (isFinishing || isDestroyed) return
        isHomeLauncherOpen = true
        val canSuspendAndUnload = !p2SelectionMode &&
            !NativeCoreBridge.isLinkActive() &&
            !isWirelessMultiplayer &&
            !binding.glSurface.renderer.isRemoteClientMode

        val was3ds = is3dsActive()
        val wasLibretro = NativeCoreBridge.isRomLoaded()
        val activeUriSnap = currentRomUri
        val activeTitleSnap = currentRomTitle
        val activeFileSnap = currentRomFileName
        val activeCrcSnap = currentRomCRC32
        val activeConsoleSnap = runningRomConsole ?: activeConsole
        val activeTid3dsSnap = if (was3ds) {
            com.retrosnes.emulator.core.AzaharRfEngine.getRunningTitleId().takeIf { it != 0L } ?: current3dsProgramId
        } else 0L

        val willSuspend3ds = canSuspendAndUnload && was3ds && activeUriSnap != null
        if (!willSuspend3ds) {
            pauseEmulation()
        }
        if (canSuspendAndUnload && (was3ds || wasLibretro) && activeUriSnap != null) {
            // Keep Resume FAB visible while freeing 100% of core RAM/GPU/threads in Library
            // IMPORTANT: use RENDERMODE_WHEN_DIRTY (never glSurface.onPause) to avoid EGL teardown stutter!
            val tempPath = if (wasLibretro && activeCrcSnap != 0L) {
                CartridgeManager.getTempResumeStateFile(this, activeCrcSnap).absolutePath
            } else null
            val preservedRawName = currentRomRawFilename.ifBlank {
                if (activeFileSnap.contains('.')) activeFileSnap else {
                    val ext = activeConsoleSnap.extensions.firstOrNull()?.removePrefix(".").orEmpty()
                    if (ext.isNotBlank()) "$activeFileSnap.$ext" else activeFileSnap
                }
            }
            suspendedSession = SuspendedGameSession(
                uri = activeUriSnap,
                title = activeTitleSnap,
                console = activeConsoleSnap,
                crc32 = activeCrcSnap,
                rawFilename = preservedRawName,
                tempStatePath = tempPath,
                tid3ds = activeTid3dsSnap
            )
            composeState.isRomLoaded = true
            binding.glSurface.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
            audioDriver.pause()
            val suspendGen = launchGeneration
            val latch = java.util.concurrent.CountDownLatch(1)
            pendingSuspendLatch = latch
            Thread({
                try {
                    if (was3ds) {
                        val savedTid = if (activeTid3dsSnap != 0L) {
                            com.retrosnes.emulator.core.AzaharRfEngine.saveTempResumeState(this@MainActivity, activeTid3dsSnap)
                        } else {
                            com.retrosnes.emulator.core.AzaharRfEngine.saveTempResumeState(this@MainActivity, 0L)
                        }
                        suspendedSession = suspendedSession?.let { s ->
                            if (s.uri == activeUriSnap && s.console == ConsoleType.N3DS) s.copy(tid3ds = savedTid) else s
                        }
                        if (launchGeneration == suspendGen) {
                            stop3dsIfRunning()
                            runOnUiThread {
                                if (composeState.route == ComposeOverlayRoute.LIBRARY) {
                                    activeAzaharSurface?.visibility = View.GONE
                                    binding.azaharSurface.visibility = View.GONE
                                }
                            }
                        }
                    } else if (wasLibretro) {
                        if (activeCrcSnap != 0L && activeTitleSnap.isNotBlank()) {
                            CartridgeManager.autoSaveSRAM(this@MainActivity, activeConsoleSnap, activeTitleSnap, activeCrcSnap, activeFileSnap)
                        }
                        if (activeConsoleSnap == ConsoleType.PSP) {
                            CartridgeManager.syncPspSavesToExternalAsync(this@MainActivity)
                        }
                        if (tempPath != null) {
                            runCatching { NativeCoreBridge.saveStateFile(tempPath) }
                        }
                        if (launchGeneration == suspendGen) {
                            // Destroy HW GL objects strictly on the GL thread before unloading core
                            val glLatch = java.util.concurrent.CountDownLatch(1)
                            binding.glSurface.queueEvent {
                                runCatching { NativeCoreBridge.destroyHwGlResources() }
                                glLatch.countDown()
                            }
                            binding.glSurface.requestRender()
                            runCatching { glLatch.await(800L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                            NativeCoreBridge.unloadCore()
                            audioDriver.stop()
                            RetroAchievementsManager.stopActiveGameSession()
                        }
                    }
                } catch (t: Throwable) {
                    Log.w("MainActivity", "Suspend/unload warning: ${t.message}")
                } finally {
                    latch.countDown()
                }
            }, "SF-CoreSuspend").start()
        } else {
            composeState.isRomLoaded = wasLibretro || was3ds || suspendedSession != null
            if (!p2SelectionMode && !NativeCoreBridge.isLinkActive()) {
                binding.glSurface.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
            }
        }

        composeState.p2SelectionMode = p2SelectionMode
        composeState.recentGamesVersion++
        if (console != null) composeState.selectedConsole = console
        composeState.isScanning = true
        composeState.route = ComposeOverlayRoute.LIBRARY
        binding.composeOverlay.visibility = View.VISIBLE
        binding.composeOverlay.bringToFront()

        Thread {
            val loaded = try {
                CartridgeManager.getSavedGames(this@MainActivity)
            } catch (_: Exception) {
                emptyList()
            }
            runOnUiThread {
                composeState.games = loaded
                composeState.isScanning = false
            }

            // Lazily auto-extract embedded icons for existing NDS / 3DS / PSP games missing covers (or outdated PSP square covers)
            val libPrefs = getSharedPreferences("retro_shelf_prefs", Context.MODE_PRIVATE)
            val needsIcons = loaded.filter {
                if (it.isSpacer) return@filter false
                when (it.console) {
                    ConsoleType.NDS, ConsoleType.N3DS -> !CartridgeManager.hasCover(this@MainActivity, it.crc32, it.title)
                    ConsoleType.PSP -> !CartridgeManager.hasCover(this@MainActivity, it.crc32, it.title) ||
                        libPrefs.getInt("psp_cover_version_${it.crc32}", 0) < 2
                    else -> false
                }
            }
            if (needsIcons.isNotEmpty()) {
                for (g in needsIcons) {
                    if (isFinishing || isDestroyed) break
                    val extracted = runCatching {
                        CartridgeManager.tryAutoExtractEmbeddedCover(
                            this@MainActivity,
                            g.console,
                            Uri.parse(g.uriString),
                            getFileNameFromUri(Uri.parse(g.uriString)),
                            g.crc32,
                            g.title
                        )
                    }.getOrDefault(false)
                    if (extracted) {
                        runOnUiThread {
                            CartridgeManager.clearCache()
                            com.retrosnes.emulator.ui.compose.LibraryCoverCache.clear()
                            composeState.coverCacheVersion++
                        }
                    }
                }
            }
        }.start()
    }

    private fun openComposeAchievements(initialGame: GameCartridge? = null) {
        if (isFinishing || isDestroyed) return
        pauseEmulation()
        composeState.achievementsInitialGame = initialGame
        if (composeState.games.isEmpty() && initialGame == null) {
            Thread {
                val loaded = try {
                    CartridgeManager.getSavedGames(this@MainActivity)
                } catch (_: Exception) {
                    emptyList()
                }
                runOnUiThread { composeState.games = loaded }
            }.start()
        }
        composeState.route = ComposeOverlayRoute.ACHIEVEMENTS
        binding.composeOverlay.visibility = View.VISIBLE
        binding.composeOverlay.bringToFront()
    }

    private fun startCoverScrapeForCurrentFilter() {
        if (composeState.coverScrapeRunning) return
        val filter = composeState.selectedConsole
        val candidates = composeState.games.filter { g ->
            !g.isSpacer && (filter == null || g.console == filter)
        }
        // Filtrar ESTRICTAMENTE primero para no recontar NDS ni portadas ya creadas o capturadas
        val missing = candidates.filter { !CartridgeManager.hasCover(this@MainActivity, it.crc32, it.title) }
        if (missing.isEmpty()) {
            showToast(getString(R.string.scrape_all_ready))
            return
        }

        coverScrapeCancel.set(false)
        composeState.coverScrapeRunning = true
        composeState.coverScrapeProgress = 0 to missing.size

        val activeRomUriBackup = currentRomUri
        val activeRomCrcBackup = currentRomCRC32
        val activeConsoleBackup = runningRomConsole ?: activeConsole
        val activeTitleBackup = currentRomTitle
        val activeFileBackup = currentRomFileName
        var usedHeadlessCore = false

        Thread {
            var created = 0
            var done = 0
            val offscreenEgl = if (missing.any { it.console == ConsoleType.N64 }) OffscreenEglContext() else null
            try {
                for (game in missing) {
                    if (coverScrapeCancel.get()) break
                    var savedThisGame = false

                    // 1. Prefer embedded icons for NDS / 3DS / PSP before online download
                    if (game.console == ConsoleType.NDS || game.console == ConsoleType.PSP || game.console == ConsoleType.N3DS) {
                        try {
                            savedThisGame = CartridgeManager.tryAutoExtractEmbeddedCover(
                                this@MainActivity,
                                game.console,
                                Uri.parse(game.uriString),
                                getFileNameFromUri(Uri.parse(game.uriString)),
                                game.crc32,
                                game.title
                            )
                        } catch (_: Throwable) {}
                    }

                    // 2. Intentar descarga online recortada automáticamente a calcomanía limpia
                    if (!savedThisGame) {
                        val onlineBmp = CartridgeManager.downloadConsoleCover(game.console, game.title)
                        if (onlineBmp != null) {
                            savedThisGame = CartridgeManager.saveCoverBitmap(this@MainActivity, game.crc32, game.title, onlineBmp)
                            onlineBmp.recycle()
                        }
                    }

                    // 3. Fallback OFFLINE: emulación headless real por consola (si no hubo en internet o no hay red)
                    if (!savedThisGame && !coverScrapeCancel.get()) {
                        if (!usedHeadlessCore) {
                            usedHeadlessCore = true
                            if (activeRomCrcBackup != 0L && activeTitleBackup.isNotBlank()) {
                                CartridgeManager.autoSaveSRAM(this@MainActivity, activeConsoleBackup, activeTitleBackup, activeRomCrcBackup, activeFileBackup)
                                CartridgeManager.quickSaveState(this@MainActivity, activeRomCrcBackup, 9)
                            }
                            audioDriver.stop()
                            offscreenEgl?.init()
                        }
                        savedThisGame = generateOfflineCoverForGame(game)
                    }

                    if (savedThisGame) created++
                    done++
                    val d = done
                    runOnUiThread {
                        composeState.coverScrapeProgress = d to missing.size
                        if (savedThisGame) {
                            CartridgeManager.clearCache()
                            com.retrosnes.emulator.ui.compose.LibraryCoverCache.clear()
                            composeState.coverCacheVersion++
                        }
                    }
                }

                // Restaurar juego activo si hubo que usar el core headless
                if (usedHeadlessCore) {
                    if (activeRomUriBackup != null) {
                        try {
                            if (activeConsoleBackup == ConsoleType.PSX) {
                                val cueFile = File(filesDir, "running_disc.cue")
                                if (cueFile.exists()) {
                                    CoreManager.prepareCore(this@MainActivity, activeConsoleBackup)
                                    NativeCoreBridge.loadRomFile(cueFile.absolutePath, activeTitleBackup, activeConsoleBackup.id)
                                    CartridgeManager.autoLoadSRAM(this@MainActivity, activeConsoleBackup, activeTitleBackup, activeRomCrcBackup, activeFileBackup)
                                    val saveFile = CartridgeManager.getSaveFile(this@MainActivity, activeTitleBackup, activeRomCrcBackup, activeFileBackup)
                                    NativeCoreBridge.setSramSavePath(saveFile.absolutePath)
                                    CartridgeManager.quickLoadState(this@MainActivity, activeRomCrcBackup, 9)
                                }
                            } else {
                                val b = contentResolver.openInputStream(activeRomUriBackup)?.use { it.readBytes() }
                                if (b != null) {
                                    CoreManager.prepareCore(this@MainActivity, activeConsoleBackup)
                                    val (romBytes, realName) = extractRomBytesAndName(b, getFileNameFromUri(activeRomUriBackup))
                                    NativeCoreBridge.loadRom(romBytes, realName, activeConsoleBackup.id)
                                    CartridgeManager.autoLoadSRAM(this@MainActivity, activeConsoleBackup, activeTitleBackup, activeRomCrcBackup, activeFileBackup)
                                    val saveFile = CartridgeManager.getSaveFile(this@MainActivity, activeTitleBackup, activeRomCrcBackup, activeFileBackup)
                                    NativeCoreBridge.setSramSavePath(saveFile.absolutePath)
                                    CartridgeManager.quickLoadState(this@MainActivity, activeRomCrcBackup, 9)
                                }
                            }
                        } catch (_: Throwable) {}
                    } else {
                        NativeCoreBridge.resetCore()
                    }
                }
            } finally {
                offscreenEgl?.release()
            }

            val wasCancelled = coverScrapeCancel.get()
            runOnUiThread {
                CartridgeManager.clearCache()
                com.retrosnes.emulator.ui.compose.LibraryCoverCache.clear()
                composeState.coverCacheVersion++
                composeState.coverScrapeRunning = false
                composeState.coverScrapeProgress = null
                if (usedHeadlessCore) {
                    val sr = NativeCoreBridge.getAudioSampleRate()
                    if (sr in 8000..96000) audioDriver.restart(sr)
                }
                showToast(
                    if (wasCancelled) getString(R.string.scrape_cancelled, created)
                    else getString(R.string.scrape_done, created)
                )
                val pending = pendingActionAfterScrapeCancel
                pendingActionAfterScrapeCancel = null
                composeState.scrapeCancelConfirmVisible = false
                pending?.invoke()
            }
        }.start()
    }

    private fun generateOfflineCoverForGame(game: GameCartridge): Boolean {
        return try {
            val uri = Uri.parse(game.uriString)
            val console = game.console
            if (console == ConsoleType.NDS) {
                val icon = CartridgeManager.extractNdsIcon(this, uri) ?: return false
                val cover = CartridgeManager.createNdsCartridgeCover(icon, game.title)
                val ok = CartridgeManager.saveCoverBitmap(this, game.crc32, game.title, cover)
                cover.recycle()
                icon.recycle()
                return ok
            }
            val rawName = getFileNameFromUri(uri)
            val fileSize = try {
                contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
            } catch (_: Throwable) { -1L }

            CoreManager.prepareCore(this, console)
            var loaded = false
            var realCrc = game.crc32

            if (console == ConsoleType.PSP || console == ConsoleType.N3DS) {
                return false
            }
            if (console == ConsoleType.PSX) {
                val cleanExt = if (rawName.contains('.')) rawName.substring(rawName.lastIndexOf('.')).lowercase() else ".bin"
                val targetFile = if (cleanExt == ".bin" || cleanExt == ".img") File(filesDir, "running_disc.bin") else File(filesDir, "running_disc$cleanExt")
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buf = ByteArray(256 * 1024)
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                        }
                    }
                }
                if (cleanExt == ".bin" || cleanExt == ".img") {
                    val cueFile = File(filesDir, "running_disc.cue")
                    cueFile.writeText("FILE \"running_disc.bin\" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\n")
                    loaded = NativeCoreBridge.loadRomFile(cueFile.absolutePath, game.title, console.id)
                } else {
                    loaded = NativeCoreBridge.loadRomFile(targetFile.absolutePath, game.title, console.id)
                }
                realCrc = NativeCoreBridge.getRomCRC32().let { if (it != 0L) it else game.crc32 }
            } else {
                if (fileSize > 85 * 1024 * 1024L) return false
                val rawBytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return false
                val (romBytes, realName) = extractRomBytesAndName(rawBytes, rawName)
                loaded = NativeCoreBridge.loadRom(romBytes, realName, console.id)
                realCrc = NativeCoreBridge.getRomCRC32().let { if (it != 0L) it else game.crc32 }
            }

            if (!loaded) {
                if (console == ConsoleType.N64) {
                    val fb = CartridgeManager.createN64CartridgeCover(game.title)
                    val ok = CartridgeManager.saveCoverBitmap(this, game.crc32, game.title, fb)
                    fb.recycle()
                    return ok
                }
                return false
            }

            val maxFrames = when (console) {
                ConsoleType.PSX -> 2200
                ConsoleType.N64, ConsoleType.SNES, ConsoleType.GENESIS, ConsoleType.GBA -> 1500
                else -> 1000
            }
            var framesRun = 0
            var framesSinceVisual = 0
            var bestQuality = 0f
            var bestPixels: IntArray? = null
            var bestW = 256
            var bestH = 224
            var lastPixels: IntArray? = null
            var lastW = 256
            var lastH = 224

            while (framesRun < maxFrames && !coverScrapeCancel.get()) {
                val button = if (framesRun >= 120 && (framesRun / 30) % 2 == 1) {
                    when {
                        framesRun >= 360 -> SNESButton.START or SNESButton.A or SNESButton.B
                        framesRun >= 240 -> SNESButton.START or SNESButton.B
                        else -> SNESButton.START
                    }
                } else 0
                if (!NativeCoreBridge.runHeadlessFrames(30, button)) break
                framesRun += 30
                val cw = NativeCoreBridge.getVideoWidth().coerceIn(160, 1024)
                val ch = NativeCoreBridge.getVideoHeight().coerceIn(144, 1024)
                val px = IntArray(cw * ch)
                if (NativeCoreBridge.getFramePixels(px)) {
                    val q = CartridgeManager.evaluateFrameQuality(px, cw, ch)
                    if (q > 0f) {
                        framesSinceVisual += 30
                        lastPixels = px; lastW = cw; lastH = ch
                    }
                    if (q > bestQuality) {
                        bestQuality = q; bestPixels = px; bestW = cw; bestH = ch
                    }
                    if (bestQuality > 0.35f && framesSinceVisual >= 240) break
                }
            }

            val finalPx = if (bestQuality > 0f && bestPixels != null) bestPixels else lastPixels
            val finalW = if (bestQuality > 0f && bestPixels != null) bestW else lastW
            val finalH = if (bestQuality > 0f && bestPixels != null) bestH else lastH
            if (finalPx != null) {
                CartridgeManager.saveCoverFromPixels(this, realCrc, game.title, finalPx, finalW, finalH)
                if (game.crc32 != 0L && game.crc32 != realCrc) {
                    CartridgeManager.saveCoverFromPixels(this, game.crc32, game.title, finalPx, finalW, finalH)
                }
                true
            } else if (console == ConsoleType.N64) {
                val fb = CartridgeManager.createN64CartridgeCover(game.title)
                val ok = CartridgeManager.saveCoverBitmap(this, game.crc32, game.title, fb)
                fb.recycle()
                ok
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun openComposeQuickMenu() {
        if (isFinishing || isDestroyed) return
        pauseEmulation()
        composeState.isRomLoaded = NativeCoreBridge.isRomLoaded() || is3dsActive()
        composeState.menuSnapshot = buildQuickMenuSnapshot()
        composeState.route = ComposeOverlayRoute.QUICK_MENU
        binding.composeOverlay.visibility = View.VISIBLE
        binding.composeOverlay.bringToFront()
    }

    private fun closeComposeOverlay(resumeGame: Boolean) {
        composeState.route = ComposeOverlayRoute.NONE
        binding.composeOverlay.visibility = View.GONE
        isHomeLauncherOpen = false
        if (resumeGame && (NativeCoreBridge.isRomLoaded() || is3dsActive())) {
            resumeEmulation()
        }
    }

    private fun showCartridgeLibrary(showShelfDirectly: Boolean = false, isPlayer2SelectionMode: Boolean = false) {
        if (isFinishing || isDestroyed) return
        openComposeLibrary(
            console = if (isPlayer2SelectionMode) activeConsole else null,
            p2SelectionMode = isPlayer2SelectionMode
        )
    }

    private fun getFileNameFromUri(uri: Uri): String {
        var result: String? = null
        if (uri.scheme == "content") {
            try {
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            result = cursor.getString(idx)
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        if (result.isNullOrBlank()) {
            result = uri.lastPathSegment?.substringAfterLast('/')
        }
        return result ?: "game.rom"
    }

    private fun extractRomBytesAndName(bytes: ByteArray, originalName: String): Pair<ByteArray, String> {
        val lower = originalName.lowercase()
        val isZip = lower.endsWith(".zip") ||
                (bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())
        if (isZip) {
            try {
                // Extensiones de consolas domésticas
                val homeConsoleExts = listOf(".sfc", ".smc", ".nes", ".gb", ".gbc", ".gba", ".md", ".gen", ".z64", ".n64", ".nds")
                val zis = ZipInputStream(bytes.inputStream())
                var entry = zis.nextEntry
                while (entry != null) {
                    val ename = entry.name
                    val elow = ename.lowercase()
                    if (!entry.isDirectory && !ename.startsWith("__MACOSX") && !ename.substringAfterLast('/').startsWith(".")) {
                        val isHomeRom = homeConsoleExts.any { elow.endsWith(it) }
                        if (isHomeRom) {
                            val romBytes = zis.readBytes()
                            zis.close()
                            return Pair(romBytes, ename.substringAfterLast('/'))
                        }
                    }
                    entry = zis.nextEntry
                }
                zis.close()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        return Pair(bytes, originalName)
    }

    private class OffscreenEglContext {
        private var eglDisplay: android.opengl.EGLDisplay = android.opengl.EGL14.EGL_NO_DISPLAY
        private var eglContext: android.opengl.EGLContext = android.opengl.EGL14.EGL_NO_CONTEXT
        private var eglSurface: android.opengl.EGLSurface = android.opengl.EGL14.EGL_NO_SURFACE

        fun init(): Boolean {
            try {
                eglDisplay = android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY)
                if (eglDisplay == android.opengl.EGL14.EGL_NO_DISPLAY) return false
                val version = IntArray(2)
                if (!android.opengl.EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

                val attribList = intArrayOf(
                    android.opengl.EGL14.EGL_RENDERABLE_TYPE, 0x0040 /* EGL_OPENGL_ES3_BIT */ or android.opengl.EGL14.EGL_OPENGL_ES2_BIT,
                    android.opengl.EGL14.EGL_SURFACE_TYPE, android.opengl.EGL14.EGL_PBUFFER_BIT,
                    android.opengl.EGL14.EGL_RED_SIZE, 8,
                    android.opengl.EGL14.EGL_GREEN_SIZE, 8,
                    android.opengl.EGL14.EGL_BLUE_SIZE, 8,
                    android.opengl.EGL14.EGL_ALPHA_SIZE, 8,
                    android.opengl.EGL14.EGL_DEPTH_SIZE, 16,
                    android.opengl.EGL14.EGL_NONE
                )
                val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
                val numConfigs = IntArray(1)
                android.opengl.EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)
                val config = configs[0] ?: return false

                val ctxAttribs = intArrayOf(
                    android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                    android.opengl.EGL14.EGL_NONE
                )
                eglContext = android.opengl.EGL14.eglCreateContext(eglDisplay, config, android.opengl.EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
                if (eglContext == android.opengl.EGL14.EGL_NO_CONTEXT) return false

                val pbufAttribs = intArrayOf(
                    android.opengl.EGL14.EGL_WIDTH, 320,
                    android.opengl.EGL14.EGL_HEIGHT, 240,
                    android.opengl.EGL14.EGL_NONE
                )
                eglSurface = android.opengl.EGL14.eglCreatePbufferSurface(eglDisplay, config, pbufAttribs, 0)
                if (eglSurface == android.opengl.EGL14.EGL_NO_SURFACE) return false

                return android.opengl.EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            } catch (e: Exception) {
                e.printStackTrace()
                return false
            }
        }

        fun release() {
            try {
                if (eglDisplay != android.opengl.EGL14.EGL_NO_DISPLAY) {
                    android.opengl.EGL14.eglMakeCurrent(eglDisplay, android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT)
                    if (eglSurface != android.opengl.EGL14.EGL_NO_SURFACE) {
                        android.opengl.EGL14.eglDestroySurface(eglDisplay, eglSurface)
                    }
                    if (eglContext != android.opengl.EGL14.EGL_NO_CONTEXT) {
                        android.opengl.EGL14.eglDestroyContext(eglDisplay, eglContext)
                    }
                    android.opengl.EGL14.eglTerminate(eglDisplay)
                }
            } catch (_: Exception) {}
            eglDisplay = android.opengl.EGL14.EGL_NO_DISPLAY
            eglContext = android.opengl.EGL14.EGL_NO_CONTEXT
            eglSurface = android.opengl.EGL14.EGL_NO_SURFACE
        }
    }

    private fun autoCompleteCovers(
        games: List<GameCartridge>,
        recycler: RecyclerView,
        btnAutoComplete: Button,
        console: ConsoleType
    ) {
        val missing = games.filter { !it.isSpacer && !CartridgeManager.hasCover(this, it.crc32, it.title) }
        if (missing.isEmpty()) {
            btnAutoComplete.visibility = View.GONE
            return
        }

        val activeRomUri = currentRomUri
        val activeRomCRC = currentRomCRC32
        if (activeRomCRC != 0L && currentRomTitle.isNotBlank()) {
            CartridgeManager.autoSaveSRAM(this, activeConsole, currentRomTitle, activeRomCRC, currentRomFileName)
            CartridgeManager.quickSaveState(this, activeRomCRC, 9)
        }

        val progressDialogView = layoutInflater.inflate(R.layout.dialog_cover_generation_progress, null)
        val txtCoverTitle = progressDialogView.findViewById<TextView>(R.id.txtCoverProgressTitle)
        val txtCoverMsg = progressDialogView.findViewById<TextView>(R.id.txtCoverProgressMessage)
        val progressCoverBar = progressDialogView.findViewById<ProgressBar>(R.id.progressCoverBar)

        txtCoverTitle?.text = "Portadas de ${console.displayName}"
        txtCoverMsg?.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Starting cover generation...", "Iniciando generación de portadas...")
        progressCoverBar?.max = missing.size
        progressCoverBar?.progress = 0

        val progressDialog = AlertDialog.Builder(this)
            .setView(progressDialogView)
            .setCancelable(false)
            .create()

        progressDialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        progressDialog.window?.setWindowAnimations(R.style.RetroDialogAnimation)
        progressDialog.show()

        audioDriver.stop()

        Thread {
            var completed = 0
            val offscreenEgl = if (console == ConsoleType.N64) OffscreenEglContext() else null
            offscreenEgl?.init()

            try {
                // Cargar y verificar core de la consola para el scrapeo
                CoreManager.prepareCore(this, console)

                for ((index, game) in missing.withIndex()) {
                    runOnUiThread {
                        txtCoverMsg?.text = "Generando (${index + 1}/${missing.size}):\n${game.title}"
                        progressCoverBar?.progress = index + 1
                    }

                    try {
                        val uri = Uri.parse(game.uriString)
                        val rawName = getFileNameFromUri(uri)
                        val fileSize = try {
                            contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                        } catch (_: Throwable) { -1L }

                        if (console == ConsoleType.NDS) {
                            val icon = CartridgeManager.extractNdsIcon(this, uri)
                            if (icon != null) {
                                val cover = CartridgeManager.createNdsCartridgeCover(icon, game.title)
                                CartridgeManager.saveCoverBitmap(this, game.crc32, game.title, cover)
                                cover.recycle()
                                icon.recycle()
                                completed++
                            }
                            continue
                        }

                        var loaded = false
                        var realCrc = game.crc32

                        CoreManager.prepareCore(this, console)

                    if (console == ConsoleType.PSP) {
                        continue
                    }
                    if (console == ConsoleType.PSX) {
                        val cleanExt = if (rawName.contains('.')) rawName.substring(rawName.lastIndexOf('.')).lowercase() else ".bin"
                        if (cleanExt == ".bin" || cleanExt == ".img") {
                            val targetBin = File(filesDir, "running_disc.bin")
                            val cueFile = File(filesDir, "running_disc.cue")
                            val tagFile = File(filesDir, "running_disc.tag")
                            val lastUri = if (tagFile.exists()) tagFile.readText() else ""
                            val needsCopy = !targetBin.exists() || (fileSize > 0 && targetBin.length() != fileSize) || (lastUri != uri.toString())

                            if (needsCopy) {
                                contentResolver.openInputStream(uri)?.use { input ->
                                    FileOutputStream(targetBin).use { output ->
                                        val buf = ByteArray(256 * 1024)
                                        var read: Int
                                        while (input.read(buf).also { read = it } != -1) {
                                            output.write(buf, 0, read)
                                        }
                                    }
                                }
                                tagFile.writeText(uri.toString())
                            }

                            cueFile.writeText("FILE \"running_disc.bin\" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\n")
                            loaded = NativeCoreBridge.loadRomFile(cueFile.absolutePath, game.title, console.id)
                        } else {
                            val targetFile = File(filesDir, "running_disc$cleanExt")
                            val tagFile = File(filesDir, "running_disc_other.tag")
                            val lastUri = if (tagFile.exists()) tagFile.readText() else ""
                            File(filesDir, "running_disc.cue").delete()
                            val needsCopy = !targetFile.exists() || (fileSize > 0 && targetFile.length() != fileSize) || (lastUri != uri.toString())

                            if (needsCopy) {
                                contentResolver.openInputStream(uri)?.use { input ->
                                    FileOutputStream(targetFile).use { output ->
                                        val buf = ByteArray(256 * 1024)
                                        var read: Int
                                        while (input.read(buf).also { read = it } != -1) {
                                            output.write(buf, 0, read)
                                        }
                                    }
                                }
                                tagFile.writeText(uri.toString())
                            }
                            loaded = NativeCoreBridge.loadRomFile(targetFile.absolutePath, game.title, console.id)
                        }
                        realCrc = NativeCoreBridge.getRomCRC32().let { if (it != 0L) it else game.crc32 }
                    } else {
                        if (fileSize > 85 * 1024 * 1024L) continue

                        val inputStream = contentResolver.openInputStream(uri)
                        val rawBytes = inputStream?.readBytes()
                        inputStream?.close()

                        if (rawBytes != null && rawBytes.isNotEmpty()) {
                            val (romBytes, realName) = extractRomBytesAndName(rawBytes, rawName)
                            loaded = NativeCoreBridge.loadRom(romBytes, realName, console.id)
                            realCrc = NativeCoreBridge.getRomCRC32().let { if (it != 0L) it else game.crc32 }
                        }
                    }

                    if (loaded) {
                        val maxFrames = when (console) {
                            ConsoleType.PSX -> 2500
                            ConsoleType.N64 -> 1500
                            ConsoleType.SNES, ConsoleType.GENESIS, ConsoleType.GBA -> 1500
                            else -> 1000
                        }
                        var framesRun = 0
                        var framesSinceVisual = 0
                        var bestQuality = 0f
                        var bestPixels: IntArray? = null
                        var bestW = 256
                        var bestH = 224
                        var lastVisualPixels: IntArray? = null
                        var lastVisualW = 256
                        var lastVisualH = 224

                        while (framesRun < maxFrames) {
                            val button = if (framesRun >= 120 && (framesRun / 30) % 2 == 1) {
                                when {
                                    framesRun >= 360 -> SNESButton.START or SNESButton.A or SNESButton.B
                                    framesRun >= 240 -> SNESButton.START or SNESButton.B
                                    else -> SNESButton.START
                                }
                            } else 0
                            if (!NativeCoreBridge.runHeadlessFrames(30, button)) break // cores HW (N64) no corren sin contexto GL
                            framesRun += 30

                            val cw = NativeCoreBridge.getVideoWidth().coerceIn(160, 1024)
                            val ch = NativeCoreBridge.getVideoHeight().coerceIn(144, 1024)
                            val currentPixels = IntArray(cw * ch)

                            if (NativeCoreBridge.getFramePixels(currentPixels)) {
                                val q = CartridgeManager.evaluateFrameQuality(currentPixels, cw, ch)
                                if (q > 0f) {
                                    framesSinceVisual += 30
                                    lastVisualPixels = currentPixels
                                    lastVisualW = cw
                                    lastVisualH = ch
                                }
                                if (q > bestQuality) {
                                    bestQuality = q
                                    bestPixels = currentPixels
                                    bestW = cw
                                    bestH = ch
                                }

                                if (bestQuality > 0.35f && framesSinceVisual >= 240) {
                                    break
                                }
                            }
                        }

                        val finalPixels = if (bestQuality > 0f && bestPixels != null) bestPixels else lastVisualPixels
                        val finalW = if (bestQuality > 0f && bestPixels != null) bestW else lastVisualW
                        val finalH = if (bestQuality > 0f && bestPixels != null) bestH else lastVisualH

                        if (finalPixels != null) {
                            CartridgeManager.saveCoverFromPixels(this, realCrc, game.title, finalPixels, finalW, finalH)
                            if (game.crc32 != 0L && game.crc32 != realCrc) {
                                CartridgeManager.saveCoverFromPixels(this, game.crc32, game.title, finalPixels, finalW, finalH)
                            }
                            completed++
                        } else if (console == ConsoleType.N64) {
                            val fb = CartridgeManager.createN64CartridgeCover(game.title)
                            CartridgeManager.saveCoverBitmap(this, realCrc, game.title, fb)
                            fb.recycle()
                            completed++
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            // Restaurar juego activo si había uno
            if (activeRomUri != null) {
                try {
                    val restoreConsole = runningRomConsole ?: activeConsole
                    if (restoreConsole == ConsoleType.PSX) {
                        val cueFile = File(filesDir, "running_disc.cue")
                        if (cueFile.exists()) {
                            CoreManager.prepareCore(this, restoreConsole)
                            NativeCoreBridge.loadRomFile(cueFile.absolutePath, currentRomTitle, restoreConsole.id)
                            CartridgeManager.autoLoadSRAM(this, restoreConsole, currentRomTitle, activeRomCRC, currentRomFileName)
                            val saveFile = CartridgeManager.getSaveFile(this, currentRomTitle, activeRomCRC, currentRomFileName)
                            NativeCoreBridge.setSramSavePath(saveFile.absolutePath)
                            CartridgeManager.quickLoadState(this, activeRomCRC, 9)
                        }
                    } else {
                        val isStream = contentResolver.openInputStream(activeRomUri)
                        val b = isStream?.readBytes()
                        isStream?.close()
                        if (b != null) {
                            CoreManager.prepareCore(this, restoreConsole)
                            val actName = getFileNameFromUri(activeRomUri)
                            val (romBytes, realName) = extractRomBytesAndName(b, actName)
                            NativeCoreBridge.loadRom(romBytes, realName, restoreConsole.id)
                            CartridgeManager.autoLoadSRAM(this, restoreConsole, currentRomTitle, activeRomCRC, currentRomFileName)
                            val saveFile = CartridgeManager.getSaveFile(this, currentRomTitle, activeRomCRC, currentRomFileName)
                            NativeCoreBridge.setSramSavePath(saveFile.absolutePath)
                            CartridgeManager.quickLoadState(this, activeRomCRC, 9)
                        }
                    }
                } catch (_: Exception) {}
            } else {
                NativeCoreBridge.resetCore()
            }

            if (activeRomUri == null || (runningRomConsole ?: activeConsole) != ConsoleType.PSX) {
                try {
                    File(filesDir, "running_disc.bin").delete()
                    File(filesDir, "running_disc.cue").delete()
                    File(filesDir, "swapped_disc.bin").delete()
                    File(filesDir, "swapped_disc.cue").delete()
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {
        } finally {
            offscreenEgl?.release()
        }

        runOnUiThread {
                progressDialog.dismiss()
                CartridgeManager.clearCache()
                recycler.adapter?.notifyDataSetChanged()
                btnAutoComplete.visibility = View.GONE
                updateMiniCartridgeIcon()
                audioDriver.restart(NativeCoreBridge.getAudioSampleRate())
            }
        }.start()
    }

    private fun startConsoleAchievementsScrape(console: ConsoleType, games: List<GameCartridge>) {
        if (!RetroAchievementsManager.isConfigured(this)) {
            showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Sign in to RetroAchievements from the menu to scrape achievements", "Inicia sesión en RetroAchievements desde el menú para scrapear logros"))
            return
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (resources.displayMetrics.density * 18).toInt()
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.parseColor("#181A20"))
        }

        val txtStatus = TextView(this).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Starting achievement scan for ${games.size} games...", "Iniciando escaneo de logros para ${games.size} juegos...")
            setTextColor(Color.WHITE)
            textSize = 13.5f
            typeface = Typeface.MONOSPACE
            setPadding(0, 0, 0, (resources.displayMetrics.density * 12).toInt())
        }

        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = games.size
            progress = 0
            progressTintList = ColorStateList.valueOf(Color.parseColor("#FFD700"))
            setPadding(0, 0, 0, (resources.displayMetrics.density * 12).toInt())
        }

        val txtDetails = TextView(this).apply {
            text = "Calculando firmas MD5 y vinculando con RetroAchievements..."
            setTextColor(Color.parseColor("#9E9EAE"))
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
        }

        layout.addView(txtStatus)
        layout.addView(progressBar)
        layout.addView(txtDetails)

        val dialog = AlertDialog.Builder(this)
            .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("🏆 Scrape Achievements • ${console.displayName}", "🏆 Scrapear Logros • ${console.displayName}"))
            .setView(layout)
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("CLOSE", "CERRAR")) { d, _ -> d.dismiss() }
            .create()

        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.parseColor("#181A20")))
        dialog.show()

        RetroAchievementsManager.scrapeConsoleAchievements(
            context = this,
            console = console,
            games = games,
            onProgress = { cur, tot, currentTitle ->
                runOnUiThread {
                    if (dialog.isShowing) {
                        progressBar.progress = cur
                        txtStatus.text = "Escaneando ($cur / $tot)..."
                        txtDetails.text = currentTitle
                    }
                }
            },
            onComplete = { found, tot ->
                runOnUiThread {
                    if (dialog.isShowing) {
                        dialog.dismiss()
                    }
                    showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Scan complete! Found achievements for $found of $tot ${console.displayName} games", "¡Scrapeo completado! Se encontraron logros para $found de $tot juegos de ${console.displayName}"))
                }
            }
        )
    }

    private fun showStyledRetroSelectionDialog(
        title: String,
        items: Array<String>,
        selectedIndex: Int = -1,
        onSelected: (Int) -> Unit
    ) {
        pauseEmulation()
        val dialogView = layoutInflater.inflate(R.layout.dialog_link_selection, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setWindowAnimations(R.style.RetroDialogAnimation)

        val txtTitle = dialogView.findViewById<TextView>(R.id.txtLinkDialogTitle)
        val imgIcon = dialogView.findViewById<ImageView>(R.id.imgLinkHeaderIcon)
        txtTitle?.text = title
        imgIcon?.setImageResource(R.drawable.ic_nso_skin)
        imgIcon?.setColorFilter(Color.parseColor("#00E5FF"))

        dialogView.findViewById<View>(R.id.txtLinkDialogSubtitle)?.visibility = View.GONE
        dialogView.findViewById<View>(R.id.cardLinkSameGame)?.visibility = View.GONE
        dialogView.findViewById<View>(R.id.cardLinkOtherGame)?.visibility = View.GONE
        dialogView.findViewById<View>(R.id.cardLinkWireless)?.visibility = View.GONE

        val density = resources.displayMetrics.density
        val scrollHeight = if (items.size > 5) (320f * density).toInt() else LinearLayout.LayoutParams.WRAP_CONTENT
        val scroll = android.widget.ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                scrollHeight
            ).apply {
                marginEnd = (2f * density).toInt()
            }
        }
        val optionsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        items.forEachIndexed { index, itemText ->
            val isCurrent = (index == selectedIndex)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_link_option_card)
                setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (6 * density).toInt()
                }
                isClickable = true
                isFocusable = true
            }

            val tv = TextView(this).apply {
                text = itemText
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (isCurrent) Color.parseColor("#00E5FF") else Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }
            card.addView(tv)

            if (isCurrent) {
                val check = TextView(this).apply {
                    text = "●"
                    textSize = 14f
                    setTextColor(Color.parseColor("#00E5FF"))
                }
                card.addView(check)
            }

            card.setOnClickListener {
                dialog.dismiss()
                onSelected(index)
            }
            optionsLayout.addView(card)
        }

        scroll.addView(optionsLayout)
        val container = dialogView.findViewById<LinearLayout>(R.id.cardLinkSameGame)?.parent as? LinearLayout
        container?.addView(scroll, 2)

        dialogView.findViewById<View>(R.id.btnCancelLinkDialog)?.setOnClickListener {
            dialog.dismiss()
        }

        dialog.setOnDismissListener {
            if (NativeCoreBridge.isRomLoaded() && !isHomeLauncherOpen && composeState.route == ComposeOverlayRoute.NONE) {
                resumeEmulation()
            }
        }
        dialog.show()
    }

    private fun showTamagotchiDialog() {
        if (isFinishing || isDestroyed) return
        pauseEmulation()
        composeState.buddyOverlayVisible = binding.touchOverlay.isTamagotchiVisible && !binding.touchOverlay.isPetHidden
        composeState.route = ComposeOverlayRoute.POCKET_BUDDY
        binding.composeOverlay.visibility = View.VISIBLE
        binding.composeOverlay.bringToFront()
    }

    private fun showThemeDialog() {
        val targetConsole = runningRomConsole ?: activeConsole
        val themes = SkinTheme.getThemesForConsole(targetConsole)
        val names = themes.map { it.displayName }.toTypedArray()
        val currentIdx = themes.indexOfFirst { it.id == binding.touchOverlay.currentTheme.id }
        showStyledRetroSelectionDialog("Skins: ${targetConsole.displayName}", names, currentIdx) { which ->
            val picked = themes[which]
            binding.touchOverlay.currentTheme = picked

            // Recordar skin por consola
            val prefs = getAppPreferences()
            prefs.edit().putString("theme_${targetConsole.id}", picked.id).apply()
            CartridgeManager.clearCache()
            updateMiniCartridgeIcon()
        }
    }

    private fun openRomFilePicker() {
        openRomLauncher.launch(
            arrayOf(
                "application/octet-stream",
                "application/zip",
                "application/x-zip-compressed",
                "*/*"
            )
        )
    }

    private fun configurePeripheralsForGame(console: ConsoleType, title: String, romBytes: ByteArray? = null) {
        val t = title.lowercase(Locale.ROOT)
        when (console) {
            ConsoleType.NES -> {
                val isLightgunGame = t.contains("zapper") || t.contains("lightgun") || t.contains("gun") || t.contains("hunt")
                binding.touchOverlay.isZapperMode = isLightgunGame
                if (NativeCoreBridge.isRomLoaded()) {
                    NativeCoreBridge.setControllerPortDevice(1, if (isLightgunGame) 0x102 else 1)
                }
                binding.touchOverlay.isMouseMode = false
                binding.layoutMouseHud.visibility = View.GONE
                binding.layoutSolarHud.visibility = View.GONE
                enableTiltSensor(false)
            }
            ConsoleType.SNES -> {
                val isMouseGame = t.contains("paint") || t.contains("mouse")
                binding.touchOverlay.isMouseMode = isMouseGame
                binding.layoutMouseHud.visibility = if (isMouseGame) View.VISIBLE else View.GONE
                if (NativeCoreBridge.isRomLoaded()) {
                    NativeCoreBridge.setControllerPortDevice(0, if (isMouseGame) 2 else 1)
                }
                binding.touchOverlay.isZapperMode = false
                binding.layoutSolarHud.visibility = View.GONE
                enableTiltSensor(false)
            }
            ConsoleType.GB -> {
                binding.touchOverlay.isZapperMode = false
                binding.touchOverlay.isMouseMode = false
                binding.layoutMouseHud.visibility = View.GONE
                binding.layoutSolarHud.visibility = View.GONE
                val mbcType = if (romBytes != null && romBytes.size > 0x147) (romBytes[0x147].toInt() and 0xFF) else 0
                val isGbTilt = (mbcType == 0x22)
                enableTiltSensor(isGbTilt)

                val gbPrefs = getAppPreferences()
                val gbLinkBusy = NativeCoreBridge.isLinkActive() || NativeCoreBridge.getGbWirelessRole() != 0
                val gbPrinter = gbPrefs.getBoolean("gb_printer_enabled", false) && !gbLinkBusy
                val gbRumble = if (gbPrinter) false else gbPrefs.getBoolean("gb_rumble_enabled", true)
                isGbPrinterEnabled = gbPrinter
                isCartridgeRumbleEnabled = gbRumble
                if (!gbRumble) cancelContinuousRumble()
                NativeCoreBridge.setGbRumbleEnabled(gbRumble)
                NativeCoreBridge.setGbPrinterEnabled(gbPrinter)
            }
            ConsoleType.GBA -> {
                binding.touchOverlay.isZapperMode = false
                binding.touchOverlay.isMouseMode = false
                binding.layoutMouseHud.visibility = View.GONE

                // Detección por código binario de 4 caracteres en el encabezado de la ROM (0xAC..0xAF)
                val gbaCode = if (romBytes != null && romBytes.size >= 0xB0) {
                    try { String(romBytes, 0xAC, 4, Charsets.US_ASCII).trim() } catch (_: Exception) { "" }
                } else ""

                val isSolarByHeader = gbaCode in listOf("U3IE", "U3IJ", "U3IP", "U32E", "U32J", "U32P", "U33J", "ALYE", "ALYJ")
                val isSolarGame = isSolarByHeader || t.contains("solar") || t.contains("boktai") || t.contains("bokura") || t.contains("tai")

                binding.layoutSolarHud.visibility = if (isSolarGame) View.VISIBLE else View.GONE
                if (isSolarGame) {
                    val curB = binding.touchOverlay.currentBrightness
                    val initialSolar = (curB * 10f).roundToInt().coerceIn(0, 10)
                    binding.seekSolarLevel.progress = initialSolar
                    binding.txtSolarLevel.text = "$initialSolar/10"
                    NativeCoreBridge.setSolarSensorLevel(initialSolar)
                }

                val isTiltByHeader = gbaCode in listOf("KYGE", "KYGJ", "KYGP", "RZWE", "RZWJ", "RZWP", "KHKJ")
                val isTiltGame = isTiltByHeader || t.contains("tilt") || t.contains("twisted")
                enableTiltSensor(isTiltGame)
            }
            else -> {
                binding.touchOverlay.isZapperMode = false
                binding.touchOverlay.isMouseMode = false
                binding.layoutMouseHud.visibility = View.GONE
                binding.layoutSolarHud.visibility = View.GONE
                enableTiltSensor(false)
            }
        }
    }

    private fun applyFastForwardMultiplier(multiplier: Int) {
        val linkOrNet = NativeCoreBridge.isLinkActive() ||
            binding.glSurface.renderer.isWirelessLinkMode ||
            binding.glSurface.renderer.isRemoteClientMode
        val effective = if (linkOrNet) {
            1
        } else {
            when {
                multiplier >= 4 -> 4
                multiplier >= 2 -> 2
                else -> 1
            }
        }
        if (is3dsActive()) {
            com.retrosnes.emulator.core.AzaharRfEngine.setFastForwardMultiplier(effective)
        } else {
            binding.glSurface.renderer.fastForwardMultiplier = effective
        }
        val tint = when (effective) {
            4 -> 0xFFFFD600.toInt()
            2 -> 0xFF00E5FF.toInt()
            else -> Color.WHITE
        }
        binding.btnFastForward.setColorFilter(tint)
        if (effective > 1) {
            binding.txtSpeedBadge.visibility = View.VISIBLE
            binding.txtSpeedBadge.text = "${effective}x"
            binding.txtSpeedBadge.setTextColor(tint)
        } else {
            binding.txtSpeedBadge.visibility = View.GONE
        }
        binding.touchOverlay.tamagotchiWidget.engine.notifyFastForward(effective > 1)
        binding.touchOverlay.invalidate()
    }

    private fun cycleFastForwardMultiplier() {
        val cur = if (is3dsActive()) {
            com.retrosnes.emulator.core.AzaharRfEngine.getFastForwardMultiplier()
        } else {
            binding.glSurface.renderer.fastForwardMultiplier
        }
        val next = when (cur) {
            1 -> 2
            2 -> 4
            else -> 1
        }
        applyFastForwardMultiplier(next)
    }

    private fun is3dsActive(): Boolean =
        (runningRomConsole == ConsoleType.N3DS || activeConsole == ConsoleType.N3DS) &&
            com.retrosnes.emulator.core.AzaharRfEngine.is3dsSessionActive()

    private fun currentDisplayRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: android.view.Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay?.rotation ?: android.view.Surface.ROTATION_0
        }
    }

    private fun attachAzaharSurfaceCallback(sv: android.view.SurfaceView) {
        sv.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {}
            override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                if (activeConsole != ConsoleType.N3DS && runningRomConsole != ConsoleType.N3DS) return
                if (width <= 0 || height <= 0 || !holder.surface.isValid) return

                val isReusedSurface = holder.surface === com.retrosnes.emulator.core.AzaharRfEngine.getLastSurface()
                val (lw, lh) = com.retrosnes.emulator.core.AzaharRfEngine.getLastSurfaceSize()
                if (com.retrosnes.emulator.core.AzaharRfEngine.isRunning() &&
                    isReusedSurface && lw > 0 && lh > 0 && (lw != width || lh != height)
                ) {
                    scheduleAzaharSurfaceRecreate()
                    binding.touchOverlay.apply {
                        loadLayout(LayoutDB.getConsoleBaseKey(ConsoleType.N3DS), resources.configuration.orientation)
                        invalidateChassisCache()
                        invalidate()
                    }
                    return
                }

                last3dsDisplayRotation = currentDisplayRotation()
                val ff = ScreenFormFactor.fromDimensions(width, height)
                com.retrosnes.emulator.core.AzaharRfEngine.onSurfaceChanged(holder.surface, width, height, ff)
                binding.touchOverlay.apply {
                    loadLayout(LayoutDB.getConsoleBaseKey(ConsoleType.N3DS), resources.configuration.orientation)
                    invalidateChassisCache()
                    invalidate()
                }
                val pending = pending3dsLaunch
                if (pending != null) {
                    pending3dsLaunch = null
                    pending.invoke()
                } else if (pendingAzaharResumeAfterRecreate) {
                    pendingAzaharResumeAfterRecreate = false
                    if (!isHomeLauncherOpen && composeState.route == ComposeOverlayRoute.NONE && is3dsActive()) {
                        com.retrosnes.emulator.core.AzaharRfEngine.resume()
                    }
                }
            }
            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                if (activeConsole == ConsoleType.N3DS || runningRomConsole == ConsoleType.N3DS) {
                    if (holder.surface === com.retrosnes.emulator.core.AzaharRfEngine.getLastSurface() ||
                        activeAzaharSurface?.holder === holder
                    ) {
                        com.retrosnes.emulator.core.AzaharRfEngine.onSurfaceDestroyed()
                    }
                }
            }
        })
    }

    private fun scheduleAzaharSurfaceRecreate() {
        azaharRecreateRunnable?.let { binding.gameplayStage.removeCallbacks(it) }
        val r = Runnable {
            azaharRecreateRunnable = null
            recreateAzaharSurfaceNow()
        }
        azaharRecreateRunnable = r
        binding.gameplayStage.postDelayed(r, 120L)
    }

    private fun recreateAzaharSurfaceNow() {
        if (isFinishing || isDestroyed || !is3dsActive()) return
        val shouldResume = (!isHomeLauncherOpen && composeState.route == ComposeOverlayRoute.NONE)
        pendingAzaharResumeAfterRecreate = shouldResume
        com.retrosnes.emulator.core.AzaharRfEngine.pause()

        val oldSv = activeAzaharSurface ?: binding.azaharSurface
        val rawIdx = binding.gameplayStage.indexOfChild(oldSv)
        val overlayIdx = binding.gameplayStage.indexOfChild(binding.touchOverlay)
        val insertIdx = if (rawIdx >= 0) rawIdx else if (overlayIdx > 0) overlayIdx else 1

        if (rawIdx >= 0) {
            binding.gameplayStage.removeViewAt(rawIdx)
        }
        val newSv = android.view.SurfaceView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.VISIBLE
        }
        activeAzaharSurface = newSv
        attachAzaharSurfaceCallback(newSv)
        val safeIdx = insertIdx.coerceIn(0, binding.gameplayStage.childCount)
        binding.gameplayStage.addView(newSv, safeIdx)
    }

    private fun stop3dsIfRunning() {
        pending3dsLaunch = null
        azaharRecreateRunnable?.let { if (::binding.isInitialized) binding.gameplayStage.removeCallbacks(it) }
        azaharRecreateRunnable = null
        pendingAzaharResumeAfterRecreate = false
        if (com.retrosnes.emulator.core.AzaharRfEngine.is3dsSessionActive()) {
            com.retrosnes.emulator.core.AzaharRfEngine.stopGame()
            CartridgeManager.sync3dsSavesToExternalAsync(this)
        }
        if (::binding.isInitialized) {
            runOnUiThread {
                activeAzaharSurface?.visibility = View.GONE
                binding.azaharSurface.visibility = View.GONE
                binding.glSurface.visibility = View.VISIBLE
            }
        }
    }

    private fun regionLabelFor3ds(region: Int): String = when (region) {
        0 -> "JPN"
        1 -> "USA"
        2 -> "EUR"
        3 -> "AUS"
        4 -> "CHN"
        5 -> "KOR"
        6 -> "TWN"
        else -> "Auto"
    }

    private fun languageLabelFor3ds(lang: Int): String = when (lang) {
        0 -> "日本語"
        1 -> "English"
        2 -> "Français"
        3 -> "Deutsch"
        4 -> "Italiano"
        5 -> "Español"
        6 -> "中文"
        7 -> "한국어"
        8 -> "Nederlands"
        9 -> "Português"
        10 -> "Русский"
        11 -> "繁體中文"
        else -> "English"
    }

    private fun show3dsRegionDialog() {
        val items = arrayOf(
            "Auto" to -1, "JPN" to 0, "USA" to 1, "EUR" to 2,
            "AUS" to 3, "CHN" to 4, "KOR" to 5, "TWN" to 6
        )
        val cur = com.retrosnes.emulator.core.AzaharRfEngine.getRegion(this)
        val checked = items.indexOfFirst { it.second == cur }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.qm_3ds_region))
            .setSingleChoiceItems(items.map { it.first }.toTypedArray(), checked) { dlg, which ->
                com.retrosnes.emulator.core.AzaharRfEngine.setRegion(this, items[which].second)
                dlg.dismiss()
                if (is3dsActive()) resumeEmulation()
            }
            .setNegativeButton(getString(R.string.common_cancel)) { _, _ ->
                if (is3dsActive()) resumeEmulation()
            }
            .setOnCancelListener {
                if (is3dsActive()) resumeEmulation()
            }
            .show()
    }

    private fun show3dsLanguageDialog() {
        val items = arrayOf(
            "English" to 1, "Español" to 5, "日本語" to 0, "Français" to 2,
            "Deutsch" to 3, "Italiano" to 4, "Português" to 9
        )
        val cur = com.retrosnes.emulator.core.AzaharRfEngine.getLanguage(this)
        val checked = items.indexOfFirst { it.second == cur }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.qm_3ds_lang))
            .setSingleChoiceItems(items.map { it.first }.toTypedArray(), checked) { dlg, which ->
                com.retrosnes.emulator.core.AzaharRfEngine.setLanguage(this, items[which].second)
                dlg.dismiss()
                if (is3dsActive()) resumeEmulation()
            }
            .setNegativeButton(getString(R.string.common_cancel)) { _, _ ->
                if (is3dsActive()) resumeEmulation()
            }
            .setOnCancelListener {
                if (is3dsActive()) resumeEmulation()
            }
            .show()
    }

    private fun show3dsMiiProfileDialog() {
        val current = com.retrosnes.emulator.core.AzaharRfEngine.getMiiProfile(this)
        val isEs = resources.configuration.locales[0].language.startsWith("es")
        val colorLabels = if (isEs) {
            com.retrosnes.emulator.core.AzaharMiiDbGenerator.COLOR_LABELS_ES
        } else {
            com.retrosnes.emulator.core.AzaharMiiDbGenerator.COLOR_LABELS_EN
        }
        val padPx = (20 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padPx, (12 * resources.displayMetrics.density).toInt(), padPx, 0)
        }
        val nameInput = android.widget.EditText(this).apply {
            setText(current.name)
            hint = getString(R.string.qm_3ds_mii_name_hint)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#8892A6"))
            isSingleLine = true
            filters = arrayOf(
                android.text.InputFilter.LengthFilter(
                    com.retrosnes.emulator.core.AzaharMiiDbGenerator.MAX_NAME_LEN
                )
            )
        }
        val genderLabel = TextView(this).apply {
            text = getString(R.string.qm_3ds_mii_gender)
            setTextColor(Color.parseColor("#B0B8C8"))
            textSize = 12f
            setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0, 4)
        }
        val genderGroup = android.widget.RadioGroup(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val radioMale = android.widget.RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.qm_3ds_mii_male)
            setTextColor(Color.WHITE)
            isChecked = !current.isFemale
        }
        val radioFemale = android.widget.RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.qm_3ds_mii_female)
            setTextColor(Color.WHITE)
            isChecked = current.isFemale
        }
        genderGroup.addView(radioMale)
        genderGroup.addView(radioFemale)

        val colorLabel = TextView(this).apply {
            text = getString(R.string.qm_3ds_mii_color)
            setTextColor(Color.parseColor("#B0B8C8"))
            textSize = 12f
            setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0, 4)
        }
        val colorSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                colorLabels
            )
            setSelection(current.favoriteColor.coerceIn(0, colorLabels.lastIndex))
        }

        container.addView(nameInput)
        container.addView(genderLabel)
        container.addView(genderGroup)
        container.addView(colorLabel)
        container.addView(colorSpinner)

        val dlg = AlertDialog.Builder(this)
            .setTitle(getString(R.string.qm_3ds_mii_dialog_title))
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val updated = com.retrosnes.emulator.core.AzaharMiiDbGenerator.MiiProfile(
                    name = nameInput.text?.toString() ?: "SF-EMU",
                    isFemale = radioFemale.isChecked,
                    favoriteColor = colorSpinner.selectedItemPosition.coerceIn(0, 11)
                )
                com.retrosnes.emulator.core.AzaharRfEngine.saveMiiProfile(this, updated)
                showToast(getString(R.string.notice_3ds_mii_saved, updated.name))
                composeState.menuSnapshot = buildQuickMenuSnapshot()
                if (is3dsActive()) resumeEmulation()
            }
            .setNegativeButton(getString(R.string.common_cancel)) { _, _ ->
                if (is3dsActive()) resumeEmulation()
            }
            .setOnCancelListener {
                if (is3dsActive()) resumeEmulation()
            }
            .create()
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.parseColor("#1C1C28")))
        dlg.show()
    }

    private fun show3dsSwkbdBlocking(
        config: org.citra.citra_emu.applets.SoftwareKeyboard.KeyboardConfig
    ): org.citra.citra_emu.applets.SoftwareKeyboard.KeyboardData {
        val swkbd = org.citra.citra_emu.applets.SoftwareKeyboard
        val okBtn = swkbd.okButtonIndex(config.buttonConfig)
        val hasCancel = swkbd.hasCancelButton(config.buttonConfig)
        val cancelBtn = swkbd.cancelButtonIndex(config.buttonConfig)

        val latch = java.util.concurrent.CountDownLatch(1)
        var resultText = ""
        var resultBtn = okBtn
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)

        fun finishWith(text: String, btn: Int) {
            if (finished.compareAndSet(false, true)) {
                resultText = text
                resultBtn = btn
                latch.countDown()
            }
        }

        runOnUiThread {
            if (isFinishing || isDestroyed) {
                finishWith("SF-EMU", okBtn)
                return@runOnUiThread
            }
            val padPx = (20 * resources.displayMetrics.density).toInt()
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padPx, (12 * resources.displayMetrics.density).toInt(), padPx, 0)
            }
            val input = android.widget.EditText(this).apply {
                setText("")
                hint = config.hintText.ifBlank { "SF-EMU" }
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#8892A6"))
                isSingleLine = !config.multilineMode
                if (config.maxTextLength > 0) {
                    filters = arrayOf(android.text.InputFilter.LengthFilter(config.maxTextLength))
                }
            }
            val errorText = TextView(this).apply {
                setTextColor(Color.parseColor("#FF6B6B"))
                textSize = 12f
                visibility = View.GONE
                setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, 0)
            }
            container.addView(input)
            container.addView(errorText)

            val okLabel = config.buttonText.getOrNull(okBtn)?.takeIf { it.isNotBlank() }
                ?: getString(android.R.string.ok)
            val cancelLabel = config.buttonText.getOrNull(0)?.takeIf { it.isNotBlank() }
                ?: getString(R.string.common_cancel)
            val midLabel = if (config.buttonConfig == 2) {
                config.buttonText.getOrNull(1)?.takeIf { it.isNotBlank() }
            } else null

            val builder = AlertDialog.Builder(this)
                .setTitle(getString(R.string.qm_3ds_swkbd_title))
                .setView(container)
                .setCancelable(hasCancel)
                .setPositiveButton(okLabel, null)

            if (hasCancel) {
                builder.setNegativeButton(cancelLabel) { _, _ ->
                    finishWith("", cancelBtn)
                }
                builder.setOnCancelListener {
                    finishWith("", cancelBtn)
                }
            }
            if (midLabel != null) {
                builder.setNeutralButton(midLabel) { _, _ ->
                    finishWith(input.text?.toString() ?: "", 1)
                }
            }

            val dlg = builder.create()
            dlg.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.parseColor("#1C1C28")))
                setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            }
            dlg.setOnDismissListener {
                if (!finished.get()) {
                    finishWith("", if (hasCancel) cancelBtn else okBtn)
                }
            }
            dlg.show()
            input.requestFocus()

            // Validate before dismissing so invalid inputs stay editable and never abort the game
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val candidate = input.text?.toString() ?: ""
                val inputErr = runCatching { swkbd.ValidateInput(candidate) }
                    .getOrDefault(org.citra.citra_emu.applets.SoftwareKeyboard.ValidationError.None)
                val filterErr = if (inputErr == org.citra.citra_emu.applets.SoftwareKeyboard.ValidationError.None) {
                    runCatching { swkbd.ValidateFilters(candidate) }
                        .getOrDefault(org.citra.citra_emu.applets.SoftwareKeyboard.ValidationError.None)
                } else inputErr

                if (filterErr != org.citra.citra_emu.applets.SoftwareKeyboard.ValidationError.None) {
                    errorText.text = getString(R.string.qm_3ds_swkbd_invalid, filterErr.name)
                    errorText.visibility = View.VISIBLE
                } else {
                    errorText.visibility = View.GONE
                    finishWith(candidate, okBtn)
                    dlg.dismiss()
                }
            }
        }
        runCatching { latch.await() }
        return org.citra.citra_emu.applets.SoftwareKeyboard.KeyboardData(resultText, resultBtn)
    }

    private fun captureStateThumbFromSurface(
        surfaceView: android.view.SurfaceView,
        crc: Long,
        slot: Int,
        is3ds: Boolean
    ) {
        if (crc == 0L || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return
        if (surfaceView.width <= 0 || surfaceView.height <= 0 || !surfaceView.holder.surface.isValid) return
        val bmp = Bitmap.createBitmap(surfaceView.width, surfaceView.height, Bitmap.Config.ARGB_8888)
        runCatching {
            android.view.PixelCopy.request(surfaceView, bmp, { code ->
                if (code == android.view.PixelCopy.SUCCESS) {
                    val finalBmp = if (is3ds) {
                        val ff = ScreenFormFactor.fromDimensions(surfaceView.width, surfaceView.height)
                        val topRect = com.retrosnes.emulator.core.AzaharRfEngine.computeScreenRects(
                            surfaceView.width, surfaceView.height, ff,
                            com.retrosnes.emulator.core.AzaharRfEngine.isSwapScreens(this),
                            resources.displayMetrics.density
                        ).top
                        runCatching {
                            Bitmap.createBitmap(
                                bmp,
                                topRect.left.coerceIn(0, bmp.width - 1),
                                topRect.top.coerceIn(0, bmp.height - 1),
                                topRect.width().coerceIn(1, bmp.width - topRect.left.coerceIn(0, bmp.width - 1)),
                                topRect.height().coerceIn(1, bmp.height - topRect.top.coerceIn(0, bmp.height - 1))
                            )
                        }.getOrDefault(bmp)
                    } else {
                        bmp
                    }
                    CartridgeManager.saveStateThumbnailBitmap(this, crc, slot, finalBmp)
                    if (finalBmp !== bmp) finalBmp.recycle()
                }
                bmp.recycle()
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        }.onFailure {
            bmp.recycle()
        }
    }

    private fun capture3dsCover(crc: Long, title: String) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return
        val surf = activeAzaharSurface ?: binding.azaharSurface
        if (surf.width <= 0 || surf.height <= 0 || !surf.holder.surface.isValid) {
            showToast(getString(R.string.notice_cover_failed))
            return
        }
        val bmp = Bitmap.createBitmap(surf.width, surf.height, Bitmap.Config.ARGB_8888)
        android.view.PixelCopy.request(surf, bmp, { code ->
            if (code == android.view.PixelCopy.SUCCESS) {
                val ff = ScreenFormFactor.fromDimensions(surf.width, surf.height)
                val topRect = com.retrosnes.emulator.core.AzaharRfEngine.computeScreenRects(
                    surf.width, surf.height, ff,
                    com.retrosnes.emulator.core.AzaharRfEngine.isSwapScreens(this),
                    resources.displayMetrics.density
                ).top
                val cropped = runCatching {
                    Bitmap.createBitmap(
                        bmp,
                        topRect.left.coerceIn(0, bmp.width - 1),
                        topRect.top.coerceIn(0, bmp.height - 1),
                        topRect.width().coerceIn(1, bmp.width - topRect.left.coerceIn(0, bmp.width - 1)),
                        topRect.height().coerceIn(1, bmp.height - topRect.top.coerceIn(0, bmp.height - 1))
                    )
                }.getOrDefault(bmp)
                CartridgeManager.saveCoverBitmap(this, crc, title, cropped)
                if (cropped !== bmp) cropped.recycle()
                bmp.recycle()
                CartridgeManager.clearCache()
                com.retrosnes.emulator.ui.compose.LibraryCoverCache.clear()
                composeState.coverCacheVersion++
                showToast(getString(R.string.notice_cover_saved))
            } else {
                bmp.recycle()
                showToast(getString(R.string.notice_cover_failed))
            }
        }, android.os.Handler(android.os.Looper.getMainLooper()))
    }

    private fun prepareFreshAzaharSurfaceForLaunch(): android.view.SurfaceView {
        val oldSv = activeAzaharSurface ?: binding.azaharSurface
        val rawIdx = binding.gameplayStage.indexOfChild(oldSv)
        val overlayIdx = binding.gameplayStage.indexOfChild(binding.touchOverlay)
        val insertIdx = if (rawIdx >= 0) rawIdx else if (overlayIdx > 0) overlayIdx else 1

        if (rawIdx >= 0) {
            binding.gameplayStage.removeViewAt(rawIdx)
        }
        val newSv = android.view.SurfaceView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.VISIBLE
        }
        activeAzaharSurface = newSv
        attachAzaharSurfaceCallback(newSv)
        val safeIdx = insertIdx.coerceIn(0, binding.gameplayStage.childCount)
        binding.gameplayStage.addView(newSv, safeIdx)
        return newSv
    }

    private fun launch3dsGame(uri: Uri, preferredTitle: String?, preferredCrc: Long, rawFilename: String) {
        if (!com.retrosnes.emulator.core.AzaharRfEngine.isSupportedOnDevice(this)) {
            showToast(getString(R.string.qm_3ds_unsupported))
            openComposeLibrary(null)
            return
        }

        // Pause GL/audio instantaneously (never destroy EGL or block UI thread!)
        binding.glSurface.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
        audioDriver.pause()
        discardAllTempResumeState(exceptUri = uri, exceptConsole = ConsoleType.N3DS)

        // Wait briefly for any in-flight SF-CoreSuspend and unload libretro cleanly on a background thread
        val priorLatch = pendingSuspendLatch
        if (priorLatch != null || NativeCoreBridge.isRomLoaded()) {
            Thread({
                runCatching { priorLatch?.await(2500L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                if (NativeCoreBridge.isRomLoaded()) {
                    val glLatch = java.util.concurrent.CountDownLatch(1)
                    binding.glSurface.queueEvent {
                        runCatching { NativeCoreBridge.destroyHwGlResources() }
                        glLatch.countDown()
                    }
                    binding.glSurface.requestRender()
                    runCatching { glLatch.await(800L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    NativeCoreBridge.unloadCore()
                }
                audioDriver.stop()
                runOnUiThread {
                    proceedLaunch3dsGame(uri, preferredTitle, preferredCrc, rawFilename)
                }
            }, "SF-3dsPrep").start()
            return
        }
        proceedLaunch3dsGame(uri, preferredTitle, preferredCrc, rawFilename)
    }

    private fun proceedLaunch3dsGame(uri: Uri, preferredTitle: String?, preferredCrc: Long, rawFilename: String) {

        // Handle installable .cia/.zcia/.bcia titles seamlessly first
        if (com.retrosnes.emulator.core.AzaharRfEngine.isCiaFilename(rawFilename) &&
            com.retrosnes.emulator.core.AzaharRfEngine.getCachedCiaAppPath(this, uri) == null
        ) {
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(60, 45, 60, 45)
                gravity = Gravity.CENTER_VERTICAL
                addView(ProgressBar(this@MainActivity).apply { isIndeterminate = true })
                addView(TextView(this@MainActivity).apply {
                    text = "  ${getString(R.string.n3ds_installing_cia)}"
                    setTextColor(Color.WHITE)
                    textSize = 14f
                })
            }
            val dlg = AlertDialog.Builder(this)
                .setCancelable(false)
                .setView(layout)
                .create()
            dlg.window?.setBackgroundDrawable(ColorDrawable(Color.parseColor("#1C1C28")))
            dlg.show()

            Thread {
                val res = com.retrosnes.emulator.core.AzaharRfEngine.installOrResolveCiaAppPath(this@MainActivity, uri)
                runOnUiThread {
                    runCatching { if (dlg.isShowing) dlg.dismiss() }
                    res.fold(
                        onSuccess = { appPath ->
                            launch3dsGameWithResolvedPath(uri, preferredTitle, preferredCrc, rawFilename, appPath)
                        },
                        onFailure = { err ->
                            val msg = if (err.message?.contains("Encrypted", true) == true) {
                                getString(R.string.qm_3ds_encrypted_error)
                            } else {
                                getString(R.string.qm_3ds_core_error, err.message ?: "CIA install failed")
                            }
                            showToast(msg)
                            openComposeLibrary(ConsoleType.N3DS)
                        }
                    )
                }
            }.start()
            return
        }

        val cachedCia = if (com.retrosnes.emulator.core.AzaharRfEngine.isCiaFilename(rawFilename)) {
            com.retrosnes.emulator.core.AzaharRfEngine.getCachedCiaAppPath(this, uri)?.let { "!$it" }
        } else null
        launch3dsGameWithResolvedPath(uri, preferredTitle, preferredCrc, rawFilename, cachedCia)
    }

    private fun launch3dsGameWithResolvedPath(
        uri: Uri,
        preferredTitle: String?,
        preferredCrc: Long,
        rawFilename: String,
        preResolvedPath: String?
    ) {
        val derivedTitle = rawFilename.substringBeforeLast(".")
            .replace("_", " ")
            .replace(Regex("\\[.*?\\]|\\(.*?\\)"), "")
            .trim()
        val title = if (!preferredTitle.isNullOrBlank()) preferredTitle else derivedTitle.ifBlank { "3DS Game" }
        val crc = if (preferredCrc != 0L) preferredCrc else (title.hashCode().toLong() and 0xFFFFFFFFL)

        activeConsole = ConsoleType.N3DS
        runningRomConsole = ConsoleType.N3DS
        activeTouchPlayer = 1
        binding.touchOverlay.activeTouchPlayer = 1
        updatePlayerSwitchBadgeAppearance()
        currentRomUri = uri
        currentRomTitle = title
        currentRomFileName = rawFilename.substringBeforeLast(".")
        currentRomRawFilename = rawFilename
        currentRomCRC32 = crc
        currentRomPkVaultCompatible = false
        current3dsProgramId = 0L
        val cachedCiaForProbe = preResolvedPath?.takeIf { it.startsWith("!") }?.removePrefix("!")
        Thread({
            val pid = com.retrosnes.emulator.pkvault.Pk3dsIconExtractor.readProgramIdFromUriOrFile(
                this@MainActivity, uri, cachedCiaForProbe
            )
            if (pid != 0L && currentRomUri == uri) {
                current3dsProgramId = pid
                val tidLow = String.format(java.util.Locale.US, "%08x", pid and 0xFFFFFFFFL)
                currentRomPkVaultCompatible =
                    com.retrosnes.emulator.pkvault.Pk3dsSaveEngine.POKEMON_TITLE_IDS.containsKey(tidLow)
            }
        }, "3DS-TitleId-Probe").start()

        binding.txtGameTitle.text = title
        binding.glSurface.renderer.isEmulationPaused = true
        binding.glSurface.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
        binding.glSurface.visibility = View.GONE
        audioDriver.pause()

        val prefs = getAppPreferences()
        val savedThemeId = prefs.getString("theme_3ds", null)
        binding.touchOverlay.n3dsSwapScreens = com.retrosnes.emulator.core.AzaharRfEngine.isSwapScreens(this)
        binding.touchOverlay.currentConsole = ConsoleType.N3DS
        binding.touchOverlay.currentTheme = SkinTheme.fromId(savedThemeId, ConsoleType.N3DS)
        binding.touchOverlay.loadLayout(LayoutDB.getConsoleBaseKey(ConsoleType.N3DS), resources.configuration.orientation)
        binding.touchOverlay.visibility = View.VISIBLE
        binding.touchOverlay.alpha = 1f
        binding.touchOverlay.invalidateChassisCache()
        binding.touchOverlay.invalidate()

        // Always create a fresh visible SurfaceView so Vulkan never receives a stale/destroyed surface on resume!
        val sv = prepareFreshAzaharSurfaceForLaunch()
        closeComposeOverlay(resumeGame = false)
        CartridgeManager.recordRecentGame(this, GameCartridge(uri.toString(), title, crc, ConsoleType.N3DS))
        composeState.recentGamesVersion++
        PlaytimeManager.onGameStarted(this, crc, title)

        val startedFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val startBlock = {
            if (startedFlag.compareAndSet(false, true)) {
                val targetSv = activeAzaharSurface ?: binding.azaharSurface
                val surf = targetSv.holder.surface
                val w = if (targetSv.width > 0) targetSv.width else binding.gameplayStage.width
                val h = if (targetSv.height > 0) targetSv.height else binding.gameplayStage.height
                val ff = ScreenFormFactor.fromDimensions(w, h)
                last3dsDisplayRotation = currentDisplayRotation()
                val disp = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) display else null
                val refresh = disp?.refreshRate ?: 60f
                val maxRefresh = disp?.supportedModes?.maxOfOrNull { it.refreshRate } ?: refresh

                Thread({
                    runCatching { pendingSuspendLatch?.await(2500L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    val ok = com.retrosnes.emulator.core.AzaharRfEngine.startGame(
                        this@MainActivity, uri, rawFilename, surf, w, h, ff, refresh, maxRefresh, preResolvedPath
                    )
                    runOnUiThread {
                        if (!ok) {
                            showToast(getString(R.string.qm_3ds_core_error, "Init failed"))
                            activeAzaharSurface?.visibility = View.GONE
                            binding.azaharSurface.visibility = View.GONE
                            openComposeLibrary(ConsoleType.N3DS)
                        } else {
                            val myGen = launchGeneration
                            val resumeSnap = pendingTempResume?.takeIf {
                                it.console == ConsoleType.N3DS && it.uri == uri && it.tid3ds != 0L
                            }
                            pendingTempResume = null
                            if (resumeSnap != null) {
                                val resumeTid = resumeSnap.tid3ds
                                Thread({
                                    val deadline = System.currentTimeMillis() + 6000L
                                    var ready = false
                                    while (System.currentTimeMillis() < deadline && is3dsActive() && launchGeneration == myGen) {
                                        if (com.retrosnes.emulator.core.AzaharRfEngine.isRunning() &&
                                            com.retrosnes.emulator.core.AzaharRfEngine.getCurrentFps() > 1.0
                                        ) {
                                            ready = true
                                            break
                                        }
                                        runCatching { Thread.sleep(150L) }
                                    }
                                    if (ready && is3dsActive() && launchGeneration == myGen &&
                                        com.retrosnes.emulator.core.AzaharRfEngine.getTempResumeStateFile(this@MainActivity, resumeTid) != null
                                    ) {
                                        runCatching { Thread.sleep(600L) }
                                        if (is3dsActive() && launchGeneration == myGen) {
                                            com.retrosnes.emulator.core.AzaharRfEngine.loadTempResumeState(this@MainActivity, resumeTid)
                                        }
                                    }
                                }, "SF-3dsTempResume").apply { isDaemon = true; start() }
                            }
                            RetroAchievementsManager.startActiveGameSession(this@MainActivity, ConsoleType.N3DS, title, uri)
                            updateMiniCartridgeIcon()
                            updateGameplayCutoutBackdrop()
                            startFpsUpdater()
                        }
                    }
                }, "AzaharBoot").start()
            }
        }

        // Wait cleanly for SurfaceHolder.Callback.surfaceChanged to supply the brand-new valid Surface
        pending3dsLaunch = startBlock
        sv.postDelayed({
            val curSv = activeAzaharSurface ?: binding.azaharSurface
            val curW = if (curSv.width > 0) curSv.width else binding.gameplayStage.width
            val curH = if (curSv.height > 0) curSv.height else binding.gameplayStage.height
            if (!startedFlag.get() && curSv.holder.surface.isValid && curW > 0 && curH > 0) {
                pending3dsLaunch = null
                startBlock()
            }
        }, 700L)
    }

    private fun applyPsxControllerDevice(analogEnabled: Boolean) {
        if (NativeCoreBridge.isRomLoaded() && (runningRomConsole ?: activeConsole) == ConsoleType.PSX) {
            // PCSX ReARMed: 517 = RETRO_DEVICE_SUBCLASS(RETRO_DEVICE_ANALOG, 2) DualShock; 1 = Standard Digital
            NativeCoreBridge.setControllerPortDevice(0, if (analogEnabled) 517 else 1)
        }
    }

    private fun showPspLanguageDialog() {
        val prefs = getAppPreferences()
        val current = prefs.getString("psp_language", "automatic") ?: "automatic"
        val items = arrayOf(
            "Auto" to "automatic",
            "English" to "en_US",
            "Español" to "es_ES",
            "日本語 (Japanese)" to "ja_JP",
            "Français" to "fr_FR",
            "Deutsch" to "de_DE",
            "Italiano" to "it_IT",
            "Português" to "pt_PT"
        )
        val labels = items.map { it.first }.toTypedArray()
        val checked = items.indexOfFirst { it.second == current }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.qm_psp_lang))
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val (label, code) = items[which]
                prefs.edit().putString("psp_language", code).apply()
                NativeCoreBridge.setPspLanguage(code)
                dialog.dismiss()
                showToast(getString(R.string.notice_psp_lang_applied, label))
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun loadRomFromUri(uri: Uri, preferredTitle: String? = null, preferredConsole: ConsoleType? = null, preferredCrc: Long = 0L) {
        val myGen = launchGeneration
        pauseEmulation()
        applyFastForwardMultiplier(1)
        if (isWirelessMultiplayer) {
            stopWirelessSession(reason = null)
        }
        val expectedConsole = preferredConsole ?: runCatching { ConsoleType.fromExtension(getFileNameFromUri(uri)) }.getOrNull()
        if (expectedConsole != null) {
            discardAllTempResumeState(exceptUri = uri, exceptConsole = expectedConsole)
        } else {
            discardAllTempResumeState(exceptUri = uri, exceptConsole = null)
        }
        val prevConsole = activeConsole
        val prevTitle = currentRomTitle
        val prevCrc = currentRomCRC32
        val prevFileName = currentRomFileName
        val wasLinkActive = NativeCoreBridge.isLinkActive()
        RetroAchievementsManager.stopActiveGameSession()
        binding.touchOverlay.tamagotchiWidget.engine.notifyLinkCable(false)

        Thread({
            try {
                // Ensure any previous SF-CoreSuspend finishes before touching cores or surfaces
                runCatching { pendingSuspendLatch?.await(2500L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                if (wasLinkActive || isWirelessMultiplayer) {
                    stopLinkCableSessionInternal()
                    runOnUiThread {
                        isP2SameGameClone = false
                        activeTouchPlayer = 1
                        binding.touchOverlay.activeTouchPlayer = 1
                        NativeCoreBridge.setActiveScreen(0)
                        updatePlayerSwitchBadgeAppearance()
                        binding.glSurface.renderer.updateProjection()
                        binding.touchOverlay.tamagotchiWidget.engine.notifyLinkCable(false)
                    }
                }
                if (prevCrc != 0L && prevTitle.isNotBlank()) {
                    CartridgeManager.autoSaveSRAM(this@MainActivity, prevConsole, prevTitle, prevCrc, prevFileName)
                }

                val rawFilename = getFileNameFromUri(uri)
                val detectedConsole = preferredConsole ?: ConsoleType.fromExtension(rawFilename)

                if (detectedConsole == ConsoleType.N3DS) {
                    runOnUiThread {
                        launch3dsGame(uri, preferredTitle, preferredCrc, rawFilename)
                    }
                    return@Thread
                }

                // Stopping any active 3DS session before launching a libretro core
                stop3dsIfRunning()

                val fileSize = try {
                    contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                } catch (_: Throwable) { -1L }

                val isLargeOrDisc = (detectedConsole == ConsoleType.PSX) || (detectedConsole == ConsoleType.PSP) || (fileSize > 35 * 1024 * 1024L)

                val success: Boolean
                val effectiveFilename: String
                val console: ConsoleType
                var romBytes: ByteArray? = null

                if (isLargeOrDisc) {
                    console = detectedConsole
                    effectiveFilename = rawFilename
                    val cleanExt = if (rawFilename.contains('.')) "." + rawFilename.substringAfterLast('.').lowercase() else ".bin"

                    if (cleanExt == ".cue") {
                        runOnUiThread {
                            showToast(getString(R.string.notice_psx_select_bin))
                            resumeEmulation()
                        }
                        return@Thread
                    } else if (cleanExt == ".bin" || cleanExt == ".img") {
                        val targetBin = File(filesDir, "running_disc.bin")
                        val tagFile = File(filesDir, "running_disc.tag")
                        val lastUri = if (tagFile.exists()) tagFile.readText() else ""
                        val needsCopy = !targetBin.exists() || (fileSize > 0 && targetBin.length() != fileSize) || (lastUri != uri.toString())
                        if (needsCopy) {
                            contentResolver.openInputStream(uri)?.use { input ->
                                FileOutputStream(targetBin).use { output ->
                                    val buf = ByteArray(256 * 1024)
                                    var read: Int
                                    while (input.read(buf).also { read = it } != -1) {
                                        output.write(buf, 0, read)
                                    }
                                }
                            }
                            try { tagFile.writeText(uri.toString()) } catch (_: Exception) {}
                        }

                        // Always generate a matching .cue in the same folder pointing directly to running_disc.bin
                        val cueFile = File(filesDir, "running_disc.cue")
                        cueFile.writeText("FILE \"running_disc.bin\" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\n")

                        if (console == ConsoleType.PSX) {
                            val psxRes = getAppPreferences().getInt("psx_resolution_factor", 1).coerceIn(1, 3)
                            NativeCoreBridge.setPsxResolution(psxRes)
                        }
                        CoreManager.prepareCore(this@MainActivity, console)
                        // Boot through the cue file so PCSX ReARMed gets track layout MODE2/2352 guaranteed!
                        success = NativeCoreBridge.loadRomFile(cueFile.absolutePath, effectiveFilename, console.id)
                    } else {
                        // Other formats: .chd, .pbp, .iso (self-contained images)
                        val targetFile = File(filesDir, "running_disc$cleanExt")
                        val tagFile = File(filesDir, "running_disc_other.tag")
                        val lastUri = if (tagFile.exists()) tagFile.readText() else ""
                        // Delete any stale .cue so it doesn't conflict
                        File(filesDir, "running_disc.cue").delete()

                        // Delete stale running_disc image files of other extensions only; never delete saves/backups/tags
                        val staleDiscExts = setOf(".bin", ".img", ".iso", ".chd", ".pbp", ".cso", ".nds", ".dsi", ".ids", ".cue")
                        filesDir.listFiles()?.forEach { f ->
                            val ext = if (f.name.contains('.')) "." + f.name.substringAfterLast('.').lowercase() else ""
                            if (f.name.startsWith("running_disc.") && ext in staleDiscExts && f.name != "running_disc$cleanExt") {
                                f.delete()
                            }
                        }

                        val needsCopy = !targetFile.exists() || (fileSize > 0 && targetFile.length() != fileSize) || (lastUri != uri.toString())
                        if (needsCopy) {
                            contentResolver.openInputStream(uri)?.use { input ->
                                FileOutputStream(targetFile).use { output ->
                                    val buf = ByteArray(256 * 1024)
                                    var read: Int
                                    while (input.read(buf).also { read = it } != -1) {
                                        output.write(buf, 0, read)
                                    }
                                }
                            }
                            try { tagFile.writeText(uri.toString()) } catch (_: Exception) {}
                        }

                        if (console == ConsoleType.PSP) {
                            val prefs = getAppPreferences()
                            val pspRes = prefs.getInt("psp_resolution", 1).coerceIn(1, 3)
                            val pspFrameskip = prefs.getBoolean("psp_auto_frameskip", false)
                            val pspLang = prefs.getString("psp_language", "automatic") ?: "automatic"
                            NativeCoreBridge.setPspResolution(pspRes)
                            NativeCoreBridge.setPspAutoFrameskip(pspFrameskip)
                            NativeCoreBridge.setPspLanguage(pspLang)
                        } else if (console == ConsoleType.N64) {
                            purgeStaleN64TextureCache()
                            val n64Res = getAppPreferences().getInt("n64_resolution", 1).coerceIn(1, 3)
                            NativeCoreBridge.setN64Resolution(n64Res)
                        } else if (console == ConsoleType.PSX) {
                            val psxRes = getAppPreferences().getInt("psx_resolution_factor", 1).coerceIn(1, 3)
                            NativeCoreBridge.setPsxResolution(psxRes)
                        }
                        CoreManager.prepareCore(this@MainActivity, console)
                        var headerPkCompat = false
                        if (console == ConsoleType.N64) {
                            val header64 = try {
                                java.io.FileInputStream(targetFile).use { fis ->
                                    val h = ByteArray(0x40)
                                    val n = fis.read(h)
                                    if (n >= 0x40) h else null
                                }
                            } catch (_: Exception) { null }
                            prepareN64PaksBeforeLoad(header64, preferredTitle ?: effectiveFilename)
                        } else if (console in listOf(ConsoleType.GB, ConsoleType.GBA, ConsoleType.NDS)) {
                            val headerSlice = try {
                                java.io.FileInputStream(targetFile).use { fis ->
                                    val h = ByteArray(0x200)
                                    val n = fis.read(h)
                                    if (n > 0) (if (n < h.size) h.copyOf(n) else h) else null
                                }
                            } catch (_: Exception) { null }
                            headerPkCompat = if (headerSlice != null) {
                                com.retrosnes.emulator.pkvault.PkSaveEngine.isMainlinePokemonRomHeader(console, headerSlice)
                            } else false
                            if (console == ConsoleType.NDS) {
                                val ndsLang = getAppPreferences().getString("nds_language", "Spanish") ?: "Spanish"
                                NativeCoreBridge.setNdsLanguage(ndsLang)
                                binding.touchOverlay.isNdsMicActive = getAppPreferences().getBoolean("nds_mic_enabled", false)
                                val ndsBaseName = effectiveFilename.substringBeforeLast(".")
                                val ndsSave = CartridgeManager.migrateLegacyNdsSaveIfNeeded(
                                    this@MainActivity,
                                    preferredTitle ?: ndsBaseName,
                                    preferredCrc,
                                    ndsBaseName,
                                    headerSlice
                                )
                                if (!ndsSave.exists() || ndsSave.length() == 0L) {
                                    runCatching {
                                        CartridgeManager.syncSaveFromExternalStorage(
                                            this@MainActivity,
                                            ConsoleType.NDS,
                                            preferredTitle ?: ndsBaseName,
                                            ndsSave,
                                            ndsBaseName
                                        )
                                    }
                                }
                                NativeCoreBridge.setNdsSavePath(ndsSave.absolutePath)
                            }
                        }
                        success = NativeCoreBridge.loadRomFile(targetFile.absolutePath, effectiveFilename, console.id)
                        if (success) {
                            currentRomPkVaultCompatible = headerPkCompat
                            current3dsProgramId = 0L
                        }
                    }
                } else {
                    val inputStream: InputStream? = contentResolver.openInputStream(uri)
                    val rawBytes = inputStream?.readBytes()
                    inputStream?.close()

                    if (rawBytes != null && rawBytes.isNotEmpty()) {
                        val extracted = extractRomBytesAndName(rawBytes, rawFilename)
                        romBytes = extracted.first
                        effectiveFilename = extracted.second
                        console = preferredConsole ?: ConsoleType.fromExtension(effectiveFilename)

                        if (console == ConsoleType.NDS) {
                            val ndsLang = getAppPreferences().getString("nds_language", "Spanish") ?: "Spanish"
                            NativeCoreBridge.setNdsLanguage(ndsLang)
                            binding.touchOverlay.isNdsMicActive = getAppPreferences().getBoolean("nds_mic_enabled", false)
                            val ndsBaseName = effectiveFilename.substringBeforeLast(".")
                            val ndsSave = CartridgeManager.migrateLegacyNdsSaveIfNeeded(
                                this@MainActivity,
                                preferredTitle ?: ndsBaseName,
                                preferredCrc,
                                ndsBaseName,
                                romBytes
                            )
                            if (!ndsSave.exists() || ndsSave.length() == 0L) {
                                runCatching {
                                    CartridgeManager.syncSaveFromExternalStorage(
                                        this@MainActivity,
                                        ConsoleType.NDS,
                                        preferredTitle ?: ndsBaseName,
                                        ndsSave,
                                        ndsBaseName
                                    )
                                }
                            }
                            NativeCoreBridge.setNdsSavePath(ndsSave.absolutePath)
                        }

                        if (console == ConsoleType.N64) {
                            purgeStaleN64TextureCache()
                            val n64Res = getAppPreferences().getInt("n64_resolution", 1).coerceIn(1, 3)
                            NativeCoreBridge.setN64Resolution(n64Res)
                        }
                        if (console == ConsoleType.GB) {
                            val mbcType = if (romBytes.size > 0x147) (romBytes[0x147].toInt() and 0xFF) else 0
                            val needsMgba = mbcType in setOf(0x1C, 0x1D, 0x1E, 0x22, 0xFC)
                            val wantsPrinter = getAppPreferences().getBoolean("gb_printer_enabled", false)
                            val useMgba = needsMgba || wantsPrinter
                            currentGbNeedsMgbaHardware = needsMgba
                            isGbUsingMgbaCore = useMgba
                            CoreManager.prepareGbCore(this@MainActivity, useMgba)
                        } else {
                            CoreManager.prepareCore(this@MainActivity, console)
                        }
                        if (console == ConsoleType.N64) {
                            prepareN64PaksBeforeLoad(romBytes, preferredTitle ?: effectiveFilename)
                        }
                        val headerPkCompat = com.retrosnes.emulator.pkvault.PkSaveEngine.isMainlinePokemonRomHeader(console, romBytes)
                        success = NativeCoreBridge.loadRom(romBytes, effectiveFilename, console.id)
                        if (success) {
                            currentRomPkVaultCompatible = headerPkCompat
                            current3dsProgramId = 0L
                        }
                    } else {
                        success = false
                        effectiveFilename = rawFilename
                        console = detectedConsole
                    }
                }

                // Pre-preparar metadatos, SRAM y bitmap del cartucho en el hilo secundario antes de ir al UI thread
                var preloadedTitle = ""
                var preloadedCrc = 0L
                var preloadedFileName = ""
                var preloadedAnimBmp: Bitmap? = null
                if (success) {
                    val rawTitle = NativeCoreBridge.getRomTitle()
                    val derivedTitle = effectiveFilename.substringBeforeLast(".")
                        .replace("_", " ")
                        .replace(Regex("\\[.*?\\]|\\(.*?\\)"), "")
                        .trim()
                    preloadedTitle = if (!preferredTitle.isNullOrBlank()) preferredTitle
                                else if (derivedTitle.isNotBlank()) derivedTitle
                                else rawTitle
                    val nativeCrc = NativeCoreBridge.getRomCRC32()
                    val titleCrc = (preloadedTitle.hashCode().toLong() and 0xFFFFFFFFL)
                    preloadedCrc = if (console == ConsoleType.PSX || console == ConsoleType.PSP) {
                        if (preferredCrc != 0L) preferredCrc
                        else if (nativeCrc != 0L) nativeCrc
                        else titleCrc
                    } else {
                        if (nativeCrc != 0L) nativeCrc else (if (preferredCrc != 0L) preferredCrc else titleCrc)
                    }
                    preloadedFileName = effectiveFilename.substringBeforeLast(".")

                    val saveFile = CartridgeManager.getSaveFile(this@MainActivity, preloadedTitle, preloadedCrc, preloadedFileName)
                    CartridgeManager.autoLoadSRAM(this@MainActivity, console, preloadedTitle, preloadedCrc, preloadedFileName)
                    NativeCoreBridge.setSramSavePath(saveFile.absolutePath)
                    CheatsManager.applyCheats(this@MainActivity, console, preloadedCrc)
                    preloadedAnimBmp = CartridgeManager.getCartridgeBitmap(this@MainActivity, preloadedCrc, preloadedTitle, console, 400)
                }

                runOnUiThread {
                    if (success) {
                        activeConsole = console
                        val title = preloadedTitle
                        val crc = preloadedCrc
                        currentRomUri = uri
                        currentRomTitle = title
                        currentRomFileName = preloadedFileName
                        currentRomRawFilename = effectiveFilename
                        currentRomCRC32 = crc

                        CartridgeManager.recordRecentGame(this, GameCartridge(uri.toString(), title, crc, console))
                        composeState.recentGamesVersion++
                        PlaytimeManager.onGameStarted(this, crc, title)
                        RetroAchievementsManager.startActiveGameSession(this, console, title, uri)

                        binding.txtGameTitle.text = title

                        activeConsole = console
                        runningRomConsole = console

                        // Sincronizar TouchOverlay y GLSurface con la consola activa con transición suave
                        binding.glSurface.renderer.currentConsole = console

                        // Cargar skin recordada de esta consola
                        val prefs = getAppPreferences()
                        val savedThemeId = prefs.getString("theme_${console.id}", null)

                        // Cargar shader recordado de esta consola (o predeterminado de la plataforma)
                        val defaultShader = console.defaultShader
                        val savedShaderName = prefs.getString("shader_${console.id}", defaultShader.name)
                        val shader = try { ShaderType.valueOf(savedShaderName ?: defaultShader.name) } catch(_: Exception) { defaultShader }
                        binding.glSurface.renderer.setShader(shader)

                        // Si la consola es diferente a la anterior, realizar transición elegante tipo crossfade
                        val isConsoleChanged = (prevConsole != console && binding.touchOverlay.visibility == View.VISIBLE)
                        if (isConsoleChanged) {
                            binding.touchOverlay.animate()
                                .alpha(0f)
                                .setDuration(110)
                                .withEndAction {
                                    binding.touchOverlay.currentConsole = console
                                    binding.touchOverlay.currentTheme = SkinTheme.fromId(savedThemeId, console)
                                    binding.touchOverlay.loadLayout(LayoutDB.getConsoleBaseKey(console), resources.configuration.orientation)
                                    binding.touchOverlay.alpha = 0f
                                    binding.touchOverlay.visibility = View.VISIBLE
                                    binding.touchOverlay.animate().alpha(1f).setDuration(160).start()
                                }
                                .start()
                        } else {
                            binding.touchOverlay.currentConsole = console
                            binding.touchOverlay.currentTheme = SkinTheme.fromId(savedThemeId, console)
                            binding.touchOverlay.loadLayout(LayoutDB.getConsoleBaseKey(console), resources.configuration.orientation)
                            binding.touchOverlay.visibility = View.VISIBLE
                            binding.touchOverlay.alpha = 1f
                        }

                        // Notificar a la mascota que se cargó un nuevo juego (aprende nuevo cartucho con entusiasmo)
                        binding.touchOverlay.tamagotchiWidget.engine.notifyLinkCable(false)
                        binding.touchOverlay.tamagotchiWidget.engine.notifyCartridgeSnack()

                        // Ocultar bienvenida
                        binding.layoutWelcome.visibility = View.GONE

                        CartridgeManager.addGameToLibrary(
                            this,
                            GameCartridge(uri.toString(), title, crc, console)
                        )
                        CartridgeManager.setLastPlayedGame(this, uri, title, console)
                        updateMiniCartridgeIcon()

                        // Reiniciar asignación de multijugador y actualizar visibilidad del botón P1/P2
                        activeTouchPlayer = 1
                        binding.touchOverlay.activeTouchPlayer = 1
                        NativeCoreBridge.setAnalogStick(0, 0f, 0f)
                        NativeCoreBridge.setAnalogStick(1, 0f, 0f)
                        NativeCoreBridge.setRightAnalogStick(0, 0f, 0f)
                        NativeCoreBridge.setRightAnalogStick(1, 0f, 0f)
                        gamepadManager.resetPlayerAssignments()
                        updatePlayerSwitchBadgeAppearance()

                        // Auto-configurar periféricos de acuerdo al título del juego y encabezado de la ROM
                        configurePeripheralsForGame(console, title, romBytes)
                        if (console == ConsoleType.PSX) {
                            val psxAnalog = getAppPreferences().getBoolean("psx_dual_analog", false)
                            binding.touchOverlay.isPsxDualAnalogActive = psxAnalog
                            applyPsxControllerDevice(psxAnalog)
                            val savedDiscIdx = getAppPreferences().getInt("psx_last_disc_" + title, 0)
                            val numImgs = NativeCoreBridge.diskGetNumImages()
                            if (savedDiscIdx > 0 && numImgs > savedDiscIdx) {
                                NativeCoreBridge.diskSetEjectState(true)
                                NativeCoreBridge.diskSetImageIndex(savedDiscIdx)
                                NativeCoreBridge.diskSetEjectState(false)
                            }
                        }

                        discardAllTempResumeState(exceptUri = uri, exceptConsole = console)
                        binding.glSurface.visibility = View.VISIBLE
                        if (console == ConsoleType.N64 || console == ConsoleType.PSP) {
                            if (lastUsedHwLibretroConsole != null && lastUsedHwLibretroConsole != console) {
                                // Force a pristine EGL context when switching between HW Libretro cores (e.g. PSP -> N64 DK64)
                                binding.glSurface.preserveEGLContextOnPause = false
                                binding.glSurface.onPause()
                                binding.glSurface.onResume()
                                binding.glSurface.preserveEGLContextOnPause = true
                            }
                            lastUsedHwLibretroConsole = console
                        }
                        binding.glSurface.renderer.ndsResolutionFactor = getAppPreferences().getInt("nds_resolution", 1).coerceIn(1, 3)
                        // Keep RENDERMODE_WHEN_DIRTY during insert animation so CPU/UI animates at full smooth 60/120 Hz!
                        binding.glSurface.renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY

                        // Animación de inserción física del cartucho en el gameplay
                        val animBmp = preloadedAnimBmp ?: CartridgeManager.getCartridgeBitmap(this, crc, title, console, 400)
                        playCartridgeInsertAnimation(animBmp) {
                            // Reiniciar audio y despausar emulación una vez que el cartucho ya quedó insertado
                            val resumeSnap = pendingTempResume
                            pendingTempResume = null
                            if (resumeSnap != null &&
                                resumeSnap.console == console &&
                                resumeSnap.uri == uri &&
                                (resumeSnap.crc32 == 0L || crc == 0L || resumeSnap.crc32 == crc) &&
                                launchGeneration == myGen
                            ) {
                                val resumeStatePath = resumeSnap.tempStatePath
                                if (!resumeStatePath.isNullOrBlank()) {
                                    val sf = File(resumeStatePath)
                                    if (sf.exists() && sf.length() > 0L) {
                                        if (console == ConsoleType.N64 || console == ConsoleType.PSP) {
                                            // Defer HW-core savestate restore until after context_reset() + initial frames render
                                            binding.glSurface.renderer.schedulePostBootStateLoad(sf.absolutePath, delayFrames = 4)
                                        } else {
                                            runCatching { NativeCoreBridge.loadStateFile(sf.absolutePath) }
                                            runCatching { sf.delete() }
                                        }
                                    }
                                }
                            } else if (resumeSnap?.tempStatePath != null && resumeSnap.uri != uri) {
                                runCatching { File(resumeSnap.tempStatePath).delete() }
                            }
                            val rate = NativeCoreBridge.getAudioSampleRate()
                            val effectiveRate = if (rate in 8000..96000) rate else console.defaultSampleRate
                            audioDriver.restart(effectiveRate)
                            resumeEmulation()
                        }
                    } else {
                        showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Could not load game for ${console.displayName}", "No se pudo cargar el juego para ${console.displayName}"))
                        showCartridgeLibrary(showShelfDirectly = true)
                        resumeEmulation()
                    }
                }
            } catch (t: Throwable) {
                Log.e("MainActivity", "Error loading ROM", t)
                runOnUiThread {
                    showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("Error opening game: ${t.message}", "Error al abrir juego: ${t.message}"))
                    showCartridgeLibrary(showShelfDirectly = true)
                    resumeEmulation()
                }
            }
        }, "SFEMU-RomLoader").start()
    }

    private fun showShaderDialog() {
        val targetConsole = runningRomConsole ?: activeConsole
        val shaders = ShaderType.values()
        val names = shaders.map { it.displayName }.toTypedArray()
        val prefs = getAppPreferences()
        val defaultShader = targetConsole.defaultShader
        val savedShaderName = prefs.getString("shader_${targetConsole.id}", defaultShader.name)
        val currentIdx = shaders.indexOfFirst { it.name == savedShaderName }.let { if (it >= 0) it else shaders.indexOf(defaultShader) }
        showStyledRetroSelectionDialog("Filtros de Video (${targetConsole.displayName})", names, currentIdx) { which ->
            val picked = shaders[which]
            binding.glSurface.renderer.setShader(picked)

            // Recordar filtro por consola
            val prefs = getAppPreferences()
            prefs.edit().putString("shader_${targetConsole.id}", picked.name).apply()
        }
    }

    private fun showAspectRatioDialog() {
        val ratios = AspectRatio.values()
        val names = ratios.map { it.displayName }.toTypedArray()
        val currentIdx = ratios.indexOfFirst { it == binding.glSurface.renderer.aspectRatio }
        showStyledRetroSelectionDialog(getString(R.string.menu_aspect_ratio), names, currentIdx) { which ->
            binding.glSurface.renderer.aspectRatio = ratios[which]
        }
    }

    private fun showNdsLanguageDialog() {
        val languages = arrayOf("Español", "English", "Français", "Deutsch", "Italiano", "日本語")
        val codes = arrayOf("Spanish", "English", "French", "German", "Italian", "Japanese")
        val currentCode = getAppPreferences().getString("nds_language", "Spanish") ?: "Spanish"
        val currentIdx = codes.indexOf(currentCode).let { if (it >= 0) it else 0 }

        showStyledRetroSelectionDialog(com.retrosnes.emulator.ui.AppLanguageManager.tr("NDS FIRMWARE LANGUAGE", "IDIOMA FIRMWARE NDS"), languages, currentIdx) { selected ->
            val code = codes[selected]
            getAppPreferences().edit().putString("nds_language", code).apply()
            NativeCoreBridge.setNdsLanguage(code)
            showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("NDS Language: ${languages[selected]} (restart game to apply)", "Idioma NDS: ${languages[selected]} (reinicia el juego para aplicar)"))
        }
    }

    private fun show3dResolutionDialog() {
        if (activeConsole == ConsoleType.PSX) {
            val labels = arrayOf("1x (Nativo PSX 240p)", "2x (Enhanced High-Res NEON)")
            val vals = arrayOf("1x", "2x")
            val curVal = getAppPreferences().getString("psx_resolution", "1x") ?: "1x"
            val curIdx = vals.indexOf(curVal).let { if (it >= 0) it else 0 }
            showStyledRetroSelectionDialog(com.retrosnes.emulator.ui.AppLanguageManager.tr("PSX INTERNAL RESOLUTION", "RESOLUCIÓN INTERNA PSX"), labels, curIdx) { selected ->
                val chosen = vals[selected]
                getAppPreferences().edit().putString("psx_resolution", chosen).apply()
                showToast(com.retrosnes.emulator.ui.AppLanguageManager.tr("PSX Resolution: ${labels[selected]}", "Resolución PSX: ${labels[selected]}"))
            }
        }
    }

    private fun startLayoutEditorMode() {
        pauseEmulation()
        binding.touchOverlay.isEditMode = true
        updateAnalogEditorButtonState()
        binding.editorBanner.visibility = View.VISIBLE
        binding.topBar.visibility = View.GONE
    }

    private val fpsUpdaterRunnable = object : Runnable {
        override fun run() {
            if (!isActivityResumed || isFinishing || isDestroyed) return
            val fps = if (is3dsActive()) {
                kotlin.math.round(com.retrosnes.emulator.core.AzaharRfEngine.getCurrentFps()).toInt()
            } else {
                binding.glSurface.renderer.currentFps
            }
            val mult = if (is3dsActive()) {
                com.retrosnes.emulator.core.AzaharRfEngine.getFastForwardMultiplier()
            } else {
                binding.glSurface.renderer.fastForwardMultiplier
            }
            binding.txtFps.text = if (mult > 1) "$fps FPS (${mult}x)" else "$fps FPS"
            binding.txtFps.postDelayed(this, 1000)
        }
    }

    private val peripheralPollingRunnable = object : Runnable {
        override fun run() {
            if (!isActivityResumed || isFinishing || isDestroyed) return
            if (NativeCoreBridge.isRomLoaded()) {
                val activeRumble = NativeCoreBridge.getActiveRumbleStrength()
                val pendingRumble = NativeCoreBridge.pullRumbleStrength()
                triggerCartridgeRumble(if (activeRumble > 0) activeRumble else pendingRumble)
                if (NativeCoreBridge.hasPendingPrinterImage()) {
                    val dims = IntArray(2)
                    if (NativeCoreBridge.pullPrinterImageDimensions(dims)) {
                        val pixels = NativeCoreBridge.pullPrinterImagePixels()
                        if (pixels != null && pixels.isNotEmpty()) {
                            val consoleSnap = activeConsole
                            val titleSnap = currentRomTitle
                            backgroundIoExecutor.execute {
                                val savedFile = CartridgeManager.savePrintedImage(
                                    this@MainActivity,
                                    consoleSnap,
                                    titleSnap,
                                    pixels,
                                    dims[0],
                                    dims[1]
                                )
                                if (savedFile != null) {
                                    runOnUiThread {
                                        if (!isFinishing && !isDestroyed) {
                                            showToast(getString(R.string.notice_gb_print_saved, savedFile))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (isActivityResumed && !isFinishing && !isDestroyed) {
                binding.root.postDelayed(this, 60)
            }
        }
    }

    private val autoSaveRunnable = object : Runnable {
        override fun run() {
            if (!isActivityResumed || isFinishing || isDestroyed) return
            val dirtyMask = NativeCoreBridge.checkAndClearSramDirty()
            if ((dirtyMask and 1) != 0 && currentRomCRC32 != 0L && currentRomTitle.isNotBlank()) {
                val p1File = CartridgeManager.getSaveFile(this@MainActivity, currentRomTitle, currentRomCRC32, currentRomFileName)
                CartridgeManager.syncSaveToExternalStorageAsync(this@MainActivity, activeConsole, currentRomTitle, p1File, currentRomFileName)
            }
            if ((dirtyMask and 2) != 0 && NativeCoreBridge.isLinkActive()) {
                if (isWirelessMultiplayer && NetplayManager.isSessionActive && NetplayManager.currentRole == NetplayManager.Role.HOST) {
                    backgroundIoExecutor.execute {
                        val isolatedP2 = getWirelessIsolatedP2SaveFile()
                        if (NativeCoreBridge.saveP2SRAM(isolatedP2.absolutePath) && isolatedP2.exists() && isolatedP2.length() > 0) {
                            NetplayManager.sendSaveData(isolatedP2.readBytes())
                        }
                    }
                } else if (!isP2SameGameClone && p2RomTitle.isNotBlank()) {
                    val p2File = CartridgeManager.getSaveFile(this@MainActivity, p2RomTitle, p2RomCRC32, p2RomFileName)
                    CartridgeManager.syncSaveToExternalStorageAsync(this@MainActivity, activeConsole, p2RomTitle, p2File, p2RomFileName)
                }
            }

            if (isActivityResumed && !isFinishing && !isDestroyed) {
                binding.root.postDelayed(this, 1000)
            }
        }
    }

    private fun stopPeriodicTimers() {
        binding.txtFps.removeCallbacks(fpsUpdaterRunnable)
        binding.root.removeCallbacks(peripheralPollingRunnable)
        binding.root.removeCallbacks(autoSaveRunnable)
    }

    private fun startFpsUpdater() {
        binding.txtFps.removeCallbacks(fpsUpdaterRunnable)
        binding.txtFps.postDelayed(fpsUpdaterRunnable, 1000)
    }

    private fun startPeripheralPollingTimer() {
        binding.root.removeCallbacks(peripheralPollingRunnable)
        binding.root.postDelayed(peripheralPollingRunnable, 60)
    }

    private fun startAutoSaveTimer() {
        binding.root.removeCallbacks(autoSaveRunnable)
        binding.root.postDelayed(autoSaveRunnable, 1000)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Permitir que el sistema maneje el volumen de audio sin interferencia
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return super.dispatchKeyEvent(event)
        }

        interceptNextKeyForSnesButton?.let { snesBtn ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                gamepadManager.setMapping(snesBtn, event.keyCode)
                interceptNextKeyForSnesButton = null
                return true
            }
            return true
        }

        if (gamepadManager.handleKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (gamepadManager.handleMotionEvent(event)) {
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun playCartridgeSound() {
        try {
            if (!binding.touchOverlay.isHapticsOn) return
            val vol = audioDriver.getVolume()
            if (vol <= 0.01f) return
            if (cartridgeClickSoundId != 0) {
                soundPool?.play(cartridgeClickSoundId, vol, vol, 1, 0, 1.0f)
            }
        } catch (_: Exception) {}
    }

    private fun extractDiscBitmap(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val cx = w * 0.4990f
        val cy = h * 0.5400f
        val outerR = w * 0.3800f
        val innerR = w * 0.1250f
        val path = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addCircle(cx, cy, outerR, Path.Direction.CW)
            addCircle(cx, cy, innerR, Path.Direction.CW)
        }
        canvas.clipPath(path)
        canvas.drawBitmap(src, 0f, 0f, null)
        return out
    }

    private fun playCartridgeInsertAnimation(cartridgeBmp: Bitmap?, onComplete: (() -> Unit)? = null) {
        if (cartridgeBmp == null) {
            onComplete?.invoke()
            return
        }
        val container = binding.layoutCartridgeAnimContainer
        val animView = binding.imgCartridgeInsertAnimation

        container.visibility = View.VISIBLE
        container.alpha = 1f
        container.rotation = 0f
        animView.setImageBitmap(cartridgeBmp)
        animView.alpha = 1f
        animView.rotation = 0f

        if (activeConsole == ConsoleType.PSX) {
            // Animación exclusiva de disco PlayStation 1: gira el CD completo
            container.translationY = -350f
            container.scaleX = 1.05f
            container.scaleY = 1.05f

            container.postDelayed({
                playCartridgeSound()
            }, 300)

            container.animate()
                .translationY(60f)
                .rotation(1080f)
                .scaleX(0.96f)
                .scaleY(0.96f)
                .setDuration(950)
                .setInterpolator(AccelerateInterpolator(1.4f))
                .withEndAction {
                    if (binding.touchOverlay.isHapticsOn) {
                        binding.touchOverlay.triggerHaptic()
                    }
                    container.animate()
                        .translationY(110f)
                        .alpha(0f)
                        .setDuration(280)
                        .setInterpolator(AccelerateInterpolator())
                        .withEndAction {
                            container.visibility = View.GONE
                            container.rotation = 0f
                            onComplete?.invoke()
                        }
                        .start()
                }
                .start()
            return
        }

        // Animación de cartucho tradicional (SNES, NES, GB, GBA, Genesis, N64, NDS)
        container.translationY = -400f
        container.scaleX = 1.08f
        container.scaleY = 1.08f

        container.postDelayed({
            playCartridgeSound()
        }, 280)

        container.animate()
            .translationY(70f)
            .scaleX(1.0f)
            .scaleY(1.0f)
            .setDuration(360)
            .setInterpolator(OvershootInterpolator(1.8f))
            .withEndAction {
                if (binding.touchOverlay.isHapticsOn) {
                    binding.touchOverlay.triggerHaptic()
                }
                container.animate()
                    .translationY(140f)
                    .alpha(0f)
                    .setDuration(240)
                    .setInterpolator(AccelerateInterpolator())
                    .withEndAction {
                        container.visibility = View.GONE
                        onComplete?.invoke()
                    }
                    .start()
            }
            .start()
    }


    private class CartridgeCardAdapter(
        private val context: Context,
        private val games: List<GameCartridge>,
        private val onGameClick: (GameCartridge) -> Unit
    ) : RecyclerView.Adapter<CartridgeCardAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val imgCartridge: ImageView = view.findViewById(R.id.imgCardCartridge)
            val txtTitle: TextView = view.findViewById(R.id.txtCardTitle)
            val txtBadge: TextView = view.findViewById(R.id.txtCardConsoleBadge)
            val progressLoading: ProgressBar = view.findViewById(R.id.progressCardLoading)
            val txtPlaytime: TextView? = view.findViewById(R.id.txtCardPlaytime)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_cartridge_card, parent, false)
            return ViewHolder(v)
        }

        override fun getItemCount(): Int = games.size

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val game = games[position]
            val isFav = CartridgeManager.isFavoriteGame(context, game.console, game.crc32, game.title)
            holder.txtTitle.text = game.title
            holder.txtTitle.setTextColor(if (isFav) Color.parseColor("#FDE047") else Color.parseColor("#F8FAFC"))
            holder.txtBadge.text = game.console.displayName
            holder.imgCartridge.tag = game.crc32

            val playtimeMs = PlaytimeManager.getPlaytimeMs(context, game.crc32, game.title)
            if (playtimeMs > 0) {
                holder.txtPlaytime?.visibility = View.VISIBLE
                holder.txtPlaytime?.text = PlaytimeManager.formatPlaytime(playtimeMs)
            } else {
                holder.txtPlaytime?.visibility = View.GONE
            }

            val cachedBmp = CartridgeManager.getCachedBitmap(context, game.crc32, game.title, game.console, 260)
            if (cachedBmp != null) {
                holder.imgCartridge.setImageBitmap(cachedBmp)
                holder.progressLoading.visibility = View.GONE
            } else {
                holder.imgCartridge.setImageBitmap(null)
                holder.progressLoading.visibility = View.VISIBLE
                val targetCrc = game.crc32
                Thread {
                    val bmp = CartridgeManager.getCartridgeBitmap(context, game.crc32, game.title, game.console, 260)
                    holder.itemView.post {
                        if (holder.imgCartridge.tag == targetCrc) {
                            holder.imgCartridge.setImageBitmap(bmp)
                            holder.progressLoading.visibility = View.GONE
                        }
                    }
                }.start()
            }

            holder.itemView.setOnClickListener {
                onGameClick(game)
            }

            holder.itemView.setOnLongClickListener {
                (context as? MainActivity)?.let { act ->
                    act.binding.touchOverlay.triggerHaptic()
                    CartridgeManager.toggleFavoriteGame(context, game.console, game.crc32, game.title)
                    act.updateMiniCartridgeIcon()
                    notifyItemChanged(holder.adapterPosition)
                }
                true
            }
        }
    }

    private fun showCreditsDialog() {
        val density = resources.displayMetrics.density
        val dWidth = (resources.displayMetrics.widthPixels * 0.90f).toInt().coerceAtMost((460 * density).toInt())

        val rootCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_3ds_shelf)
            setPadding((18 * density).toInt(), (18 * density).toInt(), (18 * density).toInt(), (18 * density).toInt())
        }

        val headerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (10 * density).toInt())
        }

        val iconStar = ImageView(this).apply {
            setImageResource(R.drawable.ic_pixel_star)
            layoutParams = LinearLayout.LayoutParams((22 * density).toInt(), (22 * density).toInt())
        }
        headerLayout.addView(iconStar)

        val txtTitle = TextView(this).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("SF-POCKET • CREDITS", "SF-EMU • CRÉDITOS")
            setTextColor(Color.parseColor("#1E202B"))
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = (8 * density).toInt()
            layoutParams = lp
        }
        headerLayout.addView(txtTitle)
        rootCard.addView(headerLayout)

        val divider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                bottomMargin = (12 * density).toInt()
            }
            setBackgroundColor(Color.parseColor("#18000000"))
        }
        rootCard.addView(divider)

        val txtAuthor = TextView(this).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Created and designed by\n★ FrankCreaTuImagen ★\n", "Creado y diseñado por\n★ FrankCreaTuImagen ★\n")
            setTextColor(Color.parseColor("#2563EB"))
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        rootCard.addView(txtAuthor)

        val txtDesc = TextView(this).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr(
    "Multi-system emulator supporting classic titles from:\n\n• Super Nintendo (SNES)\n• Nintendo Entertainment System (NES)\n• Game Boy & Game Boy Color (GB)\n• Game Boy Advance (GBA)\n• Sega Genesis / Mega Drive\n• Sony PlayStation (PSX)\n• Nintendo 64 (N64)\n• Nintendo DS (NDS)\n• PlayStation Portable (PSP)\n• Nintendo 3DS (3DS)\n\nPowered by open-source Libretro cores & Azahar RF:\nSnes9x, FCEUmm, Gambatte, mGBA, Genesis Plus GX, PCSX-ReARMed, Mupen64Plus-Next, melonDS, PPSSPP, and Azahar RF.\n\nInterface inspired by tactile retro handheld design with a unified interactive launcher.",
    "Emulador multisistema compatible con títulos clásicos de:\n\n• Super Nintendo (SNES)\n• Nintendo Entertainment System (NES)\n• Game Boy & Game Boy Color (GB)\n• Game Boy Advance (GBA)\n• Sega Genesis / Mega Drive\n• Sony PlayStation (PSX)\n• Nintendo 64 (N64)\n• Nintendo DS (NDS)\n• PlayStation Portable (PSP)\n• Nintendo 3DS (3DS)\n\nPotenciado por núcleos Libretro de código abierto y Azahar RF:\nSnes9x, FCEUmm, Gambatte, mGBA, Genesis Plus GX, PCSX-ReARMed, Mupen64Plus-Next, melonDS, PPSSPP y Azahar RF.\n\nInterfaz inspirada en el diseño táctil de consolas portátiles retro con Launcher unificado e interactivo."
)
            setTextColor(Color.parseColor("#334155"))
            textSize = 11.5f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setLineSpacing(3 * density, 1f)
        }

        val scrollContent = android.widget.ScrollView(this).apply {
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            lp.bottomMargin = (12 * density).toInt()
            layoutParams = lp
            addView(txtDesc)
        }
        rootCard.addView(scrollContent)

        val txtDisclaimer = TextView(this).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr(
    "Legal notice: All trademarks, system names, and logos belong to their respective owners. SF-Pocket is an independent project for retro software preservation.",
    "Aviso legal: Todas las marcas, nombres de sistemas y logotipos mencionados pertenecen a sus respectivos dueños. SF-EMU es un proyecto independiente para preservación de software retro."
)
            setTextColor(Color.parseColor("#64748B"))
            textSize = 9.5f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (10 * density).toInt())
        }
        rootCard.addView(txtDisclaimer)

        val cDialog = Dialog(this, R.style.Theme_RetroDialog)
        cDialog.setContentView(rootCard)
        cDialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        cDialog.window?.setLayout(dWidth, (resources.displayMetrics.heightPixels * 0.75f).toInt())

        val btnClose = TextView(this).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("OK", "ACEPTAR")
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_iisu_widget)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (38 * density).toInt())
            setOnClickListener { cDialog.dismiss() }
        }
        rootCard.addView(btnClose)

        cDialog.show()
    }

    private class CartridgeAdapter(
        private val context: Context,
        private val games: List<GameCartridge>,
        private val console: ConsoleType,
        private val isListView: Boolean = true,
        private val onGameClick: (GameCartridge) -> Unit,
        private val onGameLongClick: ((GameCartridge, Int, View) -> Unit)? = null
    ) : RecyclerView.Adapter<CartridgeAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val imgCartridge: ImageView? = view.findViewById(R.id.imgCartridge)
            val txtTitle: TextView? = view.findViewById(R.id.txtCartridgeTitle)
            val progressLoading: ProgressBar? = view.findViewById(R.id.progressCartridgeLoading)
            val txtPlaytime: TextView? = view.findViewById(R.id.txtCartridgePlaytime)

            // Views para modo Lista / Renglones (item_game_row.xml)
            val imgRowStar: ImageView? = view.findViewById(R.id.imgRowStar)
            val txtRowTitle: TextView? = view.findViewById(R.id.txtRowTitle)
            val txtRowPlaytime: TextView? = view.findViewById(R.id.txtRowPlaytime)
            val viewRowDivider: View? = view.findViewById(R.id.viewRowDivider)
            val layoutRowContent: LinearLayout? = view.findViewById(R.id.layoutGameRowContent)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val layoutId = if (isListView) R.layout.item_game_row else R.layout.item_cartridge
            val v = LayoutInflater.from(parent.context).inflate(layoutId, parent, false)
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val game = games[position]
            if (game.isSpacer) {
                if (isListView) {
                    holder.itemView.visibility = View.GONE
                    val lp = holder.itemView.layoutParams
                    lp.height = 0
                    holder.itemView.layoutParams = lp
                } else {
                    holder.itemView.visibility = View.INVISIBLE
                }
                holder.itemView.isClickable = false
                holder.itemView.isFocusable = false
                holder.itemView.setOnClickListener(null)
                holder.itemView.setOnLongClickListener(null)
                return
            }

            val isDark = context.getSharedPreferences("retro_shelf_prefs", Context.MODE_PRIVATE).getBoolean("home_dark_mode", true)
            val isFav = CartridgeManager.isFavoriteGame(context, console, game.crc32, game.title)
            val playtimeMs = PlaytimeManager.getPlaytimeMs(context, game.crc32, game.title)

            holder.itemView.visibility = View.VISIBLE
            if (isListView) {
                val lp = holder.itemView.layoutParams
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                holder.itemView.layoutParams = lp
            }
            holder.itemView.isClickable = true
            holder.itemView.isFocusable = true

            if (isListView) {
                // Modo Renglón / Lista limpia instantánea
                holder.txtRowTitle?.text = game.title
                if (isDark) {
                    holder.txtRowTitle?.setTextColor(if (isFav) Color.parseColor("#FDE047") else Color.parseColor("#F8FAFC"))
                    holder.viewRowDivider?.setBackgroundColor(Color.parseColor("#1E293B"))
                } else {
                    holder.txtRowTitle?.setTextColor(if (isFav) Color.parseColor("#D97706") else Color.parseColor("#0F172A"))
                    holder.viewRowDivider?.setBackgroundColor(Color.parseColor("#E2E8F0"))
                }

                // Estrella pixel art si es favorito
                holder.imgRowStar?.visibility = if (isFav) View.VISIBLE else View.GONE

                if (playtimeMs > 0) {
                    holder.txtRowPlaytime?.visibility = View.VISIBLE
                    holder.txtRowPlaytime?.text = PlaytimeManager.formatPlaytime(playtimeMs)
                    holder.txtRowPlaytime?.setTextColor(if (isDark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B"))
                } else {
                    holder.txtRowPlaytime?.visibility = View.GONE
                }

                holder.itemView.setOnClickListener {
                    onGameClick(game)
                }
            } else {
                // Modo Cartuchos 3D
                holder.itemView.setBackgroundResource(if (isDark) R.drawable.bg_3ds_square_card_dark else R.drawable.bg_3ds_square_card)
                holder.txtTitle?.text = game.title
                holder.txtTitle?.setTextColor(if (isFav) Color.parseColor("#FDE047") else Color.parseColor("#F8FAFC"))
                holder.imgCartridge?.tag = game.crc32

                if (playtimeMs > 0) {
                    holder.txtPlaytime?.visibility = View.VISIBLE
                    holder.txtPlaytime?.text = PlaytimeManager.formatPlaytime(playtimeMs)
                } else {
                    holder.txtPlaytime?.visibility = View.GONE
                }

                val cachedBmp = CartridgeManager.getCachedBitmap(context, game.crc32, game.title, console, 320)
                if (cachedBmp != null) {
                    holder.imgCartridge?.setImageBitmap(cachedBmp)
                    holder.progressLoading?.visibility = View.GONE
                } else {
                    holder.imgCartridge?.setImageBitmap(null)
                    holder.progressLoading?.visibility = View.VISIBLE
                    val targetCrc = game.crc32
                    Thread {
                        val bmp = CartridgeManager.getCartridgeBitmap(context, game.crc32, game.title, console, 320)
                        holder.itemView.post {
                            if (holder.imgCartridge?.tag == targetCrc) {
                                holder.imgCartridge?.setImageBitmap(bmp)
                                holder.progressLoading?.visibility = View.GONE
                            }
                        }
                    }.start()
                }

                holder.itemView.setOnClickListener {
                    holder.itemView.animate()
                        .translationY(-150f)
                        .alpha(0f)
                        .setDuration(220)
                        .setInterpolator(AccelerateInterpolator())
                        .withEndAction {
                            onGameClick(game)
                        }
                        .start()
                }
            }

            holder.itemView.setOnLongClickListener {
                val isPinned = HomePinnedManager.isPinned(context, console, game.crc32, game.title)
                val isFavNow = CartridgeManager.isFavoriteGame(context, console, game.crc32, game.title)
                val favText = if (isFavNow) com.retrosnes.emulator.ui.AppLanguageManager.tr("REMOVE FROM FAVORITES", "QUITAR DE FAVORITOS") else com.retrosnes.emulator.ui.AppLanguageManager.tr("ADD TO FAVORITES", "MARCAR COMO FAVORITO")
                val pinText = if (isPinned) "DESFIJAR DEL HOME" else "FIJAR PEGATINA AL HOME"

                val fView = LayoutInflater.from(context).inflate(R.layout.dialog_retro_glass_action, null)
                val fDialog = Dialog(context, R.style.Theme_RetroDialog)
                fDialog.setContentView(fView)
                fDialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

                val txtTitle = fView.findViewById<TextView>(R.id.txtGlassDialogTitle)
                val txtMsg = fView.findViewById<TextView>(R.id.txtGlassDialogMessage)
                val btnPrimary = fView.findViewById<TextView>(R.id.btnGlassActionPrimary)
                val btnSecondary = fView.findViewById<TextView>(R.id.btnGlassActionSecondary)
                val btnCancel = fView.findViewById<TextView>(R.id.btnGlassActionCancel)

                txtTitle.text = game.title.uppercase()
                txtMsg.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${console.displayName} • Customize quick access", "${console.displayName} • Personalizar acceso rápido")
                btnPrimary.text = favText
                btnSecondary.text = pinText
                val isSimpleActive = context.getSharedPreferences("retro_shelf_prefs", Context.MODE_PRIVATE).getBoolean("home_simple_mode", true)
                btnSecondary.visibility = if (isSimpleActive) View.GONE else View.VISIBLE

                btnPrimary.setOnClickListener {
                    fDialog.dismiss()
                    onGameLongClick?.invoke(game, holder.adapterPosition, holder.itemView)
                }
                btnSecondary.setOnClickListener {
                    fDialog.dismiss()
                    HomePinnedManager.togglePinned(context, game)
                    (context as? MainActivity)?.refreshHomeLauncherItemsHot()
                }
                btnCancel.setOnClickListener { fDialog.dismiss() }
                fDialog.show()
                val dWidth = (context.resources.displayMetrics.widthPixels * 0.85f).toInt().coerceAtMost((380 * context.resources.displayMetrics.density).toInt())
                fDialog.window?.setLayout(dWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
                true
            }
        }

        override fun getItemCount(): Int = games.size
    }
}
