package com.retrosnes.emulator.ui

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * Clean, extensible localization manager built on Android's native AppCompat per-app locales.
 * - Base/default resources live in `res/values/strings.xml` (English).
 * - Translations live in `res/values-<tag>/strings.xml` (e.g., `values-es/strings.xml`).
 * - To add a new language later, add its `values-<tag>/strings.xml` and one entry below.
 */
enum class AppLanguageMode(val code: String, val nativeLabel: String) {
    SYSTEM("system", "Auto (System)"),
    ENGLISH("en", "English"),
    SPANISH("es", "Español");

    companion object {
        fun fromCode(code: String?): AppLanguageMode =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: SYSTEM
    }
}

object AppLanguageManager {
    private const val PREFS_NAME = "sf_pocket_i18n"
    private const val KEY_LANG = "app_language_mode"

    fun getCurrentMode(context: Context): AppLanguageMode {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_LANG, AppLanguageMode.SYSTEM.code)
        return AppLanguageMode.fromCode(saved)
    }

    fun applyMode(context: Context, mode: AppLanguageMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANG, mode.code)
            .apply()
        val locales = when (mode) {
            AppLanguageMode.SYSTEM -> LocaleListCompat.getEmptyLocaleList()
            AppLanguageMode.ENGLISH -> LocaleListCompat.forLanguageTags("en")
            AppLanguageMode.SPANISH -> LocaleListCompat.forLanguageTags("es")
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    @Volatile
    internal var testOverrideSpanish: Boolean? = null

    fun isSpanishActive(context: Context? = null): Boolean {
        testOverrideSpanish?.let { return it }
        val appTag = runCatching {
            val locales = AppCompatDelegate.getApplicationLocales()
            if (!locales.isEmpty) locales.get(0)?.language else null
        }.getOrNull()
        if (!appTag.isNullOrBlank()) return appTag.startsWith("es", ignoreCase = true)
        val ctxTag = runCatching {
            context?.resources?.configuration?.locales?.get(0)?.language
        }.getOrNull()
        if (!ctxTag.isNullOrBlank()) return ctxTag.startsWith("es", ignoreCase = true)
        return java.util.Locale.getDefault().language.startsWith("es", ignoreCase = true)
    }

    fun tr(en: String, es: String, context: Context? = null): String =
        if (isSpanishActive(context)) es else en

    fun restoreSavedLocale(context: Context) {
        val mode = getCurrentMode(context)
        val desired = when (mode) {
            AppLanguageMode.SYSTEM -> LocaleListCompat.getEmptyLocaleList()
            AppLanguageMode.ENGLISH -> LocaleListCompat.forLanguageTags("en")
            AppLanguageMode.SPANISH -> LocaleListCompat.forLanguageTags("es")
        }
        if (AppCompatDelegate.getApplicationLocales().toLanguageTags() != desired.toLanguageTags()) {
            AppCompatDelegate.setApplicationLocales(desired)
        }
    }
}
