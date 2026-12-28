package com.retrosnes.emulator.library

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.text.Normalizer
import java.util.zip.ZipInputStream

data class AchievementItem(
    val id: Long,
    val title: String,
    val description: String,
    val points: Int,
    val badgeName: String,
    val isUnlocked: Boolean,
    val dateUnlocked: String?,
    val memAddr: String = ""
)

data class GameAchievementsInfo(
    val gameId: Long,
    val gameTitle: String,
    val consoleName: String,
    val totalAchievements: Int,
    val unlockedCount: Int,
    val totalPoints: Int,
    val earnedPoints: Int,
    val achievements: List<AchievementItem>
)

object RetroAchievementsManager {

    private const val TAG = "RetroAchievements"
    private const val PREFS_NAME = "sfemu_retroachievements"
    private const val KEY_USERNAME = "ra_username"
    private const val KEY_TOKEN = "ra_token"
    private const val KEY_AUTH_MODE = "ra_auth_mode" // "connect" o "webapi"
    private const val KEY_ENABLED = "ra_enabled"
    private const val KEY_HARDCORE = "ra_hardcore"

    private const val BASE_URL = "https://retroachievements.org"
    private const val USER_AGENT = "RetroArch/1.19.1 (Android; rcheevos/11.5.0; SF-EMU/1.0)"

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val badgeCache = LruCache<String, Bitmap>(96)

    val POPULAR_GAME_IDS_BY_CONSOLE: Map<ConsoleType, Map<String, Long>> = mapOf(
        ConsoleType.NDS to mapOf(
            "heartgold" to 594L,
            "soulsilver" to 595L,
            "pokemon heartgold" to 594L,
            "pokemon soulsilver" to 595L,
            "pokemon soul silver" to 595L,
            "pokemon heart gold" to 594L,
            "pokemon platino" to 597L,
            "pokemon platinum" to 597L,
            "pokemon diamante" to 599L,
            "pokemon diamond" to 599L,
            "pokemon perla" to 600L,
            "pokemon pearl" to 600L,
            "pokemon blanco 2" to 1045L,
            "pokemon white 2" to 1045L,
            "pokemon negro 2" to 1044L,
            "pokemon black 2" to 1044L,
            "pokemon blanco" to 1043L,
            "pokemon white" to 1043L,
            "pokemon negro" to 1042L,
            "pokemon black" to 1042L,
            "new super mario bros" to 591L,
            "mario kart ds" to 593L,
            "zelda phantom hourglass" to 596L,
            "phantom hourglass" to 596L,
            "zelda spirit tracks" to 604L,
            "spirit tracks" to 604L,
            "chrono trigger ds" to 592L,
            "chrono trigger" to 592L,
            "super mario 64 ds" to 598L,
            "super mario 64" to 598L
        ),
        ConsoleType.N64 to mapOf(
            "donkey kong 64" to 10075L,
            "donkeykong64" to 10075L,
            "dk64" to 10075L,
            "super mario 64" to 10052L,
            "mario 64" to 10052L,
            "zelda ocarina of time" to 10061L,
            "ocarina of time" to 10061L,
            "zelda majoras mask" to 10063L,
            "majoras mask" to 10063L,
            "mario kart 64" to 10058L,
            "super smash bros" to 10057L,
            "banjo kazooie" to 10055L,
            "banjo tooie" to 10056L,
            "goldeneye 007" to 10054L,
            "goldeneye" to 10054L,
            "diddy kong racing" to 10060L,
            "star fox 64" to 10059L,
            "lylat wars" to 10059L,
            "paper mario" to 10062L
        ),
        ConsoleType.SNES to mapOf(
            "super mario world" to 228L,
            "super metroid" to 242L,
            "zelda a link to the past" to 236L,
            "a link to the past" to 236L,
            "link to the past" to 236L,
            "chrono trigger" to 238L,
            "donkey kong country 3" to 232L,
            "donkey kong country 2" to 231L,
            "donkey kong country" to 230L,
            "super mario kart" to 229L
        ),
        ConsoleType.GBA to mapOf(
            "pokemon rojo fuego" to 708L,
            "pokemon fire red" to 708L,
            "pokemon firered" to 708L,
            "rojo fuego" to 708L,
            "firered" to 708L,
            "pokemon esmeralda" to 709L,
            "pokemon emerald" to 709L,
            "esmeralda" to 709L,
            "pokemon rubi" to 710L,
            "pokemon ruby" to 710L,
            "pokemon zafiro" to 711L,
            "pokemon sapphire" to 711L,
            "zelda minish cap" to 716L,
            "the minish cap" to 716L,
            "minish cap" to 716L,
            "zelda a link to the past" to 770L,
            "a link to the past" to 770L,
            "link to the past" to 770L,
            "four swords" to 770L
        ),
        ConsoleType.PSX to mapOf(
            "castlevania symphony of the night" to 11252L,
            "symphony of the night" to 11252L,
            "sotn" to 11252L,
            "final fantasy vii" to 11251L,
            "final fantasy 7" to 11251L,
            "crash bandicoot" to 11260L,
            "metal gear solid" to 11263L,
            "resident evil 2" to 11270L,
            "silent hill" to 11275L,
            "tekken 3" to 11283L,
            "gran turismo 2" to 11300L,
            "spyro the dragon" to 11287L
        )
    )

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isConfigured(context: Context): Boolean {
        val p = getPrefs(context)
        return p.getString(KEY_USERNAME, null)?.isNotBlank() == true &&
                p.getString(KEY_TOKEN, null)?.isNotBlank() == true
    }

    fun getUsername(context: Context): String {
        return getPrefs(context).getString(KEY_USERNAME, "") ?: ""
    }

    fun getToken(context: Context): String {
        return getPrefs(context).getString(KEY_TOKEN, "") ?: ""
    }

    private fun getAuthMode(context: Context): String {
        return getPrefs(context).getString(KEY_AUTH_MODE, "connect") ?: "connect"
    }

