package com.retrosnes.emulator.netplay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.Inflater

/**
 * Gestor de Red Local (Wi-Fi LAN / Hotspot) para SF-Pocket:
 * 1. Cable Link P2P (GB, GBC, GBA): Sincronización de registros seriales SIO (`MSG_GBA_LINK_PACKET` / Puerto 56400) con calidad 100% nativa.
 * 2. Modo Descarga Portátil: Sincronización de sesión en red local entre dispositivos móviles.
 */
object NetplayManager {

    private const val TAG = "NetplayManager"
    const val DISCOVERY_PORT = 56410
    const val TCP_PORT = 56412
    private const val MAGIC_HEADER = 0x5346544E // "SFTN"

    // Tipos de Mensaje
    const val MSG_HANDSHAKE: Byte = 0x01
    const val MSG_ROM_DATA: Byte = 0x02 // Obsoleto (mantenido solo por compatibilidad de protocolo)
    const val MSG_INPUT: Byte = 0x03
    const val MSG_VIDEO: Byte = 0x04
    const val MSG_AUDIO: Byte = 0x05
    const val MSG_SAVE_DATA: Byte = 0x06
    const val MSG_DISCONNECT: Byte = 0x07
    const val MSG_GB_READY: Byte = 0x08
    const val MSG_POINTER: Byte = 0x09
    const val MSG_GBA_LINK_PACKET: Byte = 0x0A

    // Identificadores de códec para Modo Descarga
    private const val VIDEO_CODEC_LOSSLESS_LZ77_ARGB8888: Byte = 0x01
    private const val VIDEO_CODEC_JPEG: Byte = 0x02

    enum class Role {
        NONE, HOST, CLIENT
    }

    var currentRole = Role.NONE
        private set

    var currentPin: String? = null
        private set

    var discoveredHostConsole: String? = null
        private set

    var discoveredHostRomTitle: String? = null
        private set

    var discoveredHostIp: String? = null
        private set

    var isSessionActive: Boolean = false
        private set

    private val isRunning = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    // Sockets y Threads
    private var udpDiscoverySocket: DatagramSocket? = null
    private var discoveryThread: Thread? = null

    private var serverSocket: ServerSocket? = null
    private var clientSocket: Socket? = null
    private var dataIn: DataInputStream? = null
    private var dataOut: DataOutputStream? = null
    private var receiveThread: Thread? = null

    data class ClientChannel(
        val slot: Int, // 2 para P2, 3 para P3, 4 para P4
        val socket: Socket,
        val dataIn: DataInputStream,
        val dataOut: DataOutputStream
    )

    private val connectedClients = java.util.concurrent.ConcurrentHashMap<Int, ClientChannel>()
    val connectedClientsCount: Int get() = connectedClients.size

    // Callbacks
    var onClientJoined: ((clientInfo: String) -> Unit)? = null
    var onConnectedToHost: ((hostInfo: String) -> Unit)? = null
    var onRemoteFrameReceived: ((bitmap: Bitmap) -> Unit)? = null
    var onRemoteAudioReceived: ((samples: ShortArray) -> Unit)? = null
    var onRemoteInputReceived: ((padMask: Int) -> Unit)? = null
    var onRemoteInputReceivedWithSlot: ((slot: Int, padMask: Int) -> Unit)? = null
    var onClientCountChanged: ((totalPlayers: Int) -> Unit)? = null
    var onClientDisconnected: ((slot: Int) -> Unit)? = null
    var onRomDataReceived: ((romName: String, romBytes: ByteArray) -> Unit)? = null
    var onSaveDataReceived: ((saveBytes: ByteArray) -> Unit)? = null
    var onGbaLinkPacketReceived: ((packetBytes: ByteArray) -> Unit)? = null
    var onRemotePointerReceived: ((x: Int, y: Int, pressed: Boolean) -> Unit)? = null
    var lastGbServerIp: String? = null
        private set
    var onGbServerReady: ((serverIp: String) -> Unit)? = null
        set(value) {
            field = value
            val cachedIp = lastGbServerIp
            if (value != null && cachedIp != null) {
                mainHandler.post { value.invoke(cachedIp) }
            }
        }
    var onSessionEnded: ((reason: String) -> Unit)? = null
    var onHostInfoReceived: ((hostConsole: String, romTitle: String) -> Unit)? = null
    var onClientHandshakeReceived: ((mode: String, clientConsole: String, romTitle: String) -> Unit)? = null

    private class ExposedByteArrayOutputStream(size: Int) : ByteArrayOutputStream(size) {
        fun internalBuffer(): ByteArray = buf
    }

    // Streaming de video/audio Zero-GC con hilo independiente para inputs de baja latencia
    private val videoSendLock = Any()
    private val videoDecodeLock = Any()
    private val socketSendLock = Any()
    private val isVideoSending = AtomicBoolean(false)

