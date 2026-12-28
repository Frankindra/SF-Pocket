package com.retrosnes.emulator.gl

import android.graphics.Bitmap
import android.graphics.RectF
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import com.retrosnes.emulator.core.NativeCoreBridge
import com.retrosnes.emulator.library.ConsoleType
import com.retrosnes.emulator.ui.AppLanguageManager
import com.retrosnes.emulator.ui.ScreenFormFactor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

enum class AspectRatio(private val displayNameEn: String, private val displayNameEs: String) {
    ASPECT_4_3("Native Console Aspect", "Aspecto Nativo de Consola"),
    PIXEL_PERFECT("Pixel Perfect (1:1)", "Pixel Perfect (1:1)"),
    STRETCHED("Full Screen", "Pantalla Completa");

    val displayName: String
        get() = AppLanguageManager.tr(displayNameEn, displayNameEs)
}

class GLRenderer : GLSurfaceView.Renderer {

    companion object {
        const val MAX_WIDTH = 1536
        const val MAX_HEIGHT = 1024
    }

    private var currentShader: ShaderType = ShaderType.DEFAULT
    private var shaderProgram: ShaderProgram? = null
    private var pendingShaderChange = false

    var currentConsole: ConsoleType = ConsoleType.SNES
        set(value) {
            field = value
            fpsRefreshCounter = 0
            updateProjection()
        }

    @Volatile
    var ndsResolutionFactor: Int = 1

    @Volatile
    private var pendingPostBootStatePath: String? = null
    @Volatile
    private var pendingPostBootCountdown: Int = 0

    fun schedulePostBootStateLoad(path: String, delayFrames: Int = 4) {
        pendingPostBootCountdown = delayFrames.coerceAtLeast(1)
        pendingPostBootStatePath = path
    }

    fun clearPostBootStateLoad() {
        pendingPostBootStatePath = null
        pendingPostBootCountdown = 0
    }

    var activeCoreWidth: Int = 256
    var activeCoreHeight: Int = 224

    var aspectRatio: AspectRatio = AspectRatio.ASPECT_4_3
        set(value) {
            field = value
            updateProjection()
        }

    var brightness: Float = 0.0f
    var contrast: Float = 1.0f
    @Volatile
    var fastForwardMultiplier: Int = 1
        set(value) {
            field = when {
                value >= 4 -> 4
                value >= 2 -> 2
                else -> 1
            }
        }

    var isFastForward: Boolean
        get() = fastForwardMultiplier > 1
        set(value) {
            fastForwardMultiplier = if (value) 2 else 1
        }

