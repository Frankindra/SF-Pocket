package org.citra.citra_emu.camera

import android.graphics.Bitmap
import androidx.annotation.Keep

@Keep
object StillImageCameraHelper {
    @Keep
    @JvmStatic
    fun openFilePicker(): String? = null

    @Keep
    @JvmStatic
    fun loadImageFromFile(path: String, width: Int, height: Int): Bitmap? = null
}
