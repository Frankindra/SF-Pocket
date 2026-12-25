package org.citra.citra_emu.utils

import androidx.annotation.Keep

@Keep
object GpuDriverHelper {
    external fun supportsCustomDriverLoading(): Boolean
    external fun isAdrenoGpu(): Boolean
}
