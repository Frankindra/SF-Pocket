package org.citra.citra_emu.utils

import androidx.annotation.Keep

@Keep
object SystemSaveGame {
    external fun load()
    external fun save()
    external fun getUsername(): String
    external fun setUsername(username: String)
    external fun getSystemLanguage(): Int
    external fun setSystemLanguage(language: Int)
    external fun getIsSystemSetupNeeded(): Boolean
    external fun setSystemSetupNeeded(needed: Boolean)
    external fun getConsoleId(): Long
    external fun getMac(): String
}
