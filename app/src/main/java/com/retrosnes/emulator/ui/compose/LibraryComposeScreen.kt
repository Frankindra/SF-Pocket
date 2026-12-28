package com.retrosnes.emulator.ui.compose

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.retrosnes.emulator.R
import com.retrosnes.emulator.library.CartridgeManager
import com.retrosnes.emulator.library.ConsoleType
import com.retrosnes.emulator.library.GameCartridge
import com.retrosnes.emulator.library.PlaytimeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale

/**
 * Caché ligera en memoria para portadas cargadas en background (cero decodificación en hilo UI).
 */
object LibraryCoverCache {
    private val cache = object : LruCache<String, Bitmap>(64) {}
    fun get(key: String): Bitmap? = cache.get(key)
    fun put(key: String, bmp: Bitmap) { cache.put(key, bmp) }
    fun clear() { cache.evictAll() }
}

private val ALPHABET_RAIL_CHARS: List<Char> = listOf('#') + ('A'..'Z').toList()

private fun normalizeLeadingIndexChar(title: String): Char {
    val trimmed = title.trim()
    if (trimmed.isEmpty()) return '#'
    val nfd = Normalizer.normalize(trimmed.take(1), Normalizer.Form.NFD)
    val base = nfd.firstOrNull { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        ?.uppercaseChar() ?: return '#'
    return if (base in 'A'..'Z') base else '#'
}

/**
 * Biblioteca unificada SF-Pocket ("Obsidian & Crystal") en Jetpack Compose.
 * - Funciona sin trabas en Vertical, 1:1, 4:3 y Horizontal panorámico.
 * - Pestañas dinámicas (solo muestra consolas con ROMs detectadas).
 * - Top 6 recientes al inicio de TODAS (también repetidos en su letra A–Z).
 * - Barra rápida A–Z a la derecha en cada pestaña.
 * - Carga 100% asíncrona de carátulas y tiempos jugados.
 */
@Composable
fun LibraryComposeScreen(
    games: List<GameCartridge>,
    isRomLoaded: Boolean,
    isScanning: Boolean,
    selectedConsole: ConsoleType?,
    showFavoritesOnly: Boolean = false,
    coverCacheVersion: Int = 0,
    recentGamesVersion: Int = 0,
    coverScrapeRunning: Boolean = false,
    coverScrapeProgress: Pair<Int, Int>? = null,
    p2SelectionMode: Boolean = false,
    availableUpdateTag: String? = null,
    availableUpdateUrl: String? = null,
    onOpenUpdateUrl: (String) -> Unit = {},
    onSelectConsole: (ConsoleType?) -> Unit,
    onSelectFavoritesOnly: () -> Unit = {},
    onLaunchGame: (GameCartridge) -> Unit,
    onPickFolder: () -> Unit,
    onScrapeCovers: () -> Unit = {},
    onCancelScrapeCovers: () -> Unit = {},
    onOpenPkVault: () -> Unit,
    onOpenTamagotchi: () -> Unit,
    onOpenAchievements: () -> Unit,
    onOpenLanguage: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    onBackToGame: () -> Unit,
    onGameLongClick: (GameCartridge) -> Unit
) {
    val context = LocalContext.current
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    var searchVisible by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var activeRailLetter by remember { mutableStateOf<Char?>(null) }
    val headerAccent = if (showFavoritesOnly) SFPocketColors.AccentGold else (selectedConsole?.brandStyle()?.accent ?: SFPocketColors.AccentCyan)

    val is3dsSupported = remember(context) {
        com.retrosnes.emulator.core.AzaharRfEngine.isSupportedOnDevice(context)
    }
    val visibleGames = remember(games, is3dsSupported) {
        if (is3dsSupported) games else games.filter { it.console != ConsoleType.N3DS }
    }

    val countsByConsole = remember(visibleGames) {
        visibleGames.filter { !it.isSpacer }.groupingBy { it.console }.eachCount()
    }

    val availableConsoles = remember(countsByConsole) {
        ConsoleType.entries.filter { (countsByConsole[it] ?: 0) > 0 }
    }

    // Si se re-escanea y la consola seleccionada ya no tiene ROMs, volver a TODAS
    LaunchedEffect(availableConsoles, selectedConsole, showFavoritesOnly) {
        if (!showFavoritesOnly && selectedConsole != null && (countsByConsole[selectedConsole] ?: 0) == 0) {
            onSelectConsole(null)
        }
    }

    // Reiniciar scroll al cambiar de pestaña
    LaunchedEffect(selectedConsole, showFavoritesOnly) {
        gridState.scrollToItem(0)
        activeRailLetter = null
    }

    val favoriteGames = remember(visibleGames, coverCacheVersion) {
        visibleGames.filter { g ->
            !g.isSpacer && try {
                CartridgeManager.isFavoriteGame(context, g.console, g.crc32, g.title)
            } catch (_: Throwable) {
                false
            }
        }
    }

    // Si se quita el último favorito estando en la pestaña ★ FAVORITOS, volver a TODAS
    LaunchedEffect(favoriteGames.isEmpty(), showFavoritesOnly) {
        if (showFavoritesOnly && favoriteGames.isEmpty()) {
            onSelectConsole(null)
        }
    }

    val filteredGames = remember(visibleGames, selectedConsole, showFavoritesOnly, searchQuery, favoriteGames) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        val base = if (showFavoritesOnly) favoriteGames else visibleGames
        base.filter { g ->
            !g.isSpacer &&
                (showFavoritesOnly || selectedConsole == null || g.console == selectedConsole) &&
                (q.isEmpty() || g.title.lowercase(Locale.ROOT).contains(q) || g.console.displayName.lowercase(Locale.ROOT).contains(q))
        }.sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    // Top 6 últimos jugados en la pestaña TODAS (también se mantienen abajo en su letra A–Z)
    val recentTop6 = remember(visibleGames, recentGamesVersion) {
        val active = visibleGames.filter { !it.isSpacer }
        if (active.isEmpty()) {
            emptyList()
        } else {
            val savedRecents = try {
                CartridgeManager.getRecentGames(context)
            } catch (_: Throwable) {
                emptyList()
            }
            val matched = mutableListOf<GameCartridge>()
            val seenKeys = HashSet<String>()
            for (r in savedRecents) {
                val match = active.firstOrNull { it.uriString == r.uriString }
                    ?: if (r.crc32 != 0L) active.firstOrNull { it.console == r.console && it.crc32 == r.crc32 } else null
                    ?: active.firstOrNull { it.console == r.console && it.title.equals(r.title, ignoreCase = true) }
                if (match != null) {
                    val key = "${match.console.id}_${match.crc32}_${match.uriString}"
                    if (seenKeys.add(key)) {
                        matched.add(match)
                        if (matched.size >= 6) break
                    }
                }
            }
            matched
        }
    }

    val showRecentSection = !showFavoritesOnly && selectedConsole == null && searchQuery.isBlank() && recentTop6.isNotEmpty()
    val alphaStartOffset = if (showRecentSection) (1 + recentTop6.size + 1) else 0

    val letterToGridIndex = remember(filteredGames, alphaStartOffset) {
        val map = LinkedHashMap<Char, Int>()
        filteredGames.forEachIndexed { idx, g ->
            val ch = normalizeLeadingIndexChar(g.title)
            if (!map.containsKey(ch)) {
                map[ch] = alphaStartOffset + idx
            }
        }
        map
    }

    val showAlphaRail = filteredGames.isNotEmpty() && searchQuery.isBlank()

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(SFPocketColors.SurfaceCanvas)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
    ) {
        val screenMaxWidth = maxWidth
        val isSquareOrWide = (maxWidth / maxHeight.coerceAtLeast(1.dp)) >= 0.85f
        val minCellDp = if (isSquareOrWide) 114.dp else 108.dp

        Column(modifier = Modifier.fillMaxSize()) {
            // ── Franja temática superior segura para notch / cámara ─────────
            PocketCutoutHeaderStrip(accentColor = headerAccent)

            // ── Banner de selección de P2 (Cable Link local) ────────────────
            AnimatedVisibility(visible = p2SelectionMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SFPocketColors.AccentGold.copy(alpha = 0.16f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Cable, contentDescription = null, tint = SFPocketColors.AccentGold, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.lib_pick_p2_banner),
                        style = MaterialTheme.typography.labelMedium,
                        color = SFPocketColors.AccentGold,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // ── Barra superior limpia ───────────────────────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!p2SelectionMode && !availableUpdateUrl.isNullOrBlank()) {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onOpenUpdateUrl(availableUpdateUrl) }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.lib_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = Color(0xFF38BDF8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (!availableUpdateTag.isNullOrBlank()) {
                                stringResource(R.string.lib_update_available_tag, availableUpdateTag)
                            } else {
                                stringResource(R.string.lib_update_available)
                            },
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF7DD3FC),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    Text(
                        text = if (p2SelectionMode) stringResource(R.string.lib_pick_p2) else stringResource(R.string.lib_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = SFPocketColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.weight(1f))

                TopBarIconButton(
                    icon = if (searchVisible) Icons.Rounded.Close else Icons.Rounded.Search,
                    contentDescription = stringResource(R.string.lib_search_games),
                    onClick = {
                        searchVisible = !searchVisible
                        if (!searchVisible) searchQuery = ""
                    }
                )
                if (!p2SelectionMode) {
                    TopBarIconButton(
                        icon = Icons.Rounded.ImageSearch,
                        contentDescription = stringResource(R.string.lib_covers),
                        tint = if (coverScrapeRunning) SFPocketColors.AccentGold else SFPocketColors.AccentCyan,
                        onClick = {
                            if (coverScrapeRunning) onCancelScrapeCovers() else onScrapeCovers()
                        }
                    )
                    TopBarIconButton(
                        icon = Icons.Rounded.CreateNewFolder,
                        contentDescription = stringResource(R.string.lib_choose_folder),
                        tint = SFPocketColors.AccentCyan,
                        onClick = onPickFolder
                    )
                    TopBarIconButton(
                        icon = Icons.Rounded.Inventory2,
                        contentDescription = "PK-Vault",
                        tint = ConsoleType.GBA.brandStyle().accent,
                        onClick = onOpenPkVault
                    )
                    TopBarIconButton(
                        icon = Icons.Rounded.Pets,
                        contentDescription = stringResource(R.string.qm_buddy_section),
                        tint = ConsoleType.GB.brandStyle().accent,
                        onClick = onOpenTamagotchi
                    )
                    TopBarIconButton(
                        icon = Icons.Rounded.EmojiEvents,
                        contentDescription = stringResource(R.string.ach_title),
                        tint = SFPocketColors.AccentGold,
                        onClick = onOpenAchievements
                    )
                    TopBarIconButton(
                        icon = Icons.Rounded.Translate,
                        contentDescription = stringResource(R.string.lang_title),
                        tint = SFPocketColors.TextSecondary,
                        onClick = onOpenLanguage
                    )
                    TopBarIconButton(
                        icon = Icons.Rounded.Info,
                        contentDescription = stringResource(R.string.about_title),
                        tint = SFPocketColors.TextSecondary,
                        onClick = onOpenAbout
                    )
                }
                if (p2SelectionMode) {
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick = onBackToGame,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SFPocketColors.SurfaceElevated,
                            contentColor = SFPocketColors.TextPrimary
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.heightIn(min = 36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.common_cancel),
                            modifier = Modifier.size(18.dp)
                        )
                        if (screenMaxWidth > 420.dp) {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.common_cancel),
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // ── Progreso de descarga de portadas (con cancelar) ─────────────
            AnimatedVisibility(visible = coverScrapeRunning) {
                val cur = coverScrapeProgress?.first ?: 0
                val tot = (coverScrapeProgress?.second ?: 0).coerceAtLeast(1)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SFPocketColors.SurfaceCard)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.ImageSearch,
                            contentDescription = null,
                            tint = SFPocketColors.AccentCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.lib_covers_progress, cur, tot),
                            style = MaterialTheme.typography.labelMedium,
                            color = SFPocketColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onCancelScrapeCovers,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            modifier = Modifier.heightIn(min = 28.dp)
                        ) {
                            Text(stringResource(R.string.common_cancel), color = SFPocketColors.AccentDanger, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    LinearProgressIndicator(
                        progress = { (cur.toFloat() / tot.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = SFPocketColors.AccentCyan,
                        trackColor = SFPocketColors.SurfaceElevated
                    )
                }
            }

            // ── Buscador desplegable ────────────────────────────────────────
            AnimatedVisibility(visible = searchVisible) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    placeholder = {
                        Text(
                            stringResource(R.string.lib_search_hint),
                            color = SFPocketColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    leadingIcon = {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = SFPocketColors.TextSecondary)
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_clear), tint = SFPocketColors.TextSecondary)
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SFPocketColors.AccentCyan,
                        unfocusedBorderColor = SFPocketColors.BorderSubtle,
                        focusedTextColor = SFPocketColors.TextPrimary,
                        unfocusedTextColor = SFPocketColors.TextPrimary,
                        focusedContainerColor = SFPocketColors.SurfaceCard,
                        unfocusedContainerColor = SFPocketColors.SurfaceCard,
                        cursorColor = SFPocketColors.AccentCyan
                    )
                )
            }

            // ── Pestañas con color para TODAS + ★ FAVORITOS (si existen) + 8 consolas ─
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val totalGames = countsByConsole.values.sum()
                PocketBadgeChip(
                    label = stringResource(R.string.lib_tab_all),
                    selected = !showFavoritesOnly && selectedConsole == null,
                    accentColor = SFPocketColors.AccentCyan,
                    onAccentColor = SFPocketColors.OnAccentCyan,
                    countBadge = totalGames,
                    onClick = { onSelectConsole(null) }
                )
                if (favoriteGames.isNotEmpty()) {
                    PocketBadgeChip(
                        label = stringResource(R.string.lib_tab_favorites),
                        selected = showFavoritesOnly,
                        accentColor = SFPocketColors.AccentGold,
                        onAccentColor = SFPocketColors.OnAccentGold,
                        countBadge = favoriteGames.size,
                        onClick = onSelectFavoritesOnly
                    )
                }
                availableConsoles.forEach { console ->
                    val style = console.brandStyle()
                    val count = countsByConsole[console] ?: 0
                    PocketBadgeChip(
                        label = style.shortLabel,
                        selected = !showFavoritesOnly && selectedConsole == console,
                        accentColor = style.accent,
                        onAccentColor = style.onAccent,
                        countBadge = count,
                        onClick = { onSelectConsole(console) }
                    )
                }
            }

            if (isScanning) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = SFPocketColors.AccentCyan,
                    trackColor = SFPocketColors.SurfaceCard
                )
            } else {
                HorizontalDivider(color = SFPocketColors.BorderSubtle, thickness = 1.dp)
            }

            // ── Cuadrícula de juegos o estado vacío ─────────────────────────
            if (filteredGames.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.widthIn(max = 360.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(SFPocketColors.SurfaceElevated),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SportsEsports,
                                contentDescription = null,
                                tint = SFPocketColors.AccentCyan,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Text(
                            text = if (searchQuery.isNotBlank()) {
                                stringResource(R.string.lib_empty_search, searchQuery)
                            } else if (selectedConsole != null) {
                                stringResource(R.string.lib_empty_console, selectedConsole.displayName)
                            } else {
                                stringResource(R.string.lib_empty_title)
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = SFPocketColors.TextPrimary,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = stringResource(R.string.lib_empty_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = SFPocketColors.TextSecondary,
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onClick = onPickFolder,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SFPocketColors.AccentCyan,
                                contentColor = SFPocketColors.OnAccentCyan
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.lib_choose_folder_btn), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    val isCompactRailHeight = maxHeight < 460.dp

                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(minSize = minCellDp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 12.dp,
                            top = 12.dp,
                            end = if (showAlphaRail) 30.dp else 12.dp,
                            bottom = if (isRomLoaded && !p2SelectionMode) 88.dp else 12.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (showRecentSection) {
                            item(
                                key = "header_recent",
                                span = { GridItemSpan(maxLineSpan) }
                            ) {
                                LibrarySectionHeader(
                                    title = stringResource(R.string.lib_section_recent),
                                    accentColor = SFPocketColors.AccentCyan
                                )
                            }
                            items(
                                items = recentTop6,
                                key = { "recent_${it.console.id}_${it.crc32}_${it.uriString}" }
                            ) { game ->
                                GameCartridgeCard(
                                    game = game,
                                    context = context,
                                    coverCacheVersion = coverCacheVersion,
                                    onClick = { onLaunchGame(game) },
                                    onLongClick = { onGameLongClick(game) }
                                )
                            }
                            item(
                                key = "header_all_az",
                                span = { GridItemSpan(maxLineSpan) }
                            ) {
                                LibrarySectionHeader(
                                    title = stringResource(R.string.lib_section_all_az),
                                    accentColor = headerAccent,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                        }

                        items(
                            items = filteredGames,
                            key = { "${it.console.id}_${it.crc32}_${it.uriString}" }
                        ) { game ->
                            GameCartridgeCard(
                                game = game,
                                context = context,
                                coverCacheVersion = coverCacheVersion,
                                onClick = { onLaunchGame(game) },
                                onLongClick = { onGameLongClick(game) }
                            )
                        }
                    }

                    if (showAlphaRail) {
                        AlphabetFastScrollRail(
                            availableLetters = letterToGridIndex.keys,
                            activeLetter = activeRailLetter,
                            accentColor = headerAccent,
                            compact = isCompactRailHeight,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxHeight()
                                .padding(
                                    top = 6.dp,
                                    end = 3.dp,
                                    bottom = if (isRomLoaded && !p2SelectionMode) 80.dp else 8.dp
                                ),
                            onSelectLetter = { ch ->
                                activeRailLetter = ch
                                val targetIdx = findNearestGridIndex(ch, letterToGridIndex)
                                if (targetIdx != null) {
                                    scope.launch { gridState.scrollToItem(targetIdx) }
                                }
                            },
                            onGestureEnd = { activeRailLetter = null }
                        )
                    }

                    // Indicador flotante de letra al deslizar la barra A–Z
                    androidx.compose.animation.AnimatedVisibility(
                        visible = activeRailLetter != null,
                        enter = fadeIn() + scaleIn(initialScale = 0.8f),
                        exit = fadeOut() + scaleOut(targetScale = 0.8f),
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 44.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(SFPocketColors.SurfaceElevated.copy(alpha = 0.94f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = activeRailLetter?.toString().orEmpty(),
                                fontSize = 26.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = headerAccent
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = isRomLoaded && !p2SelectionMode,
            enter = fadeIn() + scaleIn(initialScale = 0.85f),
            exit = fadeOut() + scaleOut(targetScale = 0.85f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 18.dp)
        ) {
            ExtendedFloatingActionButton(
                onClick = onBackToGame,
                containerColor = SFPocketColors.AccentCyan,
                contentColor = SFPocketColors.OnAccentCyan,
                shape = RoundedCornerShape(16.dp),
                elevation = FloatingActionButtonDefaults.elevation(
                    defaultElevation = 8.dp,
                    pressedElevation = 12.dp
                ),
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(R.string.lib_resume_game)
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.lib_resume_game),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            )
        }
    }
}

@Composable
private fun LibrarySectionHeader(
    title: String,
    accentColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(14.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accentColor)
        )
        Text(
            text = title.uppercase(Locale.ROOT),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.ExtraBold,
            color = SFPocketColors.TextSecondary,
            letterSpacing = 0.8.sp,
            maxLines = 1
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = SFPocketColors.BorderSubtle,
            thickness = 1.dp
        )
    }
}

private fun findNearestGridIndex(letter: Char, map: Map<Char, Int>): Int? {
    map[letter]?.let { return it }
    val pos = ALPHABET_RAIL_CHARS.indexOf(letter)
    if (pos < 0) return null
    for (i in pos + 1 until ALPHABET_RAIL_CHARS.size) {
        map[ALPHABET_RAIL_CHARS[i]]?.let { return it }
    }
    for (i in pos - 1 downTo 0) {
        map[ALPHABET_RAIL_CHARS[i]]?.let { return it }
    }
    return null
}

@Composable
private fun AlphabetFastScrollRail(
    availableLetters: Set<Char>,
    activeLetter: Char?,
    accentColor: androidx.compose.ui.graphics.Color,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onSelectLetter: (Char) -> Unit,
    onGestureEnd: () -> Unit
) {
    var railHeightPx by remember { mutableIntStateOf(1) }
    val currentOnSelect by rememberUpdatedState(onSelectLetter)
    val currentOnGestureEnd by rememberUpdatedState(onGestureEnd)

    fun letterAtY(y: Float): Char {
        val frac = (y / railHeightPx.coerceAtLeast(1).toFloat()).coerceIn(0f, 0.9999f)
        val idx = (frac * ALPHABET_RAIL_CHARS.size).toInt().coerceIn(0, ALPHABET_RAIL_CHARS.lastIndex)
        return ALPHABET_RAIL_CHARS[idx]
    }

    Column(
        modifier = modifier
            .width(22.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(SFPocketColors.SurfaceCard.copy(alpha = 0.62f))
            .padding(vertical = 3.dp)
            .onSizeChanged { railHeightPx = it.height.coerceAtLeast(1) }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { offset ->
                        currentOnSelect(letterAtY(offset.y))
                        tryAwaitRelease()
                        currentOnGestureEnd()
                    }
                )
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { offset -> currentOnSelect(letterAtY(offset.y)) },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        currentOnSelect(letterAtY(change.position.y))
                    },
                    onDragEnd = { currentOnGestureEnd() },
                    onDragCancel = { currentOnGestureEnd() }
                )
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly
    ) {
        val letterSize = if (compact) 7.5.sp else 9.sp
        val letterLine = if (compact) 8.5.sp else 10.sp
        ALPHABET_RAIL_CHARS.forEach { ch ->
            val isActive = (ch == activeLetter)
            val isPresent = ch in availableLetters
            Text(
                text = ch.toString(),
                fontSize = if (isActive) letterSize * 1.15f else letterSize,
                lineHeight = letterLine,
                fontWeight = if (isActive || isPresent) FontWeight.Bold else FontWeight.Normal,
                color = when {
                    isActive -> accentColor
                    isPresent -> SFPocketColors.TextPrimary.copy(alpha = 0.88f)
                    else -> SFPocketColors.TextMuted.copy(alpha = 0.30f)
                },
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun TopBarIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    tint: androidx.compose.ui.graphics.Color = SFPocketColors.TextPrimary,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(40.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GameCartridgeCard(
    game: GameCartridge,
    context: android.content.Context,
    coverCacheVersion: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val style = game.console.brandStyle()
    val cacheKey = "${game.console.id}_${game.crc32}_${game.title}_v$coverCacheVersion"

    val isFavorite = remember(game.console, game.crc32, game.title, coverCacheVersion) {
        try {
            CartridgeManager.isFavoriteGame(context, game.console, game.crc32, game.title)
        } catch (_: Throwable) {
            false
        }
    }

    val coverBitmap by produceState<Bitmap?>(initialValue = LibraryCoverCache.get(cacheKey), key1 = cacheKey) {
        val cached = LibraryCoverCache.get(cacheKey)
        if (cached != null && !cached.isRecycled) {
            value = cached
            return@produceState
        }
        val loaded = withContext(Dispatchers.IO) {
            try {
                if (game.console == ConsoleType.NDS ||
                    game.console == ConsoleType.PSP ||
                    game.console == ConsoleType.N3DS
                ) {
                    val uri = android.net.Uri.parse(game.uriString)
                    val hintName = uri.lastPathSegment?.substringAfterLast('/') ?: game.title
                    CartridgeManager.tryAutoExtractEmbeddedCover(
                        context, game.console, uri, hintName, game.crc32, game.title
                    )
                }
                CartridgeManager.getCartridgeBitmap(context, game.crc32, game.title, game.console, 280)
            } catch (_: Throwable) {
                null
            }
        }
        if (loaded != null) {
            LibraryCoverCache.put(cacheKey, loaded)
            value = loaded
        }
    }

    val playtimeLabel = remember(game.crc32, game.title) {
        try {
            val ms = PlaytimeManager.getPlaytimeMs(context, game.crc32)
            val mins = (ms / 60_000L).toInt()
            when {
                mins >= 60 -> "${mins / 60}h ${mins % 60}m"
                mins > 0 -> "${mins}m"
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        shape = RoundedCornerShape(14.dp),
        color = SFPocketColors.SurfaceCard,
        border = BorderStroke(1.dp, SFPocketColors.BorderSubtle)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.92f)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(style.container, SFPocketColors.SurfaceElevated)
                        )
                    )
                    .padding(6.dp),
                contentAlignment = Alignment.Center
            ) {
                val bmp = coverBitmap
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = game.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.SportsEsports,
                        contentDescription = null,
                        tint = style.accent.copy(alpha = 0.65f),
                        modifier = Modifier.size(34.dp)
                    )
                }

                // Badge de consola con contraste garantizado
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .clip(RoundedCornerShape(6.dp))
                        .background(style.accent)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = style.shortLabel,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = style.onAccent,
                        maxLines = 1
                    )
                }

                if (isFavorite) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .clip(CircleShape)
                            .background(SFPocketColors.SurfaceCanvas.copy(alpha = 0.85f))
                            .padding(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = stringResource(R.string.lib_favorite),
                            tint = SFPocketColors.AccentGold,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }

                if (playtimeLabel != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .clip(RoundedCornerShape(6.dp))
                            .background(SFPocketColors.SurfaceCanvas.copy(alpha = 0.85f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = playtimeLabel,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SFPocketColors.TextPrimary,
                            maxLines = 1
                        )
                    }
                }
            }

            Text(
                text = game.title,
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = SFPocketColors.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 38.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }
    }
}
