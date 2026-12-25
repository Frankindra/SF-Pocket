package com.retrosnes.emulator.input

import android.content.Context
import android.database.ContentObserver
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import kotlin.math.abs

/**
 * Monitor de brillo y sensor de luz ambiente para periféricos de hardware
 * (como el Sensor Solar de Boktai en GBA).
 */
class DeviceBrightnessMonitor(
    context: Context,
    private val onStateChanged: () -> Unit
) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var isRegistered = false
    private var cachedBrightness = 0.5f
    private var manualBrightnessOverride: Float? = null
    private var isFirstBrightnessRead = true

    var onBrightnessChanged: ((Float) -> Unit)? = null
    val currentBrightness: Float get() = cachedBrightness

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            super.onChange(selfChange, uri)
            refreshHardwareState()
        }
    }

    fun start() {
        if (isRegistered) return
        isRegistered = true

        // Sensor de luz ambiente
        runCatching {
            val lightSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
            if (lightSensor != null) {
                sensorManager?.registerListener(this, lightSensor, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }

        // Observador de brillo del sistema
        runCatching {
            appContext.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
                false,
                settingsObserver
            )
        }
        runCatching {
            appContext.contentResolver.registerContentObserver(
                Settings.System.getUriFor("screen_brightness_float"),
                false,
                settingsObserver
            )
        }

        refreshHardwareState()
    }

    fun stop() {
        if (!isRegistered) return
        isRegistered = false
        runCatching { sensorManager?.unregisterListener(this) }
        runCatching { appContext.contentResolver.unregisterContentObserver(settingsObserver) }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type == Sensor.TYPE_LIGHT) {
            val lux = event.values.firstOrNull() ?: return
            // Escala de luz ambiental (0 a 10,000+ lux a rango 0.0 .. 1.0)
            val luxRatio = (lux / 1000f).coerceIn(0f, 1f)
            if (manualBrightnessOverride == null) {
                val prev = cachedBrightness
                cachedBrightness = (cachedBrightness * 0.7f + luxRatio * 0.3f).coerceIn(0f, 1f)
                if (abs(cachedBrightness - prev) > 0.02f) {
                    onBrightnessChanged?.invoke(cachedBrightness)
                    onStateChanged()
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    fun setManualBrightnessRatio(ratio: Float) {
        val clamped = ratio.coerceIn(0f, 1f)
        manualBrightnessOverride = clamped
        cachedBrightness = clamped
        onBrightnessChanged?.invoke(cachedBrightness)
        onStateChanged()
    }

    fun refreshHardwareState() {
        val prevBrightness = cachedBrightness
        cachedBrightness = manualBrightnessOverride ?: runCatching {
            val floatVal = try {
                Settings.System.getFloat(appContext.contentResolver, "screen_brightness_float")
            } catch (_: Exception) { -1f }

            if (floatVal in 0f..1f) {
                floatVal
            } else {
                val raw = Settings.System.getInt(
                    appContext.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                    128
                )
                (raw / 255f).coerceIn(0f, 1f)
            }
        }.getOrDefault(0.5f)

        if (isFirstBrightnessRead || abs(cachedBrightness - prevBrightness) > 0.015f) {
            isFirstBrightnessRead = false
            onBrightnessChanged?.invoke(cachedBrightness)
            onStateChanged()
        }
    }
}