    fun isEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_ENABLED, true)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun isHardcore(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_HARDCORE, false)
    }

    fun setHardcore(context: Context, hardcore: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_HARDCORE, hardcore).apply()
    }

    fun getTotalUnlockedTrophiesCount(context: Context): Int {
        val breakdown = getUnlockedTrophiesByConsole(context)
        return breakdown.values.sum()
    }

    fun getUnlockedTrophiesByConsole(context: Context): Map<ConsoleType, Int> {
        val counts = mutableMapOf<ConsoleType, Int>()
        for (c in ConsoleType.values()) {
            counts[c] = 0
        }
        try {
            val cacheDir = File(context.filesDir, "ra_cache")
            if (cacheDir.exists()) {
                val gameUnlockMap = mutableMapOf<Long, MutableSet<Long>>()
                cacheDir.listFiles()?.forEach { file ->
                    val name = file.name
                    val regex = Regex("""(?:offline_)?unlocks_g(\d+)(?:_.*)?\.json""")
                    val match = regex.find(name)
                    if (match != null) {
                        val gId = match.groupValues[1].toLongOrNull() ?: 0L
                        if (gId > 0L) {
                            val set = gameUnlockMap.getOrPut(gId) { mutableSetOf() }
                            val textContent = file.readText()
                            if (textContent.startsWith("[")) {
                                val arr = org.json.JSONArray(textContent)
                                for (i in 0 until arr.length()) {
                                    val id = arr.optLong(i, 0L)
                                    if (id > 0L) set.add(id)
                                }
                            }
                        }
                    }
                }
                for ((gId, achSet) in gameUnlockMap) {
                    val console = OfflineVaultManager.getConsoleForGame(context, gId) ?: ConsoleType.SNES
                    counts[console] = (counts[console] ?: 0) + achSet.size
                }
            }
        } catch (_: Exception) {}
        return counts
    }

    fun saveCredentials(context: Context, user: String, token: String) {
        saveCredentialsWithMode(context, user, token, "connect")
    }

    private fun saveCredentialsWithMode(context: Context, user: String, token: String, mode: String) {
        getPrefs(context).edit()
            .putString(KEY_USERNAME, user.trim())
            .putString(KEY_TOKEN, token.trim())
            .putString(KEY_AUTH_MODE, mode)
            .putBoolean(KEY_ENABLED, true)
            .apply()
    }

    fun logout(context: Context) {
        getPrefs(context).edit()
            .remove(KEY_USERNAME)
            .remove(KEY_TOKEN)
            .remove(KEY_AUTH_MODE)
            .apply()
    }

    fun getRaConsoleId(console: ConsoleType, uri: Uri? = null, title: String? = null): Int {
        return when (console) {
            ConsoleType.SNES -> 3
            ConsoleType.NES -> 7
            ConsoleType.GB -> {
                val hint = ((uri?.lastPathSegment ?: "") + " " + (title ?: "")).lowercase()
                if (hint.contains(".gbc") || hint.contains("game boy color")) 6 else 4
            }
            ConsoleType.GBA -> 5
            ConsoleType.GENESIS -> 1
            ConsoleType.PSX -> 12
            ConsoleType.N64 -> 2
            ConsoleType.NDS -> 18
            ConsoleType.PSP -> 41
            ConsoleType.N3DS -> 62
        }
    }

    private fun openConnection(urlStr: String, postBody: String? = null): HttpURLConnection {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = 12000
        conn.readTimeout = 12000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "application/json, text/plain, */*")
        if (postBody != null) {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            val bytes = postBody.toByteArray(Charsets.UTF_8)
            conn.setRequestProperty("Content-Length", bytes.size.toString())
            conn.outputStream.use { it.write(bytes) }
        }
        return conn
    }

    private fun readHttpResponse(conn: HttpURLConnection): Pair<Int, String> {
        val code = try { conn.responseCode } catch (_: Exception) { -1 }
        val stream = try {
            if (code in 200..299) conn.inputStream else conn.errorStream ?: conn.inputStream
        } catch (_: Exception) {
            null
        }
        val body = try {
            stream?.bufferedReader()?.use { it.readText() } ?: ""
        } catch (_: Exception) {
            ""
        }
        return code to body
    }

    fun login(context: Context, username: String, passOrToken: String, callback: (Boolean, String) -> Unit) {
        Thread {
            try {
                val cleanUser = username.trim()
                val cleanPass = passOrToken.trim()
                if (cleanUser.isEmpty() || cleanPass.isEmpty()) {
                    runOnMain { callback(false, com.retrosnes.emulator.ui.AppLanguageManager.tr("Username and password / key cannot be empty", "Usuario y contraseña / clave no pueden estar vacíos")) }
                    return@Thread
                }

                val encodedUser = URLEncoder.encode(cleanUser, "UTF-8")
                val encodedPass = URLEncoder.encode(cleanPass, "UTF-8")

                // 1. Intentar inicio de sesión estándar rcheevos (dorequest.php?r=login2 con usuario + contraseña vía POST y fallback GET)
                val postParams = "r=login2&u=$encodedUser&p=$encodedPass"
                var (code, resp) = try {
                    readHttpResponse(openConnection("$BASE_URL/dorequest.php", postBody = postParams))
                } catch (_: Exception) {
                    -1 to ""
                }

                if (code != 200 || resp.isBlank() || !resp.trim().startsWith("{")) {
                    val getUrl = "$BASE_URL/dorequest.php?r=login2&u=$encodedUser&p=$encodedPass"
                    val getRes = try { readHttpResponse(openConnection(getUrl)) } catch (_: Exception) { -1 to "" }
                    if (getRes.second.isNotBlank()) {
                        code = getRes.first
                        resp = getRes.second
                    }
                }

                var loginErrorMsg = "Credenciales incorrectas"
                if (resp.trim().startsWith("{")) {
                    try {
                        val json = JSONObject(resp)
                        if (json.optBoolean("Success", false)) {
                            val token = json.optString("Token", "").ifBlank { cleanPass }
                            val user = json.optString("User", cleanUser).ifBlank { cleanUser }
                            saveCredentialsWithMode(context, user, token, "connect")
                            runOnMain { callback(true, com.retrosnes.emulator.ui.AppLanguageManager.tr("Signed in to RetroAchievements!", "¡Sesión iniciada con éxito en RetroAchievements!")) }
                            return@Thread
                        } else {
                            loginErrorMsg = json.optString("Error", loginErrorMsg)
                        }
                    } catch (_: Exception) {}
                }

                // 2. Si el usuario ingresó un Connect Token o una Web API Key (en lugar de contraseña)
                val looksLikeTokenOrKey = cleanPass.length in 16..64 && cleanPass.matches(Regex("^[a-zA-Z0-9]+$"))
                if (looksLikeTokenOrKey) {
                    // 2A. Verificar si es un Connect Token activo (r=login2&u=...&t=...)
                    try {
                        val tokenCheckBody = "r=login2&u=$encodedUser&t=$encodedPass"
                        val (_, tokResp) = readHttpResponse(openConnection("$BASE_URL/dorequest.php", postBody = tokenCheckBody))
                        if (tokResp.trim().startsWith("{")) {
                            val tokJson = JSONObject(tokResp)
                            if (tokJson.optBoolean("Success", false)) {
                                val resolvedToken = tokJson.optString("Token", cleanPass).ifBlank { cleanPass }
                                val resolvedUser = tokJson.optString("User", cleanUser).ifBlank { cleanUser }
                                saveCredentialsWithMode(context, resolvedUser, resolvedToken, "connect")
                                runOnMain { callback(true, com.retrosnes.emulator.ui.AppLanguageManager.tr("Connected with Connect Token!", "¡Conectado correctamente con Connect Token!")) }
                                return@Thread
                            }
                        }
                    } catch (_: Exception) {}

                    // 2B. Verificar si es una Web API Key oficial del panel de control de RetroAchievements
                    try {
                        val webApiUrl = "$BASE_URL/API/API_GetUserPoints.php?z=$encodedUser&y=$encodedPass&u=$encodedUser"
                        val (apiCode, apiResp) = readHttpResponse(openConnection(webApiUrl))
                        if (apiCode == 200 && apiResp.trim().startsWith("{")) {
                            val apiJson = JSONObject(apiResp)
                            if (apiJson.has("Points") || apiJson.has("SoftcorePoints") || apiJson.has("User")) {
                                saveCredentialsWithMode(context, cleanUser, cleanPass, "webapi")
                                runOnMain { callback(true, com.retrosnes.emulator.ui.AppLanguageManager.tr("Connected with Web API Key!", "¡Conectado con éxito mediante Web API Key!")) }
                                return@Thread
                            }
                        }

                        val profileUrl = "$BASE_URL/API/API_GetUserProfile.php?z=$encodedUser&y=$encodedPass&u=$encodedUser"
                        val (profCode, profResp) = readHttpResponse(openConnection(profileUrl))
                        if (profCode == 200 && profResp.trim().startsWith("{")) {
                            val profJson = JSONObject(profResp)
                            if (profJson.has("User") || profJson.has("TotalPoints") || profJson.has("ID")) {
                                val realUser = profJson.optString("User", cleanUser).ifBlank { cleanUser }
                                saveCredentialsWithMode(context, realUser, cleanPass, "webapi")
                                runOnMain { callback(true, com.retrosnes.emulator.ui.AppLanguageManager.tr("Connected with Web API Key!", "¡Conectado con éxito mediante Web API Key!")) }
                                return@Thread
                            }
                        }
                    } catch (_: Exception) {}

                    // 2C. Si tiene formato exacto de clave/token (30..36 alfanumérico) y no hubo rechazo explícito de red
                    if (cleanPass.length in 30..36 && code <= 0) {
                        saveCredentialsWithMode(context, cleanUser, cleanPass, "webapi")
                        runOnMain { callback(true, "Clave guardada correctamente") }
                        return@Thread
                    }
                }

                if (code > 0) {
                    runOnMain { callback(false, "Error: $loginErrorMsg") }
                } else {
                    runOnMain { callback(false, com.retrosnes.emulator.ui.AppLanguageManager.tr("Could not connect to RetroAchievements. Check your Internet connection.", "No se pudo conectar con RetroAchievements. Verifica tu conexión a Internet.")) }
                }
            } catch (e: Exception) {
                runOnMain { callback(false, com.retrosnes.emulator.ui.AppLanguageManager.tr("Connection error: ${e.localizedMessage ?: "Unknown error"}", "Error al conectar: ${e.localizedMessage ?: "Error desconocido"}")) }
            }
        }.start()
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    private fun isIgnorableZipEntry(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".txt") ||
                lower.endsWith(".nfo") ||
                lower.endsWith(".diz") ||
                lower.endsWith(".htm") ||
                lower.endsWith(".html") ||
                lower.endsWith(".jpg") ||
                lower.endsWith(".png") ||
                lower.endsWith(".sav") ||
                lower.endsWith(".srm") ||
                lower.endsWith(".ips") ||
                lower.endsWith(".bps") ||
                lower.endsWith(".ups")
    }

    fun calculateRomMd5(context: Context, uri: Uri?, console: ConsoleType? = null): String? {
        if (uri == null) return null
        return try {
            val rawCheck = context.contentResolver.openInputStream(uri) ?: return null
            val magic = ByteArray(4)
            val magicLen = rawCheck.read(magic)
            rawCheck.close()

            val isZip = (magicLen == 4 && magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() &&
                    magic[2] == 0x03.toByte() && magic[3] == 0x04.toByte())

            if (console == ConsoleType.N3DS) {
                // RetroAchievements currently exposes Console ID 62 metadata, but raw .cci MD5 is not an RA hash.
                return null
            }
            if (console == ConsoleType.NDS) {
                return calculateNdsMd5(context, uri, isZip)
            }
            if (console == ConsoleType.PSP) {
                return calculatePspMd5(context, uri)
            }
            if (console == ConsoleType.PSX) {
                return calculatePsxMd5(context, uri)
            }

            if (isZip) {
                val zis = ZipInputStream(context.contentResolver.openInputStream(uri) ?: return null)
                var entry = zis.nextEntry
                while (entry != null && (entry.isDirectory || isIgnorableZipEntry(entry.name))) {
                    entry = zis.nextEntry
                }
                if (entry == null) {
                    zis.close()
                    return null
                }
                val res = hashRomStream(zis, console, entry.size)
                zis.close()
                return res
            }

            // Normal ROM stream
            val pfd = try { context.contentResolver.openFileDescriptor(uri, "r") } catch (_: Throwable) { null }
            val fileSize = pfd?.statSize ?: -1L
            pfd?.close()

            val stream = context.contentResolver.openInputStream(uri) ?: return null
            val res = hashRomStream(stream, console, fileSize)
            stream.close()
            res
        } catch (e: Exception) {
            Log.e(TAG, "calculateRomMd5 error: ${e.localizedMessage}")
            null
        }
    }

    private fun hashRomStream(stream: InputStream, console: ConsoleType?, fileSize: Long = -1L): String? {
        // Para SNES dentro de un ZIP donde entry.size es -1L, determinar tamaño exacto para quitar cabecera copier de 512 bytes si existe
        if (console == ConsoleType.SNES && fileSize <= 0L) {
            val baos = ByteArrayOutputStream()
            val tmp = ByteArray(64 * 1024)
            var r: Int
            var total = 0L
            while (stream.read(tmp).also { r = it } != -1 && total < 12 * 1024 * 1024L) {
                baos.write(tmp, 0, r)
                total += r
            }
            val data = baos.toByteArray()
            if (data.isEmpty()) return null
            return hashRomStream(ByteArrayInputStream(data), console, data.size.toLong())
        }

        val digest = MessageDigest.getInstance("MD5")
        val header = ByteArray(512)
        var headerLen = 0
        while (headerLen < 512) {
            val r = stream.read(header, headerLen, 512 - headerLen)
            if (r == -1) break
            headerLen += r
        }
        if (headerLen == 0) return null

        var skipBytes = 0
        when (console) {
            ConsoleType.NES -> {
                // Cabecera iNES de 16 bytes: "NES\x1A" (4E 45 53 1A)
                if (headerLen >= 4 && header[0] == 0x4E.toByte() && header[1] == 0x45.toByte() &&
                    header[2] == 0x53.toByte() && header[3] == 0x1A.toByte()) {
                    skipBytes = 16
                }
            }
            ConsoleType.SNES -> {
                // Cabecera copier SMC de 512 bytes si el tamaño total de la ROM tiene residuo 512
                if (fileSize > 512 && (fileSize % 1024L == 512L)) {
                    skipBytes = 512
                }
            }
            ConsoleType.N64 -> {
                val isV64 = (headerLen >= 4 && header[0] == 0x37.toByte() && header[1] == 0x80.toByte())
                val isN64 = (headerLen >= 4 && header[0] == 0x40.toByte() && header[1] == 0x12.toByte())
                if (isV64 || isN64) {
                    val buf = ByteArray(128 * 1024)
                    System.arraycopy(header, 0, buf, 0, headerLen)
                    var bytesInBuf = headerLen
                    var totalRead = 0L
                    var eof = false
                    while (!eof && totalRead < 64 * 1024 * 1024L) {
                        if (bytesInBuf > 0) {
                            if (isV64) {
                                for (i in 0 until (bytesInBuf and -2) step 2) {
                                    val t = buf[i]
                                    buf[i] = buf[i + 1]
                                    buf[i + 1] = t
                                }
                            } else if (isN64) {
                                for (i in 0 until (bytesInBuf and -4) step 4) {
                                    val b0 = buf[i]
                                    val b1 = buf[i + 1]
                                    buf[i] = buf[i + 3]
                                    buf[i + 1] = buf[i + 2]
                                    buf[i + 2] = b1
                                    buf[i + 3] = b0
                                }
                            }
                            digest.update(buf, 0, bytesInBuf)
                            totalRead += bytesInBuf
                        }
                        bytesInBuf = stream.read(buf)
                        if (bytesInBuf == -1) eof = true
                    }
                    return bytesToHex(digest.digest()).lowercase()
                }
            }
            else -> {}
        }

        if (skipBytes < headerLen) {
            digest.update(header, skipBytes, headerLen - skipBytes)
        }

        val buffer = ByteArray(128 * 1024)
        var bytesRead: Int
        var totalRead = (headerLen - skipBytes).toLong()
        val maxHashBytes = 64 * 1024 * 1024L
        while (stream.read(buffer).also { bytesRead = it } != -1 && totalRead < maxHashBytes) {
            digest.update(buffer, 0, bytesRead)
            totalRead += bytesRead
        }

        return bytesToHex(digest.digest()).lowercase()
    }

    /**
     * Exact NDS 4-region hashing algorithm (rc_hash_nds de rcheevos):
     * Header (0x160 bytes) + ARM9 Code + ARM7 Code + Icon/Title Banner (0xA00 bytes).
     */
    private fun calculateNdsMd5(context: Context, uri: Uri, isZip: Boolean): String? {
        var tempFile: File? = null
        return try {
            val targetFile: File
            if (isZip) {
                tempFile = File(context.cacheDir, "temp_ra_nds_${System.currentTimeMillis()}.nds")
                ZipInputStream(context.contentResolver.openInputStream(uri) ?: return null).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null && (entry.isDirectory || isIgnorableZipEntry(entry.name))) {
                        entry = zis.nextEntry
                    }
                    if (entry == null) return null
                    FileOutputStream(tempFile).use { out -> zis.copyTo(out) }
                }
                targetFile = tempFile
            } else {
                val pfd = try { context.contentResolver.openFileDescriptor(uri, "r") } catch (_: Throwable) { null }
                if (pfd != null) {
                    val channel = FileInputStream(pfd.fileDescriptor).channel
                    val res = hashNdsChannel(channel)
                    pfd.close()
                    return res
                }
                // Si no se puede abrir descriptor con seek, copiar temporalmente
                tempFile = File(context.cacheDir, "temp_ra_nds_${System.currentTimeMillis()}.nds")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { out -> input.copyTo(out) }
                }
                targetFile = tempFile
            }

            FileInputStream(targetFile).channel.use { channel ->
                hashNdsChannel(channel)
            }
        } catch (e: Exception) {
            Log.e(TAG, "calculateNdsMd5 failed: ${e.localizedMessage}")
            null
        } finally {
            try { tempFile?.delete() } catch (_: Throwable) {}
        }
    }

    private fun hashNdsChannel(channel: java.nio.channels.FileChannel): String? {
        val digest = MessageDigest.getInstance("MD5")
        val header = ByteBuffer.allocate(0x160)
        channel.position(0)
        channel.read(header)
        header.flip()
        if (header.remaining() < 0x160) return null
        val headerBytes = ByteArray(0x160)
        header.get(headerBytes)
        header.order(ByteOrder.LITTLE_ENDIAN)

        val arm9Offset = header.getInt(0x20).toLong() and 0xFFFFFFFFL
        val arm9Size = header.getInt(0x2C).toLong() and 0xFFFFFFFFL
        val arm7Offset = header.getInt(0x30).toLong() and 0xFFFFFFFFL
        val arm7Size = header.getInt(0x3C).toLong() and 0xFFFFFFFFL
        val bannerOffset = header.getInt(0x68).toLong() and 0xFFFFFFFFL
        val bannerSize = 0xA00L

        digest.update(headerBytes)

        fun hashRegion(offset: Long, size: Long) {
            if (offset <= 0 || size <= 0 || offset + size > channel.size()) return
            channel.position(offset)
            val buf = ByteBuffer.allocate(64 * 1024)
            var remaining = size
            while (remaining > 0) {
                buf.clear()
                val toRead = remaining.coerceAtMost(buf.capacity().toLong()).toInt()
                buf.limit(toRead)
                val read = channel.read(buf)
                if (read <= 0) break
                buf.flip()
                digest.update(buf)
                remaining -= read
            }
        }

        hashRegion(arm9Offset, arm9Size)
        hashRegion(arm7Offset, arm7Size)
        hashRegion(bannerOffset, bannerSize)

        return bytesToHex(digest.digest()).lowercase()
    }

    /**
     * rcheevos-compatible ISO9660 reader for PSP (PARAM.SFO + EBOOT.BIN) and PSX (SYSTEM.CNF + EXE).
     * Supports raw 2048-byte/sector ISOs, raw 2352-byte/sector BINs, and compressed PSP CSO images.
     */
    private class DiscSectorReader(private val channel: java.nio.channels.FileChannel) {
        private var sectorSize = 2048L
        private var dataOffset = 0L
        private var isCso = false
        private var csoBlockSize = 2048
        private var csoIndexShift = 0
        private var csoOffsets = IntArray(0)
        private val csoCache = HashMap<Int, ByteArray>()

        init {
            val head = ByteArray(24)
            channel.position(0)
            val n = channel.read(ByteBuffer.wrap(head))
            if (n >= 24 && head[0] == 'C'.code.toByte() && head[1] == 'I'.code.toByte() &&
                head[2] == 'S'.code.toByte() && head[3] == 'O'.code.toByte()
            ) {
                val bb = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                val totalBytes = bb.getLong(8)
                csoBlockSize = bb.getInt(16).coerceAtLeast(2048)
                csoIndexShift = head[21].toInt() and 0xFF
                val numBlocks = ((totalBytes + csoBlockSize - 1) / csoBlockSize).toInt().coerceIn(0, 2_000_000)
                if (numBlocks > 0) {
                    val idxBytes = ByteBuffer.allocate((numBlocks + 1) * 4).order(ByteOrder.LITTLE_ENDIAN)
                    channel.position(24)
                    while (idxBytes.hasRemaining() && channel.read(idxBytes) > 0) {}
                    idxBytes.flip()
                    csoOffsets = IntArray(numBlocks + 1) { idxBytes.int }
                    isCso = true
                }
            } else {
                // Probe sector 16 for "CD001" ISO9660 signature (2048 raw ISO vs 2352 Mode1/Mode2 BIN)
                val probe = ByteArray(8)
                val candidates = listOf(2048L to 0L, 2352L to 24L, 2352L to 16L)
                for ((ss, off) in candidates) {
                    val pos = 16L * ss + off + 1L
                    if (pos + 5 <= channel.size()) {
                        channel.position(pos)
                        channel.read(ByteBuffer.wrap(probe))
                        if (String(probe, 0, 5, Charsets.US_ASCII) == "CD001") {
                            sectorSize = ss
                            dataOffset = off
                            break
                        }
                    }
                }
            }
        }

        fun readSector(lba: Int): ByteArray? {
            if (lba < 0) return null
            if (!isCso) {
                val pos = lba.toLong() * sectorSize + dataOffset
                if (pos < 0 || pos + 2048 > channel.size()) return null
                val out = ByteArray(2048)
                channel.position(pos)
                var total = 0
                while (total < 2048) {
                    val r = channel.read(ByteBuffer.wrap(out, total, 2048 - total))
                    if (r <= 0) break
                    total += r
                }
                return out
            }
            csoCache[lba]?.let { return it }
            if (lba + 1 >= csoOffsets.size) return null
            val rawStart = csoOffsets[lba]
            val rawEnd = csoOffsets[lba + 1]
            val uncompressed = (rawStart and 0x80000000.toInt()) != 0
            val startPos = (rawStart and 0x7FFFFFFF).toLong() shl csoIndexShift
            val endPos = (rawEnd and 0x7FFFFFFF).toLong() shl csoIndexShift
            val len = (endPos - startPos).toInt().coerceIn(0, 65536)
            if (len <= 0) return null
            val comp = ByteArray(len)
            channel.position(startPos)
            var total = 0
            while (total < len) {
                val r = channel.read(ByteBuffer.wrap(comp, total, len - total))
                if (r <= 0) break
                total += r
            }
            val block = if (uncompressed) {
                comp.copyOf(csoBlockSize)
            } else {
                val inflater = java.util.zip.Inflater(true)
                try {
                    inflater.setInput(comp)
                    val out = ByteArray(csoBlockSize)
                    val outLen = inflater.inflate(out)
                    if (outLen <= 0) return null
                    out
                } finally {
                    inflater.end()
                }
            }
            if (csoCache.size > 64) csoCache.clear()
            csoCache[lba] = block
            return block
        }

        fun readFileBytes(lba: Int, size: Int, maxBytes: Int = 16 * 1024 * 1024): ByteArray? {
            if (lba < 0 || size <= 0) return null
            val target = size.coerceAtMost(maxBytes)
            val out = ByteArray(target)
            var written = 0
            var curLba = lba
            while (written < target) {
                val sec = readSector(curLba++) ?: break
                val copy = (target - written).coerceAtMost(2048)
                System.arraycopy(sec, 0, out, written, copy)
                written += copy
            }
            return if (written > 0) out.copyOf(written) else null
        }

        fun findIsoEntry(pathParts: List<String>): Pair<Int, Int>? {
            val pvd = readSector(16) ?: return null
            if (String(pvd, 1, 5, Charsets.US_ASCII) != "CD001") return null
            val bb = ByteBuffer.wrap(pvd).order(ByteOrder.LITTLE_ENDIAN)
            var dirLba = bb.getInt(156 + 2)
            var dirSize = bb.getInt(156 + 10)
            for (idx in pathParts.indices) {
                val targetName = pathParts[idx].uppercase()
                val dirBytes = readFileBytes(dirLba, dirSize, 256 * 1024) ?: return null
                var pos = 0
                var found: Pair<Int, Int>? = null
                while (pos < dirBytes.size) {
                    val recLen = dirBytes[pos].toInt() and 0xFF
                    if (recLen == 0) {
                        pos = ((pos / 2048) + 1) * 2048
                        continue
                    }
                    if (pos + recLen > dirBytes.size) break
                    val nameLen = dirBytes[pos + 32].toInt() and 0xFF
                    val rawName = if (nameLen > 0 && pos + 33 + nameLen <= dirBytes.size) {
                        String(dirBytes, pos + 33, nameLen, Charsets.US_ASCII).substringBefore(';').uppercase()
                    } else ""
                    if (rawName == targetName) {
                        val entryBb = ByteBuffer.wrap(dirBytes).order(ByteOrder.LITTLE_ENDIAN)
                        found = entryBb.getInt(pos + 2) to entryBb.getInt(pos + 10)
                        break
                    }
                    pos += recLen
                }
                if (found == null) return null
                if (idx == pathParts.lastIndex) return found
                dirLba = found.first
                dirSize = found.second
            }
            return null
        }
    }

    internal fun hashPspChannel(ch: java.nio.channels.FileChannel): String? {
        return try {
            val reader = DiscSectorReader(ch)
            val sfo = reader.findIsoEntry(listOf("PSP_GAME", "PARAM.SFO")) ?: return null
            val eboot = reader.findIsoEntry(listOf("PSP_GAME", "SYSDIR", "EBOOT.BIN")) ?: return null
            val sfoBytes = reader.readFileBytes(sfo.first, sfo.second) ?: return null
            val ebootBytes = reader.readFileBytes(eboot.first, eboot.second, 32 * 1024 * 1024) ?: return null
            val digest = MessageDigest.getInstance("MD5")
            digest.update(sfoBytes)
            digest.update(ebootBytes)
            bytesToHex(digest.digest()).lowercase()
        } catch (_: Exception) {
            null
        }
    }

    internal fun hashPsxChannel(ch: java.nio.channels.FileChannel): String? {
        return try {
            val reader = DiscSectorReader(ch)
            val cnf = reader.findIsoEntry(listOf("SYSTEM.CNF")) ?: return null
            val cnfBytes = reader.readFileBytes(cnf.first, cnf.second, 16 * 1024) ?: return null
            val cnfText = String(cnfBytes, Charsets.US_ASCII)
            val bootLine = cnfText.lineSequence()
                .firstOrNull { it.trim().startsWith("BOOT", ignoreCase = true) } ?: return null
            val exePath = bootLine.substringAfter("=", "")
                .substringAfter(":", "")
                .trim()
                .trimStart('\\', '/')
                .substringBefore(';')
            if (exePath.isBlank()) return null
            val exeParts = exePath.split('\\', '/').filter { it.isNotBlank() }
            val exeName = exeParts.last()
            val exeEntry = reader.findIsoEntry(exeParts) ?: return null
            val exeBytes = reader.readFileBytes(exeEntry.first, exeEntry.second, 16 * 1024 * 1024) ?: return null
            val digest = MessageDigest.getInstance("MD5")
            digest.update(exeName.toByteArray(Charsets.US_ASCII))
            digest.update(exeBytes)
            bytesToHex(digest.digest()).lowercase()
        } catch (_: Exception) {
            null
        }
    }

    private fun calculatePspMd5(context: Context, uri: Uri): String? {
        val fromUri = try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                    hashPspChannel(ch)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "calculatePspMd5 URI failed: ${e.message}")
            null
        }
        if (fromUri != null) return fromUri
        // Fallback to local staged running_disc image if SAF descriptor wasn't seekable
        for (name in listOf("running_disc.iso", "running_disc.cso")) {
            val f = File(context.filesDir, name)
            if (f.isFile && f.length() > 64 * 1024L) {
                runCatching {
                    FileInputStream(f).channel.use { ch ->
                        hashPspChannel(ch)?.let { return it }
                    }
                }
            }
        }
        return null
    }

    private fun calculatePsxMd5(context: Context, uri: Uri): String? {
        val fromUri = try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                    hashPsxChannel(ch)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "calculatePsxMd5 URI failed: ${e.message}")
            null
        }
        if (fromUri != null) return fromUri
        // Fallback to local staged running_disc image if SAF descriptor wasn't seekable
        for (name in listOf("running_disc.bin", "running_disc.img", "running_disc.iso")) {
            val f = File(context.filesDir, name)
            if (f.isFile && f.length() > 64 * 1024L) {
                runCatching {
                    FileInputStream(f).channel.use { ch ->
                        hashPsxChannel(ch)?.let { return it }
                    }
                }
            }
        }
        return null
    }

    fun normalizeTitle(title: String): String {
        val noAccents = Normalizer.normalize(title, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return noAccents
            .replace(Regex("\\.(nds|gba|gbc|gb|sfc|smc|nes|z64|n64|v64|md|gen|bin|iso|cue|chd|pbp|ecm|img|zip|7z|rar)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\([^)]*\\)|\\[[^]]*\\]"), " ")
            .replace(Regex("^\\s*\\d{1,5}\\s*[-_.]\\s*"), "")
            .replace(Regex("[-_:/&,.!'~]"), " ")
            .replace(Regex("\\b(the|a|an|version|edition|edicion|oro|plata)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\bblanca\\b", RegexOption.IGNORE_CASE), "blanco")
            .replace(Regex("\\bnegra\\b", RegexOption.IGNORE_CASE), "negro")
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase()
    }

    private fun translateSpanishTitleToEnglish(normTitle: String): String {
        return normTitle
            .replace("rojo fuego", "firered")
            .replace("verde hoja", "leafgreen")
            .replace("esmeralda", "emerald")
            .replace("rubi", "ruby")
            .replace("zafiro", "sapphire")
            .replace("platino", "platinum")
            .replace("diamante", "diamond")
            .replace("perla", "pearl")
            .replace("blanco 2", "white 2")
            .replace("negro 2", "black 2")
            .replace("blanco", "white")
            .replace("negro", "black")
            .replace("amarillo", "yellow")
            .replace("cristal", "crystal")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    internal fun matchPopularGameId(title: String, console: ConsoleType): Long {
        val consoleMap = POPULAR_GAME_IDS_BY_CONSOLE[console] ?: return 0L
        val norm = normalizeTitle(title)
        if (norm.isBlank()) return 0L
        val eng = translateSpanishTitleToEnglish(norm)

        val normalizedEntries = consoleMap.entries
            .map { (k, id) -> normalizeTitle(k) to id }
            .filter { it.first.isNotBlank() }
            .sortedByDescending { it.first.length }

        for ((normKey, id) in normalizedEntries) {
            if (norm == normKey || eng == normKey) return id
        }
        for ((normKey, id) in normalizedEntries) {
            if (norm.contains(normKey) || eng.contains(normKey)) {
                return id
            }
        }
        for ((normKey, id) in normalizedEntries) {
            if (norm.length >= 4 && normKey.contains(norm)) {
                return id
            }
        }
        return 0L
    }

    private fun resolveLocalVaultGameId(
        context: Context,
        console: ConsoleType,
        queryTitle: String,
        fallbackGameTitle: String,
        uri: Uri?,
        md5: String?
    ): Long {
        // 1. Búsqueda directa por MD5 en el SQLite Vault
        if (!md5.isNullOrBlank()) {
            val byMd5 = try { OfflineVaultManager.findGameIdByMd5(context, md5) } catch (_: Exception) { 0L }
            if (byMd5 > 0L) {
                Log.i(TAG, "Matched GameID via SQLite Vault MD5: $byMd5")
                return byMd5
            }
        }

        val consoleId = getRaConsoleId(console, uri, queryTitle)
        val normQuery = normalizeTitle(queryTitle)
        val engQuery = translateSpanishTitleToEnglish(normQuery)
        val engSpaced = engQuery.replace("firered", "fire red").replace("leafgreen", "leaf green")
        val uriName = uri?.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: ""
        val normUriName = normalizeTitle(uriName)

        // 2. Búsqueda por variantes del título en SQLite Vault
        val titleCandidates = linkedSetOf(
            queryTitle.trim(),
            normQuery,
            engQuery,
            engSpaced,
            fallbackGameTitle.trim(),
            normalizeTitle(fallbackGameTitle),
            translateSpanishTitleToEnglish(normalizeTitle(fallbackGameTitle)),
            normUriName,
            translateSpanishTitleToEnglish(normUriName)
        ).filter { it.isNotBlank() }

        for (candidate in titleCandidates) {
            val match = try { OfflineVaultManager.findGameByTitle(context, consoleId, candidate) } catch (_: Exception) { null }
            if (match != null && match.first > 0L) {
                Log.i(TAG, "Matched GameID via SQLite Vault Title ('$candidate'): ${match.first} (${match.second})")
                return match.first
            }
        }

        // 3. Diccionario de juegos populares (español / inglés)
        val popId = matchPopularGameId(queryTitle, console).takeIf { it > 0L }
            ?: matchPopularGameId(fallbackGameTitle, console).takeIf { it > 0L }
            ?: matchPopularGameId(uriName, console)
        if (popId > 0L) {
            Log.i(TAG, "Matched GameID via popular games dictionary: $popId")
            return popId
        }

        return 0L
    }

    /**
     * Queries and caches (7 days) the official RetroAchievements game catalog for a console
     * using Web API Key credentials so PSP/PSX/NDS/N64/GBA/etc. match cleanly by title even
     * for compressed .chd/.pbp discs without raw ISO hashes.
     */
    private fun findGameIdInConsoleCatalog(
        context: Context,
        console: ConsoleType,
        title: String,
        user: String,
        token: String
    ): Long {
        if (user.isBlank() || token.isBlank() || title.isBlank()) return 0L
        val consoleId = getRaConsoleId(console, title = title)
        val cacheDir = File(context.filesDir, "ra_cache").apply { if (!exists()) mkdirs() }
        val catalogFile = File(cacheDir, "catalog_${consoleId}.json")
        val maxAgeMs = 7L * 24L * 60L * 60L * 1000L

        val jsonText = if (catalogFile.exists() && catalogFile.length() > 10L &&
            (System.currentTimeMillis() - catalogFile.lastModified()) < maxAgeMs
        ) {
            runCatching { catalogFile.readText() }.getOrNull()
        } else {
            try {
                val encU = URLEncoder.encode(user, "UTF-8")
                val encT = URLEncoder.encode(token, "UTF-8")
                val url = "$BASE_URL/API/API_GetGameList.php?z=$encU&y=$encT&i=$consoleId&f=1"
                val (code, body) = readHttpResponse(openConnection(url))
                if (code == 200 && body.trim().startsWith("[")) {
                    catalogFile.writeText(body)
                    body
                } else {
                    if (catalogFile.exists()) catalogFile.readText() else null
                }
            } catch (e: Exception) {
                Log.w(TAG, "Catalog lookup failed for console $consoleId: ${e.message}")
                if (catalogFile.exists()) runCatching { catalogFile.readText() }.getOrNull() else null
            }
        } ?: return 0L

        val targetNorm = normalizeTitle(title)
        if (targetNorm.isBlank()) return 0L
        val targetEng = translateSpanishTitleToEnglish(targetNorm)

        return try {
            val arr = JSONArray(jsonText)
            var bestPartialId = 0L
            var bestPartialLen = 0
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optLong("ID", 0L)
                val gTitle = obj.optString("Title", "")
                if (id <= 0L || gTitle.isBlank()) continue
                val gNorm = normalizeTitle(gTitle)
                if (gNorm == targetNorm || gNorm == targetEng) {
                    return id
                }
                if (gNorm.length >= 6 && (targetNorm.contains(gNorm) || targetEng.contains(gNorm) || gNorm.contains(targetNorm))) {
                    if (gNorm.length > bestPartialLen) {
                        bestPartialLen = gNorm.length
                        bestPartialId = id
                    }
                }
            }
            bestPartialId
        } catch (_: Exception) {
            0L
        }
    }

    private fun queryOnlineGameIdByMd5(md5: String?): Long {
        if (md5.isNullOrBlank()) return 0L
        return try {
            val hashUrl = "$BASE_URL/dorequest.php?r=gameid&m=$md5"
            val (code, resp) = readHttpResponse(openConnection(hashUrl))
            if (code == 200 && resp.isNotBlank()) {
                val trimmed = resp.trim()
                val id = try {
                    val j = JSONObject(trimmed)
                    j.optLong("GameID", j.optLong("ID", 0L))
                } catch (_: Exception) {
                    trimmed.toLongOrNull() ?: 0L
                }
                if (id > 0L) {
                    Log.i(TAG, "Matched official online GameID via MD5 ($md5): $id")
                }
                id
            } else 0L
        } catch (e: Exception) {
            Log.w(TAG, "queryOnlineGameIdByMd5 error: ${e.localizedMessage}")
            0L
        }
    }

    private fun getUnlocksCacheFile(context: Context, gameId: Long, username: String): File {
        val cacheDir = File(context.filesDir, "ra_cache").apply { if (!exists()) mkdirs() }
        val cleanUser = CartridgeManager.sanitizeKey(username.ifBlank { "guest" })
        return File(cacheDir, "unlocks_g${gameId}_${cleanUser}.json")
    }

    private fun loadCachedUnlocks(file: File): Set<Long> {
        if (!file.exists() || file.length() == 0L) return emptySet()
        return try {
            val jsonArr = JSONArray(file.readText())
            val set = mutableSetOf<Long>()
            for (i in 0 until jsonArr.length()) {
                val id = jsonArr.optLong(i, 0L)
                if (id > 0L) set.add(id)
            }
            set
        } catch (_: Exception) {
            emptySet()
        }
    }

    private fun saveCachedUnlocks(file: File, unlockIds: Set<Long>) {
        try {
            val jsonArr = JSONArray()
            unlockIds.forEach { jsonArr.put(it) }
            file.writeText(jsonArr.toString())
        } catch (e: Exception) {
            Log.w(TAG, "saveCachedUnlocks error: ${e.localizedMessage}")
        }
    }

    /**
     * Obtiene los IDs de logros conseguidos localmente (modo offline, independiente de cuenta).
     */
    fun getOfflineUnlocks(context: Context, gameId: Long): Set<Long> {
        if (gameId <= 0L) return emptySet()
        val cacheDir = File(context.filesDir, "ra_cache").apply { if (!exists()) mkdirs() }
        val file = File(cacheDir, "offline_unlocks_g${gameId}.json")
        return loadCachedUnlocks(file)
    }

    /**
     * Guarda los IDs de logros conseguidos localmente para este juego.
     */
    fun saveOfflineUnlocks(context: Context, gameId: Long, unlockIds: Set<Long>) {
        if (gameId <= 0L) return
        val cacheDir = File(context.filesDir, "ra_cache").apply { if (!exists()) mkdirs() }
        val file = File(cacheDir, "offline_unlocks_g${gameId}.json")
        saveCachedUnlocks(file, unlockIds)
    }

    /**
     * Registra un logro conseguido localmente en modo offline.
     * Retorna true si es la primera vez que se consigue.
     */
    fun unlockAchievementOffline(context: Context, gameId: Long, achId: Long): Boolean {
        if (gameId <= 0L || achId <= 0L) return false
        val current = getOfflineUnlocks(context, gameId).toMutableSet()
        val isNew = current.add(achId)
        if (isNew) {
            saveOfflineUnlocks(context, gameId, current)
            synchronized(currentUnlockedIds) {
                currentUnlockedIds.add(achId)
            }
        }
        return isNew
    }

    /**
     * Reinicia y borra los logros locales (offline) de un juego específico.
     */
    fun resetOfflineUnlocks(context: Context, gameId: Long) {
        if (gameId <= 0L) return
        val cacheDir = File(context.filesDir, "ra_cache").apply { if (!exists()) mkdirs() }
        val file = File(cacheDir, "offline_unlocks_g${gameId}.json")
        if (file.exists()) file.delete()
        if (activeGameId == gameId) {
            synchronized(currentUnlockedIds) {
                currentUnlockedIds.clear()
            }
        }
        Log.i(TAG, "Reset offline unlocks for GameID: $gameId")
    }

    private fun fetchOnlineUnlocksSet(
        user: String,
        token: String,
        gameId: Long,
        isHardcoreMode: Boolean
    ): Set<Long>? {
        if (user.isBlank() || token.isBlank() || gameId <= 0L) return null
        val encodedUser = URLEncoder.encode(user, "UTF-8")
        val encodedToken = URLEncoder.encode(token, "UTF-8")
        val isHard = if (isHardcoreMode) 1 else 0

        // 1. Intentar mediante dorequest.php?r=unlocks (Connect Token)
        try {
            val unlocksUrl = "$BASE_URL/dorequest.php?r=unlocks&u=$encodedUser&t=$encodedToken&g=$gameId&h=$isHard"
            val (code, content) = readHttpResponse(openConnection(unlocksUrl))
            if (code == 200 && content.trim().startsWith("{")) {
                val json = JSONObject(content)
                if (json.optBoolean("Success", true)) {
                    val arr = json.optJSONArray("UserUnlocks") ?: json.optJSONArray("HardcoreUnlocks")
                    if (arr != null) {
                        val set = mutableSetOf<Long>()
                        for (i in 0 until arr.length()) {
                            val id = arr.optLong(i, 0L)
                            if (id > 0L) set.add(id)
                        }
                        return set
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "dorequest unlocks failed: ${e.localizedMessage}")
        }

        // 2. Fallback mediante Web API (API_GetGameInfoAndUserProgress.php) si el usuario usa Web API Key
        try {
            val apiUrl = "$BASE_URL/API/API_GetGameInfoAndUserProgress.php?z=$encodedUser&y=$encodedToken&u=$encodedUser&g=$gameId"
            val (code, content) = readHttpResponse(openConnection(apiUrl))
            if (code == 200 && content.trim().startsWith("{")) {
                val json = JSONObject(content)
                val achObj = json.optJSONObject("Achievements") ?: json.optJSONObject("achievements")
                if (achObj != null) {
                    val set = mutableSetOf<Long>()
                    val keys = achObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val a = achObj.optJSONObject(k) ?: continue
                        val id = a.optLong("ID", a.optLong("id", k.toLongOrNull() ?: 0L))
                        val earnedSoft = a.optString("DateEarned", a.optString("dateEarned", ""))
                        val earnedHard = a.optString("DateEarnedHardcore", a.optString("dateEarnedHardcore", ""))
                        val unlocked = if (isHardcoreMode) {
                            earnedHard.isNotBlank() && earnedHard != "null"
                        } else {
                            (earnedSoft.isNotBlank() && earnedSoft != "null") ||
                                    (earnedHard.isNotBlank() && earnedHard != "null")
                        }
                        if (unlocked && id > 0L) set.add(id)
                    }
                    return set
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Web API unlocks fallback failed: ${e.localizedMessage}")
        }

        return null
    }

    private fun fetchOnlineGameJson(
        context: Context,
        user: String,
        token: String,
        gameId: Long
    ): String? {
        if (user.isBlank() || token.isBlank() || gameId <= 0L) return null
        val encodedUser = URLEncoder.encode(user, "UTF-8")
        val encodedToken = URLEncoder.encode(token, "UTF-8")
        val preferWebApi = getAuthMode(context) == "webapi"

        fun tryConnectPatch(): String? {
            return try {
                val patchUrl = "$BASE_URL/dorequest.php?r=patch&u=$encodedUser&t=$encodedToken&g=$gameId"
                val (code, body) = readHttpResponse(openConnection(patchUrl))
                if (code == 200 && body.trim().startsWith("{")) {
                    val parsed = parseGameInfoJson(body, emptySet(), fallbackGameId = gameId)
                    if (parsed != null && parsed.achievements.isNotEmpty()) body else null
                } else null
            } catch (_: Exception) {
                null
            }
        }

        fun tryWebApiExtended(): String? {
            // Intentar primero API_GetGameInfoAndUserProgress (incluye logros y progreso del usuario)
            try {
                val progressUrl = "$BASE_URL/API/API_GetGameInfoAndUserProgress.php?z=$encodedUser&y=$encodedToken&u=$encodedUser&g=$gameId"
                val (code, body) = readHttpResponse(openConnection(progressUrl))
                if (code == 200 && body.trim().startsWith("{")) {
                    val parsed = parseGameInfoJson(body, emptySet(), fallbackGameId = gameId)
                    if (parsed != null && parsed.achievements.isNotEmpty()) return body
                }
            } catch (_: Exception) {}

            // Fallback a API_GetGameExtended.php
            return try {
                val extUrl = "$BASE_URL/API/API_GetGameExtended.php?z=$encodedUser&y=$encodedToken&i=$gameId"
                val (code, body) = readHttpResponse(openConnection(extUrl))
                if (code == 200 && body.trim().startsWith("{")) {
                    val parsed = parseGameInfoJson(body, emptySet(), fallbackGameId = gameId)
                    if (parsed != null && parsed.achievements.isNotEmpty()) body else null
                } else null
            } catch (_: Exception) {
                null
            }
        }

        return if (preferWebApi) {
            tryWebApiExtended() ?: tryConnectPatch()
        } else {
            tryConnectPatch() ?: tryWebApiExtended()
        }
    }

    private fun buildVaultGameAchievementsInfo(
        context: Context,
        gameId: Long,
        console: ConsoleType,
        fallbackTitle: String,
        user: String,
        extraOnlineUnlocks: Set<Long> = emptySet()
    ): GameAchievementsInfo? {
        if (gameId <= 0L) return null
        val vaultAchievements = try { OfflineVaultManager.getAchievements(context, gameId) } catch (_: Exception) { emptyList() }
        if (vaultAchievements.isEmpty()) return null

        val vaultTitle = try { OfflineVaultManager.getGameTitle(context, gameId) } catch (_: Exception) { null }
            ?.takeIf { it.isNotBlank() } ?: fallbackTitle
        val offlineUnlocks = getOfflineUnlocks(context, gameId)
        val unlocksFile = getUnlocksCacheFile(context, gameId, user)
        val cachedOnlineUnlocks = if (user.isNotBlank()) loadCachedUnlocks(unlocksFile) else emptySet()
        val inMemoryUnlocks = if (activeGameId == gameId || activeGameId <= 0L) {
            synchronized(currentUnlockedIds) { currentUnlockedIds.toSet() }
        } else emptySet()
        val combinedUnlocks = offlineUnlocks + cachedOnlineUnlocks + extraOnlineUnlocks + inMemoryUnlocks

        val mappedAchievements = vaultAchievements.map { ach ->
            val unlocked = combinedUnlocks.contains(ach.achId)
            AchievementItem(
                id = ach.achId,
                title = ach.title,
                description = ach.description,
                points = ach.points,
                badgeName = ach.badgeName,
                isUnlocked = unlocked,
                dateUnlocked = if (unlocked) "Desbloqueado" else null,
                memAddr = ach.memAddr
            )
        }
        val unlockedCount = mappedAchievements.count { it.isUnlocked }
        val totalPoints = mappedAchievements.sumOf { it.points }
        val earnedPoints = mappedAchievements.filter { it.isUnlocked }.sumOf { it.points }

        return GameAchievementsInfo(
            gameId = gameId,
            gameTitle = vaultTitle,
            consoleName = console.displayName,
            totalAchievements = mappedAchievements.size,
            unlockedCount = unlockedCount,
            totalPoints = totalPoints,
            earnedPoints = earnedPoints,
            achievements = mappedAchievements
        )
    }

    fun fetchGameAchievements(
        context: Context,
        console: ConsoleType,
        gameTitle: String,
        uri: Uri?,
        customSearchQuery: String? = null,
        callback: (GameAchievementsInfo?) -> Unit
    ) {
        fetchGameAchievementsInternal(
            context = context,
            console = console,
            gameTitle = gameTitle,
            uri = uri,
            customSearchQuery = customSearchQuery,
            dispatchToMain = true,
            callback = callback
        )
    }

    private fun fetchGameAchievementsInternal(
        context: Context,
        console: ConsoleType,
        gameTitle: String,
        uri: Uri?,
        customSearchQuery: String? = null,
        dispatchToMain: Boolean = true,
        callback: (GameAchievementsInfo?) -> Unit
    ) {
        fun deliver(info: GameAchievementsInfo?) {
            if (dispatchToMain) {
                runOnMain { callback(info) }
            } else {
                callback(info)
            }
        }

        Thread {
            var deliveredAny = false
            try {
                val user = getUsername(context)
                val token = getToken(context)
                val hasAccount = user.isNotBlank() && token.isNotBlank()

                val cacheDir = File(context.filesDir, "ra_cache").apply { if (!exists()) mkdirs() }
                val queryTitle = customSearchQuery?.trim()?.ifBlank { null } ?: gameTitle
                val safeTitle = CartridgeManager.sanitizeKey(queryTitle)
                val cacheFile = File(cacheDir, "game_${console.id}_${safeTitle}.json")

                // A. Si el usuario ingresó un ID numérico directo (ej. "594" o "10075")
                val directNum = customSearchQuery?.trim()?.toLongOrNull()
                var gameId: Long = if (directNum != null && directNum > 0L) directNum else 0L

                // Calcular MD5 de la ROM una sola vez si no es búsqueda manual
                val md5 = if (uri != null && customSearchQuery.isNullOrBlank()) {
                    calculateRomMd5(context, uri, console)
                } else null

                // 1. RESOLUCIÓN EXACTA POR HASH MD5 PRIMERO (evita cruzar logros entre consolas como GBA vs SNES)
                var gameIdFromMd5 = false
                if (gameId <= 0L && !md5.isNullOrBlank()) {
                    val vaultMd5Id = try { OfflineVaultManager.findGameIdByMd5(context, md5) } catch (_: Exception) { 0L }
                    if (vaultMd5Id > 0L) {
                        gameId = vaultMd5Id
                        gameIdFromMd5 = true
                    } else if (hasAccount) {
                        val onlineHashId = queryOnlineGameIdByMd5(md5)
                        if (onlineHashId > 0L) {
                            gameId = onlineHashId
                            gameIdFromMd5 = true
                        }
                    }
                }

                // 2. Fallback offline por título estrictamente filtrado a la consola actual
                if (gameId <= 0L) {
                    gameId = resolveLocalVaultGameId(context, console, queryTitle, gameTitle, uri, md5)
                }

                Log.d("RA_DEBUG", "ROM MD5 calculado: $md5 -> GameID: $gameId (fromMd5=$gameIdFromMd5, console=${console.id})")

                // Si encontramos el juego en el SQLite Vault local, entregamos la lista de logros DE INMEDIATO
                val initialVaultInfo = buildVaultGameAchievementsInfo(context, gameId, console, queryTitle, user)
                if (initialVaultInfo != null) {
                    deliveredAny = true
                    deliver(initialVaultInfo)

                    // Si el usuario está en modo offline / sin cuenta, ya tiene su lista completa
                    if (!hasAccount) {
                        return@Thread
                    }

                    // Sincronizar unlocks SIEMPRE usando el mismo gameId del set cargado (jamás mezclar IDs de juegos distintos)
                    try {
                        val freshUnlocks = fetchOnlineUnlocksSet(user, token, gameId, isHardcore(context))
                        if (freshUnlocks != null) {
                            val validAchIds = initialVaultInfo.achievements.map { it.id }.toSet()
                            val filteredUnlocks = freshUnlocks.filter { it in validAchIds }.toSet()
                            saveCachedUnlocks(getUnlocksCacheFile(context, gameId, user), filteredUnlocks)
                            val updatedVaultInfo = buildVaultGameAchievementsInfo(
                                context = context,
                                gameId = gameId,
                                console = console,
                                fallbackTitle = queryTitle,
                                user = user,
                                extraOnlineUnlocks = filteredUnlocks
                            )
                            if (updatedVaultInfo != null) {
                                deliver(updatedVaultInfo)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Background online sync after vault load skipped: ${e.localizedMessage}")
                    }
                    return@Thread
                }

                // 2. Verificar si existe un caché JSON válido en disco (purgando JSONs de error antiguos)
                if (cacheFile.exists()) {
                    val cachedText = try { cacheFile.readText() } catch (_: Exception) { "" }
                    val previewInfo = parseGameInfoJson(cachedText, emptySet(), fallbackTitle = queryTitle, fallbackConsoleName = console.displayName)
                    if (previewInfo != null && previewInfo.achievements.isNotEmpty()) {
                        if (gameId <= 0L && previewInfo.gameId > 0L) {
                            gameId = previewInfo.gameId
                        }
                        val inMemoryUnlocks = if (activeGameId == previewInfo.gameId || activeGameId <= 0L) {
                            synchronized(currentUnlockedIds) { currentUnlockedIds.toSet() }
                        } else emptySet()
                        val combinedUnlocks = getOfflineUnlocks(context, previewInfo.gameId) +
                                (if (hasAccount) loadCachedUnlocks(getUnlocksCacheFile(context, previewInfo.gameId, user)) else emptySet()) +
                                inMemoryUnlocks
                        val validCachedInfo = parseGameInfoJson(
                            cachedText,
                            combinedUnlocks,
                            fallbackGameId = previewInfo.gameId,
                            fallbackTitle = queryTitle,
                            fallbackConsoleName = console.displayName
                        )
                        if (validCachedInfo != null) {
                            deliveredAny = true
                            deliver(validCachedInfo)
                            if (!hasAccount) {
                                return@Thread
                            }
                        }
                    } else {
                        // Eliminar archivo de caché corrupto (ej. {"Success":false})
                        try { cacheFile.delete() } catch (_: Exception) {}
                    }
                }

                // 3. Consultar GameID oficial por MD5 en línea (no requiere cuenta)
                if (gameId <= 0L && !md5.isNullOrBlank()) {
                    val onlineHashId = queryOnlineGameIdByMd5(md5)
                    if (onlineHashId > 0L) {
                        gameId = onlineHashId
                        // Verificar si el SQLite Vault local tiene logros bajo este GameID oficial
                        val vaultByOnlineId = buildVaultGameAchievementsInfo(context, gameId, console, queryTitle, user)
                        if (vaultByOnlineId != null) {
                            deliveredAny = true
                            deliver(vaultByOnlineId)
                            if (!hasAccount) return@Thread
                        }
                    }
                }

                if (gameId <= 0L && hasAccount) {
                    gameId = findGameIdInConsoleCatalog(context, console, queryTitle, user, token)
                    if (gameId > 0L) {
                        Log.i(TAG, "Matched official GameID via RA console catalog (${console.id}): $gameId")
                    }
                }

                if (gameId <= 0L) {
                    if (!deliveredAny) deliver(null)
                    return@Thread
                }

                // Verificar también caché por ID de juego (game_id_<id>.json) para modo offline/online
                val idCacheFile = File(cacheDir, "game_id_${gameId}.json")
                if (!deliveredAny && idCacheFile.exists()) {
                    val idCachedText = try { idCacheFile.readText() } catch (_: Exception) { "" }
                    val inMemoryUnlocks = if (activeGameId == gameId || activeGameId <= 0L) {
                        synchronized(currentUnlockedIds) { currentUnlockedIds.toSet() }
                    } else emptySet()
                    val combinedUnlocks = getOfflineUnlocks(context, gameId) +
                            (if (hasAccount) loadCachedUnlocks(getUnlocksCacheFile(context, gameId, user)) else emptySet()) +
                            inMemoryUnlocks
                    val idCachedInfo = parseGameInfoJson(
                        idCachedText,
                        combinedUnlocks,
                        fallbackGameId = gameId,
                        fallbackTitle = queryTitle,
                        fallbackConsoleName = console.displayName
                    )
                    if (idCachedInfo != null && idCachedInfo.achievements.isNotEmpty()) {
                        deliveredAny = true
                        deliver(idCachedInfo)
                        if (!hasAccount) return@Thread
                    } else {
                        try { idCacheFile.delete() } catch (_: Exception) {}
                    }
                }

                // Si no hay cuenta configurada, no podemos descargar parches nuevos autenticados
                if (!hasAccount) {
                    if (!deliveredAny) deliver(null)
                    return@Thread
                }

                // 4. Descargar metadatos y lista de logros de RetroAchievements (Connect API o Web API)
                val patchContent = fetchOnlineGameJson(context, user, token, gameId)
                if (patchContent == null) {
                    if (!deliveredAny) deliver(null)
                    return@Thread
                }

                // Guardar únicamente respuestas válidas en caché
                try {
                    cacheFile.writeText(patchContent)
                    idCacheFile.writeText(patchContent)
                } catch (_: Exception) {}

                // 5. Obtener lista de logros desbloqueados por el usuario
                val unlocksFile = getUnlocksCacheFile(context, gameId, user)
                val onlineUnlocks = fetchOnlineUnlocksSet(user, token, gameId, isHardcore(context))
                val unlockedIds = mutableSetOf<Long>()
                unlockedIds.addAll(getOfflineUnlocks(context, gameId))
                if (onlineUnlocks != null) {
                    saveCachedUnlocks(unlocksFile, onlineUnlocks)
                    unlockedIds.addAll(onlineUnlocks)
                } else {
                    unlockedIds.addAll(loadCachedUnlocks(unlocksFile))
                }

                val info = parseGameInfoJson(
                    patchContent,
                    unlockedIds,
                    fallbackGameId = gameId,
                    fallbackTitle = queryTitle,
                    fallbackConsoleName = console.displayName
                )
                if (info != null && info.achievements.isNotEmpty()) {
                    runCatching {
                        OfflineVaultManager.cacheGameAchievementSet(
                            context = context,
                            gameId = info.gameId,
                            consoleId = getRaConsoleId(console, uri, queryTitle),
                            title = info.gameTitle,
                            md5 = md5,
                            achievements = info.achievements
                        )
                    }
                }
                if (info != null || !deliveredAny) {
                    deliver(info)
                }
            } catch (e: Exception) {
                Log.e(TAG, "fetchGameAchievements error: ${e.localizedMessage}")
                if (!deliveredAny) {
                    deliver(null)
                }
            }
        }.start()
    }

    private fun parseGameInfoJson(
        jsonStr: String,
        unlockedIds: Set<Long>,
        fallbackGameId: Long = 0L,
        fallbackTitle: String = "Juego Retro",
        fallbackConsoleName: String = ""
    ): GameAchievementsInfo? {
        if (jsonStr.isBlank()) return null
        return try {
            val root = JSONObject(jsonStr)
            if (root.has("Success") && !root.optBoolean("Success", true)) {
                return null
            }
            val patchData = root.optJSONObject("PatchData") ?: root
            val gameId = patchData.optLong(
                "ID",
                patchData.optLong("GameID", patchData.optLong("id", fallbackGameId))
            )
            val title = patchData.optString("Title", patchData.optString("title", fallbackTitle))
                .ifBlank { fallbackTitle }
            val consoleName = patchData.optString("ConsoleName", patchData.optString("consoleName", fallbackConsoleName))
                .ifBlank { fallbackConsoleName }

            val list = mutableListOf<AchievementItem>()
            var totalPts = 0
            var earnedPts = 0
            var unlockedCount = 0

            val achArray = patchData.optJSONArray("Achievements") ?: patchData.optJSONArray("achievements")
            val achObj = patchData.optJSONObject("Achievements") ?: patchData.optJSONObject("achievements")

            if (achArray != null) {
                for (i in 0 until achArray.length()) {
                    val a = achArray.optJSONObject(i) ?: continue
                    val id = a.optLong("ID", a.optLong("id", 0L))
                    if (id <= 0L) continue
                    val aTitle = a.optString("Title", a.optString("title", "Logro"))
                    val desc = a.optString("Description", a.optString("description", ""))
                    val pts = a.optInt("Points", a.optInt("points", 0))
                    val badge = a.optString("BadgeName", a.optString("badgeName", "")).removeSuffix(".png")
                    val memAddr = a.optString("MemAddr", a.optString("memAddr", ""))
                    val dateEarned = a.optString("DateEarnedHardcore", a.optString("dateEarnedHardcore", ""))
                        .ifBlank { a.optString("DateEarned", a.optString("dateEarned", "")) }
                        .takeIf { it.isNotBlank() && it != "null" }
                    val isUnlocked = unlockedIds.contains(id) || dateEarned != null

                    totalPts += pts
                    if (isUnlocked) {
                        earnedPts += pts
                        unlockedCount++
                    }

                    list.add(
                        AchievementItem(
                            id = id,
                            title = aTitle,
                            description = desc,
                            points = pts,
                            badgeName = badge,
                            isUnlocked = isUnlocked,
                            dateUnlocked = dateEarned,
                            memAddr = memAddr
                        )
                    )
                }
            } else if (achObj != null) {
                val keys = achObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val a = achObj.optJSONObject(key) ?: continue
                    val id = a.optLong("ID", a.optLong("id", key.toLongOrNull() ?: 0L))
                    if (id <= 0L) continue
                    val aTitle = a.optString("Title", a.optString("title", "Logro"))
                    val desc = a.optString("Description", a.optString("description", ""))
                    val pts = a.optInt("Points", a.optInt("points", 0))
                    val badge = a.optString("BadgeName", a.optString("badgeName", "")).removeSuffix(".png")
                    val memAddr = a.optString("MemAddr", a.optString("memAddr", ""))
                    val dateEarned = a.optString("DateEarnedHardcore", a.optString("dateEarnedHardcore", ""))
                        .ifBlank { a.optString("DateEarned", a.optString("dateEarned", "")) }
                        .takeIf { it.isNotBlank() && it != "null" }
                    val isUnlocked = unlockedIds.contains(id) || dateEarned != null

                    totalPts += pts
                    if (isUnlocked) {
                        earnedPts += pts
                        unlockedCount++
                    }

                    list.add(
                        AchievementItem(
                            id = id,
                            title = aTitle,
                            description = desc,
                            points = pts,
                            badgeName = badge,
                            isUnlocked = isUnlocked,
                            dateUnlocked = dateEarned,
                            memAddr = memAddr
                        )
                    )
                }
            }

            if (gameId <= 0L && list.isEmpty()) {
                return null
            }

            GameAchievementsInfo(
                gameId = gameId,
                gameTitle = title,
                consoleName = consoleName,
                totalAchievements = list.size,
                unlockedCount = unlockedCount,
                totalPoints = totalPts,
                earnedPoints = earnedPts,
                achievements = list
            )
        } catch (e: Exception) {
            Log.e(TAG, "parseGameInfoJson error: ${e.localizedMessage}")
            null
        }
    }

    private var defaultUnlockedBadge: Bitmap? = null
    private var defaultLockedBadge: Bitmap? = null

    fun getDefaultBadgeBitmap(isUnlocked: Boolean): Bitmap {
        val cached = if (isUnlocked) defaultUnlockedBadge else defaultLockedBadge
        if (cached != null && !cached.isRecycled) return cached

        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }

        val r = size * 0.44f
        val cx = size * 0.5f
        val cy = size * 0.5f
        if (isUnlocked) {
            bgPaint.color = Color.rgb(255, 193, 7) // Dorado brillante
            strokePaint.color = Color.rgb(255, 235, 150)
        } else {
            bgPaint.color = Color.rgb(40, 48, 60) // Gris oscuro elegante
            strokePaint.color = Color.rgb(80, 92, 108)
        }
        canvas.drawCircle(cx, cy, r, bgPaint)
        canvas.drawCircle(cx, cy, r, strokePaint)

        // Trofeo pixel-art 16x16
        val pixelPaint = Paint().apply {
            color = if (isUnlocked) Color.rgb(38, 26, 8) else Color.rgb(120, 132, 148)
            style = Paint.Style.FILL
        }
        val rows = com.superfrank.pocketbuddy.TamaSpriteCatalog.SPRITE_TROPHY_CUP
        val trophySize = r * 1.35f
        val startX = cx - trophySize * 0.5f
        val startY = cy - trophySize * 0.48f
        val pixelSize = trophySize / 16f
        for (y in 0 until 16) {
            val row = rows[y]
            for (x in 0 until 16) {
                if (((row shr (15 - x)) and 1) != 0) {
                    canvas.drawRect(
                        startX + x * pixelSize,
                        startY + y * pixelSize,
                        startX + (x + 1) * pixelSize,
                        startY + (y + 1) * pixelSize,
                        pixelPaint
                    )
                }
            }
        }
        if (isUnlocked) defaultUnlockedBadge = bmp else defaultLockedBadge = bmp
        return bmp
    }

    fun getBadgeBitmap(context: Context, badgeName: String, isUnlocked: Boolean): Bitmap? {
        val cleanBadge = badgeName.trim().removeSuffix(".png").removeSuffix("_lock")
        if (cleanBadge.isBlank()) return null
        val cacheKey = "${cleanBadge}_$isUnlocked"
        badgeCache.get(cacheKey)?.let { return it }

        val badgeDir = File(context.filesDir, "ra_badges").apply { if (!exists()) mkdirs() }
        val filename = if (isUnlocked) "${cleanBadge}.png" else "${cleanBadge}_lock.png"
        val badgeFile = File(badgeDir, filename)

        if (badgeFile.exists() && badgeFile.length() > 0) {
            val bmp = BitmapFactory.decodeFile(badgeFile.absolutePath)
            if (bmp != null) {
                badgeCache.put(cacheKey, bmp)
                return bmp
            }
        }

        return try {
            val urlSuffix = if (isUnlocked) "$cleanBadge.png" else "${cleanBadge}_lock.png"
            val urlStr = "https://media.retroachievements.org/Badge/$urlSuffix"
            val conn = openConnection(urlStr)
            if (conn.responseCode == 200) {
                conn.inputStream.use { input ->
                    FileOutputStream(badgeFile).use { output ->
                        input.copyTo(output)
                    }
                }
                val bmp = BitmapFactory.decodeFile(badgeFile.absolutePath)
                if (bmp != null) {
                    badgeCache.put(cacheKey, bmp)
                }
                bmp
            } else null
        } catch (_: Exception) {
            null
        }
    }

    var onAchievementUnlockedListener: ((title: String, points: Int) -> Unit)? = null

    private var activeSessionThread: Thread? = null
    @Volatile
    private var isSessionRunning = false
    @Volatile
    private var activeGameId = 0L

    fun getActiveGameId(): Long = activeGameId
    private val currentUnlockedIds = mutableSetOf<Long>()

    /**
     * Inicia una sesión activa para el juego en ejecución:
     * Carga sus logros y verifica en segundo plano si se desbloquea algún logro nuevo
     * para notificarlo de inmediato a la mascota virtual Mybot.
     */
    fun startActiveGameSession(context: Context, console: ConsoleType, gameTitle: String, uri: Uri?) {
        stopActiveGameSession()

        isSessionRunning = true
        activeSessionThread = Thread {
            try {
                var latestInfo: GameAchievementsInfo? = null
                val latch = java.util.concurrent.CountDownLatch(1)
                fetchGameAchievementsInternal(
                    context = context,
                    console = console,
                    gameTitle = gameTitle,
                    uri = uri,
                    dispatchToMain = false
                ) { info ->
                    if (info != null && info.achievements.isNotEmpty()) {
                        latestInfo = info
                        synchronized(currentUnlockedIds) {
                            info.achievements.filter { it.isUnlocked }.forEach { currentUnlockedIds.add(it.id) }
                        }
                    }
                    latch.countDown()
                }
                latch.await(10, java.util.concurrent.TimeUnit.SECONDS)

                val info = latestInfo ?: return@Thread
                if (info.gameId <= 0L || info.achievements.isEmpty()) return@Thread

                activeGameId = info.gameId
                // Pocket Buddy v3: silencioso, solo celebra logros visualmente.
                Log.i(TAG, "Started active RetroAchievements session for GameID: ${info.gameId} (${info.achievements.size} achievements)")
                synchronized(currentUnlockedIds) {
                    currentUnlockedIds.clear()
                    info.achievements.filter { it.isUnlocked }.forEach { currentUnlockedIds.add(it.id) }
                }

                // Inicializar evaluador de memoria RAM en vivo (solo cores Libretro; 3DS corre aislado en Azahar RF)
                if (console != ConsoleType.N3DS) {
                    AchievementEvaluator.loadSessionAchievements(activeGameId, info.achievements)
                    AchievementEvaluator.onAchievementTriggered = { achId, achTitle, achPoints ->
                        val curGameId = activeGameId
                        if (curGameId > 0L && achTitle.isNotBlank()) {
                            unlockAchievementOffline(context, curGameId, achId)
                            synchronized(currentUnlockedIds) {
                                currentUnlockedIds.add(achId)
                            }
                            runOnMain {
                                onAchievementUnlockedListener?.invoke(achTitle, achPoints)
                            }
                            if (isConfigured(context)) {
                                awardOnlineAchievement(context, curGameId, achId)
                            }
                        }
                    }
                } else {
                    AchievementEvaluator.stopSession()
                }

                if (!isConfigured(context)) {
                    return@Thread
                }

                val user = getUsername(context)
                val unlocksFile = getUnlocksCacheFile(context, activeGameId, user)

                // Polling reactivo en segundo plano mientras dure la sesión de juego
                var isFirstCheck = true
                while (isSessionRunning && activeGameId > 0L) {
                    Thread.sleep(if (isFirstCheck) 2_500L else 4_500L)
                    val silentInitialSync = isFirstCheck
                    isFirstCheck = false
                    if (!isSessionRunning || !isConfigured(context)) break

                    val curUser = getUsername(context)
                    val curToken = getToken(context)
                    if (curUser.isBlank() || curToken.isBlank()) break

                    val freshSet = fetchOnlineUnlocksSet(curUser, curToken, activeGameId, isHardcore(context))
                    if (freshSet != null) {
                        var anyNew = false
                        val currentAchList = latestInfo?.achievements ?: info.achievements
                        for (id in freshSet) {
                            val item = currentAchList.find { it.id == id }
                            // Jamás mostrar alertas fantasma con números sin logro válido en la lista del juego
                            if (item == null || item.title.isBlank()) continue
                            val wasNew: Boolean
                            synchronized(currentUnlockedIds) {
                                wasNew = currentUnlockedIds.add(id)
                            }
                            if (wasNew) {
                                anyNew = true
                                if (!silentInitialSync) {
                                    runOnMain {
                                        onAchievementUnlockedListener?.invoke(item.title, item.points)
                                    }
                                }
                            }
                        }
                        if (anyNew) {
                            synchronized(currentUnlockedIds) {
                                saveCachedUnlocks(unlocksFile, currentUnlockedIds)
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                Log.w(TAG, "Active session error: ${e.localizedMessage}")
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    fun stopActiveGameSession() {
        isSessionRunning = false
        activeSessionThread?.interrupt()
        activeSessionThread = null
        activeGameId = 0L
        AchievementEvaluator.stopSession()
    }

    private fun awardOnlineAchievement(context: Context, gameId: Long, achId: Long) {
        val user = getUsername(context)
        val token = getToken(context)
        if (user.isBlank() || token.isBlank()) return

        Thread {
            try {
                val isHard = if (isHardcore(context)) 1 else 0
                val encodedUser = URLEncoder.encode(user, "UTF-8")
                val encodedToken = URLEncoder.encode(token, "UTF-8")
                val postBody = "r=awardachievement&u=$encodedUser&t=$encodedToken&a=$achId&h=$isHard"
                val (code, resp) = readHttpResponse(openConnection("$BASE_URL/dorequest.php", postBody = postBody))
                if (code == 200) {
                    Log.i(TAG, "Online award response for AchID $achId (Game $gameId): $resp")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error awarding online achievement: ${e.message}")
            }
        }.start()
    }

    /**
     * Scrapea en segundo plano todos los juegos de una consola:
     * Calcula sus hashes MD5, busca su GameID en RetroAchievements o Vault local y guarda
     * localmente la lista de logros de cada juego encontrado.
     */
    fun scrapeConsoleAchievements(
        context: Context,
        console: ConsoleType,
        games: List<GameCartridge>,
        onProgress: (current: Int, total: Int, currentTitle: String) -> Unit,
        onComplete: (foundCount: Int, totalCount: Int) -> Unit
    ) {
        Thread {
            val user = getUsername(context)
            val token = getToken(context)
            val hasAccount = user.isNotBlank() && token.isNotBlank()
            val cacheDir = File(context.filesDir, "ra_cache").apply { if (!exists()) mkdirs() }
            var foundCount = 0

            for ((index, game) in games.withIndex()) {
                val title = game.title
                val safeTitle = CartridgeManager.sanitizeKey(title)
                val cacheFile = File(cacheDir, "game_${console.id}_${safeTitle}.json")

                runOnMain { onProgress(index + 1, games.size, title) }

                if (cacheFile.exists() && cacheFile.length() > 50) {
                    val cachedValid = try {
                        parseGameInfoJson(cacheFile.readText(), emptySet())?.achievements?.isNotEmpty() == true
                    } catch (_: Exception) { false }
                    if (cachedValid) {
                        foundCount++
                        continue
                    } else {
                        try { cacheFile.delete() } catch (_: Exception) {}
                    }
                }

                try {
                    val uri = Uri.parse(game.uriString)
                    val md5 = calculateRomMd5(context, uri, console)
                    var gameId = resolveLocalVaultGameId(context, console, title, title, uri, md5)

                    if (gameId > 0L) {
                        val vaultAchs = try { OfflineVaultManager.getAchievements(context, gameId) } catch (_: Exception) { emptyList() }
                        if (vaultAchs.isNotEmpty()) {
                            foundCount++
                            continue
                        }
                    }

                    if (gameId <= 0L && !md5.isNullOrBlank()) {
                        gameId = queryOnlineGameIdByMd5(md5)
                    }

                    if (gameId > 0L && hasAccount) {
                        val patchContent = fetchOnlineGameJson(context, user, token, gameId)
                        if (patchContent != null) {
                            cacheFile.writeText(patchContent)
                            File(cacheDir, "game_id_${gameId}.json").writeText(patchContent)
                            foundCount++
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Scrape error on $title: ${e.localizedMessage}")
                }

                try { Thread.sleep(80L) } catch (_: Throwable) {}
            }

            runOnMain { onComplete(foundCount, games.size) }
        }.apply {
            isDaemon = true
            start()
        }
    }
}