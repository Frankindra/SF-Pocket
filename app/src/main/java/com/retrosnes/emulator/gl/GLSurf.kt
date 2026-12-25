package com.retrosnes.emulator.gl

import android.content.Context
import android.opengl.GLSurfaceView
import android.util.AttributeSet

class GLSurf @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {

    val renderer = GLRenderer()

    init {
        // GLES3 (como LibretroDroid): requerido por Mupen64Plus-Next GLES3/GLideN64 vía HW render.
        // Un contexto GLES3 es retrocompatible con todas las llamadas GLES20 del renderer.
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val glEsVersion = am?.deviceConfigurationInfo?.reqGlEsVersion ?: 0x20000
        setEGLContextClientVersion(if (glEsVersion >= 0x30000) 3 else 2)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        preserveEGLContextOnPause = true
    }
}
