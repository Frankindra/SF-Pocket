package com.retrosnes.emulator.library

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock

object PlaytimeManager {

    private const val PREFS_NAME = "sfemu_playtime"
    private var activeSessionStart: Long = 0L
    private var activeCrc: Long = 0L
    private var activeTitle: String = ""
    private var isSessionRunning: Boolean = false
    private val playtimeMemoryCache = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun getKey(crc32: Long, title: String?): String {
        return if (crc32 != 0L) {
            "playtime_crc_${crc32}"
        } else {
            "playtime_title_${CartridgeManager.sanitizeKey(title)}"
        }
    }

    @Synchronized
    fun onGameStarted(context: Context, crc32: Long, title: String) {
        commitCurrentSession(context)
        activeCrc = crc32
        activeTitle = title
        activeSessionStart = SystemClock.elapsedRealtime()
        isSessionRunning = true
    }

    @Synchronized
    fun onGamePaused(context: Context) {
        commitCurrentSession(context)
        isSessionRunning = false
    }

    @Synchronized
    fun onGameResumed() {
        if (activeCrc != 0L || activeTitle.isNotBlank()) {
            activeSessionStart = SystemClock.elapsedRealtime()
            isSessionRunning = true
        }
    }

    @Synchronized
    fun commitCurrentSession(context: Context) {
        if (isSessionRunning && activeSessionStart > 0L && (activeCrc != 0L || activeTitle.isNotBlank())) {
            val now = SystemClock.elapsedRealtime()
            val elapsed = now - activeSessionStart
            if (elapsed > 0) {
                addPlaytime(context, activeCrc, activeTitle, elapsed)
            }
            activeSessionStart = now
        }
    }

    private fun addPlaytime(context: Context, crc32: Long, title: String, elapsedMs: Long) {
        if (elapsedMs <= 0) return
        val prefs = getPrefs(context)
        val key = getKey(crc32, title)
        val current = playtimeMemoryCache[key] ?: prefs.getLong(key, 0L)
        val updated = current + elapsedMs
        playtimeMemoryCache[key] = updated
        prefs.edit().putLong(key, updated).apply()
    }

    fun getPlaytimeMs(context: Context, crc32: Long, title: String? = null): Long {
        val key = getKey(crc32, title)
        var total = playtimeMemoryCache[key]
        if (total == null) {
            val prefs = getPrefs(context)
            total = prefs.getLong(key, 0L)
            playtimeMemoryCache[key] = total
        }
        if (isSessionRunning && ((crc32 != 0L && crc32 == activeCrc) || (!title.isNullOrBlank() && title == activeTitle))) {
            total += (SystemClock.elapsedRealtime() - activeSessionStart).coerceAtLeast(0L)
        }
        return total
    }

    fun formatPlaytime(playtimeMs: Long): String {
        if (playtimeMs <= 0L) return com.retrosnes.emulator.ui.AppLanguageManager.tr("Unplayed", "Sin jugar")
        val totalSec = playtimeMs / 1000
        val minutes = totalSec / 60
        val hours = minutes / 60
        val remainingMin = minutes % 60

        return when {
            minutes < 1 -> "< 1 min"
            hours == 0L -> "$minutes min"
            remainingMin == 0L -> "${hours}h"
            else -> "${hours}h ${remainingMin}m"
        }
    }
}
