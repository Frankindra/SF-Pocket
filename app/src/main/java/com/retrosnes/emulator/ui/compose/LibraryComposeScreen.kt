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
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import kotlinx.coroutines.withContext

/**
 * Caché ligera en memoria para portadas cargadas en background (cero decodificación en hilo UI).
 */
object LibraryCoverCache {
    private val cache = object : LruCache<String, Bitmap>(64) {}
    fun get(key: String): Bitmap? = cache.get(key)
    fun put(key: String, bmp: Bitmap) { cache.put(key, bmp) }
    fun clear() { cache.evictAll() }
}

/**
 * Biblioteca unificada SF-Pocket ("Obsidian & Crystal") en Jetpack Compose.
 * - Funciona sin trabas en Vertical, 1:1, 4:3 y Horizontal panorámico.
 * - Pestañas con colores de marca verificados para TODAS + las 8 consolas.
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
    coverScrapeRunning: Boolean = false,
    coverScrapeProgress: Pair<Int, Int>? = null,
    p2SelectionMode: Boolean = false,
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
    var searchVisible by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val headerAccent = if (showFavoritesOnly) SFPocketColors.AccentGold else (selectedConsole?.brandStyle()?.accent ?: SFPocketColors.AccentCyan)

    val countsByConsole = remember(games) {
        games.filter { !it.isSpacer }.groupingBy { it.console }.eachCount()
    }

    val favoriteGames = remember(games, coverCacheVersion) {
        games.filter { g ->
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

    val filteredGames = remember(games, selectedConsole, showFavoritesOnly, searchQuery, favoriteGames) {
        val q = searchQuery.trim().lowercase()
        val base = if (showFavoritesOnly) favoriteGames else games
        base.filter { g ->
            !g.isSpacer &&
                (showFavoritesOnly || selectedConsole == null || g.console == selectedConsole) &&
                (q.isEmpty() || g.title.lowercase().contains(q) || g.console.displayName.lowercase().contains(q))
        }.sortedBy { it.title.lowercase() }
    }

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
                Text(
                    text = if (p2SelectionMode) stringResource(R.string.lib_pick_p2) else stringResource(R.string.lib_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = SFPocketColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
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
                ConsoleType.entries.forEach { console ->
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
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = minCellDp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        top = 12.dp,
                        end = 12.dp,
                        bottom = if (isRomLoaded && !p2SelectionMode) 88.dp else 12.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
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
