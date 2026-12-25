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
    private const val CLEAN_CACHE_FLAG = "pkvault_clean_v6.flag"
    private const val POKE_ICON_BASE_PAL_TAG = 0xDAC0

    private val memoryCache = object : LruCache<String, Bitmap>(250) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.byteCount / 1024
        }
    }

    @Volatile
    private var isExtractionRunning = false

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

    fun triggerBackgroundExtraction(context: Context) {
        ensureCleanCache(context)
        if (isExtractionRunning) return
        val spritesDir = File(context.cacheDir, "pkvault_sprites").apply { if (!exists()) mkdirs() }
        if (File(spritesDir, "mon_1.png").exists() &&
            File(spritesDir, "mon_10.png").exists() &&
            File(spritesDir, "mon_237.png").exists() &&
            File(spritesDir, "mon_386.png").exists()
        ) {
            return
        }

        isExtractionRunning = true
        val appContext = context.applicationContext
        Thread({
            try {
                var extractedTotal = 0

                // 1. Buscar en CartridgeManager (primero juegos GBA, luego cualquier entrada con ROM GBA)
                val games = CartridgeManager.getSavedGames(appContext)
                val prioritizedGames = games.sortedByDescending { it.console == ConsoleType.GBA }

                for (g in prioritizedGames) {
                    val uri = try { Uri.parse(g.uriString) } catch (_: Exception) { continue }
                    val bytes = readBytesFromUriOrFile(appContext, uri) ?: continue
                    val (romBytes, _) = extractRomBytes(bytes, g.title)
                    if (romBytes.size >= 0x400000 && isLikelyGbaRom(romBytes)) {
                        val count = extractSpritesFromGbaRom(appContext, romBytes)
                        if (count > 0) {
                            extractedTotal = count
                            Log.i(TAG, "Extraídos $count sprites oficiales desde ROM: ${g.title}")
                            break
                        }
                    }
                }

                // 2. Respaldo: escanear directorios locales de la app por si la ROM está en filesDir / externalFilesDir
                if (extractedTotal == 0) {
                    val candidateDirs = listOfNotNull(
                        appContext.filesDir,
                        appContext.getExternalFilesDir(null),
                        CartridgeManager.getSavesDir(appContext).parentFile
                    )
                    for (dir in candidateDirs) {
                        if (extractedTotal > 0) break
                        val romFiles = findRomFilesRecursive(dir, maxDepth = 2)
                        for (f in romFiles) {
                            val raw = try { f.readBytes() } catch (_: Exception) { continue }
                            val (romBytes, _) = extractRomBytes(raw, f.name)
                            if (romBytes.size >= 0x400000 && isLikelyGbaRom(romBytes)) {
                                val count = extractSpritesFromGbaRom(appContext, romBytes)
                                if (count > 0) {
                                    extractedTotal = count
                                    Log.i(TAG, "Extraídos $count sprites oficiales desde archivo local: ${f.name}")
                                    break
                                }
                            }
                        }
                    }
                }

                if (extractedTotal > 0) {
                    memoryCache.evictAll()
                    Handler(Looper.getMainLooper()).post {
                        onSpritesExtractedListener?.invoke()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error durante extracción de sprites GBA: ${e.message}")
            } finally {
                isExtractionRunning = false
            }
        }, "PKVault-SpriteExtractor").start()
    }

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
            in 1..3, in 152..154, in 252..254, 43, 44, 45, 69, 70, 71, 102, 103, 114 -> "GRASS"
            in 4..6, in 155..157, in 255..257, 37, 38, 58, 59, 77, 78, 126, 136, 146 -> "FIRE"
            in 7..9, in 158..160, in 258..260, 54, 55, 60, 61, 62, 72, 73, 79, 80, 86, 87, 90, 91, in 98..99, in 116..121, in 129..131, 134, in 138..141 -> "WATER"
            25, 26, 81, 82, 100, 101, 125, 135, 145, 172, in 179..181, in 309..312 -> "ELECTRIC"
            in 10..15, in 46..49, 123, 127, in 165..168, 204, 205, 212, 213, 214, in 265..269 -> "BUG"
            in 16..18, 21, 22, 83, 84, 85, 142, 144, 149, 163, 164, 198, 225, 227, in 276..279 -> "FLYING"
            23, 24, in 29..34, 41, 42, 88, 89, 109, 110, 169, 316, 317 -> "POISON"
            27, 28, 50, 51, 104, 105, 111, 112, 231, 232, in 328..330 -> "GROUND"
            in 74..76, 95, 185, in 246..248, 299, in 304..306, in 345..348, 377 -> "ROCK"
            in 63..65, 96, 97, 122, 124, 150, 151, 196, in 201..203, in 280..282, 358, 386 -> "PSYCHIC"
            in 92..94, 200, in 353..356 -> "GHOST"
            56, 57, in 66..68, 106, 107, 236, 237, 296, 297 -> "FIGHTING"
            147, 148, 230, 334, in 371..373, 380, 381, 384 -> "DRAGON"
            197, 215, 228, 229, 261, 262, 302, 318, 319, 359 -> "DARK"
            208, 227, 303, in 374..376, 379 -> "STEEL"
            124, 131, 144, 220, 221, 225, 238, in 361..365, 378 -> "ICE"
            else -> "NORMAL"
        }
    }
}
