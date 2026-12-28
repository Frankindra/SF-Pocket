package com.retrosnes.emulator.pkvault

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import com.retrosnes.emulator.library.CartridgeManager
import com.retrosnes.emulator.library.ConsoleType
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * PkRomIconRenderer: Renderizador de badges y sprites para PK-Vault.
 * 100% legal y libre de copyright pre-empaquetado:
 * 1. Extrae en caliente (on-the-fly) los sprites oficiales 32x32 4bpp y sus paletas BGR555 reales
 *    desde cualquier ROM de GBA (Rojo Fuego, Verde Hoja, Esmeralda, Rubí, Zafiro) que el usuario posea.
 * 2. Verifica con precisión matemática el inicio exacto (índice 0) de gMonIconTable mediante la
 *    frontera invariante de los 25 slots reservados 252..276 (p251 != p252 == p276 != p277) y
 *    extrae las paletas BGR555 directamente desde los punteros de gMonIconPaletteTable (tags 0xDAC0..0xDAC2).
 * 3. Guarda los sprites extraídos en cacheDir/pkvault_sprites y notifica a la UI en el hilo principal.
 */
object PkRomIconRenderer {

    private const val TAG = "PkRomIconRenderer"
    private const val CLEAN_CACHE_FLAG = "pkvault_clean_v8.flag"
    private const val POKE_ICON_BASE_PAL_TAG = 0xDAC0

