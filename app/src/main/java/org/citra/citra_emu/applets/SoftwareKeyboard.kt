package org.citra.citra_emu.applets

import androidx.annotation.Keep
import org.citra.citra_emu.NativeLibrary

@Keep
object SoftwareKeyboard {
    @Keep
    class KeyboardConfig {
        @JvmField
        var buttonConfig: Int = 0

        @JvmField
        var maxTextLength: Int = 0

        @JvmField
        var multilineMode: Boolean = false

        @JvmField
        var hintText: String = ""

        @JvmField
        var buttonText: Array<String> = emptyArray()
    }

    @Keep
    class KeyboardData(
        @JvmField var text: String,
        @JvmField var button: Int
    )

    @Keep
    enum class ValidationError {
        None,
        ButtonOutOfRange,
        MaxDigitsExceeded,
        AtSignNotAllowed,
        PercentNotAllowed,
        BackslashNotAllowed,
        ProfanityNotAllowed,
        CallbackFailed,
        FixedLengthRequired,
        MaxLengthExceeded,
        BlankInputNotAllowed,
        EmptyInputNotAllowed
    }

    fun okButtonIndex(buttonConfig: Int): Int = when (buttonConfig) {
        1 -> 1 // Dual: 0 = Cancel, 1 = OK
        2 -> 2 // Triple: 0 = Cancel, 1 = Middle, 2 = OK
        else -> 0 // Single: 0 = OK
    }

    fun hasCancelButton(buttonConfig: Int): Boolean =
        (buttonConfig == 1 || buttonConfig == 2)

    fun cancelButtonIndex(buttonConfig: Int): Int =
        if (hasCancelButton(buttonConfig)) 0 else okButtonIndex(buttonConfig)

    @Keep
    @JvmStatic
    fun execute(config: KeyboardConfig): KeyboardData {
        return NativeLibrary.onSoftwareKeyboardCallback?.invoke(config)
            ?: KeyboardData("SF-EMU", okButtonIndex(config.buttonConfig))
    }

    @Keep
    @JvmStatic
    fun showError(error: String) {
        // Handled silently / logged by SF-Pocket bridge
    }

    external fun ValidateFilters(text: String): ValidationError
    external fun ValidateInput(text: String): ValidationError
}
