package com.retrosnes.emulator.core

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import com.retrosnes.emulator.input.SNESButton
import com.retrosnes.emulator.ui.ScreenFormFactor
import org.citra.citra_emu.NativeLibrary
import org.citra.citra_emu.model.GameInfo
import org.citra.citra_emu.utils.CiaInstallWorker
import org.citra.citra_emu.utils.GpuDriverHelper
import org.citra.citra_emu.utils.SystemSaveGame
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Decoupled controller for the Azahar RF Nintendo 3DS engine (libcitra-android.so)
 * with embedded Turnip v53 support on Qualcomm Adreno GPUs.
 *
 * Uses SF-Pocket's own SurfaceView, TouchOverlayView, Quick Menu, and preferences —
 * zero Azahar UI components are used.
 */
object AzaharRfEngine {
    private const val TAG = "AzaharRfEngine"
    private const val PREFS_NAME = "sf_emu_prefs"

    const val PREF_RESOLUTION = "pref_3ds_resolution"
    const val PREF_REGION = "pref_3ds_region"
    const val PREF_LANGUAGE = "pref_3ds_language"
    const val PREF_DRIVER_MODE = "pref_3ds_driver_mode"
    const val PREF_SWAP_SCREENS = "pref_3ds_swap_screens"
    const val PREF_MII_NAME = "pref_3ds_mii_name"
    const val PREF_MII_FEMALE = "pref_3ds_mii_female"
    const val PREF_MII_COLOR = "pref_3ds_mii_color"

    const val DRIVER_AUTO = "auto"
    const val DRIVER_SYSTEM = "system"
    const val DEFAULT_USERNAME = "SF-EMU"

    private const val BUILT_IN_DRIVER_META = "gpu_driver/meta.json"
    private const val TURNIP_TRIAL_FILE = "azahar_turnip_trial.txt"
    private const val CIA_MAP_PREFS = "azahar_cia_map"
    private const val CLEAN_SHUTDOWN_MARKER = "session_running.flag"

    @Volatile
    private var isStartingSession = false

    @Volatile
    private var sessionStartMs: Long = 0L

    fun purgeShaderCacheDir(rootDir: File): Int {
        var deleted = 0
        for (rel in listOf("shaders", "gpu/vk_file_redirect")) {
            val dir = File(rootDir, rel)
            if (dir.exists()) {
                dir.walkBottomUp().forEach { f ->
                    if (f != dir && f.isFile && runCatching { f.delete() }.getOrDefault(false)) {
                        deleted++
                    } else if (f != dir && f.isDirectory) {
                        runCatching { f.delete() }
                    }
                }
            }
            dir.mkdirs()
        }
        return deleted
    }

    fun clearShaderCache(context: Context): Int = purgeShaderCacheDir(getUserDir(context))

    data class ScreenLayoutRects(
        val top: Rect,
        val bottom: Rect
    )

    @Volatile
    private var initialized = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var userDir: File? = null

    @Volatile
    private var emuThread: Thread? = null

    @Volatile
    private var runningTitlePath: String? = null

    @Volatile
    private var cachedTitleId: Long = 0L

    @Volatile
    private var hiddenSecondaryTexture: SurfaceTexture? = null

    @Volatile
    private var hiddenSecondarySurface: Surface? = null

    @Volatile
    private var activeRomPfd: ParcelFileDescriptor? = null

    @Volatile
    private var activeRomUri: Uri? = null

    @Volatile
    private var activeRawFilename: String = ""

    @Volatile
    private var lastSurface: Surface? = null

    @Volatile
    private var lastSurfaceW: Int = 0

    @Volatile
    private var lastSurfaceH: Int = 0

    @Volatile
    private var lastFormFactor: ScreenFormFactor = ScreenFormFactor.PORTRAIT_TALL

    @Volatile
    private var lastPadMask: Int = 0

    @Volatile
    private var currentFastForward: Int = 1

    @Volatile
    var activeGpuDriverLabel: String = "System Vulkan"
        private set

    @Volatile
    var isBuiltInTurnipActive: Boolean = false
        private set

    private val buttonMappings = arrayOf(
        SNESButton.A to NativeLibrary.ButtonType.BUTTON_A,
        SNESButton.B to NativeLibrary.ButtonType.BUTTON_B,
        SNESButton.X to NativeLibrary.ButtonType.BUTTON_X,
        SNESButton.Y to NativeLibrary.ButtonType.BUTTON_Y,
        SNESButton.UP to NativeLibrary.ButtonType.DPAD_UP,
        SNESButton.DOWN to NativeLibrary.ButtonType.DPAD_DOWN,
        SNESButton.LEFT to NativeLibrary.ButtonType.DPAD_LEFT,
        SNESButton.RIGHT to NativeLibrary.ButtonType.DPAD_RIGHT,
        SNESButton.L to NativeLibrary.ButtonType.TRIGGER_L,
        SNESButton.R to NativeLibrary.ButtonType.TRIGGER_R,
        SNESButton.L2 to NativeLibrary.ButtonType.BUTTON_ZL,
        SNESButton.R2 to NativeLibrary.ButtonType.BUTTON_ZR,
        SNESButton.START to NativeLibrary.ButtonType.BUTTON_START,
        SNESButton.SELECT to NativeLibrary.ButtonType.BUTTON_SELECT
    )

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var cachedCitraLibAvailable: Boolean? = null

