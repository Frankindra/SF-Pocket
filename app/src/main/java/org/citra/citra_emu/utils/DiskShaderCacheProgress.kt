package org.citra.citra_emu.utils

import androidx.annotation.Keep
import org.citra.citra_emu.NativeLibrary

@Keep
object DiskShaderCacheProgress {
    @Keep
    enum class LoadCallbackStage {
        Prepare,
        Decompile,
        Build,
        Complete
    }

    @Keep
    @JvmStatic
    fun loadProgress(stage: LoadCallbackStage, progress: Int, max: Int, obj: String) {
        NativeLibrary.onShaderProgressCallback?.invoke(stage, progress, max, obj)
    }
}
