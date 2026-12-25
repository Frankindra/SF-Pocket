package org.citra.citra_emu.utils

import androidx.annotation.Keep
import org.citra.citra_emu.NativeLibrary

@Keep
class CiaInstallWorker {
    @Volatile
    var onProgress: ((max: Int, progress: Int) -> Unit)? = null

    @Keep
    fun setProgressCallback(max: Int, progress: Int) {
        onProgress?.invoke(max, progress)
    }

    external fun installCIA(path: String): NativeLibrary.InstallStatus
}
