package com.retrosnes.emulator.netplay

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/**
 * Gestor de punto de acceso local temporal (LocalOnlyHotspot), generador/lector de Código QR
 * y conexión automática Wi-Fi (WifiNetworkSpecifier) para multijugador offline sin fricciones.
 */
object HotspotManager {
    private const val TAG = "HotspotManager"

    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var activeNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    var currentSsid: String? = null
        private set
    var currentPassword: String? = null
        private set

    val isActive: Boolean
        get() = reservation != null

    /**
     * Datos estructurados extraídos al escanear el Código QR del Anfitrión.
     */
    data class QrRoomInfo(
        val ssid: String,
        val password: String,
        val pin: String,
        val hostIp: String = ""
    )

    /**
     * Devuelve la lista de permisos en tiempo de ejecución requeridos según la versión de Android.
     * - Android 13+ (API 33+): NEARBY_WIFI_DEVICES (con neverForLocation en el Manifest).
     * - Android <= 12 (API <= 32): ACCESS_FINE_LOCATION.
     */
    fun getRequiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    /**
     * Verifica si el dispositivo ya cuenta con los permisos necesarios para iniciar LocalOnlyHotspot.
     */
    fun hasRequiredPermissions(context: Context): Boolean {
        return getRequiredPermissions().all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * En Android <= 12 (API <= 32), el sistema exige que la Ubicación (GPS) esté encendida
     * para poder levantar un LocalOnlyHotspot. En Android 13+ con neverForLocation no es necesario.
     */
    fun isLocationServiceEnabledIfRequired(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return true
        }
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager.isLocationEnabled
        } else {
            try {
                locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                        locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            } catch (_: Exception) {
                false
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startHotspot(
        context: Context,
        onStarted: (ssid: String, pass: String) -> Unit,
        onFailed: (error: String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            onFailed("El punto de acceso local requiere Android 8.0 (Oreo) o superior.")
            return
        }

        if (!hasRequiredPermissions(context)) {
            onFailed("Permiso de dispositivos cercanos o ubicación no concedido.")
            return
        }

        if (!isLocationServiceEnabledIfRequired(context)) {
            onFailed("Activa la Ubicación (GPS) del teléfono para crear un Punto de Acceso en Android 12 o inferior.")
            return
        }

        stopHotspot()

        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiManager == null) {
            onFailed("Servicio Wi-Fi no disponible.")
            return
        }

        try {
            wifiManager.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation?) {
                    super.onStarted(res)
                    reservation = res
                    if (res != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val config = res.softApConfiguration
                            currentSsid = config.ssid ?: "SF-EMU-ROOM"
                            currentPassword = config.passphrase ?: ""
                        } else {
                            @Suppress("DEPRECATION")
                            val config = res.wifiConfiguration
                            currentSsid = config?.SSID ?: "SF-EMU-ROOM"
                            currentPassword = config?.preSharedKey ?: ""
                        }
                        Log.i(TAG, "LocalOnlyHotspot iniciado: SSID=$currentSsid")
                        mainHandler.post {
                            onStarted(currentSsid ?: "SF-EMU-ROOM", currentPassword ?: "")
                        }
                    } else {
                        mainHandler.post { onFailed("No se pudo reservar el punto de acceso.") }
                    }
                }

                override fun onStopped() {
                    super.onStopped()
                    Log.i(TAG, "LocalOnlyHotspot detenido")
                    reservation = null
                    currentSsid = null
                    currentPassword = null
                }

                override fun onFailed(reason: Int) {
                    super.onFailed(reason)
                    Log.e(TAG, "Fallo al iniciar LocalOnlyHotspot. Código: $reason")
                    reservation = null
                    currentSsid = null
                    currentPassword = null
                    val msg = when (reason) {
                        ERROR_NO_CHANNEL -> "Sin canales Wi-Fi disponibles para Hotspot."
                        ERROR_GENERIC -> "Error general del sistema al iniciar Hotspot."
                        ERROR_INCOMPATIBLE_MODE -> "Modo Wi-Fi incompatible (desactiva el Hotspot del sistema si está activo)."
                        ERROR_TETHERING_DISALLOWED -> "El sistema no permite anclaje Wi-Fi en este momento."
                        else -> "Error desconocido al iniciar Hotspot ($reason)."
                    }
                    mainHandler.post { onFailed(msg) }
                }
            }, mainHandler)
        } catch (e: SecurityException) {
            Log.e(TAG, "Permiso denegado para Hotspot: ${e.message}")
            onFailed("Falta permiso de Dispositivos Cercanos o Ubicación para iniciar el Hotspot.")
        } catch (e: Exception) {
            Log.e(TAG, "Error iniciando Hotspot: ${e.message}")
            onFailed("Error al iniciar Hotspot: ${e.message}")
        }
    }

    fun stopHotspot() {
        try {
            reservation?.close()
        } catch (e: Exception) {
            Log.e(TAG, "Error deteniendo Hotspot: ${e.message}")
        }
        reservation = null
        currentSsid = null
        currentPassword = null
    }

    /**
     * Construye la cadena estándar Wi-Fi + PIN para el Código QR del Anfitrión:
     * WIFI:T:WPA;S:<SSID>;P:<PASSWORD>;;PIN:<PIN>;IP:<HOST_IP>;
     */
    fun buildRoomQrPayload(pin: String, ssid: String? = currentSsid, password: String? = currentPassword, hostIp: String = ""): String {
        val cleanSsid = ssid?.trim() ?: ""
        val cleanPass = password?.trim() ?: ""
        val cleanPin = pin.trim()
        val cleanIp = hostIp.trim()
        val authType = if (cleanSsid.isNotEmpty() && cleanPass.isNotEmpty()) "WPA" else "NONE"
        return "WIFI:T:$authType;S:$cleanSsid;P:$cleanPass;;PIN:$cleanPin;IP:$cleanIp;"
    }

    /**
     * Genera un Bitmap nítido con el Código QR usando ZXing Core.
     */
    fun generateRoomQrBitmap(
        pin: String,
        ssid: String? = currentSsid,
        password: String? = currentPassword,
        hostIp: String = "",
        sizePx: Int = 512
    ): Bitmap? {
        return try {
            val payload = buildRoomQrPayload(pin, ssid, password, hostIp)
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 1
            )
            val bitMatrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val width = bitMatrix.width
            val height = bitMatrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val offset = y * width
                for (x in 0 until width) {
                    pixels[offset + x] = if (bitMatrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, width, 0, 0, width, height)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error generando QR con ZXing: ${e.message}", e)
            null
        }
    }

    /**
     * Parsea el contenido escaneado de un Código QR con formato:
     * WIFI:T:WPA;S:<SSID>;P:<PASSWORD>;;PIN:<PIN>;
     */
    fun parseRoomQrPayload(rawContent: String): QrRoomInfo? {
        val text = rawContent.trim()
        if (text.isEmpty()) return null

        // Si el QR contiene únicamente un PIN de 4 dígitos
        if (text.length == 4 && text.all { it.isDigit() }) {
            return QrRoomInfo(ssid = "", password = "", pin = text)
        }

        if (!text.startsWith("WIFI:", ignoreCase = true) && !text.contains("PIN:")) {
            return null
        }

        var ssid = ""
        var password = ""
        var pin = ""
        var hostIp = ""

        val body = if (text.startsWith("WIFI:", ignoreCase = true)) text.substring(5) else text
        val tokens = body.split(";")
        for (token in tokens) {
            when {
                token.startsWith("S:", ignoreCase = true) -> ssid = token.substring(2)
                token.startsWith("P:", ignoreCase = true) -> password = token.substring(2)
                token.startsWith("PIN:", ignoreCase = true) -> pin = token.substring(4)
                token.startsWith("IP:", ignoreCase = true) -> hostIp = token.substring(3)
            }
        }

        if (pin.length != 4 || !pin.all { it.isDigit() }) {
            return null
        }

        return QrRoomInfo(ssid = ssid, password = password, pin = pin, hostIp = hostIp)
    }

    /**
     * Conecta automáticamente el teléfono del Jugador 2 a la red Wi-Fi (Hotspot) del Jugador 1
     * utilizando WifiNetworkSpecifier (Android 10+ / API 29+) sin salir a los ajustes del sistema,
     * y enlaza el proceso actual a esa red Wi-Fi para que los sockets TCP/UDP enruten directamente.
     */
    @SuppressLint("MissingPermission")
    fun connectToHostWifi(
        context: Context,
        ssid: String,
        password: String,
        onConnected: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (ssid.isBlank()) {
            // Ya están en la misma red Wi-Fi local (modo sin Hotspot)
            mainHandler.post { onConnected() }
            return
        }

        val connectivityManager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (connectivityManager == null) {
            mainHandler.post { onError("Servicio de conectividad no disponible.") }
            return
        }

        // Limpiar cualquier solicitud de red previa
        unbindClientNetwork(context)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val specifierBuilder = WifiNetworkSpecifier.Builder()
                    .setSsid(ssid)
                if (password.isNotEmpty()) {
                    specifierBuilder.setWpa2Passphrase(password)
                }

                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(specifierBuilder.build())
                    .build()

                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        super.onAvailable(network)
                        Log.i(TAG, "Conectado al Hotspot del Host ($ssid). Enlazando sockets a la red...")
                        try {
                            connectivityManager.bindProcessToNetwork(network)
                        } catch (e: Exception) {
                            Log.w(TAG, "Error en bindProcessToNetwork: ${e.message}")
                        }
                        // Breve pausa para estabilizar la tabla ARP/DHCP antes del sondeo UDP
                        mainHandler.postDelayed({
                            onConnected()
                        }, 350L)
                    }

                    override fun onUnavailable() {
                        super.onUnavailable()
                        Log.w(TAG, "No se pudo conectar a la red Wi-Fi $ssid (cancelado o fuera de alcance)")
                        mainHandler.post {
                            onError("No se pudo conectar a la red Wi-Fi '$ssid'. Acepta el diálogo del sistema e inténtalo de nuevo.")
                        }
                    }

                    override fun onLost(network: Network) {
                        super.onLost(network)
                        Log.i(TAG, "Red Wi-Fi del Host perdida ($ssid)")
                        try {
                            connectivityManager.bindProcessToNetwork(null)
                        } catch (_: Exception) {}
                    }
                }

                activeNetworkCallback = callback
                connectivityManager.requestNetwork(request, callback)
            } catch (e: Exception) {
                Log.e(TAG, "Error en WifiNetworkSpecifier: ${e.message}", e)
                mainHandler.post { onError("Error al conectar al Wi-Fi del Anfitrión: ${e.message}") }
            }
        } else {
            // Fallback para Android 8.0 / 9.0 (API 26-28)
            try {
                val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                if (wifiManager == null) {
                    mainHandler.post { onError("Wi-Fi no disponible.") }
                    return
                }
                if (!wifiManager.isWifiEnabled) {
                    @Suppress("DEPRECATION")
                    wifiManager.isWifiEnabled = true
                }
                @Suppress("DEPRECATION")
                val conf = WifiConfiguration().apply {
                    SSID = "\"$ssid\""
                    if (password.isNotEmpty()) {
                        preSharedKey = "\"$password\""
                    } else {
                        allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                    }
                }
                @Suppress("DEPRECATION")
                val netId = wifiManager.addNetwork(conf)
                if (netId != -1) {
                    @Suppress("DEPRECATION")
                    wifiManager.disconnect()
                    @Suppress("DEPRECATION")
                    wifiManager.enableNetwork(netId, true)
                    @Suppress("DEPRECATION")
                    wifiManager.reconnect()
                    mainHandler.postDelayed({ onConnected() }, 2000L)
                } else {
                    mainHandler.post { onError("No se pudo agregar la red Wi-Fi '$ssid'.") }
                }
            } catch (e: Exception) {
                mainHandler.post { onError("Error conectando a Wi-Fi: ${e.message}") }
            }
        }
    }

    /**
     * Libera el enlace de red del cliente cuando termina la sesión multijugador.
     */
    fun unbindClientNetwork(context: Context) {
        val connectivityManager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        try {
            connectivityManager.bindProcessToNetwork(null)
        } catch (_: Exception) {}
        activeNetworkCallback?.let { cb ->
            try {
                connectivityManager.unregisterNetworkCallback(cb)
            } catch (_: Exception) {}
        }
        activeNetworkCallback = null
    }
}
