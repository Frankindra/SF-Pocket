package com.retrosnes.emulator.input

import android.content.Context
import android.content.SharedPreferences
import android.hardware.input.InputManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

class GamepadManager(private val context: Context) : InputManager.InputDeviceListener {

    private val prefs: SharedPreferences = run {
        val newPrefs = context.getSharedPreferences("sfemu_gamepad", Context.MODE_PRIVATE)
        val oldPrefs = context.getSharedPreferences("sftendo_gamepad", Context.MODE_PRIVATE)
        if (oldPrefs.all.isNotEmpty() && newPrefs.all.isEmpty()) {
            val editor = newPrefs.edit()
            for ((k, v) in oldPrefs.all) {
                when (v) {
                    is Boolean -> editor.putBoolean(k, v)
                    is Float -> editor.putFloat(k, v)
                    is Int -> editor.putInt(k, v)
                    is Long -> editor.putLong(k, v)
                    is String -> editor.putString(k, v)
                    is Set<*> -> @Suppress("UNCHECKED_CAST") editor.putStringSet(k, v as Set<String>)
                }
            }
            editor.apply()
        }
        newPrefs
    }
    private val inputManager = context.getSystemService(Context.INPUT_SERVICE) as? InputManager

    var onGamepadStateChanged: ((Boolean) -> Unit)? = null
    var onInputMaskChanged: ((Int) -> Unit)? = null
    var onMultiplayerInputMaskChanged: ((pad1: Int, pad2: Int) -> Unit)? = null
    var on4PlayerInputMaskChanged: ((p1: Int, p2: Int, p3: Int, p4: Int) -> Unit)? = null
    var onPlayerAssigned: ((playerIndex: Int, deviceName: String) -> Unit)? = null

    var isGamepadConnected: Boolean = false
        private set

    // Asignación dinámica de mandos a Jugadores 1, 2, 3 y 4
    val playerDeviceIds = IntArray(4) { -1 }

    val player1DeviceId: Int get() = playerDeviceIds[0]
    val player2DeviceId: Int get() = playerDeviceIds[1]
    val player3DeviceId: Int get() = playerDeviceIds[2]
    val player4DeviceId: Int get() = playerDeviceIds[3]

    private val pButtonMask = IntArray(4) { 0 }
    private val pDpadMask = IntArray(4) { 0 }

    fun resetPlayerAssignments() {
        for (i in 0 until 4) {
            playerDeviceIds[i] = -1
            pButtonMask[i] = 0
            pDpadMask[i] = 0
        }
        dispatchMasks()
    }

    fun getAssignedPlayer(deviceId: Int): Int {
        for (i in 0 until 4) {
            if (playerDeviceIds[i] == deviceId) return i + 1
        }
        return 0
    }

    fun resolvePlayerForDevice(deviceId: Int, deviceName: String = "Mando"): Int {
        // 1. Si el dispositivo ya está asignado a un slot, reutilizarlo
        for (i in 0 until 4) {
            if (playerDeviceIds[i] == deviceId) return i + 1
        }

        // 2. Si no está asignado, buscar el primer slot libre (0..3)
        for (i in 0 until 4) {
            if (playerDeviceIds[i] == -1) {
                playerDeviceIds[i] = deviceId
                onPlayerAssigned?.invoke(i + 1, deviceName)
                return i + 1
            }
        }

        // 3. Si los 4 slots están ocupados, fallback a Player 1
        return 1
    }

    private fun dispatchMasks() {
        val p1 = pButtonMask[0] or pDpadMask[0]
        val p2 = pButtonMask[1] or pDpadMask[1]
        val p3 = pButtonMask[2] or pDpadMask[2]
        val p4 = pButtonMask[3] or pDpadMask[3]

        if (on4PlayerInputMaskChanged != null) {
            on4PlayerInputMaskChanged?.invoke(p1, p2, p3, p4)
        } else if (onMultiplayerInputMaskChanged != null) {
            onMultiplayerInputMaskChanged?.invoke(p1, p2)
        } else {
            onInputMaskChanged?.invoke(p1)
        }
    }

    // Mapeo: SNES Button Bitmask -> Android KeyCode
    private val customMap = mutableMapOf<Int, Int>()

    init {
        loadMapping()
        inputManager?.registerInputDeviceListener(this, null)
        checkConnectedGamepads()
    }