    private var lastNativeFastForwardActive: Boolean = false
    var isGamepadConnected: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                updateProjection()
            }
        }
    var currentFormFactor: ScreenFormFactor = ScreenFormFactor.PORTRAIT_TALL
        private set

    val gameScreenRect = RectF()
    val secondaryScreenRect = RectF()
    val miniScreenRects = Array(3) { RectF() }
    var onViewportChanged: ((RectF, RectF, Array<RectF>) -> Unit)? = null
    var onRumbleTriggered: ((Int) -> Unit)? = null
    private var lastReportedRumble = 0

    private val miniTexCoordBuffers: Array<FloatBuffer> = Array(3) { i ->
        val u0 = i / 3.0f
        val u1 = (i + 1) / 3.0f
        // Vértices: 0: Top-Left, 1: Bottom-Left, 2: Bottom-Right, 3: Top-Right
        val coords = floatArrayOf(
            u0, 0.0f,
            u0, 1.0f,
            u1, 1.0f,
            u1, 0.0f
        )
        ByteBuffer.allocateDirect(coords.size * 4).run {
            order(ByteOrder.nativeOrder())
            asFloatBuffer().apply { put(coords); position(0) }
        }
    }

    // Temporizador de paso fijo (60.0 FPS exactos para Link Cable; tasa nativa del core + ventana VSync en 1P)
    private var lastFrameTimeNs = 0L
    private var timeAccumulatorNs = 0L
    private val frameDurationNs = 16_666_667L
    private var cachedCoreFps = 60.0
    private var cachedFrameDurationNs = 16_666_667L
    private var fpsRefreshCounter = 0

    private var surfaceWidth = 1
    private var surfaceHeight = 1

    private val mvpMatrix = FloatArray(16)
    private val projectionMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val identityMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    private val vertexBuffer: FloatBuffer
    private val texCoordBuffer: FloatBuffer
    private val indexBuffer: ShortBuffer

    private var textureId = 0
    private var secondaryTextureId = 0
    private val frameBuffer: ByteBuffer
    private val secondaryFrameBuffer: ByteBuffer
    private var secCoreWidth = 160
    private var secCoreHeight = 144

    // HW render (N64 / GLideN64): textura del FBO nativo muestreada directamente, sin copias por CPU
    private val hwInfo = IntArray(6)
    private var hwTextureId = 0
    private var hwFboWidth = 1
    private var hwFboHeight = 1
    private var hwAppliedFilterTex = 0
    private var hwLastU = -1f
    private var hwLastV = -1f
    private var hwLastBottomLeft = -1
    private val hwTexCoordBuffer: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).run {
        order(ByteOrder.nativeOrder())
        asFloatBuffer()
    }

    private fun updateHwTexCoords(u: Float, v: Float, bottomLeft: Int) {
        if (u == hwLastU && v == hwLastV && bottomLeft == hwLastBottomLeft) return
        hwLastU = u; hwLastV = v; hwLastBottomLeft = bottomLeft
        // Vértices: TL, BL, BR, TR. Con origen abajo-izquierda (GL), la fila superior está en v.
        val coords = if (bottomLeft == 1) {
            floatArrayOf(0f, v, 0f, 0f, u, 0f, u, v)
        } else {
            floatArrayOf(0f, 0f, 0f, v, u, v, u, 0f)
        }
        hwTexCoordBuffer.clear()
        hwTexCoordBuffer.put(coords)
        hwTexCoordBuffer.position(0)
    }

    // Contador de FPS emulados
    private var emulatedFrames = 0
    private var lastFpsTimestamp = System.currentTimeMillis()
    var currentFps = 60
        private set

    var isEmulationPaused: Boolean = false

    var isWirelessLinkMode: Boolean = false
        set(value) {
            field = value
            updateProjection()
        }

    private var lastLinkActiveState = false

    var onWirelessFrameReady: ((directBuffer: ByteBuffer, width: Int, height: Int) -> Unit)? = null

    var isRemoteClientMode: Boolean = false
        set(value) {
            field = value
            updateProjection()
        }

    private var remoteFrameBitmap: Bitmap? = null
    private val remoteBitmapLock = Any()

    fun updateRemoteBitmap(bitmap: Bitmap) {
        synchronized(remoteBitmapLock) {
            remoteFrameBitmap = bitmap
        }
    }

    init {
        val vertices = floatArrayOf(
            -1.0f,  1.0f, 0.0f,
            -1.0f, -1.0f, 0.0f,
             1.0f, -1.0f, 0.0f,
             1.0f,  1.0f, 0.0f
        )
        val texCoords = floatArrayOf(
            0.0f, 0.0f,
            0.0f, 1.0f,
            1.0f, 1.0f,
            1.0f, 0.0f
        )
        val indices = shortArrayOf(0, 1, 2, 0, 2, 3)

        vertexBuffer = ByteBuffer.allocateDirect(vertices.size * 4).run {
            order(ByteOrder.nativeOrder())
            asFloatBuffer().apply { put(vertices); position(0) }
        }
        texCoordBuffer = ByteBuffer.allocateDirect(texCoords.size * 4).run {
            order(ByteOrder.nativeOrder())
            asFloatBuffer().apply { put(texCoords); position(0) }
        }
        indexBuffer = ByteBuffer.allocateDirect(indices.size * 2).run {
            order(ByteOrder.nativeOrder())
            asShortBuffer().apply { put(indices); position(0) }
        }

        frameBuffer = ByteBuffer.allocateDirect(MAX_WIDTH * MAX_HEIGHT * 4).apply {
            order(ByteOrder.nativeOrder())
        }
        secondaryFrameBuffer = ByteBuffer.allocateDirect(MAX_WIDTH * MAX_HEIGHT * 4).apply {
            order(ByteOrder.nativeOrder())
        }
    }

    fun setShader(shader: ShaderType) {
        currentShader = shader
        pendingShaderChange = true
        if (currentConsole != ConsoleType.N64) {
            NativeCoreBridge.setDioramaLayerMaskEnabled(shader == ShaderType.DIORAMA_25D)
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
        } catch (_: Exception) {}

        GLES20.glClearColor(0.0f, 0.0f, 0.0f, 1.0f)
        // Contexto nuevo: el FBO del core HW (N64) debe recrearse y recibir context_reset
        NativeCoreBridge.notifyGlContextCreated()
        hwTextureId = 0
        hwAppliedFilterTex = 0
        shaderProgram = ShaderTools.buildShader(currentShader)

        val textures = IntArray(2)
        GLES20.glGenTextures(2, textures, 0)
        textureId = textures[0]
        secondaryTextureId = textures[1]

        val initialFilter = if (currentShader == ShaderType.SHARP_BILINEAR || currentShader == ShaderType.DIORAMA_25D) GLES20.GL_LINEAR else GLES20.GL_NEAREST

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, initialFilter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, initialFilter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        frameBuffer.position(0)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
            activeCoreWidth, activeCoreHeight, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, frameBuffer
        )

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, secondaryTextureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, initialFilter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, initialFilter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        secondaryFrameBuffer.position(0)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
            secCoreWidth, secCoreHeight, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, secondaryFrameBuffer
        )
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        GLES20.glViewport(0, 0, width, height)
        updateProjection()
    }

    fun updateProjection() {
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return

        val viewAspect = surfaceWidth.toFloat() / surfaceHeight.toFloat()
        val targetAspect = when (aspectRatio) {
            AspectRatio.ASPECT_4_3 -> currentConsole.defaultAspect
            AspectRatio.PIXEL_PERFECT -> activeCoreWidth.toFloat() / activeCoreHeight.toFloat()
            AspectRatio.STRETCHED -> viewAspect
        }

        Matrix.setIdentityM(projectionMatrix, 0)
        Matrix.setIdentityM(modelMatrix, 0)

        val formFactor = ScreenFormFactor.fromDimensions(surfaceWidth, surfaceHeight)
        currentFormFactor = formFactor
        val isPortrait = formFactor.isPortraitLike
        NativeCoreBridge.setIsLandscape(!isPortrait)

        if (formFactor.isSquare) {
            // Pantallas 1:1 / plegables / 4:5..5:4:
            // Con mando físico -> hasta 94% centrado; con táctiles -> zona superior ~54% respetando aspect ratio EXACTO
            val isLink = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode
            val is4PLink = isLink && currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4
            for (r in miniScreenRects) r.setEmpty()

            val topMarginPx = surfaceHeight * 0.045f
            val bottomLimitPx = if (isGamepadConnected) surfaceHeight * 0.96f else surfaceHeight * 0.54f
            val availW = surfaceWidth * 0.94f
            val availH = (bottomLimitPx - topMarginPx).coerceAtLeast(surfaceHeight * 0.25f)

            if (isLink && !is4PLink) {
                val consoleAspect = currentConsole.defaultAspect
                val gap = surfaceWidth * 0.025f
                val maxW = (availW - gap) * 0.5f
                var scrW = maxW
                var scrH = scrW / consoleAspect
                if (scrH > availH) {
                    scrH = availH
                    scrW = scrH * consoleAspect
                }
                val totalW = scrW * 2f + gap
                val startLeft = (surfaceWidth - totalW) * 0.5f
                val topPx = topMarginPx + (availH - scrH) * 0.5f
                val botPx = topPx + scrH
                gameScreenRect.set(startLeft, topPx, startLeft + scrW, botPx)
                secondaryScreenRect.set(startLeft + scrW + gap, topPx, startLeft + totalW, botPx)

                val p1Cx = gameScreenRect.centerX()
                val p1Cy = gameScreenRect.centerY()
                Matrix.translateM(modelMatrix, 0, (p1Cx / surfaceWidth) * 2f - 1f, 1f - (p1Cy / surfaceHeight) * 2f, 0f)
                Matrix.scaleM(modelMatrix, 0, scrW / surfaceWidth, scrH / surfaceHeight, 1f)
            } else {
                var scrW = availW
                var scrH = scrW / targetAspect
                if (scrH > availH) {
                    scrH = availH
                    scrW = scrH * targetAspect
                }
                val leftPx = (surfaceWidth - scrW) * 0.5f
                val topPx = topMarginPx + (availH - scrH) * 0.5f
                gameScreenRect.set(leftPx, topPx, leftPx + scrW, topPx + scrH)
                secondaryScreenRect.setEmpty()

                val cx = gameScreenRect.centerX()
                val cy = gameScreenRect.centerY()
                Matrix.translateM(modelMatrix, 0, (cx / surfaceWidth) * 2f - 1f, 1f - (cy / surfaceHeight) * 2f, 0f)
                Matrix.scaleM(modelMatrix, 0, scrW / surfaceWidth, scrH / surfaceHeight, 1f)
            }
        } else if (formFactor.isLandscape) {
            // Modo Horizontal (4:3, 3:2, 16:10, 16:9..21:9) con ajuste estricto FIT-INSIDE (cero deformación)
            val is4PLinkLand = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode && currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4
            for (r in miniScreenRects) r.setEmpty()

            if (NativeCoreBridge.isLinkActive() && !isWirelessLinkMode && !is4PLinkLand) {
                val consoleAspect = currentConsole.defaultAspect
                val gap = surfaceWidth * 0.03f
                val maxAllowedWidthPerScreen = (surfaceWidth * 0.94f - gap) * 0.5f
                val maxAllowedHeightPerScreen = surfaceHeight * 0.94f

                var screenWidth = maxAllowedWidthPerScreen
                var screenHeight = screenWidth / consoleAspect

                if (screenHeight > maxAllowedHeightPerScreen) {
                    screenHeight = maxAllowedHeightPerScreen
                    screenWidth = screenHeight * consoleAspect
                }

                val totalWidth = (screenWidth * 2f) + gap
                val startLeft = (surfaceWidth - totalWidth) * 0.5f
                val p1Left = startLeft
                val p1Right = p1Left + screenWidth
                val p2Left = p1Right + gap
                val p2Right = p2Left + screenWidth

                val secTop = (surfaceHeight - screenHeight) * 0.5f
                val secBottom = secTop + screenHeight

                gameScreenRect.set(p1Left, secTop, p1Right, secBottom)
                secondaryScreenRect.set(p2Left, secTop, p2Right, secBottom)

                val p1CenterX = (p1Left + p1Right) * 0.5f
                val ndcCenterX = (p1CenterX / surfaceWidth) * 2.0f - 1.0f
                val p1CenterY = (secTop + secBottom) * 0.5f
                val ndcCenterY = 1.0f - (p1CenterY / surfaceHeight) * 2.0f

                val scaleX = screenWidth / surfaceWidth
                val scaleY = screenHeight / surfaceHeight

                Matrix.translateM(modelMatrix, 0, ndcCenterX, ndcCenterY, 0.0f)
                Matrix.scaleM(modelMatrix, 0, scaleX, scaleY, 1.0f)
            } else {
                val maxW = surfaceWidth * 0.96f
                val maxH = surfaceHeight * 0.94f
                var scrW = maxW
                var scrH = scrW / targetAspect
                if (scrH > maxH) {
                    scrH = maxH
                    scrW = scrH * targetAspect
                }
                val scaleX = scrW / surfaceWidth
                val scaleY = scrH / surfaceHeight
                Matrix.scaleM(modelMatrix, 0, scaleX, scaleY, 1.0f)

                val leftPx = (surfaceWidth - scrW) * 0.5f
                val topPx = (surfaceHeight - scrH) * 0.5f
                gameScreenRect.set(leftPx, topPx, leftPx + scrW, topPx + scrH)
                secondaryScreenRect.setEmpty()
            }
        } else {
            // Modo Vertical
            val isLink = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode
            if (isLink && currentConsole == ConsoleType.NDS) {
                // Para NDS en vertical con 2 consolas: tamaño compacto para dejar espacio a la ventana P2 y botones
                val scaleX = 0.70f
                val scaleY = (viewAspect / targetAspect) * scaleX
                val translateY = 0.90f - scaleY

                Matrix.translateM(modelMatrix, 0, 0.0f, translateY, 0.0f)
                Matrix.scaleM(modelMatrix, 0, scaleX, scaleY, 1.0f)

                val leftPx = (1.0f - scaleX) * 0.5f * surfaceWidth
                val rightPx = (1.0f + scaleX) * 0.5f * surfaceWidth
                val topPx = (1.0f - (translateY + scaleY)) * 0.5f * surfaceHeight
                val bottomPx = (1.0f - (translateY - scaleY)) * 0.5f * surfaceHeight
                gameScreenRect.set(leftPx, topPx, rightPx, bottomPx)

                val secWidth = surfaceWidth * 0.24f
                val secAspect = currentConsole.defaultAspect
                val secHeight = secWidth / secAspect
                val secLeft = (surfaceWidth - secWidth) * 0.5f
                val secRight = secLeft + secWidth
                val secTop = bottomPx + (12f * (surfaceWidth / 360f).coerceAtLeast(1.2f))
                val secBottom = secTop + secHeight
                secondaryScreenRect.set(secLeft, secTop, secRight, secBottom)
            } else {
                val is4PLink = isLink && currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4
                if (is4PLink) {
                    val scaleX = 0.86f
                    val scaleY = (viewAspect / targetAspect) * scaleX
                    val translateY = 0.94f - scaleY

                    Matrix.translateM(modelMatrix, 0, 0.0f, translateY, 0.0f)
                    Matrix.scaleM(modelMatrix, 0, scaleX, scaleY, 1.0f)

                    val leftPx = (1.0f - scaleX) * 0.5f * surfaceWidth
                    val rightPx = (1.0f + scaleX) * 0.5f * surfaceWidth
                    val topPx = (1.0f - (translateY + scaleY)) * 0.5f * surfaceHeight
                    val bottomPx = (1.0f - (translateY - scaleY)) * 0.5f * surfaceHeight
                    gameScreenRect.set(leftPx, topPx, rightPx, bottomPx)

                    val density = (surfaceWidth / 360f).coerceAtLeast(1.0f)
                    val totalW = surfaceWidth * 0.94f
                    val gap = 5f * density
                    val miniW = (totalW - 2f * gap) / 3f
                    val miniH = miniW / (240f / 160f)
                    val miniTop = bottomPx + (24f * density)
                    val miniBottom = miniTop + miniH
                    val startLeft = (surfaceWidth - totalW) * 0.5f

                    for (i in 0..2) {
                        val mLeft = startLeft + i * (miniW + gap)
                        miniScreenRects[i].set(mLeft, miniTop, mLeft + miniW, miniBottom)
                    }
                    secondaryScreenRect.set(miniScreenRects[0].left, miniTop, miniScreenRects[2].right, miniBottom)
                } else {
                    for (r in miniScreenRects) r.setEmpty()
                    val scaleX = 0.93f
                    val scaleY = (viewAspect / targetAspect) * scaleX
                    val translateY = 0.88f - scaleY

                    Matrix.translateM(modelMatrix, 0, 0.0f, translateY, 0.0f)
                    Matrix.scaleM(modelMatrix, 0, scaleX, scaleY, 1.0f)

                    val leftPx = (1.0f - scaleX) * 0.5f * surfaceWidth
                    val rightPx = (1.0f + scaleX) * 0.5f * surfaceWidth
                    val topPx = (1.0f - (translateY + scaleY)) * 0.5f * surfaceHeight
                    val bottomPx = (1.0f - (translateY - scaleY)) * 0.5f * surfaceHeight
                    gameScreenRect.set(leftPx, topPx, rightPx, bottomPx)

                    if (isLink) {
                        val secWidth = surfaceWidth * 0.44f
                        val secAspect = currentConsole.defaultAspect
                        val secHeight = secWidth / secAspect
                        val secLeft = (surfaceWidth - secWidth) * 0.5f
                        val secRight = secLeft + secWidth
                        val secTop = bottomPx + (14f * (surfaceWidth / 360f).coerceAtLeast(1.5f))
                        val secBottom = secTop + secHeight
                        secondaryScreenRect.set(secLeft, secTop, secRight, secBottom)
                    } else {
                        secondaryScreenRect.setEmpty()
                    }
                }
            }
        }

        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, modelMatrix, 0)
        onViewportChanged?.invoke(gameScreenRect, secondaryScreenRect, miniScreenRects)
    }

    override fun onDrawFrame(gl: GL10?) {
        val nowNs = System.nanoTime()
        if (lastFrameTimeNs == 0L) lastFrameTimeNs = nowNs
        val deltaNs = (nowNs - lastFrameTimeNs).coerceIn(0L, 50_000_000L)
        lastFrameTimeNs = nowNs

        var shouldStepCore = false
        val linkOrNet = com.retrosnes.emulator.core.NativeCoreBridge.isLinkActive() || isWirelessLinkMode || isRemoteClientMode
        val effectiveMult = if (linkOrNet) 1 else fastForwardMultiplier
        val ffActive = effectiveMult > 1
        if (ffActive != lastNativeFastForwardActive) {
            lastNativeFastForwardActive = ffActive
            NativeCoreBridge.setFastForwardActive(ffActive)
        }

        if (!isEmulationPaused) {
            if (!linkOrNet && fpsRefreshCounter-- <= 0) {
                fpsRefreshCounter = 60
                val reported = runCatching { NativeCoreBridge.getCoreFps() }.getOrDefault(60.0)
                val safeFps = if (reported in 24.0..75.0) reported else 60.0
                if (safeFps != cachedCoreFps) {
                    cachedCoreFps = safeFps
                    cachedFrameDurationNs = (1_000_000_000.0 / safeFps).toLong()
                }
            }
            if (effectiveMult > 1) {
                val targetFrameNs = cachedFrameDurationNs / effectiveMult
                timeAccumulatorNs += deltaNs
                val stepsDue = (timeAccumulatorNs / targetFrameNs).toInt().coerceAtMost(effectiveMult)
                if (stepsDue > 0) {
                    timeAccumulatorNs -= stepsDue * targetFrameNs
                    if (timeAccumulatorNs > cachedFrameDurationNs) {
                        timeAccumulatorNs = 0L
                    }
                    val skipCount = stepsDue - 1
                    for (s in 0 until skipCount) {
                        if (System.nanoTime() - nowNs >= 13_000_000L) break
                        NativeCoreBridge.stepFrameSkipVideo(true)
                        emulatedFrames++
                    }
                    shouldStepCore = true
                } else if (timeAccumulatorNs > cachedFrameDurationNs) {
                    timeAccumulatorNs = 0L
                }
            } else {
                timeAccumulatorNs += deltaNs
                if (com.retrosnes.emulator.core.NativeCoreBridge.isLinkActive()) {
                    // Modo Link Cable: cadencia estricta de 60 FPS (evita aceleración a 120Hz y tirones)
                    if (timeAccumulatorNs >= frameDurationNs) {
                        shouldStepCore = true
                        timeAccumulatorNs -= frameDurationNs
                        if (timeAccumulatorNs > frameDurationNs) {
                            timeAccumulatorNs = 0L
                        }
                    }
                } else {
                    val targetFrameNs = cachedFrameDurationNs
                    val snapToleranceNs = 1_500_000L
                    var steps = 0
                    // En NDS/PSP 3D pesado, nunca ejecutar 2 frames seguidos en un mismo VSync
                    // para evitar espirales de muerte de frametime (frame-pacing estable).
                    val maxSteps = if (currentConsole == ConsoleType.NDS || currentConsole == ConsoleType.PSP) 1 else 2
                    while (steps < maxSteps && timeAccumulatorNs >= (targetFrameNs - if (steps == 0) snapToleranceNs else 0L)) {
                        shouldStepCore = true
                        timeAccumulatorNs = (timeAccumulatorNs - targetFrameNs).coerceAtLeast(0L)
                        steps++
                        if (steps > 1) {
                            // Compensar micro-retraso sin copiar video intermedio para mantener el audio continuo
                            NativeCoreBridge.stepFrameSkipVideo(false)
                            emulatedFrames++
                        }
                    }
                    if (timeAccumulatorNs > targetFrameNs) {
                        timeAccumulatorNs = 0L
                    }
                }
            }
        } else {
            timeAccumulatorNs = 0L
        }

        if (isRemoteClientMode) {
            val bmp: Bitmap?
            synchronized(remoteBitmapLock) {
                bmp = remoteFrameBitmap
            }
            if (bmp != null && !bmp.isRecycled) {
                val cw = bmp.width.coerceIn(160, MAX_WIDTH)
                val ch = bmp.height.coerceIn(144, MAX_HEIGHT)
                val resolutionChanged = (cw != activeCoreWidth || ch != activeCoreHeight)
                if (resolutionChanged) {
                    activeCoreWidth = cw
                    activeCoreHeight = ch
                    updateProjection()
                }
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
                try {
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                } catch (_: Exception) {}
                emulatedFrames++
            if (emulatedFrames % 3 == 0 && !NativeCoreBridge.isLinkActive() &&
                com.retrosnes.emulator.library.AchievementEvaluator.hasActiveAchievements()
            ) {
                com.retrosnes.emulator.library.AchievementEvaluator.evaluateFrame()
            }
            }
        } else if (shouldStepCore) {
            val cw = NativeCoreBridge.getVideoWidth().coerceIn(160, MAX_WIDTH)
            val ch = NativeCoreBridge.getVideoHeight().coerceIn(144, MAX_HEIGHT)

            val resolutionChanged = (cw != activeCoreWidth || ch != activeCoreHeight)
            if (resolutionChanged) {
                activeCoreWidth = cw
                activeCoreHeight = ch
                updateProjection()
            }

            frameBuffer.position(0)
            NativeCoreBridge.getVideoFrame(frameBuffer)
            frameBuffer.position(0)

            val isHwFrame = NativeCoreBridge.getHwFrameInfo(hwInfo)
            if (isHwFrame) {
                hwTextureId = hwInfo[0]
                hwFboWidth = hwInfo[3].coerceAtLeast(1)
                hwFboHeight = hwInfo[4].coerceAtLeast(1)
                val hw = hwInfo[1].coerceIn(1, hwFboWidth)
                val hh = hwInfo[2].coerceIn(1, hwFboHeight)
                if (hw != activeCoreWidth || hh != activeCoreHeight) {
                    activeCoreWidth = hw
                    activeCoreHeight = hh
                    updateProjection()
                }
                updateHwTexCoords(hw.toFloat() / hwFboWidth, hh.toFloat() / hwFboHeight, hwInfo[5])
            } else {
                hwTextureId = 0
            }

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            if (isHwFrame) {
                // Nada que subir: el core ya renderizó en la textura del FBO
            } else if (resolutionChanged) {
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                    activeCoreWidth, activeCoreHeight, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, frameBuffer
                )
            } else {
                GLES20.glTexSubImage2D(
                    GLES20.GL_TEXTURE_2D, 0, 0, 0,
                    activeCoreWidth, activeCoreHeight,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, frameBuffer
                )
            }

            if (isWirelessLinkMode) {
                if (NativeCoreBridge.isLinkActive()) {
                    val sw = NativeCoreBridge.getSecondaryVideoWidth().coerceIn(160, MAX_WIDTH)
                    val sh = NativeCoreBridge.getSecondaryVideoHeight().coerceIn(144, MAX_HEIGHT)
                    secondaryFrameBuffer.position(0)
                    NativeCoreBridge.getSecondaryVideoFrame(secondaryFrameBuffer)
                    secondaryFrameBuffer.position(0)
                    onWirelessFrameReady?.invoke(secondaryFrameBuffer, sw, sh)
                } else {
                    frameBuffer.position(0)
                    onWirelessFrameReady?.invoke(frameBuffer, activeCoreWidth, activeCoreHeight)
                }
            }

            // Secondary screen frame capture for Link Cable
            if (NativeCoreBridge.isLinkActive() && !isWirelessLinkMode) {
                val sw = NativeCoreBridge.getSecondaryVideoWidth().coerceIn(160, MAX_WIDTH)
                val sh = NativeCoreBridge.getSecondaryVideoHeight().coerceIn(144, MAX_HEIGHT)
                secondaryFrameBuffer.position(0)
                NativeCoreBridge.getSecondaryVideoFrame(secondaryFrameBuffer)
                secondaryFrameBuffer.position(0)

                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, secondaryTextureId)
                if (sw != secCoreWidth || sh != secCoreHeight) {
                    secCoreWidth = sw
                    secCoreHeight = sh
                    GLES20.glTexImage2D(
                        GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                        secCoreWidth, secCoreHeight, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, secondaryFrameBuffer
                    )
                } else {
                    GLES20.glTexSubImage2D(
                        GLES20.GL_TEXTURE_2D, 0, 0, 0,
                        secCoreWidth, secCoreHeight,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, secondaryFrameBuffer
                    )
                }
            }

            emulatedFrames++
            val deferredPath = pendingPostBootStatePath
            if (deferredPath != null) {
                val left = pendingPostBootCountdown - 1
                if (left <= 0) {
                    pendingPostBootStatePath = null
                    pendingPostBootCountdown = 0
                    val sf = java.io.File(deferredPath)
                    if (sf.exists() && sf.length() > 0L) {
                        runCatching { NativeCoreBridge.loadStateFile(sf.absolutePath) }
                        runCatching { sf.delete() }
                    }
                } else {
                    pendingPostBootCountdown = left
                }
            }
            if (emulatedFrames % 3 == 0 && !NativeCoreBridge.isLinkActive() &&
                com.retrosnes.emulator.library.AchievementEvaluator.hasActiveAchievements()
            ) {
                com.retrosnes.emulator.library.AchievementEvaluator.evaluateFrame()
            }
            val activeRumble = NativeCoreBridge.getActiveRumbleStrength()
            val pendingRumble = NativeCoreBridge.pullRumbleStrength()
            val effectiveRumble = if (activeRumble > 0) activeRumble else pendingRumble
            if (effectiveRumble > 0 || lastReportedRumble > 0) {
                lastReportedRumble = effectiveRumble
                onRumbleTriggered?.invoke(effectiveRumble)
            }
        }

        if (pendingShaderChange) {
            shaderProgram?.let { GLES20.glDeleteProgram(it.programId) }
            shaderProgram = ShaderTools.buildShader(currentShader)

            // Sharp Bilinear (Quilez) requiere filtrado LINEAR para que la interpolación en "S" suavice el borde de cada píxel
            val filter = if (currentShader == ShaderType.SHARP_BILINEAR || currentShader == ShaderType.DIORAMA_25D) GLES20.GL_LINEAR else GLES20.GL_NEAREST
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter)

            hwAppliedFilterTex = 0
            pendingShaderChange = false
        }

        val prog = shaderProgram ?: return

        val useHw = hwTextureId != 0 && !isRemoteClientMode
        // El core HW modifica el viewport al renderizar en su FBO: restaurarlo siempre
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(prog.programId)

        // Uniforms
        GLES20.glUniformMatrix4fv(prog.uMVPMatrixHandle, 1, false, mvpMatrix, 0)
        if (useHw) {
            GLES20.glUniform2f(prog.uTextureSizeHandle, hwFboWidth.toFloat(), hwFboHeight.toFloat())
        } else {
            GLES20.glUniform2f(prog.uTextureSizeHandle, activeCoreWidth.toFloat(), activeCoreHeight.toFloat())
        }
        GLES20.glUniform1f(prog.uBrightnessHandle, brightness)
        GLES20.glUniform1f(prog.uContrastHandle, contrast)

        // Texture
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        if (useHw) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, hwTextureId)
            if (hwAppliedFilterTex != hwTextureId) {
                // N64 3D: filtrado lineal salvo que el shader elegido indique lo contrario
                val f = if (currentShader == ShaderType.DEFAULT || currentShader == ShaderType.SHARP_BILINEAR || currentShader == ShaderType.DIORAMA_25D) GLES20.GL_LINEAR else GLES20.GL_NEAREST
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, f)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, f)
                hwAppliedFilterTex = hwTextureId
            }
        } else {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        }
        GLES20.glUniform1i(prog.uTextureHandle, 0)

        // Geometry
        GLES20.glEnableVertexAttribArray(prog.aPositionHandle)
        GLES20.glVertexAttribPointer(prog.aPositionHandle, 3, GLES20.GL_FLOAT, false, 0, vertexBuffer)

        GLES20.glEnableVertexAttribArray(prog.aTexCoordHandle)
        GLES20.glVertexAttribPointer(prog.aTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, if (useHw) hwTexCoordBuffer else texCoordBuffer)

        GLES20.glDrawElements(GLES20.GL_TRIANGLES, 6, GLES20.GL_UNSIGNED_SHORT, indexBuffer)

        // 2. Dibujar Segunda Pantalla (Cable Link)
        val linkActive = NativeCoreBridge.isLinkActive() && !isWirelessLinkMode
        if (linkActive != lastLinkActiveState) {
            lastLinkActiveState = linkActive
            updateProjection()
        }

        val is4PGba = linkActive && currentConsole == ConsoleType.GBA && NativeCoreBridge.getLinkPlayerCount() == 4
        if (is4PGba) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, secondaryTextureId)
            GLES20.glUniformMatrix4fv(prog.uMVPMatrixHandle, 1, false, identityMatrix, 0)
            GLES20.glUniform2f(prog.uTextureSizeHandle, secCoreWidth.toFloat(), secCoreHeight.toFloat())

            for (i in 0..2) {
                val rect = miniScreenRects[i]
                val glLeft = rect.left.toInt()
                val glBottom = (surfaceHeight - rect.bottom).toInt()
                val glWidth = rect.width().toInt()
                val glHeight = rect.height().toInt()

                if (glWidth > 0 && glHeight > 0) {
                    GLES20.glViewport(glLeft, glBottom, glWidth, glHeight)
                    GLES20.glVertexAttribPointer(prog.aTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, miniTexCoordBuffers[i])
                    GLES20.glDrawElements(GLES20.GL_TRIANGLES, 6, GLES20.GL_UNSIGNED_SHORT, indexBuffer)
                }
            }
            GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
        } else if (linkActive && secondaryScreenRect.width() > 0) {
            val glLeft = secondaryScreenRect.left.toInt()
            val glBottom = (surfaceHeight - secondaryScreenRect.bottom).toInt()
            val glWidth = secondaryScreenRect.width().toInt()
            val glHeight = secondaryScreenRect.height().toInt()

            if (glWidth > 0 && glHeight > 0) {
                GLES20.glViewport(glLeft, glBottom, glWidth, glHeight)
                GLES20.glUniformMatrix4fv(prog.uMVPMatrixHandle, 1, false, identityMatrix, 0)
                GLES20.glUniform2f(prog.uTextureSizeHandle, secCoreWidth.toFloat(), secCoreHeight.toFloat())

                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, secondaryTextureId)
                GLES20.glVertexAttribPointer(prog.aTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, 6, GLES20.GL_UNSIGNED_SHORT, indexBuffer)

                // Restaurar Viewport principal
                GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
            }
        }

        GLES20.glDisableVertexAttribArray(prog.aPositionHandle)
        GLES20.glDisableVertexAttribArray(prog.aTexCoordHandle)

        val now = System.currentTimeMillis()
        val elapsed = now - lastFpsTimestamp
        if (elapsed >= 1000) {
            currentFps = ((emulatedFrames * 1000L) / elapsed).toInt()
            emulatedFrames = 0
            lastFpsTimestamp = now
        }
    }
}
