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
        // Headless auto-selection of Standard Mii (index 0, returnCode 0 = OK)
        return MiiSelectorData(0L, 0)
    }
}