    private fun isRealGamepad(dev: InputDevice?): Boolean {
        if (dev == null || dev.isVirtual) return false
        val sources = dev.sources

        val hasGamepadSource = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                               (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

        if (!hasGamepadSource) return false

        // Evitar audífonos / diademas bluetooth y botones de volumen del sistema
        val name = dev.name.lowercase()
        if (name.contains("headset") || name.contains("headphone") || name.contains("auricular") ||
            name.contains("earbud") || name.contains("audio") || name.contains("mic")) {
            return false
        }

        // Un mando real debe tener botones de acción de gamepad o eje de joystick
        val hasButtons = try {
            val keyCheck = dev.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B)
            keyCheck.any { it }
        } catch (_: Exception) {
            false
        }

        val hasAxes = (dev.getMotionRange(MotionEvent.AXIS_X) != null || dev.getMotionRange(MotionEvent.AXIS_HAT_X) != null)

        return hasButtons || hasAxes
    }

    fun checkConnectedGamepads() {
        val ids = InputDevice.getDeviceIds()
        var found = false
        for (id in ids) {
            val dev = InputDevice.getDevice(id) ?: continue
            if (isRealGamepad(dev)) {
                found = true
                // Pre-asignar a slot disponible si no lo tiene
                resolvePlayerForDevice(id, dev.name)
            }
        }
        updateConnected(found)
    }

    private fun updateConnected(connected: Boolean) {
        if (isGamepadConnected != connected) {
            isGamepadConnected = connected
            onGamepadStateChanged?.invoke(connected)
        }
    }

    override fun onInputDeviceAdded(deviceId: Int) {
        val dev = InputDevice.getDevice(deviceId)
        if (isRealGamepad(dev)) {
            val slot = resolvePlayerForDevice(deviceId, dev?.name ?: "Mando Bluetooth")
            updateConnected(true)
        } else {
            checkConnectedGamepads()
        }
    }

    override fun onInputDeviceRemoved(deviceId: Int) {
        for (i in 0 until 4) {
            if (playerDeviceIds[i] == deviceId) {
                playerDeviceIds[i] = -1
                pButtonMask[i] = 0
                pDpadMask[i] = 0
                break
            }
        }
        dispatchMasks()
        checkConnectedGamepads()
    }

    override fun onInputDeviceChanged(deviceId: Int) = checkConnectedGamepads()

    private fun loadMapping() {
        customMap[SNESButton.B] = prefs.getInt("btn_b", KeyEvent.KEYCODE_BUTTON_A)
        customMap[SNESButton.A] = prefs.getInt("btn_a", KeyEvent.KEYCODE_BUTTON_B)
        customMap[SNESButton.Y] = prefs.getInt("btn_y", KeyEvent.KEYCODE_BUTTON_X)
        customMap[SNESButton.X] = prefs.getInt("btn_x", KeyEvent.KEYCODE_BUTTON_Y)
        customMap[SNESButton.L] = prefs.getInt("btn_l", KeyEvent.KEYCODE_BUTTON_L1)
        customMap[SNESButton.R] = prefs.getInt("btn_r", KeyEvent.KEYCODE_BUTTON_R1)
        customMap[SNESButton.SELECT] = prefs.getInt("btn_select", KeyEvent.KEYCODE_BUTTON_SELECT)
        customMap[SNESButton.START] = prefs.getInt("btn_start", KeyEvent.KEYCODE_BUTTON_START)
        customMap[SNESButton.UP] = prefs.getInt("btn_up", KeyEvent.KEYCODE_DPAD_UP)
        customMap[SNESButton.DOWN] = prefs.getInt("btn_down", KeyEvent.KEYCODE_DPAD_DOWN)
        customMap[SNESButton.LEFT] = prefs.getInt("btn_left", KeyEvent.KEYCODE_DPAD_LEFT)
        customMap[SNESButton.RIGHT] = prefs.getInt("btn_right", KeyEvent.KEYCODE_DPAD_RIGHT)
    }

    fun setMapping(snesButton: Int, keyCode: Int) {
        customMap[snesButton] = keyCode
        val keyName = when (snesButton) {
            SNESButton.A -> "btn_a"
            SNESButton.B -> "btn_b"
            SNESButton.X -> "btn_x"
            SNESButton.Y -> "btn_y"
            SNESButton.L -> "btn_l"
            SNESButton.R -> "btn_r"
            SNESButton.SELECT -> "btn_select"
            SNESButton.START -> "btn_start"
            SNESButton.UP -> "btn_up"
            SNESButton.DOWN -> "btn_down"
            SNESButton.LEFT -> "btn_left"
            SNESButton.RIGHT -> "btn_right"
            else -> return
        }
        prefs.edit().putInt(keyName, keyCode).apply()
    }

