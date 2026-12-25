package org.citra.citra_emu.model

import androidx.annotation.Keep
import java.io.Closeable

@Keep
class GameInfo(@JvmField var pointer: Long = 0L) : Closeable {

    constructor(path: String) : this(initialize(path))

    external fun isValid(): Boolean
    external fun isEncrypted(): Boolean
    external fun getTitle(): String
    external fun getCompany(): String
    external fun getTitleID(): Long
    external fun getRegions(): String
    external fun getIcon(): IntArray?
    external fun isSystemTitle(): Boolean
    external fun getIsVisibleSystemTitle(): Boolean
    external fun getFileType(): String
    external fun getIsInsertable(): Boolean

    @Keep
    external fun finalize()

    override fun close() {
        val ptr = pointer
        if (ptr != 0L) {
            pointer = 0L
            runCatching { finalizeWithPointer(ptr) }
        }
    }

    private fun finalizeWithPointer(ptr: Long) {
        val saved = pointer
        pointer = ptr
        try {
            finalize()
        } finally {
            pointer = saved
        }
    }

    companion object {
        @JvmStatic
        external fun initialize(path: String): Long
    }
}