    private val memoryCache = object : LruCache<String, Bitmap>(250) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.byteCount / 1024
        }
    }

    @Volatile
    private var isExtractionRunning = false

    @Volatile
    private var hasAttemptedExtractionThisSession = false

    fun resetExtractionSession() {
        hasAttemptedExtractionThisSession = false
    }

    @Volatile
    private var onSpritesExtractedListener: (() -> Unit)? = null

    fun setOnSpritesExtractedListener(listener: (() -> Unit)?) {
        onSpritesExtractedListener = listener
    }

    // Offsets canónicos verificados para gMonIconTable (siempre pasan por verifyIconTable con frontera exacta 252..276)
    private val KNOWN_ICON_TABLES = mapOf(
        "BPRE" to intArrayOf(0x3D37A0, 0x3D3810), // FireRed (EN v1.0 / v1.1)
        "BPGE" to intArrayOf(0x3D35DC, 0x3D364C), // LeafGreen (EN v1.0 / v1.1)
        "BPRF" to intArrayOf(0x3CD620),           // Rouge Feu (FR)
        "BPGF" to intArrayOf(0x3CD45C),           // Vert Feuille (FR)
        "BPRI" to intArrayOf(0x3CC2B0),           // Rosso Fuoco (IT)
        "BPGI" to intArrayOf(0x3CC0EC),           // Verde Foglia (IT)
        "BPRD" to intArrayOf(0x3CD3F0),           // Feuerrot (DE)
        "BPGD" to intArrayOf(0x3CD22C),           // Blattgrün (DE)
        "BPEE" to intArrayOf(0x57BCA8),           // Emerald (EN)
        "BPEI" to intArrayOf(0x57838C),           // Smeraldo (IT)
        "BPEF" to intArrayOf(0x57FFE0),           // Émeraude (FR)
        "BPED" to intArrayOf(0x58B4D4),           // Smaragd (DE)
        "AXVE" to intArrayOf(0x3BBD20, 0x3BBD3C), // Ruby (EN)
        "AXPE" to intArrayOf(0x3BBD78, 0x3BBD94)  // Sapphire (EN)
    )

    // Paletas oficiales de respaldo de 16 colores (gMonIconPalettes 0, 1 y 2 de GBA)
    private val FALLBACK_ICON_PALETTES = arrayOf(
        // Paleta 0 (Rojos / Naranjas / Rosas / Grises)
        intArrayOf(
            Color.TRANSPARENT, Color.rgb(32, 32, 32), Color.rgb(248, 248, 248), Color.rgb(208, 208, 200),
            Color.rgb(160, 160, 152), Color.rgb(248, 168, 120), Color.rgb(240, 96, 72), Color.rgb(184, 48, 40),
            Color.rgb(248, 224, 104), Color.rgb(224, 168, 56), Color.rgb(160, 112, 40), Color.rgb(248, 176, 208),
            Color.rgb(224, 112, 168), Color.rgb(168, 64, 120), Color.rgb(112, 96, 112), Color.rgb(64, 56, 64)
        ),
        // Paleta 1 (Verdes / Amarillos / Marrones)
        intArrayOf(
            Color.TRANSPARENT, Color.rgb(32, 32, 32), Color.rgb(248, 248, 248), Color.rgb(208, 208, 192),
            Color.rgb(152, 152, 136), Color.rgb(176, 240, 112), Color.rgb(104, 192, 64), Color.rgb(56, 128, 40),
            Color.rgb(248, 232, 112), Color.rgb(224, 176, 64), Color.rgb(168, 120, 48), Color.rgb(216, 176, 128),
            Color.rgb(168, 120, 80), Color.rgb(120, 80, 48), Color.rgb(88, 136, 120), Color.rgb(48, 88, 72)
        ),
        // Paleta 2 (Azules / Morados / Cian / Grises)
        intArrayOf(
            Color.TRANSPARENT, Color.rgb(32, 32, 32), Color.rgb(248, 248, 248), Color.rgb(200, 208, 216),
            Color.rgb(144, 152, 168), Color.rgb(136, 200, 248), Color.rgb(72, 136, 224), Color.rgb(40, 80, 160),
            Color.rgb(248, 224, 104), Color.rgb(208, 160, 56), Color.rgb(208, 152, 240), Color.rgb(160, 96, 200),
            Color.rgb(112, 56, 144), Color.rgb(136, 224, 216), Color.rgb(72, 168, 168), Color.rgb(56, 104, 112)
        )
    )

    fun getOrRenderBadge(context: Context, monster: UniversalMonster, sizeDp: Int = 80): Bitmap {
        ensureCleanCache(context)

        val density = context.resources.displayMetrics.density
        val sizePx = (sizeDp * density).toInt().coerceAtLeast(64)

        val spritesDir = File(context.cacheDir, "pkvault_sprites")
        val spriteFile = File(spritesDir, "mon_${monster.nationalDex}.png")
        val hasExtractedSprite = spriteFile.exists() && spriteFile.length() > 80

        val cacheKey = "pk_${monster.nationalDex}_${if (monster.isShiny) "s" else "n"}_${monster.level}_${sizeDp}_${if (hasExtractedSprite) "rom" else "proc"}"
        memoryCache.get(cacheKey)?.let { return it }

        // 1. Si ya existe el sprite oficial extraído en disco, renderizarlo con nitidez Nearest-Neighbor
        if (hasExtractedSprite) {
            val spriteBmp = BitmapFactory.decodeFile(spriteFile.absolutePath)
            if (spriteBmp != null) {
                val framed = renderSpriteBadge(spriteBmp, monster, sizePx)
                memoryCache.put(cacheKey, framed)
                return framed
            }
        }

        // 2. Si no se ha extraído aún, lanzar extracción en segundo plano desde las ROMs disponibles
        triggerBackgroundExtraction(context)

        // 3. Mientras termina la extracción, mostrar el badge procedural
        val procedural = renderProceduralBadge(monster, sizePx)
        memoryCache.put(cacheKey, procedural)
        return procedural
    }

    private fun ensureCleanCache(context: Context) {
        val flagFile = File(context.cacheDir, CLEAN_CACHE_FLAG)
        if (!flagFile.exists()) {
            try {
                val spritesDir = File(context.cacheDir, "pkvault_sprites")
                if (spritesDir.exists()) {
                    spritesDir.listFiles()?.forEach { it.delete() }
                }
                // Eliminar flags de versiones anteriores
                context.cacheDir.listFiles()?.forEach { f ->
                    if (f.name.startsWith("pkvault_clean_") && f.name != CLEAN_CACHE_FLAG) {
                        f.delete()
                    }
                }
                flagFile.createNewFile()
                memoryCache.evictAll()
                hasAttemptedExtractionThisSession = false
            } catch (_: Exception) {}
        }
    }

    private fun renderSpriteBadge(sprite: Bitmap, monster: UniversalMonster, size: Int): Bitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val type = estimateType(monster.nationalDex)
        val colors = TYPE_COLORS[type] ?: Pair(Color.rgb(40, 40, 45), Color.rgb(20, 20, 25))

        // Fondo degradado por tipo elemental
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, size.toFloat(), colors.first, colors.second, Shader.TileMode.CLAMP)
        }
        val cardRect = RectF(2f, 2f, size - 2f, size - 2f)
        canvas.drawRoundRect(cardRect, 8f, 8f, bgPaint)

        // Borde retro
        val borderPaint = Paint().apply {
            color = if (monster.isShiny) Color.rgb(255, 215, 0) else Color.rgb(25, 25, 30)
            style = Paint.Style.STROKE
            strokeWidth = if (monster.isShiny) 3.5f else 2.5f
        }
        canvas.drawRoundRect(cardRect, 8f, 8f, borderPaint)

        // Dibujar el Sprite oficial centrado y escalado con filtro Nearest-Neighbor (nítido pixel-art)
        val spritePaint = Paint().apply {
            isFilterBitmap = false
            isDither = false
        }
        val spriteTargetSize = (size * 0.78f).toInt()
        val yOffset = (size * 0.04f).toInt()
        val destRect = Rect(
            (size - spriteTargetSize) / 2,
            (size - spriteTargetSize) / 2 + yOffset,
            (size + spriteTargetSize) / 2,
            (size + spriteTargetSize) / 2 + yOffset
        )
        canvas.drawBitmap(sprite, null, destRect, spritePaint)

        // Número de Dex (#010)
        val dexPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.MONOSPACE
            textSize = size * 0.14f
            isFakeBoldText = true
            setShadowLayer(2.5f, 1f, 1f, Color.BLACK)
        }
        val dexStr = "#" + monster.nationalDex.toString().padStart(3, '0')
        canvas.drawText(dexStr, size * 0.08f, size * 0.19f, dexPaint)

        // Nivel (Lv5)
        val lvlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(240, 240, 240)
            typeface = Typeface.MONOSPACE
            textSize = size * 0.135f
            textAlign = Paint.Align.RIGHT
            setShadowLayer(2.5f, 1f, 1f, Color.BLACK)
        }
        canvas.drawText("Lv${monster.level}", size * 0.92f, size * 0.19f, lvlPaint)

        // Indicador de Shiny (estrella vectorial pura de 5 puntas sin glifos de texto)
        if (monster.isShiny) {
            drawVectorStar(canvas, size - (size * 0.14f), size - (size * 0.14f), size * 0.09f)
        }

        return out
    }

    private fun drawVectorStar(canvas: Canvas, cx: Float, cy: Float, outerRadius: Float) {
        val innerRadius = outerRadius * 0.42f
        val path = Path()
        for (i in 0 until 10) {
            val angleDeg = -90.0 + (i * 36.0)
            val angleRad = Math.toRadians(angleDeg)
            val r = if (i % 2 == 0) outerRadius else innerRadius
            val x = cx + (r * Math.cos(angleRad)).toFloat()
            val y = cy + (r * Math.sin(angleRad)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 215, 0)
            style = Paint.Style.FILL
            setShadowLayer(3f, 0f, 0f, Color.rgb(200, 90, 0))
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(180, 110, 0)
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
        }
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)
    }

    private val attemptedActiveUris = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Extrae sprites ÚNICAMENTE desde la ROM actualmente abierta por el usuario,
     * evitando escanear toda la biblioteca al abrir PK-Vault.
     */
    fun triggerActiveGameExtraction(
        context: Context,
        console: ConsoleType?,
        romUri: Uri?,
        romTitle: String?
    ) {
        if (console == null || romUri == null) return
        if (console != ConsoleType.N3DS && console != ConsoleType.NDS && console != ConsoleType.GBA) return
        ensureCleanCache(context)
        if (isExtractionRunning) return

        val spritesDir = File(context.cacheDir, "pkvault_sprites").apply { if (!exists()) mkdirs() }
        val alreadyComplete = when (console) {
            ConsoleType.N3DS -> File(spritesDir, "mon_807.png").exists()
            ConsoleType.NDS -> File(spritesDir, "mon_649.png").exists() && File(spritesDir, "mon_493.png").exists()
            ConsoleType.GBA -> File(spritesDir, "mon_386.png").exists() && File(spritesDir, "mon_1.png").exists()
            else -> true
        }
        if (alreadyComplete) return

        val uriKey = "${console.id}:$romUri"
        if (!attemptedActiveUris.add(uriKey)) return

        isExtractionRunning = true
        val appContext = context.applicationContext
        Thread({
            try {
                var extractedAny = false
                when (console) {
                    ConsoleType.N3DS -> {
                        val cachedCia = com.retrosnes.emulator.core.AzaharRfEngine.getCachedCiaAppPath(appContext, romUri)
                        val res = try {
                            Pk3dsIconExtractor.extractFromUriOrFile(appContext, romUri, cachedCia, spritesDir)
                        } catch (t: Throwable) {
                            Log.w(TAG, "Active 3DS icon extraction failed for $romTitle: ${t.message}")
                            null
                        }
                        if (res != null && res.savedCount > 0) {
                            extractedAny = true
                            Log.i(TAG, "Extracted ${res.savedCount} 3DS icons (${res.totalPresent}/${res.maxDex}) from active game $romTitle")
                        }
                    }
                    ConsoleType.NDS -> {
                        val res = runCatching { extractSpritesFromNdsUri(appContext, romUri, spritesDir) }.getOrNull()
                        if (res != null && res.first > 0) {
                            extractedAny = true
                            Log.i(TAG, "Extracted ${res.first} NDS icons (1..${res.second}) from active game $romTitle")
                        }
                    }
                    ConsoleType.GBA -> {
                        val bytes = readBytesFromUriOrFile(appContext, romUri)
                        if (bytes != null) {
                            val (romBytes, _) = extractRomBytes(bytes, romTitle ?: "game.gba")
                            if (romBytes.size >= 0x400000 && isLikelyGbaRom(romBytes)) {
                                val count = extractSpritesFromGbaRom(appContext, romBytes)
                                if (count > 0) {
                                    extractedAny = true
                                    Log.i(TAG, "Extracted $count GBA icons from active game $romTitle")
                                }
                            }
                        }
                    }
                    else -> {}
                }
                if (extractedAny) {
                    memoryCache.evictAll()
                    Handler(Looper.getMainLooper()).post {
                        onSpritesExtractedListener?.invoke()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error during active-game PK-Vault sprite extraction: ${e.message}")
            } finally {
                isExtractionRunning = false
            }
        }, "PKVault-ActiveSpriteExtractor").start()
    }

    fun triggerBackgroundExtraction(context: Context) {
        ensureCleanCache(context)
        if (isExtractionRunning || hasAttemptedExtractionThisSession) return
        val spritesDir = File(context.cacheDir, "pkvault_sprites").apply { if (!exists()) mkdirs() }
        val hasGbaSprites = File(spritesDir, "mon_1.png").exists() &&
            File(spritesDir, "mon_10.png").exists() &&
            File(spritesDir, "mon_237.png").exists() &&
            File(spritesDir, "mon_386.png").exists()
        val hasGen4Sprites = File(spritesDir, "mon_387.png").exists() && File(spritesDir, "mon_493.png").exists()
        val hasGen5Sprites = File(spritesDir, "mon_494.png").exists() && File(spritesDir, "mon_649.png").exists()
        val hasGen7Sprites = File(spritesDir, "mon_807.png").exists()

        if (hasGbaSprites && hasGen4Sprites && hasGen5Sprites && hasGen7Sprites) {
            return
        }

        hasAttemptedExtractionThisSession = true
        isExtractionRunning = true
        val appContext = context.applicationContext
        Thread({
            try {
                var extractedAny = false
                val games = CartridgeManager.getSavedGames(appContext)

                // 0. Extract 3DS icons on-the-fly via random-access FileChannel (USUM #1..807 -> SM #1..802 -> ORAS/XY #1..721)
                if (!hasGen7Sprites) {
                    val n3dsGames = games.filter { it.console == ConsoleType.N3DS }
                        .sortedByDescending { g ->
                            val t = g.title.lowercase()
                            when {
                                t.contains("ultra") -> 4
                                t.contains("sun") || t.contains("moon") || t.contains("sol") || t.contains("luna") -> 3
                                t.contains("omega") || t.contains("alpha") || t.contains("rub") || t.contains("zaf") || t.contains("sapph") -> 2
                                t.contains("pokemon x") || t.contains("pokemon y") || t.contains("pokémon x") || t.contains("pokémon y") -> 1
                                else -> 0
                            }
                        }
                    Log.i(TAG, "Scanning ${n3dsGames.size} N3DS games for Gen 6-7 Pokémon icons")
                    for (g in n3dsGames) {
                        if (File(spritesDir, "mon_807.png").exists()) break
                        val uri = try { Uri.parse(g.uriString) } catch (_: Exception) { continue }
                        val cachedCia = com.retrosnes.emulator.core.AzaharRfEngine.getCachedCiaAppPath(appContext, uri)
                        val res = try {
                            Pk3dsIconExtractor.extractFromUriOrFile(appContext, uri, cachedCia, spritesDir)
                        } catch (t: Throwable) {
                            Log.w(TAG, "3DS icon extraction failed for ${g.title}: ${t.message}", t)
                            null
                        } ?: continue
                        if (res.savedCount > 0) {
                            extractedAny = true
                            Log.i(TAG, "Extracted ${res.savedCount} 3DS icons (${res.totalPresent}/${res.maxDex}) from ${g.title} (${res.matchedPath})")
                        }
                    }
                }

                // 1. Extract NDS icons on-the-fly via random-access FileChannel (Gen 5 #1..649 first, then Gen 4 #1..493)
                if (!hasGen5Sprites || !hasGen4Sprites) {
                    val ndsGames = games.filter { it.console == ConsoleType.NDS }
                        .sortedByDescending { g ->
                            val t = g.title.lowercase()
                            when {
                                t.contains("black") || t.contains("white") || t.contains("negro") || t.contains("blanco") -> 3
                                t.contains("heart") || t.contains("soul") || t.contains("platinum") || t.contains("platino") -> 2
                                t.contains("diamond") || t.contains("pearl") || t.contains("diamante") || t.contains("perla") -> 1
                                else -> 0
                            }
                        }
                    var ndsMaxDone = if (hasGen5Sprites) 649 else if (hasGen4Sprites) 493 else 0
                    for (g in ndsGames) {
                        if (ndsMaxDone >= 649) break
                        val uri = try { Uri.parse(g.uriString) } catch (_: Exception) { continue }
                        val res = runCatching { extractSpritesFromNdsUri(appContext, uri, spritesDir) }.getOrNull() ?: continue
                        val (count, maxDex) = res
                        if (count > 0) {
                            extractedAny = true
                            val hasTargetCap = File(spritesDir, "mon_$maxDex.png").exists() &&
                                (maxDex < 493 || File(spritesDir, "mon_493.png").exists())
                            if (hasTargetCap && maxDex > ndsMaxDone) {
                                ndsMaxDone = maxDex
                            }
                            Log.i(TAG, "Extracted $count NDS icons (1..$maxDex, capOk=$hasTargetCap) from ${g.title}")
                        }
                    }
                }

                // 2. Fallback / supplement GBA icons (#1..386) from user GBA ROMs
                if (!File(spritesDir, "mon_386.png").exists()) {
                    var extractedGba = 0
                    for (g in games) {
                        if (g.console != ConsoleType.GBA) continue
                        val uri = try { Uri.parse(g.uriString) } catch (_: Exception) { continue }
                        val bytes = readBytesFromUriOrFile(appContext, uri) ?: continue
                        val (romBytes, _) = extractRomBytes(bytes, g.title)
                        if (romBytes.size >= 0x400000 && isLikelyGbaRom(romBytes)) {
                            val count = extractSpritesFromGbaRom(appContext, romBytes)
                            if (count > 0) {
                                extractedGba = count
                                extractedAny = true
                                Log.i(TAG, "Extracted $count official GBA icons from ROM: ${g.title}")
                                break
                            }
                        }
                    }

                    if (extractedGba == 0) {
                        val candidateDirs = listOfNotNull(
                            appContext.filesDir,
                            appContext.getExternalFilesDir(null),
                            CartridgeManager.getSavesDir(appContext).parentFile
                        )
                        for (dir in candidateDirs) {
                            if (extractedGba > 0) break
                            val romFiles = findRomFilesRecursive(dir, maxDepth = 2)
                            for (f in romFiles) {
                                val raw = try { f.readBytes() } catch (_: Exception) { continue }
                                val (romBytes, _) = extractRomBytes(raw, f.name)
                                if (romBytes.size >= 0x400000 && isLikelyGbaRom(romBytes)) {
                                    val count = extractSpritesFromGbaRom(appContext, romBytes)
                                    if (count > 0) {
                                        extractedGba = count
                                        extractedAny = true
                                        Log.i(TAG, "Extracted $count official GBA icons from local file: ${f.name}")
                                        break
                                    }
                                }
                            }
                        }
                    }
                }

                if (extractedAny) {
                    memoryCache.evictAll()
                    Handler(Looper.getMainLooper()).post {
                        onSpritesExtractedListener?.invoke()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error during PK-Vault sprite extraction: ${e.message}")
            } finally {
                isExtractionRunning = false
            }
        }, "PKVault-SpriteExtractor").start()
    }

    // -----------------------------------------------------------------------------------------
    // ON-THE-FLY NDS NITROFS / NARC / NCLR / NCGR ICON EXTRACTOR (Gen 4 #1..493 & Gen 5 #1..649)
    // -----------------------------------------------------------------------------------------

    private data class NdsIconTarget(val narcPath: String, val maxDex: Int)

    private fun resolveNdsIconTarget(gameCode: String): NdsIconTarget? {
        if (gameCode.length < 3) return null
        return when (gameCode.substring(0, 3)) {
            "ADA", "APA" -> NdsIconTarget("poketool/icongra/poke_icon.narc", 493)
            "CPU" -> NdsIconTarget("poketool/icongra/pl_poke_icon.narc", 493)
            "IPK", "IPG" -> NdsIconTarget("a/0/2/0", 493)
            "IRB", "IRA", "IRE", "IRD" -> NdsIconTarget("a/0/0/7", 649)
            else -> null
        }
    }

    private fun extractSpritesFromNdsUri(context: Context, uri: Uri, spritesDir: File): Pair<Int, Int>? {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        pfd.use { fd ->
            java.io.FileInputStream(fd.fileDescriptor).use { fis ->
                val ch = fis.channel
                val header = readChannelSlice(ch, 0L, 0x60) ?: return null
                val gameCode = String(header, 0x0C, 4, Charsets.US_ASCII).trim { it <= ' ' }
                val target = resolveNdsIconTarget(gameCode) ?: return null

                val fntOff = readLe32Int(header, 0x40)
                val fntSize = readLe32Int(header, 0x44)
                val fatOff = readLe32Int(header, 0x48)
                val fatSize = readLe32Int(header, 0x4C)
                if (fntOff <= 0 || fntSize <= 0 || fntSize > 4 * 1024 * 1024 ||
                    fatOff <= 0 || fatSize <= 0 || fatSize > 4 * 1024 * 1024
                ) return null

                val fnt = readChannelSlice(ch, fntOff.toLong(), fntSize) ?: return null
                val fileId = findNitroFsFileId(fnt, target.narcPath) ?: return null
                val fatEntryOff = fatOff.toLong() + (fileId.toLong() * 8L)
                val fatEntry = readChannelSlice(ch, fatEntryOff, 8) ?: return null
                val narcStart = readLe32Int(fatEntry, 0)
                val narcEnd = readLe32Int(fatEntry, 4)
                val narcLen = narcEnd - narcStart
                if (narcStart <= 0 || narcLen <= 32 || narcLen > 12 * 1024 * 1024) return null

                val narcBytes = readChannelSlice(ch, narcStart.toLong(), narcLen) ?: return null
                val count = extractSpritesFromNarcBytes(narcBytes, target.maxDex, spritesDir)
                return Pair(count, target.maxDex)
            }
        }
    }

    private fun readChannelSlice(ch: java.nio.channels.FileChannel, offset: Long, length: Int): ByteArray? {
        if (offset < 0 || length <= 0 || offset + length > ch.size()) return null
        val buf = java.nio.ByteBuffer.allocate(length)
        var total = 0
        while (total < length) {
            val n = ch.read(buf, offset + total)
            if (n <= 0) return null
            total += n
        }
        return buf.array()
    }

    internal fun findNitroFsFileId(fnt: ByteArray, targetPath: String): Int? {
        val parts = targetPath.trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null

        var dirId = 0xF000
        for (depth in parts.indices) {
            val targetName = parts[depth]
            val isFinalFile = (depth == parts.lastIndex)
            val dirIdx = dirId - 0xF000
            val mainOff = dirIdx * 8
            if (mainOff < 0 || mainOff + 8 > fnt.size) return null

            var subOff = readLe32Int(fnt, mainOff)
            var fileId = readLe16Int(fnt, mainOff + 4)
            var matched = false

            while (subOff in 0 until fnt.size) {
                val typeLen = fnt[subOff].toInt() and 0xFF
                subOff++
                if (typeLen == 0) break
                val isSubDir = (typeLen and 0x80) != 0
                val nameLen = typeLen and 0x7F
                if (subOff + nameLen > fnt.size) return null
                val entryName = String(fnt, subOff, nameLen, Charsets.UTF_8)
                subOff += nameLen

                if (isSubDir) {
                    if (subOff + 2 > fnt.size) return null
                    val childDirId = readLe16Int(fnt, subOff)
                    subOff += 2
                    if (!isFinalFile && entryName.equals(targetName, ignoreCase = true)) {
                        dirId = childDirId
                        matched = true
                        break
                    }
                } else {
                    if (isFinalFile && entryName.equals(targetName, ignoreCase = true)) {
                        return fileId
                    }
                    fileId++
                }
            }
            if (!matched) return null
        }
        return null
    }

    internal fun extractSpritesFromNarcBytes(narc: ByteArray, maxDex: Int, spritesDir: File): Int {
        if (narc.size < 0x1C) return 0
        if (narc[0] != 'N'.code.toByte() || narc[1] != 'A'.code.toByte() ||
            narc[2] != 'R'.code.toByte() || narc[3] != 'C'.code.toByte()
        ) return 0

        val btafOff = readLe16Int(narc, 0x0C)
        if (btafOff + 12 > narc.size) return 0
        val btafSize = readLe32Int(narc, btafOff + 4)
        val numFiles = readLe32Int(narc, btafOff + 8)
        if (numFiles <= 10 || btafOff + 12 + numFiles * 8 > narc.size) return 0

        val btnfOff = btafOff + btafSize
        if (btnfOff + 8 > narc.size) return 0
        val btnfSize = readLe32Int(narc, btnfOff + 4)
        val gmifOff = btnfOff + btnfSize
        val dataBase = gmifOff + 8
        if (dataBase >= narc.size) return 0

        fun getEntry(index: Int): ByteArray? {
            if (index !in 0 until numFiles) return null
            val relStart = readLe32Int(narc, btafOff + 12 + index * 8)
            val relEnd = readLe32Int(narc, btafOff + 12 + index * 8 + 4)
            val absStart = dataBase + relStart
            val absEnd = dataBase + relEnd
            if (absStart < dataBase || absEnd <= absStart || absEnd > narc.size) return null
            return narc.copyOfRange(absStart, absEnd)
        }

        val rawPal = getEntry(0)?.let { maybeDecompressLz(it) }
        val palettes = parseNclrPalettes(rawPal) ?: FALLBACK_ICON_PALETTES

        val isGen5Paired = (maxDex >= 649 && numFiles >= 1300)
        val baseOffset = if (isGen5Paired) {
            calibrateGen5NarcBaseOffset(narc, btafOff, numFiles, dataBase)
        } else {
            calibrateGen4NarcBaseOffset(narc, btafOff, numFiles, dataBase)
        }

        var newlySaved = 0
        var totalPresent = 0

        for (natDex in 1..maxDex) {
            val outFile = File(spritesDir, "mon_$natDex.png")
            if (outFile.exists() && outFile.length() > 80) {
                totalPresent++
                continue
            }
            val rawEntry = if (isGen5Paired) {
                val entryIdx = baseOffset + natDex * 2
                readNarcEntrySlice(narc, btafOff, numFiles, dataBase, entryIdx)
                    ?: readNarcEntrySlice(narc, btafOff, numFiles, dataBase, entryIdx + 1)
            } else {
                readNarcEntrySlice(narc, btafOff, numFiles, dataBase, baseOffset + natDex)
            } ?: continue
            val ncgr = maybeDecompressLz(rawEntry) ?: continue
            val palIdx = estimateNdsPaletteIndex(natDex)
            val bmp = decodeNcgrIconToBitmap(ncgr, palettes[palIdx]) ?: continue
            try {
                FileOutputStream(outFile).use { fos ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                newlySaved++
                totalPresent++
            } catch (_: Exception) {
            } finally {
                bmp.recycle()
            }
        }
        Log.i(TAG, "NARC parsed: numFiles=$numFiles paired=$isGen5Paired base=$baseOffset newlySaved=$newlySaved totalPresent=$totalPresent/$maxDex")
        return totalPresent
    }

    internal fun parseNclrPalettes(nclr: ByteArray?): Array<IntArray>? {
        if (nclr == null || nclr.size < 0x28) return null
        val magic = String(nclr, 0, 4, Charsets.US_ASCII)
        if (magic != "RLCN") return null
        var off = readLe16Int(nclr, 0x0C)
        val sections = readLe16Int(nclr, 0x0E)
        repeat(sections.coerceIn(1, 8)) {
            if (off + 8 > nclr.size) return null
            val secId = String(nclr, off, 4, Charsets.US_ASCII)
            val secSize = readLe32Int(nclr, off + 4)
            if (secId == "TTLP" && off + 0x18 <= nclr.size) {
                val palDataLen = readLe32Int(nclr, off + 0x10)
                val palDataOffRel = readLe32Int(nclr, off + 0x14)
                val palStart = off + 0x08 + palDataOffRel
                if (palStart + 32 <= nclr.size && palDataLen >= 32) {
                    val palCount = (palDataLen / 32).coerceIn(1, 3)
                    return Array(3) { p ->
                        if (p >= palCount) {
                            FALLBACK_ICON_PALETTES[p]
                        } else {
                            IntArray(16) { c ->
                                if (c == 0) {
                                    Color.TRANSPARENT
                                } else {
                                    val bgr = readLe16Int(nclr, palStart + p * 32 + c * 2)
                                    val r = ((bgr and 0x1F) * 255) / 31
                                    val g = (((bgr ushr 5) and 0x1F) * 255) / 31
                                    val b = (((bgr ushr 10) and 0x1F) * 255) / 31
                                    Color.rgb(r, g, b)
                                }
                            }
                        }
                    }
                }
            }
            if (secSize <= 0) return null
            off += secSize
        }
        return null
    }

    internal fun decodeNcgrIconToBitmap(ncgr: ByteArray, palette: IntArray): Bitmap? {
        if (ncgr.size < 0x30) return null
        val magic = String(ncgr, 0, 4, Charsets.US_ASCII)
        if (magic != "RGCN") return null

        var off = readLe16Int(ncgr, 0x0C)
        val sections = readLe16Int(ncgr, 0x0E)
        var pixelStart = -1
        var pixelLen = 0

        repeat(sections.coerceIn(1, 8)) {
            if (off + 8 > ncgr.size) return@repeat
            val secId = String(ncgr, off, 4, Charsets.US_ASCII)
            val secSize = readLe32Int(ncgr, off + 4)
            if (secId == "RAHC" && off + 0x20 <= ncgr.size) {
                pixelLen = readLe32Int(ncgr, off + 0x18)
                val dataOffRel = readLe32Int(ncgr, off + 0x1C)
                pixelStart = off + 0x08 + dataOffRel
                return@repeat
            }
            if (secSize <= 0) return@repeat
            off += secSize
        }

        if (pixelStart < 0 || pixelLen < 512 || pixelStart + 512 > ncgr.size) return null
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        for (ty in 0 until 4) {
            for (tx in 0 until 4) {
                val tileBase = pixelStart + (ty * 4 + tx) * 32
                for (py in 0 until 8) {
                    val rowBase = tileBase + py * 4
                    for (pxPair in 0 until 4) {
                        val byte = ncgr[rowBase + pxPair].toInt() and 0xFF
                        val c0 = byte and 0x0F
                        val c1 = (byte ushr 4) and 0x0F
                        val x0 = tx * 8 + pxPair * 2
                        val y = ty * 8 + py
                        bmp.setPixel(x0, y, palette[c0])
                        bmp.setPixel(x0 + 1, y, palette[c1])
                    }
                }
            }
        }
        return bmp
    }

    private fun maybeDecompressLz(data: ByteArray): ByteArray? {
        if (data.size < 4) return data
        val magic = data[0].toInt() and 0xFF
        if (magic != 0x10 && magic != 0x11) return data
        val outLen = (data[1].toInt() and 0xFF) or
            ((data[2].toInt() and 0xFF) shl 8) or
            ((data[3].toInt() and 0xFF) shl 16)
        if (outLen <= 0 || outLen > 2 * 1024 * 1024) return data
        val out = ByteArray(outLen)
        var src = 4
        var dst = 0
        while (dst < outLen && src < data.size) {
            val flags = data[src++].toInt() and 0xFF
            for (bit in 7 downTo 0) {
                if (dst >= outLen) break
                val compressed = ((flags ushr bit) and 1) != 0
                if (!compressed) {
                    if (src >= data.size) return null
                    out[dst++] = data[src++]
                } else if (magic == 0x10) {
                    if (src + 1 >= data.size) return null
                    val b1 = data[src++].toInt() and 0xFF
                    val b2 = data[src++].toInt() and 0xFF
                    val len = (b1 ushr 4) + 3
                    val disp = (((b1 and 0x0F) shl 8) or b2) + 1
                    repeat(len) {
                        if (dst >= outLen || dst - disp < 0) return@repeat
                        out[dst] = out[dst - disp]
                        dst++
                    }
                } else {
                    if (src + 1 >= data.size) return null
                    val b1 = data[src++].toInt() and 0xFF
                    val top = b1 ushr 4
                    val len: Int
                    val disp: Int
                    when (top) {
                        0 -> {
                            if (src + 1 >= data.size) return null
                            val b2 = data[src++].toInt() and 0xFF
                            val b3 = data[src++].toInt() and 0xFF
                            len = (((b1 and 0x0F) shl 4) or (b2 ushr 4)) + 0x11
                            disp = (((b2 and 0x0F) shl 8) or b3) + 1
                        }
                        1 -> {
                            if (src + 2 >= data.size) return null
                            val b2 = data[src++].toInt() and 0xFF
                            val b3 = data[src++].toInt() and 0xFF
                            val b4 = data[src++].toInt() and 0xFF
                            len = (((b1 and 0x0F) shl 12) or (b2 shl 4) or (b3 ushr 4)) + 0x111
                            disp = (((b3 and 0x0F) shl 8) or b4) + 1
                        }
                        else -> {
                            val b2 = data[src++].toInt() and 0xFF
                            len = top + 1
                            disp = (((b1 and 0x0F) shl 8) or b2) + 1
                        }
                    }
                    repeat(len) {
                        if (dst >= outLen || dst - disp < 0) return@repeat
                        out[dst] = out[dst - disp]
                        dst++
                    }
                }
            }
        }
        return out
    }

    private fun estimateNdsPaletteIndex(nationalDex: Int): Int {
        return when (estimateType(nationalDex)) {
            "GRASS", "BUG", "ELECTRIC" -> 1
            "WATER", "ICE", "DRAGON", "GHOST", "PSYCHIC", "STEEL", "POISON" -> 2
            else -> 0
        }
    }

    private fun readLe16Int(d: ByteArray, o: Int): Int =
        (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)

    private fun readLe32Int(d: ByteArray, o: Int): Int =
        (d[o].toInt() and 0xFF) or
            ((d[o + 1].toInt() and 0xFF) shl 8) or
            ((d[o + 2].toInt() and 0xFF) shl 16) or
            ((d[o + 3].toInt() and 0xFF) shl 24)

    private fun findRomFilesRecursive(dir: File?, maxDepth: Int): List<File> {
        if (dir == null || !dir.exists() || maxDepth < 0) return emptyList()
        val out = mutableListOf<File>()
        val children = dir.listFiles() ?: return emptyList()
        for (c in children) {
            if (c.isDirectory && maxDepth > 0) {
                out.addAll(findRomFilesRecursive(c, maxDepth - 1))
            } else if (c.isFile && c.length() >= 0x100000) {
                val name = c.name.lowercase()
                if (name.endsWith(".gba") || name.endsWith(".zip")) {
                    out.add(c)
                }
            }
        }
        return out
    }

    private fun isLikelyGbaRom(romBytes: ByteArray): Boolean {
        if (romBytes.size < 0xC0) return false
        val code = String(romBytes, 0xAC, 4)
        if (code in KNOWN_ICON_TABLES.keys) return true
        if (code.startsWith("BP") || code.startsWith("AX")) return true
        return (romBytes[0xB2].toInt() and 0xFF) == 0x96
    }

    /**
     * Extrae los 386 iconos 32x32 4bpp de la ROM de GBA junto con sus paletas BGR555 oficiales
     * (gMonIconPalettes) y la tabla de índices de paleta por especie (gMonIconPaletteIndices).
     */
    private fun extractSpritesFromGbaRom(context: Context, romBytes: ByteArray): Int {
        val spritesDir = File(context.cacheDir, "pkvault_sprites").apply { if (!exists()) mkdirs() }
        val code = if (romBytes.size >= 0xB0) String(romBytes, 0xAC, 4) else "UNKN"

        val verifiedTableOffset = findVerifiedIconTableOffset(romBytes, code)
        if (verifiedTableOffset == -1) {
            Log.w(TAG, "No se encontró gMonIconTable en ROM ($code)")
            return 0
        }

        // Localizar gMonIconPaletteIndices (normalmente en verifiedTableOffset + 0x6E0, tras los 440 punteros)
        val palIndicesOffset = findPaletteIndicesOffset(romBytes, verifiedTableOffset)
        val palettes = extractIconPalettesFromRom(romBytes, verifiedTableOffset)

        var count = 0
        val maxSpecies = 386

        for (dex in 1..maxSpecies) {
            val internalSpecies = PkSaveEngine.nationalToGen3Internal(dex)
            val ptrOffset = verifiedTableOffset + (internalSpecies * 4)
            if (ptrOffset + 4 > romBytes.size) break

            val rawPtr = readLE32(romBytes, ptrOffset)
            val iconRomOffset = (rawPtr - 0x08000000L).toInt()

            if (iconRomOffset in 0..(romBytes.size - 512)) {
                val palIdx = if (palIndicesOffset != -1 && palIndicesOffset + internalSpecies < romBytes.size) {
                    (romBytes[palIndicesOffset + internalSpecies].toInt() and 0xFF).coerceIn(0, 2)
                } else {
                    getFallbackIconPaletteIndex(dex)
                }
                val palette = palettes[palIdx]
                val bmp = decode4bppIcon(romBytes, iconRomOffset, palette)

                val file = File(spritesDir, "mon_$dex.png")
                FileOutputStream(file).use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                count++
            }
        }
        return count
    }

    /**
     * Localiza la dirección exacta del índice 0 de gMonIconTable en la ROM:
     * 1. Primero verifica los offsets canónicos conocidos para el código de la ROM.
     * 2. Si es otra edición o idioma (ej. BPRS Rojo Fuego Español), busca gMonIconPaletteTable por sus
     *    tags oficiales (0xDAC0, 0xDAC1, 0xDAC2) y verifica la ventana alrededor de off - 0x898.
     * 3. Como tercer nivel, escanea la frontera exacta de los 25 punteros idénticos de los slots 252..276.
     */
    private fun findVerifiedIconTableOffset(rom: ByteArray, code: String): Int {
        // 1. Probar offsets conocidos para este código
        val candidates = KNOWN_ICON_TABLES[code]
        if (candidates != null) {
            for (cand in candidates) {
                if (verifyIconTable(rom, cand)) {
                    Log.d(TAG, "gMonIconTable verificado por offset conocido 0x${Integer.toHexString(cand)} ($code)")
                    return cand
                }
            }
        }

        // Probar offsets conocidos de otras ediciones por si es un hack basado en BPRE/BPEE
        for ((_, list) in KNOWN_ICON_TABLES) {
            for (cand in list) {
                if (verifyIconTable(rom, cand)) {
                    return cand
                }
            }
        }

        // 2. Escaneo por tags de paleta POKE_ICON_BASE_PAL_TAG (0xDAC0, 0xDAC1, 0xDAC2) en gMonIconPaletteTable
        val searchLimit = rom.size - 0x900
        for (off in 0x100000 until searchLimit step 4) {
            if (isPaletteTableAt(rom, off)) {
                // En todas las ROMs GBA oficiales la distancia es 0x898; exploramos una ventana por si hay alineamiento
                val exactCand = off - 0x898
                if (exactCand >= 0 && verifyIconTable(rom, exactCand)) {
                    Log.d(TAG, "gMonIconTable localizado vía PaletteTags en 0x${Integer.toHexString(exactCand)} ($code)")
                    return exactCand
                }
                for (delta in 0x860..0x8D0 step 4) {
                    val candTable = off - delta
                    if (candTable >= 0 && verifyIconTable(rom, candTable)) {
                        Log.d(TAG, "gMonIconTable localizado vía PaletteTags (delta=0x${Integer.toHexString(delta)}) en 0x${Integer.toHexString(candTable)}")
                        return candTable
                    }
                }
            }
        }

        // 3. Escaneo estructural directo por la frontera exacta de los 25 slots reservados 252..276
        for (off in 0x100000 until searchLimit step 4) {
            val p252 = readLE32(rom, off + (252 * 4))
            if ((p252 ushr 24) == 0x08L && (p252 and 3L) == 0L) {
                if (p252 == readLE32(rom, off + (276 * 4)) &&
                    p252 != readLE32(rom, off + (251 * 4)) &&
                    p252 != readLE32(rom, off + (277 * 4))
                ) {
                    if (verifyIconTable(rom, off)) {
                        Log.d(TAG, "gMonIconTable localizado por frontera 252..276 en 0x${Integer.toHexString(off)}")
                        return off
                    }
                }
            }
        }

        return -1
    }

    /**
     * Verifica que tableOffset sea EXACTAMENTE el índice 0 de gMonIconTable (sin ningún desfase k != 0):
     * - En Gen 3, los índices 252..276 (25 entradas exactas) son los slots reservados entre Celebi (251)
     *   y Treecko (277), y todos apuntan al mismo sprite gMonIcon_QuestionMark.
     * - Por tanto, p[251] != p[252], p[252] == p[253] == ... == p[276], y p[277] != p[252] solo se
     *   cumple cuando el desfase k es exactamente 0.
     */
    private fun verifyIconTable(rom: ByteArray, tableOffset: Int): Boolean {
        if (tableOffset < 0 || tableOffset + (412 * 4) > rom.size) return false
        val romSize = rom.size.toLong()

        val p251 = readLE32(rom, tableOffset + (251 * 4))
        val p252 = readLE32(rom, tableOffset + (252 * 4))
        val p276 = readLE32(rom, tableOffset + (276 * 4))
        val p277 = readLE32(rom, tableOffset + (277 * 4))

        // Frontera estricta k == 0:
        if ((p252 ushr 24) != 0x08L || (p252 and 3L) != 0L) return false
        if (p251 == p252 || p277 == p252 || p252 != p276) return false

        // Todos los 25 slots reservados (252..276) deben apuntar exactamente al mismo icono (?)
        for (idx in 253..275) {
            if (readLE32(rom, tableOffset + (idx * 4)) != p252) return false
        }

        // Verificar punteros de especies Kanto, Johto y Hoenn
        val checkIndices = intArrayOf(1, 4, 7, 10, 25, 150, 151, 237, 251, 277, 300, 411)
        for (idx in checkIndices) {
            val ptr = readLE32(rom, tableOffset + (idx * 4))
            if ((ptr ushr 24) != 0x08L || (ptr and 3L) != 0L) return false
            val off = ptr - 0x08000000L
            if (off !in 0x1000L until (romSize - 512)) return false

            // En un icono 32x32 4bpp de criatura, el primer píxel superior izquierdo es transparente (0x00)
            val b0 = rom[off.toInt()].toInt() and 0xFF
            if ((b0 and 0x0F) != 0) return false
        }
        return true
    }

    private fun findPaletteIndicesOffset(rom: ByteArray, verifiedTableOffset: Int): Int {
        // En FireRed, LeafGreen, Ruby, Sapphire y Emerald, gMonIconTable tiene 440 entradas (0x6E0 bytes)
        val primary = verifiedTableOffset + 0x6E0
        if (verifyPaletteIndicesTable(rom, primary)) return primary

        for (delta in 0x670..0x720 step 4) {
            val cand = verifiedTableOffset + delta
            if (verifyPaletteIndicesTable(rom, cand)) return cand
        }
        return -1
    }

    private fun verifyPaletteIndicesTable(rom: ByteArray, palIndicesOffset: Int): Boolean {
        if (palIndicesOffset < 0 || palIndicesOffset + 412 > rom.size) return false
        for (i in 0 until 412) {
            val v = rom[palIndicesOffset + i].toInt() and 0xFF
            if (v > 5) return false
        }
        // En Gen 3: Bulbasaur (1) y Caterpie (10) usan paleta 1 (Verde); Charmander (4) usa paleta 0 (Roja)
        val b1 = rom[palIndicesOffset + 1].toInt() and 0xFF
        val b4 = rom[palIndicesOffset + 4].toInt() and 0xFF
        val b10 = rom[palIndicesOffset + 10].toInt() and 0xFF
        return (b1 == 1 && b4 == 0 && b10 == 1)
    }

    private fun isPaletteTableAt(rom: ByteArray, off: Int): Boolean {
        if (off < 0 || off + 24 > rom.size) return false
        if (readLE16(rom, off + 4) != POKE_ICON_BASE_PAL_TAG ||
            readLE16(rom, off + 12) != POKE_ICON_BASE_PAL_TAG + 1 ||
            readLE16(rom, off + 20) != POKE_ICON_BASE_PAL_TAG + 2
        ) {
            return false
        }
        for (i in 0..2) {
            val ptr = readLE32(rom, off + (i * 8))
            val palOff = (ptr - 0x08000000L).toInt()
            if ((ptr ushr 24) != 0x08L || (ptr and 3L) != 0L || palOff !in 0..(rom.size - 32)) {
                return false
            }
        }
        return true
    }

    /**
     * Extrae las 3 paletas oficiales de 16 colores BGR555 (gMonIconPalettes[0..2]) directamente desde
     * los punteros de gMonIconPaletteTable (identificados por los tags 0xDAC0, 0xDAC1, 0xDAC2).
     */
    private fun extractIconPalettesFromRom(rom: ByteArray, tableOffset: Int): Array<IntArray> {
        val result = Array(3) { i -> FALLBACK_ICON_PALETTES[i].clone() }

        // Buscar gMonIconPaletteTable en la vecindad de tableOffset + 0x898
        val exactOff = tableOffset + 0x898
        val palTableOff = when {
            isPaletteTableAt(rom, exactOff) -> exactOff
            else -> {
                var found = -1
                for (delta in 0x850..0x920 step 4) {
                    if (isPaletteTableAt(rom, tableOffset + delta)) {
                        found = tableOffset + delta
                        break
                    }
                }
                found
            }
        }

        if (palTableOff != -1) {
            for (i in 0..2) {
                val ptr = readLE32(rom, palTableOff + (i * 8))
                val palOff = (ptr - 0x08000000L).toInt()
                if (palOff in 0..(rom.size - 32)) {
                    result[i] = decodeBgr555Palette(rom, palOff)
                }
            }
            return result
        }

        return result
    }

    private fun decodeBgr555Palette(rom: ByteArray, palOffset: Int): IntArray {
        val pal = IntArray(16)
        pal[0] = Color.TRANSPARENT
        for (i in 1 until 16) {
            val bgr = readLE16(rom, palOffset + (i * 2))
            val r5 = bgr and 0x1F
            val g5 = (bgr ushr 5) and 0x1F
            val b5 = (bgr ushr 10) and 0x1F
            val r8 = (r5 shl 3) or (r5 ushr 2)
            val g8 = (g5 shl 3) or (g5 ushr 2)
            val b8 = (b5 shl 3) or (b5 ushr 2)
            pal[i] = Color.rgb(r8, g8, b8)
        }
        return pal
    }

    // Decodifica 512 bytes de tiles 4bpp (Frame 0: 4x4 tiles de 8x8 píxeles = 32x32 píxeles)
    private fun decode4bppIcon(rom: ByteArray, offset: Int, palette: IntArray): Bitmap {
        val width = 32
        val height = 32
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height)

        var src = offset
        for (tileY in 0 until 4) {
            for (tileX in 0 until 4) {
                val basePixelX = tileX * 8
                val basePixelY = tileY * 8

                for (row in 0 until 8) {
                    for (col in 0 until 4) {
                        val b = rom[src++].toInt() and 0xFF
                        val p0 = b and 0x0F
                        val p1 = (b ushr 4) and 0x0F

                        val px0 = basePixelX + (col * 2)
                        val py0 = basePixelY + row
                        pixels[(py0 * width) + px0] = palette[p0]

                        val px1 = basePixelX + (col * 2) + 1
                        val py1 = basePixelY + row
                        pixels[(py1 * width) + px1] = palette[p1]
                    }
                }
            }
        }
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return bmp
    }

    private fun getFallbackIconPaletteIndex(nationalDex: Int): Int {
        return when (estimateType(nationalDex)) {
            "GRASS", "BUG", "GROUND" -> 1
            "FIRE", "FIGHTING", "NORMAL", "ROCK" -> 0
            else -> 2
        }
    }

    private fun readBytesFromUriOrFile(context: Context, uri: Uri): ByteArray? {
        return try {
            if (uri.scheme == "file" || uri.scheme.isNullOrEmpty()) {
                val path = uri.path ?: return null
                File(path).takeIf { it.exists() }?.readBytes()
            } else {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractRomBytes(bytes: ByteArray, originalName: String): Pair<ByteArray, String> {
        val isZip = (bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())
        if (isZip) {
            try {
                ZipInputStream(bytes.inputStream()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val name = entry.name.lowercase()
                        if (name.endsWith(".gba") || name.endsWith(".gb") || name.endsWith(".gbc")) {
                            val romBytes = zis.readBytes()
                            return Pair(romBytes, entry.name)
                        }
                        entry = zis.nextEntry
                    }
                }
            } catch (_: Exception) {}
        }
        return Pair(bytes, originalName)
    }

    private fun readLE16(data: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 2 > data.size) return 0
        return (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readLE32(data: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > data.size) return 0L
        val b0 = data[offset].toLong() and 0xFFL
        val b1 = data[offset + 1].toLong() and 0xFFL
        val b2 = data[offset + 2].toLong() and 0xFFL
        val b3 = data[offset + 3].toLong() and 0xFFL
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    // Badge procedural limpio de respaldo mientras se extraen los sprites
    private fun renderProceduralBadge(monster: UniversalMonster, size: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val type = estimateType(monster.nationalDex)
        val colors = TYPE_COLORS[type] ?: Pair(Color.rgb(100, 100, 100), Color.rgb(50, 50, 50))

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, size.toFloat(), colors.first, colors.second, Shader.TileMode.CLAMP)
        }
        val cardRect = RectF(2f, 2f, size - 2f, size - 2f)
        canvas.drawRoundRect(cardRect, 10f, 10f, bgPaint)

        val borderPaint = Paint().apply {
            color = if (monster.isShiny) Color.rgb(255, 215, 0) else Color.rgb(25, 25, 30)
            style = Paint.Style.STROKE
            strokeWidth = if (monster.isShiny) 4f else 3f
        }
        canvas.drawRoundRect(cardRect, 10f, 10f, borderPaint)

        drawPixelArtCrest(canvas, size, monster.isShiny)

        val dexPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.MONOSPACE
            textSize = size * 0.14f
            isFakeBoldText = true
            setShadowLayer(2.5f, 1f, 1f, Color.BLACK)
        }
        canvas.drawText("#" + monster.nationalDex.toString().padStart(3, '0'), size * 0.08f, size * 0.19f, dexPaint)

        val lvlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(240, 240, 240)
            typeface = Typeface.MONOSPACE
            textSize = size * 0.135f
            textAlign = Paint.Align.RIGHT
            setShadowLayer(2.5f, 1f, 1f, Color.BLACK)
        }
        canvas.drawText("Lv${monster.level}", size * 0.92f, size * 0.19f, lvlPaint)

        val typeBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(190, 10, 10, 15) }
        val typeRect = RectF(6f, size * 0.76f, size * 0.55f, size - 6f)
        canvas.drawRoundRect(typeRect, 4f, 4f, typeBadgePaint)

        val typeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.MONOSPACE
            textSize = size * 0.12f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(type.take(4), typeRect.centerX(), typeRect.centerY() + (size * 0.04f), typeTextPaint)

        if (monster.isShiny) {
            drawVectorStar(canvas, size - (size * 0.14f), size - (size * 0.14f), size * 0.09f)
        }
        return bitmap
    }

    private fun drawPixelArtCrest(canvas: Canvas, size: Int, isShiny: Boolean) {
        val crestPaint = Paint().apply {
            color = if (isShiny) Color.argb(160, 255, 255, 200) else Color.argb(110, 255, 255, 255)
            style = Paint.Style.FILL
        }
        val cx = size / 2f
        val cy = size / 2f + (size * 0.05f)
        val r = size * 0.24f
        val sphereRect = RectF(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(sphereRect, 180f, 180f, true, crestPaint)

        val lowerPaint = Paint().apply {
            color = Color.argb(60, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawArc(sphereRect, 0f, 180f, true, lowerPaint)

        val centerLinePaint = Paint().apply {
            color = Color.argb(180, 20, 20, 25)
            strokeWidth = size * 0.04f
        }
        canvas.drawLine(cx - r, cy, cx + r, cy, centerLinePaint)

        val btnRadius = size * 0.07f
        val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, btnRadius, btnPaint)

        val btnInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(40, 40, 50)
            style = Paint.Style.STROKE
            strokeWidth = size * 0.02f
        }
        canvas.drawCircle(cx, cy, btnRadius, btnInnerPaint)
    }

    private val TYPE_COLORS = mapOf(
        "NORMAL"   to Pair(Color.rgb(168, 168, 120), Color.rgb(112, 112, 72)),
        "FIRE"     to Pair(Color.rgb(240, 128, 48),  Color.rgb(170, 70, 20)),
        "WATER"    to Pair(Color.rgb(104, 144, 240), Color.rgb(50, 80, 180)),
        "GRASS"    to Pair(Color.rgb(120, 200, 80),  Color.rgb(60, 130, 40)),
        "ELECTRIC" to Pair(Color.rgb(248, 208, 48),  Color.rgb(180, 140, 20)),
        "ICE"      to Pair(Color.rgb(152, 216, 216), Color.rgb(90, 150, 160)),
        "FIGHTING" to Pair(Color.rgb(192, 48, 40),   Color.rgb(120, 25, 20)),
        "POISON"   to Pair(Color.rgb(160, 64, 160),  Color.rgb(100, 30, 100)),
        "GROUND"   to Pair(Color.rgb(224, 192, 104), Color.rgb(150, 120, 60)),
        "FLYING"   to Pair(Color.rgb(168, 144, 240), Color.rgb(100, 80, 180)),
        "PSYCHIC"  to Pair(Color.rgb(248, 88, 136),  Color.rgb(170, 40, 80)),
        "BUG"      to Pair(Color.rgb(168, 184, 32),  Color.rgb(100, 120, 20)),
        "ROCK"     to Pair(Color.rgb(184, 160, 56),  Color.rgb(120, 100, 30)),
        "GHOST"    to Pair(Color.rgb(112, 88, 152),  Color.rgb(60, 40, 100)),
        "DRAGON"   to Pair(Color.rgb(112, 56, 248),  Color.rgb(60, 20, 170)),
        "STEEL"    to Pair(Color.rgb(184, 184, 208), Color.rgb(120, 120, 140)),
        "DARK"     to Pair(Color.rgb(112, 88, 72),   Color.rgb(60, 45, 35))
    )

    private fun estimateType(nationalDex: Int): String {
        return when (nationalDex) {
            in 1..3, in 152..154, in 252..254, 43, 44, 45, 69, 70, 71, 102, 103, 114, 387, 388, 389, 406, 407, 420, 421, 455, 470, 492, in 495..497, 511, 512, 546, 547, 548, 549, 556, 590, 591, 597, 598, 640, in 650..652, 672, 673, 708, 709, 710, 711, in 722..724, 753, 754, 755, 756, 761, 762, 763, 781, 787, 798 -> "GRASS"
            in 4..6, in 155..157, in 255..257, 37, 38, 58, 59, 77, 78, 126, 136, 146, 390, 391, 392, 467, 498, 499, 500, 513, 514, 554, 555, 631, in 653..655, 662, 663, 667, 668, 721, in 725..727, 757, 758, 776, 806 -> "FIRE"
            in 7..9, in 158..160, in 258..260, 54, 55, 60, 61, 62, 72, 73, 79, 80, 86, 87, 90, 91, in 98..99, in 116..121, in 129..131, 134, in 138..141, 393, 394, 418, 419, 422, 456, 457, 489, 490, in 501..503, 515, 516, 535, 550, 594, 647, in 656..658, 690, 691, 692, 693, in 728..730, 746, 747, 748, 751, 752, 771, 779, 788 -> "WATER"
            25, 26, 81, 82, 100, 101, 125, 135, 145, 172, in 179..181, in 309..312, 403, 404, 405, 417, 466, 479, 522, 523, 587, 602, 603, 604, 694, 695, 702, 737, 738, 777, 785, 796, 807 -> "ELECTRIC"
            in 10..15, in 46..49, 123, 127, in 165..168, 204, 205, 212, 213, 214, in 265..269, 401, 402, 412, 413, 415, 416, 469, 540, 541, 542, 543, 544, 545, 588, 589, 616, 617, 636, 637, 664, 665, 666, 736, 742, 743, 767, 768, 794, 795 -> "BUG"
            in 16..18, 21, 22, 83, 84, 85, 142, 144, 149, 163, 164, 198, 225, 227, in 276..279, in 396..398, 441, in 519..521, 627, 628, 641, 642, 661, 701, 714, 715, 731, 732, 733, 741 -> "FLYING"
            23, 24, in 29..34, 41, 42, 88, 89, 109, 110, 169, 316, 317, 451, 452, 453, 454, 568, 569, 803, 804 -> "POISON"
            27, 28, 50, 51, 104, 105, 111, 112, 231, 232, in 328..330, 449, 450, 529, 530, 551, 552, 553, 618, 622, 623, 645, 749, 750 -> "GROUND"
            in 74..76, 95, 185, in 246..248, 299, in 304..306, in 345..348, 377, 408, 409, 410, 411, 464, 476, 524, 525, 526, 564, 565, 566, 567, 639, 688, 689, 696, 697, 698, 699, 703, 719, 744, 745, 774, 793, 805 -> "ROCK"
            in 63..65, 96, 97, 122, 124, 150, 151, 196, in 201..203, in 280..282, 325, 326, 358, 386, 433, 439, 475, in 480..482, 488, 494, 517, 518, 527, 528, 561, in 574..579, 605, 606, 648, 677, 678, 686, 687, 700, 720, 786, in 789..792, 800, 801 -> "PSYCHIC"
            in 92..94, 200, in 353..356, 425, 426, 429, 442, 477, 487, 562, 563, 592, 593, 607, 608, 609, 769, 770, 778, 802 -> "GHOST"
            56, 57, in 66..68, 106, 107, 236, 237, 296, 297, 447, 448, in 532..534, 538, 539, 619, 620, 674, 675, 739, 740, 759, 760, 766 -> "FIGHTING"
            147, 148, 230, 334, in 371..373, 380, 381, 384, 443, 444, 445, 483, 484, 610, 611, 612, 621, 633, 634, 635, 643, 644, 646, in 704..706, 718, 780, in 782..784 -> "DRAGON"
            197, 215, 228, 229, 261, 262, 302, 318, 319, 359, 430, 461, 491, 509, 510, 559, 560, 570, 571, 624, 625, 629, 630, 717, 799 -> "DARK"
            208, 227, 303, in 374..376, 379, 395, 436, 437, 462, 485, 599, 600, 601, 632, 638, 649, in 679..681, 707, 797 -> "STEEL"
            124, 131, 144, 220, 221, 225, 238, in 361..365, 378, 459, 460, 471, 473, 478, 582, 583, 584, 613, 614, 615, 712, 713 -> "ICE"
            else -> "NORMAL"
        }
    }
}

internal fun findNitroFsFileId(fnt: ByteArray, targetPath: String): Int? {
    val parts = targetPath.trim('/').split('/').filter { it.isNotEmpty() }
    if (parts.isEmpty()) return null

    var dirId = 0xF000
    for (depth in parts.indices) {
        val targetName = parts[depth]
        val isFinalFile = (depth == parts.lastIndex)
        val dirIdx = dirId - 0xF000
        val mainOff = dirIdx * 8
        if (mainOff < 0 || mainOff + 8 > fnt.size) return null

        var subOff = readNdsLe32Int(fnt, mainOff)
        var fileId = readNdsLe16Int(fnt, mainOff + 4)
        var matched = false

        while (subOff in 0 until fnt.size) {
            val typeLen = fnt[subOff].toInt() and 0xFF
            subOff++
            if (typeLen == 0) break
            val isSubDir = (typeLen and 0x80) != 0
            val nameLen = typeLen and 0x7F
            if (subOff + nameLen > fnt.size) return null
            val entryName = String(fnt, subOff, nameLen, Charsets.UTF_8)
            subOff += nameLen

            if (isSubDir) {
                if (subOff + 2 > fnt.size) return null
                val childDirId = readNdsLe16Int(fnt, subOff)
                subOff += 2
                if (!isFinalFile && entryName.equals(targetName, ignoreCase = true)) {
                    dirId = childDirId
                    matched = true
                    break
                }
            } else {
                if (isFinalFile && entryName.equals(targetName, ignoreCase = true)) {
                    return fileId
                }
                fileId++
            }
        }
        if (!matched) return null
    }
    return null
}

private fun readNdsLe16Int(d: ByteArray, o: Int): Int =
    (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)

private fun readNdsLe32Int(d: ByteArray, o: Int): Int =
    (d[o].toInt() and 0xFF) or
        ((d[o + 1].toInt() and 0xFF) shl 8) or
        ((d[o + 2].toInt() and 0xFF) shl 16) or
        ((d[o + 3].toInt() and 0xFF) shl 24)

internal fun readNarcEntrySlice(
    narc: ByteArray,
    btafOff: Int,
    numFiles: Int,
    dataBase: Int,
    index: Int
): ByteArray? {
    if (index !in 0 until numFiles) return null
    val entryOff = btafOff + 12 + index * 8
    if (entryOff + 8 > narc.size) return null
    val relStart = readNdsLe32Int(narc, entryOff)
    val relEnd = readNdsLe32Int(narc, entryOff + 4)
    val absStart = dataBase + relStart
    val absEnd = dataBase + relEnd
    if (absStart < dataBase || absEnd <= absStart || absEnd > narc.size) return null
    return narc.copyOfRange(absStart, absEnd)
}

internal fun isValidNcgrHeader(raw: ByteArray?): Boolean {
    if (raw == null || raw.size < 0x30) return false
    // Either raw RGCN or LZ-compressed (0x10 / 0x11)
    val b0 = raw[0].toInt() and 0xFF
    if (b0 == 0x10 || b0 == 0x11) {
        val outLen = (raw[1].toInt() and 0xFF) or
            ((raw[2].toInt() and 0xFF) shl 8) or
            ((raw[3].toInt() and 0xFF) shl 16)
        return outLen in 0x30..(2 * 1024 * 1024)
    }
    return raw[0] == 'R'.code.toByte() &&
        raw[1] == 'G'.code.toByte() &&
        raw[2] == 'C'.code.toByte() &&
        raw[3] == 'N'.code.toByte()
}

internal fun calibrateGen5NarcBaseOffset(
    narc: ByteArray,
    btafOff: Int,
    numFiles: Int,
    dataBase: Int
): Int {
    fun hasNcgr(idx: Int): Boolean = isValidNcgrHeader(readNarcEntrySlice(narc, btafOff, numFiles, dataBase, idx))

    val candidates = listOf(5, 7, 6, 8)
    // Strongest fingerprint: dimorphic Unfezant (#521) & Frillish (#592) have BOTH slots populated,
    // while Bulbasaur (#1) has male slot populated and female slot empty.
    for (base in candidates) {
        if (hasNcgr(base + 521 * 2) &&
            hasNcgr(base + 521 * 2 + 1) &&
            hasNcgr(base + 592 * 2) &&
            hasNcgr(base + 592 * 2 + 1) &&
            hasNcgr(base + 1 * 2) &&
            !hasNcgr(base + 1 * 2 + 1)
        ) {
            return base
        }
    }

    val sampleDexes = listOf(1, 4, 7, 25, 150, 387, 493, 494, 649)
    var bestBase = 5
    var bestScore = -1
    for (base in candidates) {
        val score = sampleDexes.count { hasNcgr(base + it * 2) }
        if (score > bestScore) {
            bestScore = score
            bestBase = base
        }
    }
    return bestBase
}

internal fun calibrateGen4NarcBaseOffset(
    narc: ByteArray,
    btafOff: Int,
    numFiles: Int,
    dataBase: Int
): Int {
    fun hasNcgr(idx: Int): Boolean = isValidNcgrHeader(readNarcEntrySlice(narc, btafOff, numFiles, dataBase, idx))
    val candidates = listOf(7, 6, 8)
    for (base in candidates) {
        if (hasNcgr(base + 1) && hasNcgr(base + 493)) return base
    }
    val sampleDexes = listOf(1, 4, 7, 25, 150, 387, 493)
    var bestBase = 7
    var bestScore = -1
    for (base in candidates) {
        val score = sampleDexes.count { hasNcgr(base + it) }
        if (score > bestScore) {
            bestScore = score
            bestBase = base
        }
    }
    return bestBase
}