    fun isSupportedOnDevice(context: Context? = null): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val is64Bit = runCatching { android.os.Process.is64Bit() }
            .getOrElse { Build.SUPPORTED_64_BIT_ABIS?.isNotEmpty() == true }
        if (!is64Bit) return false
        if (context == null) return true
        cachedCitraLibAvailable?.let { return it }
        val app = context.applicationContext
        val available = try {
            val libFile = File(app.applicationInfo.nativeLibraryDir, "libcitra-android.so")
            if (libFile.isFile && libFile.length() > 0L) {
                true
            } else {
                java.util.zip.ZipFile(app.applicationInfo.sourceDir).use { zip ->
                    zip.getEntry("lib/arm64-v8a/libcitra-android.so") != null
                }
            }
        } catch (_: Throwable) {
            false
        }
        cachedCitraLibAvailable = available
        return available
    }

    fun getUserDir(context: Context): File = File(context.applicationContext.filesDir, "azahar_rf")

    fun getResolutionFactor(context: Context): Int =
        prefs(context).getInt(PREF_RESOLUTION, 1).coerceIn(1, 3)

    fun getRegion(context: Context): Int =
        prefs(context).getInt(PREF_REGION, -1)

    fun getLanguage(context: Context): Int {
        val defaultLang = if (Locale.getDefault().language.startsWith("es")) 5 else 1
        return prefs(context).getInt(PREF_LANGUAGE, defaultLang).coerceIn(0, 11)
    }

    fun getDriverMode(context: Context): String =
        prefs(context).getString(PREF_DRIVER_MODE, DRIVER_AUTO) ?: DRIVER_AUTO

    fun isSwapScreens(context: Context): Boolean =
        prefs(context).getBoolean(PREF_SWAP_SCREENS, false)

    fun getFastForwardMultiplier(): Int = currentFastForward

    fun getLastSurface(): Surface? = lastSurface

    fun getLastSurfaceSize(): Pair<Int, Int> = lastSurfaceW to lastSurfaceH

    fun isRunning(): Boolean {
        return NativeLibrary.isLibraryLoaded() && runCatching { NativeLibrary.isRunning() }.getOrDefault(false)
    }

    fun is3dsSessionActive(): Boolean {
        return isRunning() || (emuThread?.isAlive == true)
    }

    fun isCiaFilename(name: String): Boolean {
        val lower = name.lowercase().trim()
        return lower.endsWith(".cia") || lower.endsWith(".zcia") || lower.endsWith(".bcia")
    }

    /**
     * Resolves an Android Uri or filesystem path into the format expected by Azahar RF vanilla builds
     * (CanUseRawFS() == true):
     *  - POSIX file path -> "!<absolutePath>"
     *  - content:// Uri  -> "fd://<dupableFd>" (caller MUST keep the returned ParcelFileDescriptor open
     *                       for the lifetime of native access, then close it after native access ends!)
     */
    fun resolveNativeRomPath(context: Context, uri: Uri): Pair<String, ParcelFileDescriptor?>? {
        return try {
            if (uri.scheme == "file" || uri.scheme.isNullOrEmpty()) {
                val p = uri.path ?: uri.toString()
                val f = File(p)
                if (f.isFile) ("!" + f.absolutePath) to null else null
            } else {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
                "fd://${pfd.fd}" to pfd
            }
        } catch (ex: Throwable) {
            Log.w(TAG, "resolveNativeRomPath failed for $uri: ${ex.message}")
            null
        }
    }

    fun getCachedCiaAppPath(context: Context, uri: Uri): String? {
        val cached = context.applicationContext
            .getSharedPreferences(CIA_MAP_PREFS, Context.MODE_PRIVATE)
            .getString(uri.toString(), null)
            ?: return null
        return if (File(cached).isFile) cached else null
    }

    @Synchronized
    fun installOrResolveCiaAppPath(
        context: Context,
        uri: Uri,
        onProgress: ((max: Int, progress: Int) -> Unit)? = null
    ): Result<String> {
        val app = context.applicationContext
        getCachedCiaAppPath(app, uri)?.let { return Result.success("!$it") }
        if (!initialize(app)) return Result.failure(IllegalStateException("Azahar RF init failed"))

        val titlesRoot = File(
            getUserDir(app),
            "sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000/title/00040000"
        )
        val beforeFiles = titlesRoot.walkTopDown()
            .filter { it.isFile && (it.extension.equals("app", true) || it.extension.equals("cxi", true)) }
            .map { it.absolutePath }
            .toSet()

        val pfd = try {
            app.contentResolver.openFileDescriptor(uri, "r")
        } catch (t: Throwable) {
            return Result.failure(t)
        } ?: return Result.failure(IllegalStateException("Could not open CIA descriptor"))

        val status = pfd.use {
            try {
                CiaInstallWorker().apply { this.onProgress = onProgress }.installCIA("fd://${it.fd}")
            } catch (t: Throwable) {
                return Result.failure(t)
            }
        }

        if (status != NativeLibrary.InstallStatus.Success) {
            return Result.failure(IllegalStateException(status.name))
        }

        val candidates = titlesRoot.walkTopDown()
            .filter { it.isFile && (it.extension.equals("app", true) || it.extension.equals("cxi", true)) }
            .sortedByDescending { it.lastModified() }
            .toList()
        val ordered = candidates.filter { it.absolutePath !in beforeFiles } +
            candidates.filter { it.absolutePath in beforeFiles }

        val picked = ordered.firstOrNull { f ->
            var ok = false
            runCatching {
                GameInfo("!" + f.absolutePath).use { gi ->
                    ok = gi.pointer != 0L && gi.isValid() && !gi.isSystemTitle()
                }
            }
            ok
        } ?: ordered.firstOrNull()
            ?: return Result.failure(IllegalStateException("Installed CIA app not found"))

        app.getSharedPreferences(CIA_MAP_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(uri.toString(), picked.absolutePath)
            .apply()
        return Result.success("!" + picked.absolutePath)
    }

    fun getRunningTitleId(): Long {
        if (isRunning()) {
            val live = runCatching { NativeLibrary.getRunningTitleId() }.getOrDefault(0L)
            if (live != 0L) {
                cachedTitleId = live
                return live
            }
        }
        return cachedTitleId
    }

    @Synchronized
    private fun ensureHiddenSecondarySurface() {
        val cur = hiddenSecondarySurface
        if (cur == null || !cur.isValid) {
            runCatching { cur?.release() }
            runCatching { hiddenSecondaryTexture?.release() }
            val st = SurfaceTexture(0).apply { setDefaultBufferSize(64, 64) }
            val surf = Surface(st)
            hiddenSecondaryTexture = st
            hiddenSecondarySurface = surf
        }
        hiddenSecondarySurface?.let { surf ->
            runCatching { NativeLibrary.secondarySurfaceChanged(surf) }
            runCatching { NativeLibrary.secondaryDisplayShown(false) }
        }
    }

    fun getCurrentFps(): Double {
        if (!isRunning()) return 0.0
        return runCatching {
            val stats = NativeLibrary.getPerfStats()
            if (stats.size > 1 && stats[1] > 0.0) stats[1] else if (stats.isNotEmpty()) stats[0] else 0.0
        }.getOrDefault(0.0)
    }

    @Synchronized
    fun initialize(context: Context): Boolean {
        if (!isSupportedOnDevice(context)) return false
        val app = context.applicationContext
        appContext = app
        NativeLibrary.appContext = app

        if (!NativeLibrary.ensureLoaded()) return false

        val root = getUserDir(app)
        userDir = root
        val subDirs = listOf(
            "config", "sdmc", "nand", "states", "shaders", "log", "gpu/vk_file_redirect"
        )
        subDirs.forEach { File(root, it).mkdirs() }
        runCatching { com.retrosnes.emulator.library.CartridgeManager.restore3dsSavesFromExternal(app) }

        NativeLibrary.userDirPath = root.absolutePath
        if (!initialized) {
            runCatching { NativeLibrary.setUserDirectory(root.absolutePath) }
            runCatching { NativeLibrary.createLogFile() }
            runCatching { NativeLibrary.logUserDirectory(root.absolutePath) }
            initializeGpuDriver(app, root)
            writeConfigIni(app, lastSurfaceW.coerceAtLeast(1080), lastSurfaceH.coerceAtLeast(1920), lastFormFactor)
            applySystemSaveGameProfile(app)
            initialized = true
        }
        return true
    }

    private fun initializeGpuDriver(app: Context, root: File) {
        val driverMode = getDriverMode(app)
        val hookLibDir = app.applicationInfo.nativeLibraryDir.trimEnd('/') + "/"
        val redirectDir = File(root, "gpu/vk_file_redirect").absolutePath.trimEnd('/') + "/"

        var useTurnip = false
        var turnipLibName = "libvulkan_freedreno.so"
        var turnipDisplayName = "Turnip v53"
        var minApi = 30

        if (driverMode != DRIVER_SYSTEM) {
            runCatching {
                val metaJson = app.assets.open(BUILT_IN_DRIVER_META).bufferedReader().use { it.readText() }
                val json = JSONObject(metaJson)
                turnipLibName = json.optString("libraryName", turnipLibName)
                turnipDisplayName = json.optString("name", turnipDisplayName)
                minApi = json.optInt("minApi", 30)
            }

            val libFile = File(app.applicationInfo.nativeLibraryDir, turnipLibName)
            val supportsCustom = runCatching { GpuDriverHelper.supportsCustomDriverLoading() }.getOrDefault(false)
            val isAdreno = runCatching { GpuDriverHelper.isAdrenoGpu() }.getOrDefault(false)

            if (Build.VERSION.SDK_INT >= minApi && supportsCustom && isAdreno && libFile.isFile) {
                val trialFile = File(app.filesDir, TURNIP_TRIAL_FILE)
                val pkgVersion = runCatching {
                    app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
                }.getOrDefault(0L)
                val buildKey = "$pkgVersion ${Build.FINGERPRINT}"
                val prevOutcome = runCatching { trialFile.readText() }.getOrDefault("")

                if (prevOutcome != "fails $buildKey" && prevOutcome != "running $buildKey") {
                    val isProven = (prevOutcome == "works $buildKey")
                    if (!isProven) {
                        runCatching {
                            FileOutputStream(trialFile).use {
                                it.write("running $buildKey".toByteArray())
                                it.fd.sync()
                            }
                        }
                    }
                    val taken = runCatching {
                        NativeLibrary.initializeGpuDriver(
                            hookLibDir,
                            hookLibDir,
                            turnipLibName,
                            redirectDir,
                            !isProven
                        )
                    }.getOrDefault(false)
                    if (!isProven) {
                        runCatching {
                            trialFile.writeText((if (taken) "works " else "fails ") + buildKey)
                        }
                    }
                    useTurnip = taken
                    if (taken) {
                        activeGpuDriverLabel = turnipDisplayName
                        isBuiltInTurnipActive = true
                        Log.i(TAG, "Embedded GPU driver active: $turnipDisplayName")
                        return
                    }
                } else {
                    Log.w(TAG, "Skipping Turnip after previous outcome: $prevOutcome")
                }
            }
        }

        // Fallback / explicit system Vulkan
        runCatching {
            NativeLibrary.initializeGpuDriver(hookLibDir, "", "", redirectDir, false)
        }
        isBuiltInTurnipActive = false
        activeGpuDriverLabel = "System Vulkan"
        Log.i(TAG, "Using System Vulkan driver (useTurnip=$useTurnip, mode=$driverMode)")
    }

    fun getMiiProfile(context: Context): AzaharMiiDbGenerator.MiiProfile {
        val p = prefs(context)
        val name = AzaharMiiDbGenerator.sanitizeName(p.getString(PREF_MII_NAME, DEFAULT_USERNAME) ?: DEFAULT_USERNAME)
        val female = p.getBoolean(PREF_MII_FEMALE, false)
        val color = p.getInt(PREF_MII_COLOR, 5).coerceIn(0, 11)
        return AzaharMiiDbGenerator.MiiProfile(name = name, isFemale = female, favoriteColor = color)
    }

    fun saveMiiProfile(context: Context, profile: AzaharMiiDbGenerator.MiiProfile): Boolean {
        val clean = profile.copy(
            name = AzaharMiiDbGenerator.sanitizeName(profile.name),
            favoriteColor = profile.favoriteColor.coerceIn(0, 11)
        )
        prefs(context).edit()
            .putString(PREF_MII_NAME, clean.name)
            .putBoolean(PREF_MII_FEMALE, clean.isFemale)
            .putInt(PREF_MII_COLOR, clean.favoriteColor)
            .apply()
        var cid = 0L
        var mac: String? = null
        if (NativeLibrary.isLibraryLoaded()) {
            runCatching {
                SystemSaveGame.load()
                SystemSaveGame.setUsername(clean.name)
                SystemSaveGame.setSystemSetupNeeded(false)
                SystemSaveGame.save()
                cid = runCatching { SystemSaveGame.getConsoleId() }.getOrDefault(0L)
                mac = runCatching { SystemSaveGame.getMac() }.getOrNull()
            }
        }
        val ok = AzaharMiiDbGenerator.ensureDefaultMiiDatabase(
            getUserDir(context),
            clean,
            consoleId = cid,
            macAddress = mac,
            overwrite = true
        )
        Log.i(
            TAG,
            "3DS Mii profile saved: name='${clean.name}' female=${clean.isFemale} color=${clean.favoriteColor} " +
                "consoleId=${String.format(Locale.US, "%016x", cid)} mac=$mac ok=$ok"
        )
        return ok
    }

    private fun applySystemSaveGameProfile(app: Context) {
        val miiProfile = getMiiProfile(app)
        var cid = 0L
        var mac: String? = null
        runCatching {
            SystemSaveGame.load()
            val curName = runCatching { SystemSaveGame.getUsername() }.getOrDefault("").trim()
            if (curName.isEmpty() || curName.equals("CITRA", ignoreCase = true) ||
                curName.equals("AZAHAR", ignoreCase = true) || curName.equals("USER", ignoreCase = true)
            ) {
                SystemSaveGame.setUsername(miiProfile.name)
            }
            SystemSaveGame.setSystemSetupNeeded(false)
            SystemSaveGame.setSystemLanguage(getLanguage(app))
            SystemSaveGame.save()
            cid = runCatching { SystemSaveGame.getConsoleId() }.getOrDefault(0L)
            mac = runCatching { SystemSaveGame.getMac() }.getOrNull()
        }.onFailure {
            Log.w(TAG, "SystemSaveGame init deferred: ${it.message}")
        }
        val dbOk = AzaharMiiDbGenerator.ensureDefaultMiiDatabase(
            getUserDir(app),
            miiProfile,
            consoleId = cid,
            macAddress = mac,
            overwrite = false
        )
        val cflDbFile = AzaharMiiDbGenerator.getCflDbFile(getUserDir(app))
        Log.i(
            TAG,
            "3DS CFL_DB ready=$dbOk path=${cflDbFile.absolutePath} size=${cflDbFile.length()} " +
                "consoleId=${String.format(Locale.US, "%016x", cid)} mac=$mac"
        )
    }

    fun computeScreenRects(
        surfaceW: Int,
        surfaceH: Int,
        formFactor: ScreenFormFactor,
        swapScreens: Boolean,
        density: Float = 2.5f
    ): ScreenLayoutRects {
        val w = surfaceW.coerceAtLeast(320)
        val h = surfaceH.coerceAtLeast(320)
        val topHudPx = (42f * density).roundToInt().coerceIn(36, (h * 0.14f).roundToInt())
        val gapPx = when (formFactor) {
            ScreenFormFactor.PORTRAIT_TALL -> (16f * density).roundToInt().coerceAtLeast(16)
            ScreenFormFactor.SQUARE_COMPACT -> (12f * density).roundToInt().coerceAtLeast(12)
            else -> (14f * density).roundToInt().coerceAtLeast(14)
        }

        val topAspect = 400f / 240f    // 5:3
        val bottomAspect = 320f / 240f // 4:3

        val (firstRect, secondRect) = when (formFactor) {
            ScreenFormFactor.PORTRAIT_TALL -> {
                val availTop = topHudPx
                val availBottom = (h * 0.535f).roundToInt()
                val availW = (w * 0.96f).roundToInt()
                val availH = (availBottom - availTop - gapPx).coerceAtLeast(160)

                // Maximize stacked 5:3 (top) + 4:3 (bottom) fitting both width and height
                val topHFromH = (availH * (topAspect / (topAspect + bottomAspect))).roundToInt()
                // Proportional width-constrained height: W_top / 1.667 + W_bot / 1.333 <= availH
                // Keep bottom at 85% of top width for authentic 3DS proportions
                val unitHPerTopW = (1f / topAspect) + (0.85f / bottomAspect)
                val topW = minOf(availW.toFloat(), availH.toFloat() / unitHPerTopW).roundToInt().coerceAtLeast(120)
                val topH = (topW / topAspect).roundToInt().coerceAtLeast(72)
                val botW = (topW * 0.85f).roundToInt().coerceAtLeast(96)
                val botH = (botW / bottomAspect).roundToInt().coerceAtLeast(72)

                val usedH = topH + gapPx + botH
                val startY = availTop + ((availBottom - availTop - usedH) / 2).coerceAtLeast(0)
                val topX = (w - topW) / 2
                val botX = (w - botW) / 2

                val rTop = Rect(topX, startY, topX + topW, startY + topH)
                val rBot = Rect(botX, startY + topH + gapPx, botX + botW, startY + topH + gapPx + botH)
                rTop to rBot
            }

            ScreenFormFactor.SQUARE_COMPACT -> {
                val availTop = topHudPx
                val availBottom = (h * 0.545f).roundToInt()
                val availW = (w * 0.96f).roundToInt()
                val availH = (availBottom - availTop).coerceAtLeast(140)

                // Compare stacked vs side-by-side and choose whichever gives larger total area
                val unitHStacked = (1f / topAspect) + (0.82f / bottomAspect)
                val stackTopW = minOf(availW.toFloat(), (availH - gapPx).coerceAtLeast(100) / unitHStacked)
                val stackArea = stackTopW * (stackTopW / topAspect) + (stackTopW * 0.82f) * (stackTopW * 0.82f / bottomAspect)

                // Side-by-side: top (5:3) + gap + bottom (4:3) sharing the same height
                val sbsH = minOf(availH.toFloat(), (availW - gapPx).coerceAtLeast(160) / (topAspect + bottomAspect))
                val sbsArea = sbsH * sbsH * (topAspect + bottomAspect)

                if (sbsArea >= stackArea) {
                    val sh = sbsH.roundToInt().coerceAtLeast(80)
                    val tw = (sh * topAspect).roundToInt()
                    val bw = (sh * bottomAspect).roundToInt()
                    val startX = (w - (tw + gapPx + bw)) / 2
                    val startY = availTop + ((availH - sh) / 2).coerceAtLeast(0)
                    Rect(startX, startY, startX + tw, startY + sh) to
                        Rect(startX + tw + gapPx, startY, startX + tw + gapPx + bw, startY + sh)
                } else {
                    val tw = stackTopW.roundToInt().coerceAtLeast(120)
                    val th = (tw / topAspect).roundToInt()
                    val bw = (tw * 0.82f).roundToInt()
                    val bh = (bw / bottomAspect).roundToInt()
                    val startY = availTop + ((availH - (th + gapPx + bh)) / 2).coerceAtLeast(0)
                    Rect((w - tw) / 2, startY, (w + tw) / 2, startY + th) to
                        Rect((w - bw) / 2, startY + th + gapPx, (w + bw) / 2, startY + th + gapPx + bh)
                }
            }

            ScreenFormFactor.LANDSCAPE_STANDARD, ScreenFormFactor.LANDSCAPE_WIDE -> {
                val safeLeft = (w * 0.19f).roundToInt()
                val safeRight = (w * 0.81f).roundToInt()
                val safeTop = topHudPx
                val safeBottom = (h * 0.90f).roundToInt()
                val availW = (safeRight - safeLeft - gapPx).coerceAtLeast(200)
                val availH = (safeBottom - safeTop).coerceAtLeast(140)

                // Large top screen (~64% width) + smaller bottom screen (~36% width), bottom-aligned
                val topBoxW = (availW * 0.64f).roundToInt()
                val botBoxW = (availW - topBoxW).coerceAtLeast(80)

                val topW = minOf(topBoxW.toFloat(), availH * topAspect).roundToInt()
                val topH = (topW / topAspect).roundToInt()
                val botW = minOf(botBoxW.toFloat(), (availH * 0.78f) * bottomAspect).roundToInt()
                val botH = (botW / bottomAspect).roundToInt()

                val totalUsedW = topW + gapPx + botW
                val startX = safeLeft + ((safeRight - safeLeft - totalUsedW) / 2).coerceAtLeast(0)
                val topY = safeTop + ((availH - topH) / 2).coerceAtLeast(0)
                val botY = safeTop + ((availH - botH) / 2).coerceAtLeast(0)

                val rTop = Rect(startX, topY, startX + topW, topY + topH)
                val rBot = Rect(startX + topW + gapPx, botY, startX + topW + gapPx + botW, botY + botH)
                rTop to rBot
            }
        }

        return if (swapScreens) {
            ScreenLayoutRects(top = secondRect, bottom = firstRect)
        } else {
            ScreenLayoutRects(top = firstRect, bottom = secondRect)
        }
    }

    @Synchronized
    fun writeConfigIni(
        context: Context,
        surfaceW: Int,
        surfaceH: Int,
        formFactor: ScreenFormFactor
    ) {
        val root = userDir ?: getUserDir(context)
        val configDir = File(root, "config").apply { mkdirs() }
        val configFile = File(configDir, "config.ini")

        val resFactor = getResolutionFactor(context)
        val regionVal = getRegion(context)
        val swap = isSwapScreens(context)
        val density = context.resources.displayMetrics.density

        val isPortrait = (surfaceH >= surfaceW)
        val landW = maxOf(surfaceW, surfaceH)
        val landH = minOf(surfaceW, surfaceH)
        val portW = minOf(surfaceW, surfaceH)
        val portH = maxOf(surfaceW, surfaceH)

        val landRects = computeScreenRects(
            if (isPortrait) landW else surfaceW,
            if (isPortrait) landH else surfaceH,
            if (!isPortrait) formFactor else if (landW.toFloat() / landH.coerceAtLeast(1) > 1.75f) ScreenFormFactor.LANDSCAPE_WIDE else ScreenFormFactor.LANDSCAPE_STANDARD,
            swap,
            density
        )
        val portRects = computeScreenRects(
            if (isPortrait) surfaceW else portW,
            if (isPortrait) surfaceH else portH,
            if (isPortrait) formFactor else ScreenFormFactor.PORTRAIT_TALL,
            swap,
            density
        )

        val ini = """
[Controls]
motion_device = engine:motion_emu,update_period:100,sensitivity:0.01,tilt_clamp:90.0
touch_device = engine:emu_window
use_artic_base_controller = 0

[Core]
use_cpu_jit = 1
use_fastinterp = 1
use_native_execution = 0
cpu_clock_percentage = 100

[Renderer]
graphics_api = 2
async_presentation = 0
async_shader_compilation = 1
stand_in_shaders = 1
spirv_shader_gen = 1
use_hw_shader = 1
use_shader_jit = 1
use_disk_shader_cache = 1
resolution_factor = $resFactor
bottom_resolution_factor = 0
use_vsync = 1
use_frame_limit = 1
frame_limit = 100
filter_mode = 1
use_skip_duplicate_frames = 1
shaders_accurate_mul = 0
bg_red = 0.043
bg_green = 0.055
bg_blue = 0.078

[Layout]
layout_option = 5
portrait_layout_option = 1
secondary_display_layout = 0
swap_screen = 0
screen_gap = 0
upright_screen = 0
custom_top_x = ${landRects.top.left}
custom_top_y = ${landRects.top.top}
custom_top_width = ${landRects.top.width()}
custom_top_height = ${landRects.top.height()}
custom_bottom_x = ${landRects.bottom.left}
custom_bottom_y = ${landRects.bottom.top}
custom_bottom_width = ${landRects.bottom.width()}
custom_bottom_height = ${landRects.bottom.height()}
custom_portrait_top_x = ${portRects.top.left}
custom_portrait_top_y = ${portRects.top.top}
custom_portrait_top_width = ${portRects.top.width()}
custom_portrait_top_height = ${portRects.top.height()}
custom_portrait_bottom_x = ${portRects.bottom.left}
custom_portrait_bottom_y = ${portRects.bottom.top}
custom_portrait_bottom_width = ${portRects.bottom.width()}
custom_portrait_bottom_height = ${portRects.bottom.height()}

[Audio]
audio_emulation = 0
enable_audio_stretching = 1
enable_realtime_audio = 0
volume = 1.0

[Data Storage]
use_virtual_sd = 1

[System]
is_new_3ds = 1
region_value = $regionVal
apply_region_free_patch = 1
lle_applets = 0

[Miscellaneous]
log_filter = *:Error
""".trimIndent() + "\n"

        runCatching {
            configFile.writeText(ini)
        }.onFailure {
            Log.e(TAG, "Failed writing config.ini: ${it.message}")
        }
    }

    @Synchronized
    fun startGame(
        context: Context,
        romUri: Uri,
        rawFilename: String,
        surface: Surface,
        surfaceW: Int,
        surfaceH: Int,
        formFactor: ScreenFormFactor,
        displayRefreshHz: Float = 60f,
        maxRefreshHz: Float = 60f,
        preResolvedPath: String? = null
    ): Boolean {
        val app = context.applicationContext
        if (!initialize(app)) return false

        stopGame()

        val nativePath: String
        val pfd: ParcelFileDescriptor?
        if (!preResolvedPath.isNullOrBlank()) {
            nativePath = preResolvedPath
            pfd = null
        } else if (isCiaFilename(rawFilename)) {
            val cached = getCachedCiaAppPath(app, romUri) ?: return false
            nativePath = "!$cached"
            pfd = null
        } else {
            val resolved = resolveNativeRomPath(app, romUri) ?: run {
                Log.e(TAG, "Failed to resolve native ROM path for $romUri")
                return false
            }
            nativePath = resolved.first
            pfd = resolved.second
        }

        lastSurface = surface
        lastSurfaceW = surfaceW
        lastSurfaceH = surfaceH
        lastFormFactor = formFactor
        lastPadMask = 0
        currentFastForward = 1
        activeRomUri = romUri
        activeRawFilename = rawFilename
        activeRomPfd = pfd
        runningTitlePath = nativePath
        cachedTitleId = runCatching {
            GameInfo(nativePath).use { gi ->
                if (gi.pointer != 0L && gi.isValid()) gi.getTitleID() else 0L
            }
        }.getOrDefault(0L)
        NativeLibrary.currentIsPortrait = (surfaceH >= surfaceW)

        val rootDir = getUserDir(app)
        val marker = File(rootDir, CLEAN_SHUTDOWN_MARKER)
        if (marker.exists()) {
            val purged = purgeShaderCacheDir(rootDir)
            Log.w(TAG, "Previous 3DS session did not shut down cleanly; purged $purged shader cache files")
        }
        runCatching {
            rootDir.mkdirs()
            marker.writeText(System.currentTimeMillis().toString())
        }

        writeConfigIni(app, surfaceW, surfaceH, formFactor)
        applySystemSaveGameProfile(app)

        runCatching {
            NativeLibrary.surfaceChanged(surface)
            ensureHiddenSecondarySurface()
            NativeLibrary.setDisplayRefreshInfo(displayRefreshHz, maxRefreshHz)
            NativeLibrary.disableTemporaryFrameLimit()
        }

        sessionStartMs = System.currentTimeMillis()
        isStartingSession = true
        val worker = Thread({
            Log.i(TAG, "Starting Azahar RF game: $rawFilename ($nativePath)")
            try {
                NativeLibrary.run(nativePath)
            } catch (t: Throwable) {
                Log.e(TAG, "Azahar RF run crashed: ${t.message}", t)
            } finally {
                isStartingSession = false
                runCatching { File(getUserDir(app), CLEAN_SHUTDOWN_MARKER).delete() }
                Log.i(TAG, "Azahar RF thread exited.")
            }
        }, "AzaharEmuThread")
        worker.isDaemon = true
        emuThread = worker
        worker.start()
        return true
    }

    fun onSurfaceChanged(surface: Surface, width: Int, height: Int, formFactor: ScreenFormFactor) {
        lastSurface = surface
        lastSurfaceW = width
        lastSurfaceH = height
        lastFormFactor = formFactor
        val isPortrait = (height >= width)
        NativeLibrary.currentIsPortrait = isPortrait
        if (!NativeLibrary.isLibraryLoaded()) return

        appContext?.let { ctx ->
            writeConfigIni(ctx, width, height, formFactor)
        }
        runCatching {
            val running = isRunning()
            val startupSettled = !isStartingSession || (System.currentTimeMillis() - sessionStartMs >= 1500L)
            if (running && startupSettled) {
                isStartingSession = false
                NativeLibrary.reloadSettings()
            }
            NativeLibrary.surfaceChanged(surface)
            if (running && startupSettled) {
                NativeLibrary.updateFramebuffer(isPortrait)
            }
        }
    }

    fun onSurfaceDestroyed() {
        lastSurface = null
        if (!NativeLibrary.isLibraryLoaded()) return
        runCatching { NativeLibrary.surfaceDestroyed() }
    }

    fun sendPadMask(newMask: Int) {
        if (!isRunning()) {
            lastPadMask = newMask
            return
        }
        val diff = newMask xor lastPadMask
        if (diff == 0) return
        lastPadMask = newMask
        for ((bit, citraCode) in buttonMappings) {
            if ((diff and bit) != 0) {
                val pressed = if ((newMask and bit) != 0) {
                    NativeLibrary.ButtonState.PRESSED
                } else {
                    NativeLibrary.ButtonState.RELEASED
                }
                NativeLibrary.onGamePadEvent(NativeLibrary.TOUCHSCREEN_DEVICE, citraCode, pressed)
            }
        }
    }

    fun sendCirclePad(x: Float, y: Float) {
        if (!isRunning()) return
        NativeLibrary.onGamePadMoveEvent(
            NativeLibrary.TOUCHSCREEN_DEVICE,
            NativeLibrary.ButtonType.STICK_LEFT,
            x.coerceIn(-1f, 1f),
            y.coerceIn(-1f, 1f)
        )
    }

    fun sendCStick(x: Float, y: Float) {
        if (!isRunning()) return
        NativeLibrary.onGamePadMoveEvent(
            NativeLibrary.TOUCHSCREEN_DEVICE,
            NativeLibrary.ButtonType.STICK_C,
            x.coerceIn(-1f, 1f),
            y.coerceIn(-1f, 1f)
        )
    }

    fun sendTouch(x: Float, y: Float, action: Int) {
        if (!isRunning()) return
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
                NativeLibrary.onTouchEvent(x, y, true)
            MotionEvent.ACTION_MOVE ->
                NativeLibrary.onTouchMoved(x, y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL ->
                NativeLibrary.onTouchEvent(x, y, false)
        }
    }

    fun setFastForwardMultiplier(mult: Int) {
        currentFastForward = when (mult) {
            2 -> 2
            4 -> 4
            else -> 1
        }
        if (!NativeLibrary.isLibraryLoaded()) return
        runCatching {
            when (currentFastForward) {
                2 -> NativeLibrary.setTemporaryFrameLimit(200.0)
                4 -> NativeLibrary.setTemporaryFrameLimit(400.0)
                else -> NativeLibrary.disableTemporaryFrameLimit()
            }
        }
    }

    fun saveState(slot: Int) {
        if (!isRunning()) return
        runCatching { NativeLibrary.saveState((slot + 1).coerceIn(1, 10)) }
    }

    fun loadState(slot: Int) {
        if (!isRunning()) return
        runCatching { NativeLibrary.loadState((slot + 1).coerceIn(1, 10)) }
    }

    const val TEMP_RESUME_SLOT = 9

    fun saveTempResumeState(context: Context, titleId: Long): Long {
        val effectiveTid = getRunningTitleId().takeIf { it != 0L } ?: titleId
        if (!isRunning() || effectiveTid == 0L) return 0L
        return runCatching {
            clearTempResumeState(context, effectiveTid)
            NativeLibrary.saveState(TEMP_RESUME_SLOT)
            // Unpause immediately after queuing saveState (matches manual quick-save + resume flow)
            runCatching { NativeLibrary.unPauseEmulation() }

            val deadline = System.currentTimeMillis() + 3500L
            var lastSize = -1L
            var stableChecks = 0
            var ok = false
            while (System.currentTimeMillis() < deadline) {
                val f = getTempResumeStateFile(context, effectiveTid)
                val size = if (f != null && f.exists()) f.length() else -1L
                val listed = runCatching {
                    NativeLibrary.getSavestateInfo()?.any { it.slot == TEMP_RESUME_SLOT } ?: false
                }.getOrDefault(false)
                if (size > 4096L && size == lastSize) {
                    stableChecks++
                    if (stableChecks >= 3 && (listed || stableChecks >= 5)) {
                        Thread.sleep(120L)
                        ok = true
                        break
                    }
                } else {
                    stableChecks = 0
                    lastSize = size
                }
                Thread.sleep(60L)
            }
            Log.i(TAG, "saveTempResumeState tid=${String.format(Locale.US, "%016x", effectiveTid)} slot=$TEMP_RESUME_SLOT ok=$ok size=$lastSize")
            if (!ok) {
                clearTempResumeState(context, effectiveTid)
                0L
            } else {
                effectiveTid
            }
        }.getOrDefault(0L)
    }

    fun loadTempResumeState(context: Context, titleId: Long): Boolean {
        if (!isRunning() || titleId == 0L) return false
        return runCatching {
            Log.i(TAG, "loadTempResumeState tid=${String.format(Locale.US, "%016x", titleId)} slot=$TEMP_RESUME_SLOT")
            NativeLibrary.loadState(TEMP_RESUME_SLOT)
            true
        }.getOrDefault(false)
    }

    fun getTempResumeStateFile(context: Context, titleId: Long): File? {
        if (titleId == 0L) return null
        val statesDir = File(getUserDir(context), "states")
        if (!statesDir.exists()) return null
        val tidHex = String.format(Locale.US, "%016x", titleId)
        val slotStr = String.format(Locale.US, "%02d", TEMP_RESUME_SLOT)
        return statesDir.listFiles()?.firstOrNull { f ->
            val name = f.name.lowercase(Locale.US)
            f.isFile && name.contains(tidHex) && (
                name.endsWith(".$slotStr.cst") ||
                name.endsWith(".$TEMP_RESUME_SLOT.cst") ||
                name.endsWith("_$slotStr.cst") ||
                name.endsWith("_$TEMP_RESUME_SLOT.cst")
            )
        }
    }

    fun clearTempResumeState(context: Context, titleId: Long) {
        runCatching {
            getTempResumeStateFile(context, titleId)?.delete()
        }
    }

    fun setResolutionFactor(context: Context, factor: Int) {
        val clamped = factor.coerceIn(1, 3)
        prefs(context).edit().putInt(PREF_RESOLUTION, clamped).apply()
        reloadLiveSettings(context)
    }

    fun setRegion(context: Context, region: Int) {
        prefs(context).edit().putInt(PREF_REGION, region).apply()
        reloadLiveSettings(context)
    }

    fun setLanguage(context: Context, language: Int) {
        val clamped = language.coerceIn(0, 11)
        prefs(context).edit().putInt(PREF_LANGUAGE, clamped).apply()
        if (NativeLibrary.isLibraryLoaded()) {
            applySystemSaveGameProfile(context)
            reloadLiveSettings(context)
        }
    }

    fun setDriverMode(context: Context, mode: String) {
        val clean = if (mode == DRIVER_SYSTEM) DRIVER_SYSTEM else DRIVER_AUTO
        prefs(context).edit().putString(PREF_DRIVER_MODE, clean).apply()
    }

    fun setSwapScreens(context: Context, swap: Boolean) {
        prefs(context).edit().putBoolean(PREF_SWAP_SCREENS, swap).apply()
        reloadLiveSettings(context)
    }

    private fun reloadLiveSettings(context: Context) {
        if (!NativeLibrary.isLibraryLoaded()) return
        writeConfigIni(
            context,
            lastSurfaceW.coerceAtLeast(1080),
            lastSurfaceH.coerceAtLeast(1920),
            lastFormFactor
        )
        if (isRunning()) {
            runCatching {
                NativeLibrary.reloadSettings()
                NativeLibrary.updateFramebuffer(lastSurfaceH >= lastSurfaceW)
            }
        }
    }

    fun pause() {
        if (!NativeLibrary.isLibraryLoaded()) return
        runCatching {
            if (NativeLibrary.isRunning()) NativeLibrary.pauseEmulation()
        }
    }

    fun resume() {
        if (!NativeLibrary.isLibraryLoaded()) return
        runCatching {
            if (NativeLibrary.isRunning()) NativeLibrary.unPauseEmulation()
        }
    }

    @Synchronized
    fun stopGame() {
        val t = emuThread
        if (NativeLibrary.isLibraryLoaded()) {
            runCatching {
                NativeLibrary.disableTemporaryFrameLimit()
                NativeLibrary.stopEmulation()
            }
        }
        if (t != null && t.isAlive && Thread.currentThread() != t) {
            runCatching { t.join(6000) }
        }
        isStartingSession = false
        if (t == null || !t.isAlive) {
            userDir?.let { runCatching { File(it, CLEAN_SHUTDOWN_MARKER).delete() } }
        }
        runCatching { activeRomPfd?.close() }
        activeRomPfd = null
        emuThread = null
        runningTitlePath = null
        cachedTitleId = 0L
        lastPadMask = 0
        currentFastForward = 1
    }

    fun restartCurrentGame(context: Context): Boolean {
        val uri = activeRomUri ?: return false
        val surf = lastSurface ?: return false
        return startGame(context, uri, activeRawFilename, surf, lastSurfaceW, lastSurfaceH, lastFormFactor)
    }

    fun getSaveStateSlotTimestamps(context: Context, titleId: Long): Map<Int, Long> {
        val result = mutableMapOf<Int, Long>()
        if (isRunning()) {
            runCatching {
                NativeLibrary.getSavestateInfo()?.forEach { info ->
                    val slotIdx = info.slot - 1
                    val ms = info.time?.time ?: 0L
                    if (slotIdx in 0..2 && ms > 0L) {
                        result[slotIdx] = maxOf(result[slotIdx] ?: 0L, ms)
                    }
                }
            }
        }
        if (titleId != 0L) {
            val statesDir = File(getUserDir(context), "states")
            val tidHex = String.format(Locale.US, "%016x", titleId)
            val files = statesDir.listFiles() ?: emptyArray()
            for (f in files) {
                if (!f.isFile || f.length() <= 0L) continue
                val name = f.name.lowercase(Locale.US)
                if (!name.contains(tidHex)) continue
                for (slotIdx in 0..2) {
                    val slotNum = slotIdx + 1
                    val padded = String.format(Locale.US, "%02d", slotNum)
                    if (name.endsWith(".$padded.cst") || name.endsWith(".$slotNum.cst") || name.endsWith("_$slotNum.cst")) {
                        val ms = f.lastModified()
                        if (ms > 0L) {
                            result[slotIdx] = maxOf(result[slotIdx] ?: 0L, ms)
                        }
                    }
                }
            }
        }
        return result
    }

    fun getCurrentSaveFileForTitle(context: Context, titleId: Long): File? {
        val app = context.applicationContext
        val userDir = getUserDir(app)
        if (titleId != 0L) {
            val low = String.format(Locale.US, "%08x", titleId and 0xFFFFFFFFL)
            val direct = File(
                userDir,
                "sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000/title/00040000/$low/data/00000001/main"
            )
            if (direct.exists() && direct.length() > 0L) return direct

            val discovered = runCatching {
                com.retrosnes.emulator.pkvault.Pk3dsSaveEngine.discover3dsPokemonSaves(app)
            }.getOrDefault(emptyList())
            discovered.firstOrNull { it.titleIdLow.equals(low, ignoreCase = true) }?.saveFile?.let { return it }

            // Bounded recursive search fallback for non-zero ID0/ID1 folders or alternate cases
            val skipDirs = setOf("shaders", "gpu", "log", "states", "cache", "covers", "pkvault_sprites", "lib")
            fun findMain(dir: File, depth: Int): File? {
                if (depth > 10 || !dir.isDirectory) return null
                val children = dir.listFiles() ?: return null
                for (c in children) {
                    if (c.isDirectory) {
                        if (c.name.lowercase(Locale.US) !in skipDirs) {
                            findMain(c, depth + 1)?.let { return it }
                        }
                    } else if (c.isFile && c.length() > 0L && c.name.equals("main", ignoreCase = true)) {
                        val pLower = c.absolutePath.replace('\\', '/').lowercase(Locale.US)
                        if (pLower.contains("/$low/")) return c
                    }
                }
                return null
            }
            findMain(userDir, 0)?.let { return it }
            findMain(app.filesDir, 0)?.let { return it }
        }
        return null
    }
}
