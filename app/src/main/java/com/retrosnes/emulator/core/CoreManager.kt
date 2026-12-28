package com.retrosnes.emulator.core

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import com.retrosnes.emulator.library.ConsoleType
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

object CoreManager {

    private const val TAG = "CoreManager"

    fun getProcessSupportedAbis(): Array<String> {
        val abis = if (Process.is64Bit()) {
            Build.SUPPORTED_64_BIT_ABIS
        } else {
            Build.SUPPORTED_32_BIT_ABIS
        }
        return if (abis.isNotEmpty()) abis else Build.SUPPORTED_ABIS
    }

    fun getActiveAbi(): String {
        return getProcessSupportedAbis().firstOrNull() ?: if (Process.is64Bit()) "arm64-v8a" else "armeabi-v7a"
    }

    fun ensurePpssppAssets(context: Context) {
        val targetDir = File(context.filesDir, "PPSSPP")
        val flag = File(targetDir, ".ppsspp_assets_v2.flag")
        if (flag.exists() && File(targetDir, "ppge_atlas.zim").exists()) return
        try {
            if (!targetDir.exists()) targetDir.mkdirs()
            context.assets.open("ppsspp_system.zip").use { rawIn ->
                java.util.zip.ZipInputStream(rawIn.buffered()).use { zis ->
                    val buf = ByteArray(65536)
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val safeName = entry.name.replace('\\', '/')
                        if (!safeName.contains("..") && !safeName.startsWith("/")) {
                            val outFile = File(targetDir, safeName)
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { fos ->
                                    var n: Int
                                    while (zis.read(buf).also { n = it } != -1) {
                                        fos.write(buf, 0, n)
                                    }
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
            flag.writeText("ok")
            Log.i(TAG, "Extracted PPSSPP system assets to ${targetDir.absolutePath}")
        } catch (e: Exception) {
            Log.e(TAG, "Error extracting PPSSPP system assets: ${e.message}", e)
        }
    }

    fun prepareCore(context: Context, console: ConsoleType): Boolean {
        if (console == ConsoleType.SNES) {
            return NativeCoreBridge.setCore("builtin")
        }
        if (console == ConsoleType.PSP) {
            ensurePpssppAssets(context)
            runCatching { com.retrosnes.emulator.library.CartridgeManager.restorePspSavesFromExternal(context) }
        }

        val corePath = getOrExtractCorePath(context, console.coreLibName)
        Log.i(TAG, "Setting core for ${console.displayName} (ABI=${getActiveAbi()}): $corePath")
        val success = NativeCoreBridge.setCore(corePath)
        if (!success) {
            Log.e(TAG, "Failed to load core for ${console.displayName}")
        }
        return success
    }

    /**
     * Hybrid GB/GBC core selection:
     * - useMgba = true: mgba_libretro_android.so (MBC5+Rumble multi-speed, MBC7+Tilt, GB Camera, GB Printer GBSIO hook)
     * - useMgba = false: gambatte_libretro_android.so (standard GB/GBC & Link Cable multiplayer)
     */
    fun prepareGbCore(context: Context, useMgba: Boolean): Boolean {
        val libName = if (useMgba) "mgba_libretro_android.so" else ConsoleType.GB.coreLibName
        val corePath = getOrExtractCorePath(context, libName)
        Log.i(TAG, "Setting GB/GBC core (useMgba=$useMgba, ABI=${getActiveAbi()}): $corePath")
        val success = NativeCoreBridge.setCore(corePath)
        if (!success) {
            Log.e(TAG, "Failed to load GB/GBC core: $libName")
        }
        return success
    }

    private fun getOrExtractCorePath(context: Context, libName: String): String {
        val namesToTry = if (!libName.startsWith("lib")) listOf("lib$libName", libName) else listOf(libName)
        val activeAbi = getActiveAbi()

        // 1. Check nativeLibraryDir
        for (name in namesToTry) {
            val nativeLib = File(context.applicationInfo.nativeLibraryDir, name)
            if (nativeLib.exists() && nativeLib.length() > 0) {
                return nativeLib.absolutePath
            }
        }

        // 2. Check internal files directory isolated by ABI
        val coresDir = File(context.filesDir, "cores/$activeAbi")
        if (!coresDir.exists()) coresDir.mkdirs()
        for (name in namesToTry) {
            val targetFile = File(coresDir, name)
            if (targetFile.exists() && targetFile.length() > 10000) {
                return targetFile.absolutePath
            }
        }

        // 3. Extract directly from APK
        try {
            val apkPath = context.applicationInfo.sourceDir
            val zipFile = ZipFile(apkPath)
            val supportedAbis = getProcessSupportedAbis()

            var matchedEntry: java.util.zip.ZipEntry? = null
            for (abi in supportedAbis) {
                for (name in namesToTry) {
                    val candidateName = "lib/$abi/$name"
                    val entry = zipFile.getEntry(candidateName)
                    if (entry != null) {
                        matchedEntry = entry
                        Log.i(TAG, "Found core in APK: $candidateName")
                        break
                    }
                }
                if (matchedEntry != null) break
            }

            if (matchedEntry != null) {
                val targetFile = File(coresDir, libName)
                zipFile.getInputStream(matchedEntry).use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output)
                        output.flush()
                    }
                }
                zipFile.close()
                targetFile.setReadable(true, false)
                targetFile.setExecutable(true, false)
                Log.i(TAG, "Extracted core to ${targetFile.absolutePath} (${targetFile.length()} bytes)")
                return targetFile.absolutePath
            }
            zipFile.close()
        } catch (e: Exception) {
            Log.e(TAG, "Error extracting core from APK", e)
        }

        return File(context.applicationInfo.nativeLibraryDir, libName).absolutePath
    }

    fun hasSplitscreenCore(context: Context): Boolean {
        val libName = "mgba_splitscreen_libretro_android.so"
        val namesToTry = listOf("lib$libName", libName)
        for (name in namesToTry) {
            val nativeLib = File(context.applicationInfo.nativeLibraryDir, name)
            if (nativeLib.isFile && nativeLib.length() > 0L) return true
        }
        val coresDir = File(context.filesDir, "cores/${getActiveAbi()}")
        for (name in namesToTry) {
            val extracted = File(coresDir, name)
            if (extracted.isFile && extracted.length() > 10000L) return true
        }
        return try {
            ZipFile(context.applicationInfo.sourceDir).use { zip ->
                getProcessSupportedAbis().any { abi ->
                    namesToTry.any { name -> zip.getEntry("lib/$abi/$name") != null }
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun getSplitscreenCorePath(context: Context): String {
        return getOrExtractCorePath(context, "mgba_splitscreen_libretro_android.so")
    }

    fun getLinkP2CorePath(context: Context, console: ConsoleType): String {
        if (console == ConsoleType.NDS || console == ConsoleType.GB) {
            val p2LibName = if (console == ConsoleType.NDS) {
                "melonds_p2_libretro_android.so"
            } else {
                "gambatte_p2_libretro_android.so"
            }
            val coresDir = File(context.filesDir, "cores/${getActiveAbi()}")
            if (!coresDir.exists()) coresDir.mkdirs()
            val targetP2 = File(coresDir, p2LibName)
            val p1CorePath = getOrExtractCorePath(context, console.coreLibName)
            val p1File = File(p1CorePath)
            if (p1File.exists() && (!targetP2.exists() || targetP2.length() != p1File.length() || targetP2.lastModified() < p1File.lastModified())) {
                try {
                    p1File.copyTo(targetP2, overwrite = true)
                    targetP2.setReadable(true, false)
                    targetP2.setExecutable(true, false)
                    Log.i(TAG, "Created cloned P2 core for ${console.id} at ${targetP2.absolutePath} (${targetP2.length()} bytes)")
                } catch (e: Exception) {
                    Log.e(TAG, "Error copying ${console.id} core for P2", e)
                }
            }
            if (targetP2.exists() && targetP2.length() > 0) {
                return targetP2.absolutePath
            }
        }
        return getOrExtractCorePath(context, console.coreLibName)
    }
}
