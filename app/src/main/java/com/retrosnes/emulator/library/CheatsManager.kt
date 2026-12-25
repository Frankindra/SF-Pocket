package com.retrosnes.emulator.library

import android.content.Context
import android.content.SharedPreferences
import com.retrosnes.emulator.core.NativeCoreBridge
import org.json.JSONArray
import org.json.JSONObject

data class CheatItem(
    val id: String,
    var name: String,
    var code: String,
    var isEnabled: Boolean = true
)

object CheatsManager {

    private const val PREFS_NAME = "sfemu_cheats"
    private const val LEGACY_PREFS_NAME = "sftendo_cheats"

    private fun getPrefs(context: Context): SharedPreferences {
        val newPrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val oldPrefs = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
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

    private fun getStorageKey(console: ConsoleType, crc32: Long): String {
        return "cheats_${console.id}_$crc32"
    }

    fun getCheatSyntaxHint(console: ConsoleType): String {
        return when (console) {
            ConsoleType.SNES -> "Formatos soportados para SNES:\n• Game Genie: ABCD-EFGH (ej: C222-D4DD)\n• Pro Action Replay: 7E001234 o 7E0012:34"
            ConsoleType.NES -> "Formatos soportados para NES:\n• Game Genie: AAAAAA o AAAAAAAA (ej: GXLVGV)\n• Pro Action Replay: 0012:34"
            ConsoleType.GB -> "Formatos soportados para GB / GBC:\n• GameShark: 01XXYYZZ (ej: 01FF16D0)\n• Game Genie: AAA-BBB-CCC (ej: 002-458-10A)"
            ConsoleType.GBA -> "Formatos soportados para GBA:\n• GameShark / Action Replay v3:\n  XXXXXXXX YYYYYYYY (ej: 82025ABC 0063)"
            ConsoleType.GENESIS -> "Formatos soportados para Genesis:\n• Game Genie: XXXX-XXXX (ej: ATET-CA34)\n• Pro Action Replay: FF0012:0034"
            ConsoleType.PSX -> "Formatos soportados para PSX:\n• GameShark / Action Replay:\n  80XXXXXX YYYY (16-bit) o 30XXXXXX 00YY (8-bit)\n  (ej: 800755A0 0003)"
            ConsoleType.N64 -> "Formatos soportados para N64:\n• GameShark N64:\n  80XXXXXX YYYY o 81XXXXXX YYYY\n  (ej: 800889A0 0004)"
            ConsoleType.NDS -> "Formatos soportados para NDS:\n• Action Replay DS:\n  XXXXXXXX YYYYYYYY (ej: 020B4450 00000063)"
            ConsoleType.PSP -> "Formatos soportados para PSP:\n• CWCheat:\n  _L 0xXXXXXXXX 0xYYYYYYYY"
            ConsoleType.N3DS -> "Formatos soportados para 3DS (Azahar RF):\n• Gateway / Action Replay 3DS:\n  XXXXXXXX YYYYYYYY"
        }
    }

    fun sanitizeCheatCode(rawCode: String): String {
        val lines = rawCode.lines()
        val cleanedLines = mutableListOf<String>()
        for (rawLine in lines) {
            var line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#") || line.startsWith("//") || line.startsWith(";")) continue
            if (line.contains("//")) line = line.substringBefore("//").trim()
            if (line.contains(";")) line = line.substringBefore(";").trim()
            if (line.contains("#")) line = line.substringBefore("#").trim()
            if (line.isNotEmpty()) {
                cleanedLines.add(line.uppercase())
            }
        }
        return cleanedLines.joinToString("\n")
    }

    fun getCheats(context: Context, console: ConsoleType, crc32: Long): MutableList<CheatItem> {
        val list = mutableListOf<CheatItem>()
        if (crc32 == 0L) return list
        val prefs = getPrefs(context)
        val jsonStr = prefs.getString(getStorageKey(console, crc32), null) ?: return list
        return try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    CheatItem(
                        id = obj.optString("id", System.currentTimeMillis().toString() + "_$i"),
                        name = obj.optString("name", "Truco ${i + 1}"),
                        code = obj.optString("code", ""),
                        isEnabled = obj.optBoolean("isEnabled", true)
                    )
                )
            }
            list
        } catch (e: Exception) {
            e.printStackTrace()
            list
        }
    }

    fun saveCheats(context: Context, console: ConsoleType, crc32: Long, cheats: List<CheatItem>) {
        if (crc32 == 0L) return
        val prefs = getPrefs(context)
        val arr = JSONArray()
        for (c in cheats) {
            val obj = JSONObject()
            obj.put("id", c.id)
            obj.put("name", c.name)
            obj.put("code", sanitizeCheatCode(c.code))
            obj.put("isEnabled", c.isEnabled)
            arr.put(obj)
        }
        prefs.edit().putString(getStorageKey(console, crc32), arr.toString()).apply()
        applyCheats(context, console, crc32)
    }

    fun applyCheats(context: Context, console: ConsoleType, crc32: Long) {
        if (crc32 == 0L || !NativeCoreBridge.isRomLoaded()) return
        try {
            NativeCoreBridge.cheatReset()
            val list = getCheats(context, console, crc32)
            var cheatIdx = 0
            for (cheat in list) {
                if (!cheat.isEnabled) continue
                val lines = cheat.code.lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
                for (line in lines) {
                    NativeCoreBridge.cheatSet(cheatIdx++, true, line)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
