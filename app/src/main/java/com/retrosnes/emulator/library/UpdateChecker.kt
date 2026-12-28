package com.retrosnes.emulator.library

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.retrosnes.emulator.BuildConfig
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateInfo(
    val versionTag: String,
    val releaseUrl: String,
    val apkDownloadUrl: String?
)

/**
 * Lightweight background checker against GitHub Releases (including pre-releases).
 * Throttled to once every 12 hours, zero UI blocking, silent offline fallback.
 */
object UpdateChecker {
    private const val TAG = "UpdateChecker"
    private const val PREFS_NAME = "sf_update_checker"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_CACHED_TAG = "cached_tag"
    private const val KEY_CACHED_URL = "cached_url"
    private const val KEY_CACHED_APK = "cached_apk"

    private const val CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L
    private const val RELEASES_API_URL =
        "https://api.github.com/repos/Frankindra/SF-Pocket/releases?per_page=5"

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun checkForUpdate(
        context: Context,
        force: Boolean = false,
        onResult: (AppUpdateInfo?) -> Unit
    ) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val currentVersion = runCatching {
            @Suppress("DEPRECATION")
            appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: BuildConfig.VERSION_NAME

        val cachedTag = prefs.getString(KEY_CACHED_TAG, null)
        val cachedUrl = prefs.getString(KEY_CACHED_URL, null)
        val cachedApk = prefs.getString(KEY_CACHED_APK, null)
        if (!cachedTag.isNullOrBlank() && !isRemoteNewer(cachedTag, currentVersion)) {
            prefs.edit()
                .remove(KEY_CACHED_TAG)
                .remove(KEY_CACHED_URL)
                .remove(KEY_CACHED_APK)
                .apply()
        } else if (!cachedTag.isNullOrBlank() && !cachedUrl.isNullOrBlank()) {
            mainHandler.post { onResult(AppUpdateInfo(cachedTag, cachedUrl, cachedApk)) }
        }

        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (!force && (now - lastCheck) < CHECK_INTERVAL_MS) {
            if (cachedTag.isNullOrBlank() || !isRemoteNewer(cachedTag, currentVersion)) {
                mainHandler.post { onResult(null) }
            }
            return
        }

        Thread({
            try {
                val conn = (URL(RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "SF-Pocket/$currentVersion")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    return@Thread
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val arr = JSONArray(body)
                var bestInfo: AppUpdateInfo? = null
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optBoolean("draft", false)) continue
                    val tag = obj.optString("tag_name", "").trim()
                    val htmlUrl = obj.optString("html_url", "").trim()
                    if (tag.isBlank() || htmlUrl.isBlank()) continue
                    if (!isRemoteNewer(tag, currentVersion)) continue

                    val assetList = mutableListOf<Pair<String, String>>()
                    val assets = obj.optJSONArray("assets")
                    if (assets != null) {
                        for (a in 0 until assets.length()) {
                            val asset = assets.optJSONObject(a) ?: continue
                            val name = asset.optString("name", "")
                            val url = asset.optString("browser_download_url", "")
                            if (name.isNotBlank() && url.isNotBlank()) {
                                assetList.add(name to url)
                            }
                        }
                    }
                    val apkUrl = selectApkDownloadUrl(assetList, android.os.Process.is64Bit())

                    if (bestInfo == null || isRemoteNewer(tag, bestInfo.versionTag)) {
                        bestInfo = AppUpdateInfo(tag, htmlUrl, apkUrl)
                    }
                }

                prefs.edit().apply {
                    putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                    if (bestInfo != null) {
                        putString(KEY_CACHED_TAG, bestInfo.versionTag)
                        putString(KEY_CACHED_URL, bestInfo.releaseUrl)
                        putString(KEY_CACHED_APK, bestInfo.apkDownloadUrl)
                    } else {
                        remove(KEY_CACHED_TAG)
                        remove(KEY_CACHED_URL)
                        remove(KEY_CACHED_APK)
                    }
                }.apply()

                mainHandler.post { onResult(bestInfo) }
            } catch (e: Exception) {
                Log.d(TAG, "Update check skipped: ${e.message}")
            }
        }, "SF-UpdateChecker").apply {
            isDaemon = true
            start()
        }
    }

    internal fun selectApkDownloadUrl(
        assets: List<Pair<String, String>>,
        is64Bit: Boolean
    ): String? {
        val apkAssets = assets.filter { (name, url) ->
            name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()
        }
        if (apkAssets.isEmpty()) return null
        val isArm64Name: (String) -> Boolean = { raw ->
            val n = raw.lowercase()
            n.contains("arm64") || n.contains("aarch64") || n.contains("64bit")
        }
        val isArm32Name: (String) -> Boolean = { raw ->
            val n = raw.lowercase()
            n.contains("arm32") || n.contains("armeabi") || n.contains("32bit")
        }
        return if (is64Bit) {
            apkAssets.firstOrNull { isArm64Name(it.first) }?.second
                ?: apkAssets.firstOrNull { !isArm32Name(it.first) }?.second
        } else {
            apkAssets.firstOrNull { isArm32Name(it.first) }?.second
                ?: apkAssets.firstOrNull { !isArm64Name(it.first) }?.second
        }
    }

    internal fun parseVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-')
            .substringBefore(' ')
        if (cleaned.isBlank()) return listOf(0)
        return cleaned.split('.').map { it.toIntOrNull() ?: 0 }
    }

    internal fun isRemoteNewer(remoteTag: String, currentVersion: String): Boolean {
        val r = parseVersionParts(remoteTag)
        val c = parseVersionParts(currentVersion)
        val maxLen = maxOf(r.size, c.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }
}