    fun resetToDefault() {
        prefs.edit().clear().apply()
        loadMapping()
    }

    fun getMapping(snesButton: Int): Int = customMap[snesButton] ?: 0

    fun handleKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode

        // NUNCA interceptar volumen ni teclas de auricular
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
            keyCode == KeyEvent.KEYCODE_HEADSETHOOK ||
            keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            keyCode == KeyEvent.KEYCODE_MEDIA_NEXT ||
            keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            return false
        }

        val dev = event.device
        if (!isRealGamepad(dev)) {
            return false
        }

        var matchedSnes = 0
        for ((snesBtn, mappedCode) in customMap) {
            if (keyCode == mappedCode) {
                matchedSnes = snesBtn
                break
            }
        }

        if (matchedSnes == 0) {
            matchedSnes = when (keyCode) {
                KeyEvent.KEYCODE_BUTTON_A -> SNESButton.B
                KeyEvent.KEYCODE_BUTTON_B -> SNESButton.A
                KeyEvent.KEYCODE_BUTTON_X -> SNESButton.Y
                KeyEvent.KEYCODE_BUTTON_Y -> SNESButton.X
                KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> SNESButton.L
                KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2 -> SNESButton.R
                KeyEvent.KEYCODE_BUTTON_SELECT -> SNESButton.SELECT
                KeyEvent.KEYCODE_BUTTON_START -> SNESButton.START
                KeyEvent.KEYCODE_DPAD_UP -> SNESButton.UP
                KeyEvent.KEYCODE_DPAD_DOWN -> SNESButton.DOWN
                KeyEvent.KEYCODE_DPAD_LEFT -> SNESButton.LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> SNESButton.RIGHT
                else -> 0
            }
        }

        if (matchedSnes == 0) return false

        updateConnected(true)

        val player = resolvePlayerForDevice(event.deviceId, dev?.name ?: "Mando Bluetooth")
        val isDown = (event.action == KeyEvent.ACTION_DOWN)
        val idx = (player - 1).coerceIn(0, 3)

        pButtonMask[idx] = if (isDown) pButtonMask[idx] or matchedSnes else pButtonMask[idx] and matchedSnes.inv()

        dispatchMasks()
        return true
    }

    fun handleMotionEvent(event: MotionEvent): Boolean {
        val dev = event.device
        if (!isRealGamepad(dev)) return false

        updateConnected(true)

        val player = resolvePlayerForDevice(event.deviceId, dev?.name ?: "Mando Bluetooth")
        val idx = (player - 1).coerceIn(0, 3)

        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val stickX = event.getAxisValue(MotionEvent.AXIS_X)
        val stickY = event.getAxisValue(MotionEvent.AXIS_Y)

        val rStickX = event.getAxisValue(MotionEvent.AXIS_Z)
        val rStickY = event.getAxisValue(MotionEvent.AXIS_RZ)

        com.retrosnes.emulator.core.NativeCoreBridge.setAnalogStick(idx, stickX, stickY)
        com.retrosnes.emulator.core.NativeCoreBridge.setRightAnalogStick(idx, rStickX, rStickY)

        val posX = if (Math.abs(hatX) > 0.3f) hatX else stickX
        val posY = if (Math.abs(hatY) > 0.3f) hatY else stickY

        var cButtons = 0
        if (rStickX < -0.4f) cButtons = cButtons or SNESButton.Y
        if (rStickX > 0.4f) cButtons = cButtons or SNESButton.R2
        if (rStickY < -0.4f) cButtons = cButtons or SNESButton.X
        if (rStickY > 0.4f) cButtons = cButtons or SNESButton.L3

        var newDpad = cButtons
        if (posX < -0.35f) newDpad = newDpad or SNESButton.LEFT
        if (posX > 0.35f) newDpad = newDpad or SNESButton.RIGHT
        if (posY < -0.35f) newDpad = newDpad or SNESButton.UP
        if (posY > 0.35f) newDpad = newDpad or SNESButton.DOWN

        if (newDpad != pDpadMask[idx]) {
            pDpadMask[idx] = newDpad
            dispatchMasks()
        }

        return true
    }
}
