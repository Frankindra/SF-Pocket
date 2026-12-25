package org.citra.citra_emu

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Surface
import androidx.annotation.Keep
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import org.citra.citra_emu.applets.SoftwareKeyboard
import org.citra.citra_emu.utils.DiskShaderCacheProgress
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Date

/**
 * Minimal headless JNI bridge for the Azahar RF native engine (libcitra-android.so).
 * Contains zero Azahar UI, Activities, Fragments, Compose, or resources.
 */
@Keep
object NativeLibrary {
    private const val TAG = "AzaharBridge"

    const val TOUCHSCREEN_DEVICE = "Touchscreen"

    @Volatile
    private var isNativeLoaded = false

    @Volatile
    var appContext: Context? = null

    @Volatile
    var userDirPath: String = ""

    @Volatile
    var currentIsPortrait: Boolean = true

    @Volatile
    var onCoreErrorCallback: ((CoreError?, String) -> Boolean)? = null

    @Volatile
    var onEmulationExitedCallback: ((Int) -> Unit)? = null

    @Volatile
    var onShaderProgressCallback: ((DiskShaderCacheProgress.LoadCallbackStage, Int, Int, String) -> Unit)? = null

    @Volatile
    var onSoftwareKeyboardCallback: ((SoftwareKeyboard.KeyboardConfig) -> SoftwareKeyboard.KeyboardData)? = null

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (isNativeLoaded) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Log.w(TAG, "Azahar RF requires Android 10+ (API 29+); current API=${Build.VERSION.SDK_INT}")
            return false
        }
        return try {
            System.loadLibrary("citra-android")
            isNativeLoaded = true
            true
        } catch (ex: UnsatisfiedLinkError) {
            Log.e(TAG, "Failed to load libcitra-android.so: ${ex.message}", ex)
            false
        } catch (ex: Throwable) {
            Log.e(TAG, "Unexpected error loading libcitra-android.so: ${ex.message}", ex)
            false
        }
    }

    fun isLibraryLoaded(): Boolean = isNativeLoaded

    // --- External JNI methods matching native.cpp ---
    external fun onGamePadEvent(device: String, button: Int, action: Int): Boolean
    external fun onGamePadMoveEvent(device: String, axis: Int, xAxis: Float, yAxis: Float): Boolean
    external fun onGamePadAxisEvent(device: String?, axisId: Int, axisVal: Float): Boolean
    external fun onTouchEvent(xAxis: Float, yAxis: Float, pressed: Boolean): Boolean
    external fun onTouchMoved(xAxis: Float, yAxis: Float)

    external fun reloadSettings()
    external fun getTitleId(filename: String): Long
    external fun setUserDirectory(directory: String)
    external fun createConfigFile()
    external fun createLogFile()
    external fun logUserDirectory(directory: String)
    external fun run(path: String)

    external fun surfaceChanged(surf: Surface)
    external fun surfaceDestroyed()
    external fun secondarySurfaceChanged(secondary_surface: Surface)
    external fun secondarySurfaceDestroyed()
    external fun secondaryDisplayShown(shown: Boolean)

    external fun unPauseEmulation()
    external fun pauseEmulation()
    external fun stopEmulation()
    external fun isRunning(): Boolean
    external fun getRunningTitleId(): Long
    external fun getPerfStats(): DoubleArray

    external fun updateFramebuffer(isPortrait: Boolean)
    external fun swapScreens(swapScreens: Boolean, rotation: Int)
    external fun setDisplayRefreshInfo(activeHz: Float, maxSupportedHz: Float)

    external fun initializeGpuDriver(
        hookLibDir: String?,
        customDriverDir: String?,
        customDriverName: String?,
        fileRedirectDir: String?,
        probeCustomDriver: Boolean
    ): Boolean

    external fun saveState(slot: Int)
    external fun loadState(slot: Int)
    external fun getSavestateInfo(): Array<SaveStateInfo>?

    external fun setTemporaryFrameLimit(speed: Double)
    external fun disableTemporaryFrameLimit()
    external fun addDefaultSetting(key: String, value: String)
    external fun nativeFileExists(path: String): Boolean

    // --- Static JNI callbacks expected by id_cache.cpp ---
    @Keep
    @JvmStatic
    fun onCoreError(error: CoreError?, details: String): Boolean {
        Log.e(TAG, "CoreError=$error details=$details")
        return onCoreErrorCallback?.invoke(error, details) ?: true
    }

    @Keep
    @JvmStatic
    fun exitEmulationActivity(resultCode: Int) {
        Log.i(TAG, "exitEmulationActivity resultCode=$resultCode")
        onEmulationExitedCallback?.invoke(resultCode)
    }

    @Keep
    @JvmStatic
    fun requestCameraPermission(): Boolean = false

    @Keep
    @JvmStatic
    fun requestMicPermission(): Boolean {
        val ctx = appContext ?: return false
        return ContextCompat.checkSelfPermission(
            ctx,
            android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    @Keep
    @JvmStatic
    fun addNetPlayMessage(type: Int, message: String) {
        // Headless stub (SF-Pocket uses its own multiplayer UI)
    }

    @Keep
    @JvmStatic
    fun clearChat() {
        // Headless stub
    }

    @Keep
    @JvmStatic
    fun onCompressProgress(total: Long, current: Long) {
        // Headless stub
    }

    // --- Static JNI callbacks expected by common/android_utils.cpp ---
    private fun normalizeRawPath(path: String): String {
        return if (path.startsWith("!")) path.substring(1) else path
    }

    private fun isContentUri(path: String): Boolean = path.startsWith("content://")

    private fun parseModeBits(openMode: String): Int {
        return when (openMode.lowercase()) {
            "r" -> ParcelFileDescriptor.MODE_READ_ONLY
            "w" -> ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE
            "wt" -> ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
            "wa" -> ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_APPEND
            "rw" -> ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
            "rwt" -> ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
            "rwa" -> ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_APPEND
            else -> ParcelFileDescriptor.MODE_READ_ONLY
        }
    }

    @Keep
    @JvmStatic
    fun getBuildFlavor(): String = "vanilla"

    @Keep
    @JvmStatic
    fun getUserDirectory(): String = userDirPath

    @Keep
    @JvmStatic
    fun isPortraitMode(): Boolean = currentIsPortrait

    @Keep
    @JvmStatic
    fun isUsingAngleForOpenGL(): Boolean = false

    @Keep
    @JvmStatic
    fun createFile(directory: String, filename: String): Boolean {
        return try {
            if (isContentUri(directory)) {
                val ctx = appContext ?: return false
                val dirDoc = DocumentFile.fromTreeUri(ctx, Uri.parse(directory))
                    ?: DocumentFile.fromSingleUri(ctx, Uri.parse(directory))
                    ?: return false
                dirDoc.findFile(filename) != null || dirDoc.createFile("application/octet-stream", filename) != null
            } else {
                val dir = File(normalizeRawPath(directory))
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, filename)
                f.exists() || f.createNewFile()
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Keep
    @JvmStatic
    fun createDir(directory: String, directoryName: String): Boolean {
        return try {
            if (isContentUri(directory)) {
                val ctx = appContext ?: return false
                val dirDoc = DocumentFile.fromTreeUri(ctx, Uri.parse(directory)) ?: return false
                dirDoc.findFile(directoryName)?.isDirectory == true || dirDoc.createDirectory(directoryName) != null
            } else {
                val dir = File(normalizeRawPath(directory), directoryName)
                dir.exists() || dir.mkdirs()
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Keep
    @JvmStatic
    fun openContentUri(path: String, openMode: String): Int {
        return try {
            if (isContentUri(path)) {
                val ctx = appContext ?: return -1
                val pfd = ctx.contentResolver.openFileDescriptor(Uri.parse(path), openMode) ?: return -1
                pfd.detachFd()
            } else {
                val raw = File(normalizeRawPath(path))
                if (openMode.contains("w")) {
                    raw.parentFile?.mkdirs()
                }
                if (!raw.exists() && !openMode.contains("w")) {
                    return -1
                }
                ParcelFileDescriptor.open(raw, parseModeBits(openMode)).detachFd()
            }
        } catch (ex: Throwable) {
            Log.w(TAG, "openContentUri failed ($path, $openMode): ${ex.message}")
            -1
        }
    }

    @Keep
    @JvmStatic
    fun getFilesName(path: String): Array<String?> {
        return try {
            if (isContentUri(path)) {
                val ctx = appContext ?: return emptyArray()
                val doc = DocumentFile.fromTreeUri(ctx, Uri.parse(path)) ?: return emptyArray()
                doc.listFiles().map { it.name }.toTypedArray()
            } else {
                val dir = File(normalizeRawPath(path))
                dir.listFiles()?.map { it.name }?.toTypedArray() ?: emptyArray()
            }
        } catch (_: Throwable) {
            emptyArray()
        }
    }

    @Keep
    @JvmStatic
    fun getSize(path: String): Long {
        return try {
            if (isContentUri(path)) {
                val ctx = appContext ?: return 0L
                val uri = Uri.parse(path)
                val docLen = DocumentFile.fromSingleUri(ctx, uri)?.length() ?: 0L
                if (docLen > 0L) return docLen
                ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize.coerceAtLeast(0L) } ?: 0L
            } else {
                File(normalizeRawPath(path)).length()
            }
        } catch (_: Throwable) {
            0L
        }
    }

    @Keep
    @JvmStatic
    fun fileExists(path: String): Boolean {
        return try {
            if (isContentUri(path)) {
                val ctx = appContext ?: return false
                val uri = Uri.parse(path)
                DocumentFile.fromSingleUri(ctx, uri)?.exists() == true ||
                    ctx.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true
            } else {
                File(normalizeRawPath(path)).exists()
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Keep
    @JvmStatic
    fun isDirectory(path: String): Boolean {
        return try {
            if (isContentUri(path)) {
                val ctx = appContext ?: return false
                DocumentFile.fromTreeUri(ctx, Uri.parse(path))?.isDirectory == true
            } else {
                File(normalizeRawPath(path)).isDirectory
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Keep
    @JvmStatic
    fun copyFile(sourcePath: String, destinationParentPath: String, destinationFilename: String): Boolean {
        return try {
            val ctx = appContext
            val destFile = File(normalizeRawPath(destinationParentPath), destinationFilename)
            destFile.parentFile?.mkdirs()
            val input = if (isContentUri(sourcePath) && ctx != null) {
                ctx.contentResolver.openInputStream(Uri.parse(sourcePath))
            } else {
                FileInputStream(File(normalizeRawPath(sourcePath)))
            } ?: return false
            input.use { ins ->
                FileOutputStream(destFile).use { outs ->
                    ins.copyTo(outs)
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    @Keep
    @JvmStatic
    fun renameFile(path: String, destinationFilename: String): Boolean {
        return try {
            if (isContentUri(path)) {
                val ctx = appContext ?: return false
                DocumentFile.fromSingleUri(ctx, Uri.parse(path))?.renameTo(destinationFilename) == true
            } else {
                val src = File(normalizeRawPath(path))
                val dst = File(src.parentFile, destinationFilename)
                src.renameTo(dst)
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Keep
    @JvmStatic
    fun updateDocumentLocation(sourcePath: String, destinationPath: String): Boolean {
        return try {
            if (isContentUri(sourcePath) || isContentUri(destinationPath)) return false
            val src = File(normalizeRawPath(sourcePath))
            val dst = File(normalizeRawPath(destinationPath))
            dst.parentFile?.mkdirs()
            src.renameTo(dst)
        } catch (_: Throwable) {
            false
        }
    }

    @Keep
    @JvmStatic
    fun moveFile(filename: String, sourceDirPath: String, destinationDirPath: String): Boolean {
        return try {
            if (isContentUri(sourceDirPath) || isContentUri(destinationDirPath)) return false
            val src = File(normalizeRawPath(sourceDirPath), filename)
            val dst = File(normalizeRawPath(destinationDirPath), filename)
            dst.parentFile?.mkdirs()
            if (src.renameTo(dst)) {
                true
            } else {
                src.copyTo(dst, overwrite = true)
                src.delete()
            }
        } catch (_: Throwable) {
            false
        }
    }

    @Keep
    @JvmStatic
    fun deleteDocument(path: String): Boolean {
        return try {
            if (isContentUri(path)) {
                val ctx = appContext ?: return false
                DocumentFile.fromSingleUri(ctx, Uri.parse(path))?.delete() == true
            } else {
                val f = File(normalizeRawPath(path))
                if (f.isDirectory) f.deleteRecursively() else f.delete()
            }
        } catch (_: Throwable) {
            false
        }
    }

    // --- Inner types required by id_cache.cpp & native.cpp ---
    @Keep
    enum class CoreError(val value: Int) {
        Success(0),
        ErrorNotInitialized(1),
        ErrorGetLoader(2),
        ErrorSystemMode(3),
        ErrorLoader(4),
        ErrorLoaderErrorEncrypted(5),
        ErrorLoaderErrorInvalidFormat(6),
        ErrorLoaderErrorGBATitle(7),
        ErrorLoaderErrorPatches(8),
        ErrorLoaderErrorPatchesInvalidTitle(9),
        ErrorSystemFiles(10),
        ErrorSavestate(11),
        ErrorArticDisconnected(12),
        ErrorN3DSApplication(13),
        ErrorCoreExceptionRaised(14),
        ErrorSavestateBuildMismatch(15),
        ShutdownRequested(16),
        ErrorUnknown(17),
        ErrorShaderCacheCrash(18),
        ErrorSavestateUnrecoverable(19);

        companion object {
            fun fromInt(value: Int): CoreError = entries.firstOrNull { it.value == value } ?: ErrorUnknown
        }
    }

    @Keep
    enum class InstallStatus {
        Success,
        ErrorFailedToOpenFile,
        ErrorFileNotFound,
        ErrorAborted,
        ErrorInvalid,
        ErrorEncrypted,
        Cancelled
    }

    @Keep
    class SaveStateInfo {
        @JvmField
        var slot: Int = 0

        @JvmField
        var time: Date? = null

        @JvmField
        var riskFlags: Int = 0

        @JvmField
        var warningSummary: String = ""
    }

    object ButtonType {
        const val BUTTON_A = 700
        const val BUTTON_B = 701
        const val BUTTON_X = 702
        const val BUTTON_Y = 703
        const val BUTTON_START = 704
        const val BUTTON_SELECT = 705
        const val BUTTON_HOME = 706
        const val BUTTON_ZL = 707
        const val BUTTON_ZR = 708
        const val DPAD_UP = 709
        const val DPAD_DOWN = 710
        const val DPAD_LEFT = 711
        const val DPAD_RIGHT = 712
        const val STICK_LEFT = 713
        const val STICK_C = 718
        const val TRIGGER_L = 773
        const val TRIGGER_R = 774
    }

    object ButtonState {
        const val RELEASED = 0
        const val PRESSED = 1
    }
}
