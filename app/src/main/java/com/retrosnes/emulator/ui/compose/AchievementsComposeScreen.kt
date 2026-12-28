package com.retrosnes.emulator.ui.compose

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.retrosnes.emulator.library.AchievementItem
import com.retrosnes.emulator.library.ConsoleType
import com.retrosnes.emulator.library.GameAchievementsInfo
import com.retrosnes.emulator.library.GameCartridge
import com.retrosnes.emulator.library.RetroAchievementsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pantalla de Logros (RetroAchievements — Opción A: Caché local bajo demanda + Login opcional).
 * - Desde Biblioteca (`initialGame == null`): Nivel 1 (pestañas con siglas sin marcas + juegos) -> Nivel 2 (logros del juego).
 * - Desde juego activo (`initialGame != null`): abre directo en el Nivel 2 de ese juego.
 */
@Composable
fun AchievementsComposeScreen(
    games: List<GameCartridge>,
    initialGame: GameCartridge?,
    raSessionVersion: Int = 0,
    onOpenAccountDialog: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var selectedConsole by remember { mutableStateOf(initialGame?.console ?: ConsoleType.SNES) }
    var activeGame by remember(initialGame) { mutableStateOf(initialGame) }
    val raUsername = remember(activeGame, raSessionVersion) {
        if (RetroAchievementsManager.isConfigured(context)) {
            RetroAchievementsManager.getUsername(context)
        } else null
    }

    val countsByConsole = remember(games) {
        games.filter { !it.isSpacer }.groupingBy { it.console }.eachCount()
    }
    val consoleGames = remember(games, selectedConsole) {
        games.filter { !it.isSpacer && it.console == selectedConsole }.sortedBy { it.title.lowercase() }
    }

    val headerAccent = (activeGame?.console ?: selectedConsole).brandStyle().accent

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SFPocketColors.SurfaceCanvas)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
    ) {
        PocketCutoutHeaderStrip(accentColor = headerAccent)

        // ── Barra superior ──────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    if (activeGame != null && initialGame == null) {
                        activeGame = null
                    } else {
                        onClose()
                    }
                }
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.common_back),
                    tint = SFPocketColors.TextPrimary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = activeGame?.title ?: stringResource(R.string.ach_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = SFPocketColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (activeGame != null) {
                        stringResource(R.string.ach_console_sub, activeGame!!.console.brandStyle().shortLabel)
                    } else {
                        if (!raUsername.isNullOrBlank()) stringResource(R.string.ach_account_connected, raUsername)
                        else stringResource(R.string.ach_account_offline)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = SFPocketColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FilledTonalButton(
                onClick = onOpenAccountDialog,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = SFPocketColors.AccentGold.copy(alpha = 0.16f),
                    contentColor = SFPocketColors.AccentGold
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .padding(end = 4.dp)
                    .heightIn(min = 36.dp)
            ) {
                Icon(Icons.Rounded.Person, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(if (!raUsername.isNullOrBlank()) R.string.ach_btn_account else R.string.ach_btn_connect),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }

        val currentGame = activeGame
        if (currentGame == null) {
            // ── NIVEL 1: Pestañas con SOLO siglas (sin marcas) + lista de juegos ─
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ConsoleType.entries.forEach { console ->
                    val style = console.brandStyle()
                    PocketBadgeChip(
                        label = style.shortLabel,
                        selected = selectedConsole == console,
                        accentColor = style.accent,
                        onAccentColor = style.onAccent,
                        countBadge = countsByConsole[console] ?: 0,
                        onClick = { selectedConsole = console }
                    )
                }
            }
            HorizontalDivider(color = SFPocketColors.BorderSubtle)

            if (selectedConsole == ConsoleType.N3DS) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = SFPocketColors.SurfaceElevated,
                    border = BorderStroke(1.dp, SFPocketColors.BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = SFPocketColors.AccentGold,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.ach_3ds_tab_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = SFPocketColors.TextSecondary
                        )
                    }
                }
            }

            if (consoleGames.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.ach_empty_console, selectedConsole.brandStyle().shortLabel),
                        style = MaterialTheme.typography.bodyMedium,
                        color = SFPocketColors.TextSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(
                        items = consoleGames,
                        key = { "${it.console.id}_${it.crc32}_${it.uriString}" }
                    ) { game ->
                        val style = game.console.brandStyle()
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { activeGame = game },
                            shape = RoundedCornerShape(12.dp),
                            color = SFPocketColors.SurfaceCard,
                            border = BorderStroke(1.dp, SFPocketColors.BorderSubtle)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(style.accent)
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = style.shortLabel,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = style.onAccent
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = game.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SFPocketColors.TextPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = com.retrosnes.emulator.ui.AppLanguageManager.tr("View achievements", "Ver logros"),
                                    tint = SFPocketColors.TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // ── NIVEL 2: Detalle de logros del juego seleccionado ───────────
            GameAchievementsDetailView(
                game = currentGame,
                raSessionVersion = raSessionVersion,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )
        }
    }
}