    private val frameInflater = Inflater(true)
    private val reusableJpegStream = ExposedByteArrayOutputStream(32768)
    private var adaptiveJpegQuality = 72
    private var clientRawPixelBytes = ByteArray(0)
    private var clientDecodedBitmaps = arrayOfNulls<Bitmap>(2)
    private var clientBitmapToggle = 0
    private var clientAudioBuf = ShortArray(0)
    private val jpegDecodeOpts = BitmapFactory.Options().apply {
        inMutable = true
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }

    private val networkSendExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SFEMU-NetplaySendThread").apply {
            priority = Thread.NORM_PRIORITY + 2
        }
    }

    private val inputSendExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SFEMU-NetplayInputThread").apply {
            priority = Thread.NORM_PRIORITY + 3
        }
    }

    fun canAcceptVideoFrame(): Boolean = isSessionActive && isRunning.get() && !isVideoSending.get()

    private var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null

    fun acquireWifiLock(context: android.content.Context) {
        try {
            val wifi = context.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            if (wifi != null && multicastLock == null) {
                multicastLock = wifi.createMulticastLock("SFEMU-NetplayMulticast").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo adquirir MulticastLock: ${e.message}")
        }
    }

    fun releaseWifiLock() {
        try {
            multicastLock?.let {
                if (it.isHeld) it.release()
            }
        } catch (_: Exception) {}
        multicastLock = null
    }

    fun generatePin(): String {
        return (1000..9999).random().toString()
    }

    fun getAllBroadcastAddresses(): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        try {
            list.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {}
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList()
            for (intf in interfaces) {
                if (intf.isLoopback || !intf.isUp) continue
                for (addr in intf.interfaceAddresses) {
                    val bcast = addr.broadcast
                    if (bcast != null && !list.contains(bcast)) {
                        list.add(bcast)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error resolving broadcast addresses: ${e.message}")
        }
        return list
    }

    fun getLocalWifiIp(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return "127.0.0.1"
            val preferredKeywords = listOf("wlan", "ap", "swlan", "softap", "rndis", "eth")

            // 1. Priorizar interfaces Wi-Fi o Hotspot
            for (kw in preferredKeywords) {
                val matched = interfaces.firstOrNull { it.isUp && !it.isLoopback && it.name.lowercase().contains(kw) }
                if (matched != null) {
                    for (addr in matched.inetAddresses) {
                        if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                            val hostAddr = addr.hostAddress ?: ""
                            if (!hostAddr.startsWith("127.")) {
                                return hostAddr
                            }
                        }
                    }
                }
            }

            // 2. Fallback excluyendo redes móviles y túneles
            for (intf in interfaces) {
                if (intf.isLoopback || !intf.isUp) continue
                val name = intf.name.lowercase()
                if (name.contains("dummy") || name.contains("rmnet") || name.contains("ccmni") || name.contains("tun")) continue
                val addrs = intf.inetAddresses
                for (addr in addrs) {
                    if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                        val hostAddr = addr.hostAddress ?: ""
                        if (!hostAddr.startsWith("127.")) {
                            return hostAddr
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error resolving local IP: ${e.message}")
        }
        return "127.0.0.1"
    }

    /**
     * Inicia una sala como Anfitrión (Jugador 1)
     */
    fun createRoom(
        pin: String,
        console: String,
        romTitle: String,
        onWaiting: () -> Unit,
        onError: (String) -> Unit
    ) {
        disconnect()
        currentRole = Role.HOST
        currentPin = pin
        isRunning.set(true)

        val localIp = getLocalWifiIp()

        Thread {
            try {
                // 1. Abrir ServerSocket TCP
                serverSocket = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(TCP_PORT))
                }
                mainHandler.post { onWaiting() }

                // 2. Iniciar descubrimiento UDP para el PIN
                startUdpHostDiscovery(pin, localIp, console, romTitle)

                // 3. Aceptar conexiones de clientes (hasta 4 jugadores en GBA y 2 en GB/GBC)
                val maxPlayers = if (console.equals("GBA", ignoreCase = true)) 4 else 2
                var nextSlot = 2

                while (isRunning.get() && connectedClients.size < (maxPlayers - 1)) {
                    val socket = try {
                        serverSocket?.accept() ?: break
                    } catch (_: Exception) {
                        break
                    }
                    socket.tcpNoDelay = true
                    socket.soTimeout = 0

                    val inStream = DataInputStream(socket.getInputStream().buffered(65536))
                    val outStream = DataOutputStream(socket.getOutputStream().buffered(65536))
                    val assignedSlot = nextSlot++

                    val channel = ClientChannel(assignedSlot, socket, inStream, outStream)
                    connectedClients[assignedSlot] = channel

                    if (assignedSlot == 2) {
                        clientSocket = socket
                        dataIn = inStream
                        dataOut = outStream
                    }

                    isSessionActive = true
                    if (connectedClients.size >= (maxPlayers - 1)) {
                        stopUdpDiscovery()
        releaseWifiLock()
                    }

                    // Enviar Handshake al cliente con la consola y el juego activo
                    try {
                        val hsBytes = JSONObject().apply {
                            put("role", "HOST")
                            put("console", console)
                            put("romTitle", romTitle)
                        }.toString().toByteArray(Charsets.UTF_8)
                        sendPacket(MSG_HANDSHAKE, hsBytes)
                    } catch (e: Exception) {
                        Log.w(TAG, "Error enviando handshake a cliente: ${e.message}")
                    }

                    mainHandler.post {
                        onClientJoined?.invoke(com.retrosnes.emulator.ui.AppLanguageManager.tr("Player $assignedSlot connected (${socket.inetAddress.hostAddress})", "Jugador $assignedSlot conectado (${socket.inetAddress.hostAddress})"))
                        onClientCountChanged?.invoke(connectedClients.size + 1)
                    }

                    startReceiveLoopForChannel(channel)
                }
            } catch (e: Exception) {
                if (isRunning.get()) {
                    Log.e(TAG, "Error in createRoom: ${e.message}", e)
                    mainHandler.post { onError(com.retrosnes.emulator.ui.AppLanguageManager.tr("Failed to create room: ${e.message}", "Error al crear sala: ${e.message}")) }
                    disconnect()
                }
            }
        }.start()
    }

    /**
     * Se une a una sala existente con el PIN (Jugador 2)
     */
    fun joinRoom(
        pin: String,
        onConnecting: () -> Unit,
        onConnected: (hostInfo: String) -> Unit,
        onError: (String) -> Unit
    ) {
        disconnect()
        currentRole = Role.CLIENT
        currentPin = pin
        isRunning.set(true)
        mainHandler.post { onConnecting() }

        Thread {
            try {
                // 1. Buscar Host en la LAN usando sondeo UDP de 4 dígitos
                val hostEndpoint = probeHostByPin(pin, timeoutMs = 8000)
                if (hostEndpoint == null) {
                    mainHandler.post { onError(com.retrosnes.emulator.ui.AppLanguageManager.tr("No room found with PIN $pin on this Wi-Fi network.", "No se encontró ninguna sala con el PIN $pin en la misma red Wi-Fi.")) }
                    disconnect()
                    return@Thread
                }

                // 2. Conectar por TCP al Host
                val socket = Socket().apply {
                    tcpNoDelay = true
                    soTimeout = 0
                    connect(InetSocketAddress(hostEndpoint.first, hostEndpoint.second), 5000)
                }
                clientSocket = socket
                dataIn = DataInputStream(socket.getInputStream().buffered(65536))
                dataOut = DataOutputStream(socket.getOutputStream().buffered(65536))

                discoveredHostIp = hostEndpoint.first
                isSessionActive = true

                mainHandler.post {
                    onConnected(com.retrosnes.emulator.ui.AppLanguageManager.tr("Connected to Host (${hostEndpoint.first})", "Conectado con el Anfitrión (${hostEndpoint.first})"))
                    onConnectedToHost?.invoke(hostEndpoint.first)
                }

                startReceiveLoop()
            } catch (e: Exception) {
                if (isRunning.get()) {
                    Log.e(TAG, "Error in joinRoom: ${e.message}", e)
                    mainHandler.post { onError(com.retrosnes.emulator.ui.AppLanguageManager.tr("Failed to join: ${e.message}", "Error al unirse: ${e.message}")) }
                    disconnect()
                }
            }
        }.start()
    }

    private fun startUdpHostDiscovery(pin: String, localIp: String, console: String, romTitle: String) {
        discoveryThread = Thread {
            try {
                udpDiscoverySocket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(DISCOVERY_PORT))
                    soTimeout = 500
                }

                val beaconPayload = "SFEMU|BEACON|$pin|$localIp|$TCP_PORT|$console|$romTitle".toByteArray(Charsets.UTF_8)
                val rxBuffer = ByteArray(1024)
                val rxPacket = DatagramPacket(rxBuffer, rxBuffer.size)

                var lastBeaconTime = 0L

                while (isRunning.get() && !isSessionActive) {
                    val now = System.currentTimeMillis()
                    if (now - lastBeaconTime > 350) {
                        val broadcastAddrs = getAllBroadcastAddresses()
                        for (bcast in broadcastAddrs) {
                            try {
                                val beaconPacket = DatagramPacket(beaconPayload, beaconPayload.size, bcast, DISCOVERY_PORT)
                                udpDiscoverySocket?.send(beaconPacket)
                            } catch (_: Exception) {}
                        }
                        lastBeaconTime = now
                    }

                    try {
                        udpDiscoverySocket?.receive(rxPacket)
                        val msg = String(rxPacket.data, 0, rxPacket.length, Charsets.UTF_8)
                        val parts = msg.split("|")
                        if (parts.size >= 3 && (parts[0] == "SFEMU" || parts[0] == "SFTENDO") && parts[1] == "PROBE" && parts[2] == pin) {
                            // Responder directamente al cliente
                            val offerPayload = "SFEMU|OFFER|$pin|$localIp|$TCP_PORT|$console|$romTitle".toByteArray(Charsets.UTF_8)
                            val offerPacket = DatagramPacket(offerPayload, offerPayload.size, rxPacket.address, rxPacket.port)
                            udpDiscoverySocket?.send(offerPacket)
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        // Esperado
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                Log.d(TAG, "UDP host discovery closed: ${e.message}")
            }
        }.apply { start() }
    }

    private fun probeHostByPin(pin: String, timeoutMs: Long): Pair<String, Int>? {
        var clientSocket: DatagramSocket? = null
        try {
            clientSocket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 300
            }

            val probePayload = "SFEMU|PROBE|$pin".toByteArray(Charsets.UTF_8)
            val rxBuffer = ByteArray(1024)
            val rxPacket = DatagramPacket(rxBuffer, rxBuffer.size)

            val startTime = System.currentTimeMillis()
            var lastProbeTime = 0L

            while (isRunning.get() && (System.currentTimeMillis() - startTime) < timeoutMs) {
                val now = System.currentTimeMillis()
                if (now - lastProbeTime > 250) {
                    val broadcastAddrs = getAllBroadcastAddresses()
                    for (bcast in broadcastAddrs) {
                        try {
                            val probePacket = DatagramPacket(probePayload, probePayload.size, bcast, DISCOVERY_PORT)
                            clientSocket.send(probePacket)
                        } catch (_: Exception) {}
                    }
                    lastProbeTime = now
                }

                try {
                    clientSocket.receive(rxPacket)
                    val msg = String(rxPacket.data, 0, rxPacket.length, Charsets.UTF_8)
                    val parts = msg.split("|")
                    if (parts.size >= 5 && (parts[0] == "SFEMU" || parts[0] == "SFTENDO") && (parts[1] == "BEACON" || parts[1] == "OFFER")) {
                        val offerPin = parts[2]
                        if (offerPin == pin) {
                            val senderIp = rxPacket.address?.hostAddress
                            val payloadIp = parts[3]
                            val hostIp = if (!senderIp.isNullOrBlank() && !senderIp.startsWith("127.")) senderIp else payloadIp
                            val hostPort = parts[4].toIntOrNull() ?: TCP_PORT
                            if (parts.size >= 6) discoveredHostConsole = parts[5]
                            if (parts.size >= 7) discoveredHostRomTitle = parts[6]
                            return Pair(hostIp, hostPort)
                        }
                    }
                } catch (_: java.net.SocketTimeoutException) {
                    // Normal
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error probing host: ${e.message}")
        } finally {
            clientSocket?.close()
        }
        return null
    }

    private fun stopUdpDiscovery() {
        try {
            udpDiscoverySocket?.close()
        } catch (_: Exception) {}
        udpDiscoverySocket = null
    }

    private fun startReceiveLoop() {
        receiveThread = Thread {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {}

            val inStream = dataIn ?: return@Thread
            val headerBytes = ByteArray(9)
            val headerBuf = ByteBuffer.wrap(headerBytes).order(ByteOrder.BIG_ENDIAN)
            var rxPayloadBuf = ByteArray(32768)

            try {
                while (isRunning.get() && isSessionActive) {
                    inStream.readFully(headerBytes, 0, 9)
                    headerBuf.clear()
                    val magic = headerBuf.int
                    if (magic != MAGIC_HEADER) {
                        Log.e(TAG, "Invalid packet magic header: $magic")
                        break
                    }
                    val type = headerBuf.get()
                    val length = headerBuf.int
                    if (length < 0 || length > 16 * 1024 * 1024) {
                        Log.e(TAG, "Invalid packet length: $length")
                        break
                    }

                    if (length > rxPayloadBuf.size) {
                        rxPayloadBuf = ByteArray(length)
                    }
                    if (length > 0) {
                        inStream.readFully(rxPayloadBuf, 0, length)
                    }

                    handleIncomingPacket(type, rxPayloadBuf, length, 2)
                }
            } catch (e: Exception) {
                if (isRunning.get()) {
                    Log.d(TAG, "Receive loop terminated: ${e.message}")
                    mainHandler.post {
                        onSessionEnded?.invoke(com.retrosnes.emulator.ui.AppLanguageManager.tr("Connection ended (${e.localizedMessage ?: "Disconnected"})", "Conexión finalizada (${e.localizedMessage ?: "Desconectado"})"))
                    }
                    disconnect()
                }
            }
        }.apply { start() }
    }

    private fun startReceiveLoopForChannel(channel: ClientChannel) {
        Thread {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {}

            val inStream = channel.dataIn
            val headerBytes = ByteArray(9)
            val headerBuf = ByteBuffer.wrap(headerBytes).order(ByteOrder.BIG_ENDIAN)
            var rxPayloadBuf = ByteArray(32768)
            try {
                while (isRunning.get() && isSessionActive) {
                    inStream.readFully(headerBytes, 0, 9)
                    headerBuf.clear()
                    val magic = headerBuf.int
                    if (magic != MAGIC_HEADER) {
                        Log.e(TAG, "Invalid packet magic header from P${channel.slot}: $magic")
                        break
                    }
                    val type = headerBuf.get()
                    val length = headerBuf.int
                    if (length < 0 || length > 16 * 1024 * 1024) {
                        Log.e(TAG, "Invalid packet length from P${channel.slot}: $length")
                        break
                    }

                    if (length > rxPayloadBuf.size) {
                        rxPayloadBuf = ByteArray(length)
                    }
                    if (length > 0) {
                        inStream.readFully(rxPayloadBuf, 0, length)
                    }

                    handleIncomingPacket(type, rxPayloadBuf, length, channel.slot)
                }
            } catch (e: Exception) {
                if (isRunning.get()) {
                    Log.d(TAG, "Client P${channel.slot} disconnected: ${e.message}")
                    connectedClients.remove(channel.slot)
                    try { channel.socket.close() } catch (_: Exception) {}
                    mainHandler.post {
                        onClientDisconnected?.invoke(channel.slot)
                        onClientCountChanged?.invoke(connectedClients.size + 1)
                    }
                    if (connectedClients.isEmpty()) {
                        mainHandler.post {
                            onSessionEnded?.invoke(com.retrosnes.emulator.ui.AppLanguageManager.tr("All remote players have disconnected.", "Todos los jugadores remotos se han desconectado."))
                        }
                        disconnect()
                    }
                }
            }
        }.start()
    }

    private fun handleIncomingPacket(type: Byte, payload: ByteArray, payloadLen: Int, sourceSlot: Int = 2) {
        when (type) {
            MSG_GBA_LINK_PACKET -> {
                if (payloadLen > 0) {
                    onGbaLinkPacketReceived?.invoke(payload.copyOf(payloadLen))
                }
            }
            MSG_INPUT -> {
                if (payloadLen >= 4) {
                    val mask = ((payload[0].toInt() and 0xFF) shl 24) or
                        ((payload[1].toInt() and 0xFF) shl 16) or
                        ((payload[2].toInt() and 0xFF) shl 8) or
                        (payload[3].toInt() and 0xFF)
                    onRemoteInputReceivedWithSlot?.invoke(sourceSlot, mask)
                    if (sourceSlot == 2) {
                        onRemoteInputReceived?.invoke(mask)
                    }
                }
            }
            MSG_VIDEO -> {
                if (payloadLen > 9) {
                    val w = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                    val h = ((payload[2].toInt() and 0xFF) shl 8) or (payload[3].toInt() and 0xFF)
                    val frameIdx = ((payload[4].toInt() and 0xFF) shl 24) or
                        ((payload[5].toInt() and 0xFF) shl 16) or
                        ((payload[6].toInt() and 0xFF) shl 8) or
                        (payload[7].toInt() and 0xFF)
                    val codec = payload[8]

                    if (codec == VIDEO_CODEC_JPEG) {
                        synchronized(videoDecodeLock) {
                            try {
                                val idx = clientBitmapToggle and 1
                                clientBitmapToggle = (clientBitmapToggle + 1) and 1
                                val candidate = clientDecodedBitmaps[idx]
                                jpegDecodeOpts.inBitmap = if (candidate != null && !candidate.isRecycled && candidate.width == w && candidate.height == h) candidate else null
                                val bmp = try {
                                    BitmapFactory.decodeByteArray(payload, 9, payloadLen - 9, jpegDecodeOpts)
                                } catch (_: IllegalArgumentException) {
                                    jpegDecodeOpts.inBitmap = null
                                    BitmapFactory.decodeByteArray(payload, 9, payloadLen - 9, jpegDecodeOpts)
                                }
                                if (bmp != null) {
                                    clientDecodedBitmaps[idx] = bmp
                                    onRemoteFrameReceived?.invoke(bmp)
                                }
                            } catch (e: Throwable) {
                                Log.d(TAG, "Error decodificando fotograma JPEG: ${e.message}")
                            }
                        }
                    } else if (codec == VIDEO_CODEC_LOSSLESS_LZ77_ARGB8888 && w in 1..1024 && h in 1..1024) {
                        val expectedBytes = w * h * 4
                        synchronized(videoDecodeLock) {
                            try {
                                if (clientRawPixelBytes.size < expectedBytes) {
                                    clientRawPixelBytes = ByteArray(expectedBytes)
                                }
                                frameInflater.reset()
                                frameInflater.setInput(payload, 9, payloadLen - 9)
                                var offset = 0
                                while (!frameInflater.finished() && offset < expectedBytes) {
                                    val count = frameInflater.inflate(clientRawPixelBytes, offset, expectedBytes - offset)
                                    if (count <= 0) break
                                    offset += count
                                }
                                if (offset == expectedBytes) {
                                    val idx = clientBitmapToggle and 1
                                    clientBitmapToggle = (clientBitmapToggle + 1) and 1
                                    var bmp = clientDecodedBitmaps[idx]
                                    if (bmp == null || bmp.width != w || bmp.height != h) {
                                        bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                        clientDecodedBitmaps[idx] = bmp
                                    }
                                    bmp.copyPixelsFromBuffer(ByteBuffer.wrap(clientRawPixelBytes, 0, expectedBytes))
                                    onRemoteFrameReceived?.invoke(bmp)
                                }
                            } catch (e: Exception) {
                                Log.d(TAG, "Error decoding lossless frame $frameIdx: ${e.message}")
                            }
                        }
                    } else {
                        // Fallback por si se recibe un paquete legado
                        val bmp = BitmapFactory.decodeByteArray(payload, 8, payloadLen - 8)
                        if (bmp != null) {
                            onRemoteFrameReceived?.invoke(bmp)
                        }
                    }
                }
            }
            MSG_AUDIO -> {
                if (payloadLen >= 2) {
                    val sampleCount = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                    if (sampleCount > 0 && payloadLen >= 2 + sampleCount * 2) {
                        if (clientAudioBuf.size != sampleCount) {
                            clientAudioBuf = ShortArray(sampleCount)
                        }
                        var off = 2
                        for (i in 0 until sampleCount) {
                            val lo = payload[off].toInt() and 0xFF
                            val hi = payload[off + 1].toInt()
                            clientAudioBuf[i] = ((hi shl 8) or lo).toShort()
                            off += 2
                        }
                        onRemoteAudioReceived?.invoke(clientAudioBuf)
                    }
                }
            }
            MSG_SAVE_DATA -> {
                if (payloadLen > 0) {
                    val saveCopy = payload.copyOf(payloadLen)
                    mainHandler.post {
                        onSaveDataReceived?.invoke(saveCopy)
                    }
                }
            }
            MSG_HANDSHAKE -> {
                try {
                    val jsonStr = String(payload, 0, payloadLen, Charsets.UTF_8)
                    val json = JSONObject(jsonStr)
                    Log.i(TAG, "Handshake received: $json")
                    val role = json.optString("role")
                    val mode = json.optString("mode")
                    val hostConsole = json.optString("console")
                    val title = json.optString("romTitle")
                    if (role == "HOST" && hostConsole.isNotBlank()) {
                        discoveredHostConsole = hostConsole
                        discoveredHostRomTitle = title
                        mainHandler.post {
                            onHostInfoReceived?.invoke(hostConsole, title)
                        }
                    } else if (role == "CLIENT") {
                        mainHandler.post {
                            onClientHandshakeReceived?.invoke(mode, hostConsole, title)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing handshake: ${e.message}")
                }
            }
            MSG_ROM_DATA -> {
                // Obsoleto: en la arquitectura P2P nativa jamás se transfieren ROMs completas por red
                Log.w(TAG, "Ignorando paquete MSG_ROM_DATA legado ($payloadLen bytes)")
            }
            MSG_GB_READY -> {
                val ip = String(payload, 0, payloadLen, Charsets.UTF_8)
                lastGbServerIp = ip
                mainHandler.post {
                    onGbServerReady?.invoke(ip)
                }
            }
            MSG_POINTER -> {
                if (payloadLen >= 5) {
                    val x = (((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)).toShort().toInt()
                    val y = (((payload[2].toInt() and 0xFF) shl 8) or (payload[3].toInt() and 0xFF)).toShort().toInt()
                    val pressed = payload[4] != 0.toByte()
                    mainHandler.post {
                        onRemotePointerReceived?.invoke(x, y, pressed)
                    }
                }
            }
            MSG_DISCONNECT -> {
                mainHandler.post {
                    onSessionEnded?.invoke(com.retrosnes.emulator.ui.AppLanguageManager.tr("The other player has disconnected.", "El otro jugador se ha desconectado."))
                }
                disconnect()
            }
        }
    }

    fun sendGbReady(serverIp: String) {
        val bytes = serverIp.toByteArray(Charsets.UTF_8)
        sendPacket(MSG_GB_READY, bytes)
    }

    fun sendHandshake(json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        sendPacket(MSG_HANDSHAKE, bytes)
    }

    fun sendGbaLinkPacket(packetBytes: ByteArray, length: Int = packetBytes.size) {
        if (!isSessionActive || !isRunning.get() || length <= 0) return
        val copy = if (length == packetBytes.size) packetBytes.clone() else packetBytes.copyOf(length)
        sendPacket(MSG_GBA_LINK_PACKET, copy)
    }

    /**
     * Envío directo e inmediato de paquetes seriales hardware (GB / GBA) sobre el socket TCP sin encolar
     * en un Executor secundario, garantizando latencia mínima (sub-milisegundo) para el cable link.
     */
    fun sendGbaLinkPacketDirect(packetBytes: ByteArray, length: Int = packetBytes.size) {
        if (!isSessionActive || !isRunning.get() || length <= 0) return
        val targetStreams = if (currentRole == Role.HOST) {
            connectedClients.values.map { it.dataOut }
        } else {
            dataOut?.let { listOf(it) } ?: emptyList()
        }
        if (targetStreams.isEmpty()) return

        synchronized(socketSendLock) {
            for (out in targetStreams) {
                try {
                    out.writeInt(MAGIC_HEADER)
                    out.writeByte(MSG_GBA_LINK_PACKET.toInt())
                    out.writeInt(length)
                    out.write(packetBytes, 0, length)
                    out.flush()
                } catch (e: Throwable) {
                    Log.d(TAG, "Error sending link packet direct: ${e.message}")
                }
            }
        }
    }

    fun sendInputMask(padMask: Int) {
        if (!isSessionActive || !isRunning.get()) return
        inputSendExecutor.execute {
            if (!isSessionActive || !isRunning.get()) return@execute
            val targetStreams = if (currentRole == Role.HOST) {
                connectedClients.values.map { it.dataOut }
            } else {
                dataOut?.let { listOf(it) } ?: emptyList()
            }
            if (targetStreams.isEmpty()) return@execute

            synchronized(socketSendLock) {
                for (out in targetStreams) {
                    try {
                        out.writeInt(MAGIC_HEADER)
                        out.writeByte(MSG_INPUT.toInt())
                        out.writeInt(4)
                        out.writeInt(padMask)
                        out.flush()
                    } catch (e: Throwable) {
                        Log.d(TAG, "Error sending input packet: ${e.message}")
                    }
                }
            }
        }
    }

    fun sendPointer(x: Int, y: Int, pressed: Boolean) {
        if (!isSessionActive || !isRunning.get()) return
        inputSendExecutor.execute {
            if (!isSessionActive || !isRunning.get()) return@execute
            val targetStreams = if (currentRole == Role.HOST) {
                connectedClients.values.map { it.dataOut }
            } else {
                dataOut?.let { listOf(it) } ?: emptyList()
            }
            if (targetStreams.isEmpty()) return@execute

            synchronized(socketSendLock) {
                for (out in targetStreams) {
                    try {
                        out.writeInt(MAGIC_HEADER)
                        out.writeByte(MSG_POINTER.toInt())
                        out.writeInt(5)
                        out.writeShort(x)
                        out.writeShort(y)
                        out.writeByte(if (pressed) 1 else 0)
                        out.flush()
                    } catch (e: Throwable) {
                        Log.d(TAG, "Error sending pointer packet: ${e.message}")
                    }
                }
            }
        }
    }

    /**
     * Transmisión de fotogramas en Modo Descarga con buffer JPEG reutilizable y calidad adaptativa (52..75).
     */
    fun sendVideoFrame(bitmap: Bitmap, frameIndex: Int) {
        if (!isSessionActive || !isRunning.get()) return
        if (!isVideoSending.compareAndSet(false, true)) {
            return
        }

        networkSendExecutor.execute {
            try {
                if (!isSessionActive || !isRunning.get()) return@execute

                val targetStreams = if (currentRole == Role.HOST) {
                    connectedClients.values.map { it.dataOut }
                } else {
                    dataOut?.let { listOf(it) } ?: emptyList()
                }
                if (targetStreams.isEmpty()) return@execute

                synchronized(videoSendLock) {
                    val tStartNs = System.nanoTime()
                    val w = bitmap.width
                    val h = bitmap.height
                    reusableJpegStream.reset()
                    bitmap.compress(Bitmap.CompressFormat.JPEG, adaptiveJpegQuality, reusableJpegStream)
                    val jpegLen = reusableJpegStream.size()
                    if (jpegLen <= 0) return@execute
                    val jpegBuf = reusableJpegStream.internalBuffer()

                    synchronized(socketSendLock) {
                        for (out in targetStreams) {
                            try {
                                out.writeInt(MAGIC_HEADER)
                                out.writeByte(MSG_VIDEO.toInt())
                                out.writeInt(9 + jpegLen)
                                out.writeShort(w)
                                out.writeShort(h)
                                out.writeInt(frameIndex)
                                out.writeByte(VIDEO_CODEC_JPEG.toInt())
                                out.write(jpegBuf, 0, jpegLen)
                                out.flush()
                            } catch (_: Exception) {}
                        }
                    }

                    val elapsedMs = (System.nanoTime() - tStartNs) / 1_000_000L
                    adaptiveJpegQuality = when {
                        elapsedMs > 14L -> (adaptiveJpegQuality - 4).coerceAtLeast(52)
                        elapsedMs < 7L -> (adaptiveJpegQuality + 2).coerceAtMost(75)
                        else -> adaptiveJpegQuality
                    }
                }
            } catch (e: Throwable) {
                Log.d(TAG, "Error streaming video frame: ${e.message}")
            } finally {
                isVideoSending.set(false)
            }
        }
    }

    fun sendAudioChunk(samples: ShortArray, length: Int) {
        if (length <= 0) return
        val count = length.coerceAtMost(samples.size)
        val byteBuffer = ByteBuffer.allocate(2 + count * 2).order(ByteOrder.BIG_ENDIAN)
        byteBuffer.putShort(count.toShort())
        byteBuffer.order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            byteBuffer.putShort(samples[i])
        }
        sendPacket(MSG_AUDIO, byteBuffer.array())
    }

    fun sendSaveData(sramBytes: ByteArray) {
        if (sramBytes.isEmpty()) return
        sendPacket(MSG_SAVE_DATA, sramBytes)
    }

    @Deprecated("No transferir ROMs por red en modo P2P; cada consola emula su propio cartucho.")
    fun sendRomData(romName: String, romBytes: ByteArray) {
        Log.w(TAG, "sendRomData ignorado: el Cable Link P2P ejecuta cada ROM localmente ($romName)")
    }

    private fun sendPacket(type: Byte, payload: ByteArray) {
        if (type != MSG_SAVE_DATA && (!isSessionActive || !isRunning.get())) return
        networkSendExecutor.execute {
            if (type != MSG_SAVE_DATA && (!isSessionActive || !isRunning.get())) return@execute
            val targetStreams = if (currentRole == Role.HOST) {
                connectedClients.values.map { it.dataOut }
            } else {
                dataOut?.let { listOf(it) } ?: emptyList()
            }
            if (targetStreams.isEmpty()) return@execute

            synchronized(socketSendLock) {
                for (out in targetStreams) {
                    try {
                        out.writeInt(MAGIC_HEADER)
                        out.writeByte(type.toInt())
                        out.writeInt(payload.size)
                        if (payload.isNotEmpty()) {
                            out.write(payload)
                        }
                        out.flush()
                    } catch (e: Throwable) {
                        Log.d(TAG, "Error sending packet (type $type): ${e.message}")
                    }
                }
            }
        }
    }

    fun disconnect() {
        if (!isRunning.get() && !isSessionActive && currentRole == Role.NONE) return
        isRunning.set(false)
        isSessionActive = false
        isVideoSending.set(false)
        adaptiveJpegQuality = 72
        currentRole = Role.NONE
        currentPin = null
        discoveredHostIp = null
        discoveredHostConsole = null
        discoveredHostRomTitle = null
        lastGbServerIp = null

        stopUdpDiscovery()
        releaseWifiLock()

        val clientsToClose = connectedClients.values.toList()
        connectedClients.clear()

        val outRef = dataOut
        val inRef = dataIn
        val cliRef = clientSocket
        val srvRef = serverSocket

        dataIn = null
        dataOut = null
        clientSocket = null
        serverSocket = null
        receiveThread = null
        discoveryThread = null

        try {
            srvRef?.close()
        } catch (_: Exception) {}

        networkSendExecutor.execute {
            synchronized(socketSendLock) {
                // Notificar a todos los canales
                for (ch in clientsToClose) {
                    try {
                        ch.dataOut.writeInt(MAGIC_HEADER)
                        ch.dataOut.writeByte(MSG_DISCONNECT.toInt())
                        ch.dataOut.writeInt(0)
                        ch.dataOut.flush()
                    } catch (_: Exception) {}
                    try { ch.dataIn.close() } catch (_: Exception) {}
                    try { ch.dataOut.close() } catch (_: Exception) {}
                    try { ch.socket.close() } catch (_: Exception) {}
                }

                try {
                    outRef?.writeInt(MAGIC_HEADER)
                    outRef?.writeByte(MSG_DISCONNECT.toInt())
                    outRef?.writeInt(0)
                    outRef?.flush()
                } catch (_: Exception) {}
                try {
                    inRef?.close()
                } catch (_: Exception) {}
                try {
                    outRef?.close()
                } catch (_: Exception) {}
                try {
                    cliRef?.close()
                } catch (_: Exception) {}
            }
        }

        Log.i(TAG, "NetplayManager disconnected cleanly")
    }
}
