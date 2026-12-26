package org.citra.citra_emu.applets

import androidx.annotation.Keep

@Keep
object MiiSelector {
    @Keep
    class MiiSelectorConfig {
        @JvmField
        var enableCancelButton: Boolean = false

        @JvmField
        var title: String = ""

        @JvmField
        var initiallySelectedMiiIndex: Long = 0L

        @JvmField
        var miiNames: Array<String> = emptyArray()
    }

    @Keep
    class MiiSelectorData(
        @JvmField var returnCode: Long,
        @JvmField var index: Int
    )

    @Keep
    @JvmStatic
    fun execute(config: MiiSelectorConfig): MiiSelectorData {
        // Index 0 is the built-in guest Standard Mii; index 1+ are personal Miis loaded from CFL_DB.dat
        val selectedIndex = if (config.miiNames.size > 1) 1 else 0
        return MiiSelectorData(0L, selectedIndex)
    }
}