@Composable
private fun GameAchievementsDetailView(
    game: GameCartridge,
    raSessionVersion: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var loading by remember(game, raSessionVersion) { mutableStateOf(true) }
    var info by remember(game, raSessionVersion) { mutableStateOf<GameAchievementsInfo?>(null) }

    LaunchedEffect(game, raSessionVersion) {
        loading = true
        info = null
        val uri = if (game.uriString.isNotBlank()) runCatching { Uri.parse(game.uriString) }.getOrNull() else null
        RetroAchievementsManager.fetchGameAchievements(
            context = context,
            console = game.console,
            gameTitle = game.title,
            uri = uri
        ) { fetched ->
            info = fetched
            loading = false
        }
    }

    HorizontalDivider(color = SFPocketColors.BorderSubtle)

    when {
        loading -> {
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(color = SFPocketColors.AccentGold)
                    Text(
                        stringResource(R.string.ach_loading),
                        style = MaterialTheme.typography.labelMedium,
                        color = SFPocketColors.TextSecondary
                    )
                }
            }
        }
        info == null || info!!.achievements.isEmpty() -> {
            Box(
                modifier = modifier.padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.widthIn(max = 360.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.EmojiEvents,
                        contentDescription = null,
                        tint = SFPocketColors.TextMuted,
                        modifier = Modifier.size(44.dp)
                    )
                    Text(
                        text = stringResource(
                            if (game.console == ConsoleType.N3DS) R.string.ach_3ds_unsupported_title
                            else R.string.ach_empty_game_title
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        color = SFPocketColors.TextPrimary,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = stringResource(
                            if (game.console == ConsoleType.N3DS) R.string.ach_3ds_unsupported_desc
                            else R.string.ach_empty_game_desc
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = SFPocketColors.TextSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
        else -> {
            val data = info!!
            val ratio = if (data.totalAchievements > 0) {
                (data.unlockedCount.toFloat() / data.totalAchievements.toFloat()).coerceIn(0f, 1f)
            } else 0f

            Column(modifier = modifier) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SFPocketColors.SurfaceCard)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.ach_progress, data.unlockedCount, data.totalAchievements),
                            style = MaterialTheme.typography.titleMedium,
                            color = SFPocketColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${data.earnedPoints} / ${data.totalPoints} PTS",
                            style = MaterialTheme.typography.labelMedium,
                            color = SFPocketColors.AccentGold,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    LinearProgressIndicator(
                        progress = { ratio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = SFPocketColors.AccentGold,
                        trackColor = SFPocketColors.SurfaceElevated
                    )
                }
                HorizontalDivider(color = SFPocketColors.BorderSubtle)

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(items = data.achievements, key = { it.id }) { ach ->
                        AchievementRowCard(ach = ach)
                    }
                }
            }
        }
    }
}

@Composable
private fun AchievementRowCard(ach: AchievementItem) {
    val context = LocalContext.current
    val badgeBmp by produceState<android.graphics.Bitmap?>(initialValue = null, key1 = ach.badgeName, key2 = ach.isUnlocked) {
        if (ach.badgeName.isNotBlank()) {
            value = withContext(Dispatchers.IO) {
                try {
                    RetroAchievementsManager.getBadgeBitmap(context, ach.badgeName, ach.isUnlocked)
                } catch (_: Throwable) {
                    null
                }
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = SFPocketColors.SurfaceCard,
        border = BorderStroke(
            width = 1.dp,
            color = if (ach.isUnlocked) SFPocketColors.AccentGold.copy(alpha = 0.65f) else SFPocketColors.BorderSubtle
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(SFPocketColors.SurfaceElevated),
                contentAlignment = Alignment.Center
            ) {
                val bmp = badgeBmp
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = ach.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = if (ach.isUnlocked) Icons.Rounded.EmojiEvents else Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = if (ach.isUnlocked) SFPocketColors.AccentGold else SFPocketColors.TextMuted,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = ach.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (ach.isUnlocked) SFPocketColors.AccentGold else SFPocketColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = ach.description,
                    style = MaterialTheme.typography.labelMedium,
                    color = SFPocketColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = stringResource(R.string.ach_points, ach.points),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (ach.isUnlocked) SFPocketColors.AccentGold else SFPocketColors.TextMuted
                )
                if (ach.isUnlocked) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Desbloqueado",
                        tint = SFPocketColors.AccentSuccess,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}
