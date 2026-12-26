package com.retrosnes.emulator.ui.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.retrosnes.emulator.ui.AppLanguageMode
import com.superfrank.pocketbuddy.TamagotchiOverlayWidget

/**
 * Public GitHub repository URL for SF-Pocket.
 * Leave blank until the repository is published; once set, tapping the GitHub card opens it directly.
 */
const val SF_POCKET_GITHUB_URL = "https://github.com/Frankindra/SF-Pocket"

enum class ComposeOverlayRoute {
    NONE,
    LIBRARY,
    QUICK_MENU,
    POCKET_BUDDY,
    ACHIEVEMENTS
}

/**
 * Single observable state driving the Jetpack Compose overlay inside MainActivity.
 */
class ComposeUiState {
    var route by mutableStateOf(ComposeOverlayRoute.NONE)
    var games by mutableStateOf<List<GameCartridge>>(emptyList())
    var selectedConsole by mutableStateOf<ConsoleType?>(null)
    var showFavoritesOnly by mutableStateOf(false)
    var isScanning by mutableStateOf(false)
    var isRomLoaded by mutableStateOf(false)
    var coverCacheVersion by mutableIntStateOf(0)
    var recentGamesVersion by mutableIntStateOf(0)
    var coverScrapeRunning by mutableStateOf(false)
    var coverScrapeProgress by mutableStateOf<Pair<Int, Int>?>(null)
    var scrapeCancelConfirmVisible by mutableStateOf(false)
    var languageModalVisible by mutableStateOf(false)
    var currentLanguageMode by mutableStateOf(AppLanguageMode.SYSTEM)
    var p2SelectionMode by mutableStateOf(false)
    var gameActionTarget by mutableStateOf<GameCartridge?>(null)
    var menuSnapshot by mutableStateOf<QuickMenuSnapshot?>(null)
    var buddyOverlayVisible by mutableStateOf(false)
    var achievementsInitialGame by mutableStateOf<GameCartridge?>(null)
    var raSessionVersion by mutableIntStateOf(0)
    var aboutModalVisible by mutableStateOf(false)
    var n64TransferPakPickerVisible by mutableStateOf(false)
    var n64TransferPakLinkedTitle by mutableStateOf<String?>(null)
    var n64TransferPakRestartPrompt by mutableStateOf<Pair<String, Int>?>(null)
    var n64TransferPakNoSaveDialog by mutableStateOf<String?>(null)
    var availableUpdateTag by mutableStateOf<String?>(null)
    var availableUpdateUrl by mutableStateOf<String?>(null)
}

@Composable
fun ComposeOverlayHost(
    state: ComposeUiState,
    tamagotchiWidget: TamagotchiOverlayWidget,
    onLaunchGame: (GameCartridge) -> Unit,
    onPickFolder: () -> Unit,
    onScrapeCovers: () -> Unit,
    onCancelScrapeCovers: () -> Unit,
    onConfirmCancelScrapeAndContinue: () -> Unit,
    onDismissCancelScrapeDialog: () -> Unit,
    onToggleFavoriteGame: (GameCartridge) -> Unit,
    onPinGameToHomeScreen: (GameCartridge) -> Unit,
    onSelectLanguageMode: (AppLanguageMode) -> Unit,
    onOpenPkVault: () -> Unit,
    onOpenTamagotchi: () -> Unit,
    onToggleBuddyOverlay: (Boolean) -> Unit,
    onOpenAchievements: () -> Unit,
    onOpenRaAccountDialog: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenGithubUrl: () -> Unit,
    onOpenUpdateUrl: (String) -> Unit = {},
    onSelectN64TransferPakGame: (GameCartridge) -> Unit,
    onUnlinkN64TransferPak: () -> Unit,
    onConfirmN64RestartForPak: () -> Unit,
    onApplyN64PakWithoutRestart: () -> Unit,
    onBackToGame: () -> Unit,
    menuCallbacks: QuickMenuCallbacks,
    onClosePocketBuddy: () -> Unit,
    onCloseAchievements: () -> Unit
) {
    SFPocketTheme {
        when (state.route) {
            ComposeOverlayRoute.NONE -> Unit
            ComposeOverlayRoute.LIBRARY -> {
                LibraryComposeScreen(
                    games = state.games,
                    isRomLoaded = state.isRomLoaded,
                    isScanning = state.isScanning,
                    selectedConsole = state.selectedConsole,
                    showFavoritesOnly = state.showFavoritesOnly,
                    coverCacheVersion = state.coverCacheVersion,
                    recentGamesVersion = state.recentGamesVersion,
                    coverScrapeRunning = state.coverScrapeRunning,
                    coverScrapeProgress = state.coverScrapeProgress,
                    p2SelectionMode = state.p2SelectionMode,
                    availableUpdateTag = state.availableUpdateTag,
                    availableUpdateUrl = state.availableUpdateUrl,
                    onOpenUpdateUrl = onOpenUpdateUrl,
                    onSelectConsole = {
                        state.showFavoritesOnly = false
                        state.selectedConsole = it
                    },
                    onSelectFavoritesOnly = {
                        state.showFavoritesOnly = true
                    },
                    onLaunchGame = onLaunchGame,
                    onPickFolder = onPickFolder,
                    onScrapeCovers = onScrapeCovers,
                    onCancelScrapeCovers = onCancelScrapeCovers,
                    onOpenPkVault = onOpenPkVault,
                    onOpenTamagotchi = onOpenTamagotchi,
                    onOpenAchievements = onOpenAchievements,
                    onOpenLanguage = { state.languageModalVisible = true },
                    onOpenAbout = onOpenAbout,
                    onBackToGame = onBackToGame,
                    onGameLongClick = { state.gameActionTarget = it }
                )
                state.gameActionTarget?.let { target ->
                    val ctx = LocalContext.current
                    val isFav = remember(target, state.coverCacheVersion) {
                        CartridgeManager.isFavoriteGame(ctx, target.console, target.crc32, target.title)
                    }
                    GameActionModal(
                        game = target,
                        isFavorite = isFav,
                        onDismiss = { state.gameActionTarget = null },
                        onToggleFavorite = {
                            state.gameActionTarget = null
                            onToggleFavoriteGame(target)
                        },
                        onPinToHomeScreen = {
                            state.gameActionTarget = null
                            onPinGameToHomeScreen(target)
                        }
                    )
                }
            }
            ComposeOverlayRoute.QUICK_MENU -> {
                state.menuSnapshot?.let { snap ->
                    QuickMenuCompose(
                        snapshot = snap,
                        currentLanguageMode = state.currentLanguageMode,
                        onSelectLanguageMode = onSelectLanguageMode,
                        callbacks = menuCallbacks
                    )
                }
            }
            ComposeOverlayRoute.POCKET_BUDDY -> {
                PocketBuddyComposeScreen(
                    widget = tamagotchiWidget,
                    overlayVisible = state.buddyOverlayVisible,
                    onToggleOverlayVisible = onToggleBuddyOverlay,
                    onClose = onClosePocketBuddy
                )
            }
            ComposeOverlayRoute.ACHIEVEMENTS -> {
                AchievementsComposeScreen(
                    games = state.games,
                    initialGame = state.achievementsInitialGame,
                    raSessionVersion = state.raSessionVersion,
                    onOpenAccountDialog = onOpenRaAccountDialog,
                    onClose = onCloseAchievements
                )
            }
        }

        if (state.scrapeCancelConfirmVisible) {
            ScrapeInProgressModal(
                progress = state.coverScrapeProgress,
                onContinueScraping = onDismissCancelScrapeDialog,
                onCancelAndProceed = onConfirmCancelScrapeAndContinue
            )
        }

        if (state.languageModalVisible) {
            LanguageSelectorModal(
                currentMode = state.currentLanguageMode,
                onSelect = {
                    state.languageModalVisible = false
                    onSelectLanguageMode(it)
                },
                onDismiss = { state.languageModalVisible = false }
            )
        }

        if (state.aboutModalVisible) {
            AboutCreditsModal(
                onOpenGithubUrl = onOpenGithubUrl,
                onDismiss = { state.aboutModalVisible = false }
            )
        }

        if (state.n64TransferPakPickerVisible) {
            N64TransferPakPickerModal(
                games = state.games,
                linkedTitle = state.n64TransferPakLinkedTitle,
                onSelectGame = { game ->
                    state.n64TransferPakPickerVisible = false
                    onSelectN64TransferPakGame(game)
                },
                onUnlink = {
                    state.n64TransferPakPickerVisible = false
                    onUnlinkN64TransferPak()
                },
                onDismiss = { state.n64TransferPakPickerVisible = false }
            )
        }

        state.n64TransferPakRestartPrompt?.let { (prefixMsg, newEffPak) ->
            N64TransferPakRestartModal(
                prefixMessage = prefixMsg,
                newEffectivePak = newEffPak,
                onRestartNow = {
                    state.n64TransferPakRestartPrompt = null
                    onConfirmN64RestartForPak()
                },
                onSwitchWithoutRestart = {
                    state.n64TransferPakRestartPrompt = null
                    onApplyN64PakWithoutRestart()
                },
                onDismiss = { state.n64TransferPakRestartPrompt = null }
            )
        }

        state.n64TransferPakNoSaveDialog?.let { body ->
            N64TransferPakNoSaveModal(
                body = body,
                onDismiss = { state.n64TransferPakNoSaveDialog = null }
            )
        }
    }
}

@Composable
private fun AboutCreditsModal(
    onOpenGithubUrl: () -> Unit,
    onDismiss: () -> Unit
) {
    val githubConfigured = SF_POCKET_GITHUB_URL.isNotBlank()
    val context = LocalContext.current
    val versionName = remember(context) {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
    }
    ResponsiveSheetContainer(
        onDismiss = onDismiss,
        maxWidth = 520.dp,
        accentColor = SFPocketColors.AccentCyan
    ) { _, _ ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Star, contentDescription = null, tint = SFPocketColors.AccentGold)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.about_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = SFPocketColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "v$versionName",
                    style = MaterialTheme.typography.labelMedium,
                    color = SFPocketColors.TextSecondary
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_close), tint = SFPocketColors.TextPrimary)
            }
        }
        HorizontalDivider(color = SFPocketColors.BorderSubtle)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = SFPocketColors.SurfaceCard,
                border = BorderStroke(1.dp, SFPocketColors.AccentCyan.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.about_creator_label),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = SFPocketColors.AccentCyan,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                )
            }

            PocketSectionTitle(stringResource(R.string.about_what_title))
            PocketPanel {
                Text(
                    text = stringResource(R.string.about_what_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = SFPocketColors.TextSecondary,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(14.dp)
                )
            }

            PocketSectionTitle(stringResource(R.string.about_cores_title))
            PocketPanel {
                Text(
                    text = stringResource(R.string.about_cores_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = SFPocketColors.TextPrimary,
                    lineHeight = 20.sp,
                    modifier = Modifier.padding(14.dp)
                )
            }

            PocketSectionTitle(stringResource(R.string.about_thanks_title))
            PocketPanel {
                Text(
                    text = stringResource(R.string.about_thanks_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = SFPocketColors.TextSecondary,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(14.dp)
                )
            }

            PocketPanel {
                PocketActionRow(
                    icon = Icons.Rounded.Code,
                    title = stringResource(R.string.about_github_title),
                    subtitle = if (githubConfigured) {
                        stringResource(R.string.about_github_sub_ready, SF_POCKET_GITHUB_URL)
                    } else {
                        stringResource(R.string.about_github_sub_soon)
                    },
                    badge = if (githubConfigured) "GITHUB" else stringResource(R.string.about_github_badge_soon),
                    badgeColor = if (githubConfigured) SFPocketColors.AccentCyan else SFPocketColors.AccentGold,
                    badgeOnColor = if (githubConfigured) SFPocketColors.OnAccentCyan else SFPocketColors.OnAccentGold,
                    iconTint = if (githubConfigured) SFPocketColors.AccentCyan else SFPocketColors.AccentGold,
                    onClick = onOpenGithubUrl
                )
            }

            Text(
                text = stringResource(R.string.about_legal_body),
                style = MaterialTheme.typography.labelSmall,
                color = SFPocketColors.TextMuted,
                textAlign = TextAlign.Center,
                lineHeight = 15.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )

            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SFPocketColors.AccentCyan,
                    contentColor = SFPocketColors.OnAccentCyan
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
            ) {
                Text(stringResource(R.string.common_close), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun N64TransferPakPickerModal(
    games: List<GameCartridge>,
    linkedTitle: String?,
    onSelectGame: (GameCartridge) -> Unit,
    onUnlink: () -> Unit,
    onDismiss: () -> Unit
) {
    val gbGames = remember(games) {
        games.filter { !it.isSpacer && it.console == ConsoleType.GB }
            .sortedBy { it.title.lowercase() }
    }
    var search by remember { mutableStateOf("") }
    val filtered = remember(gbGames, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) gbGames else gbGames.filter { it.title.lowercase().contains(q) }
    }

    ResponsiveSheetContainer(
        onDismiss = onDismiss,
        maxWidth = 480.dp,
        accentColor = ConsoleType.N64.brandStyle().accent
    ) { _, _ ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.SdCard, contentDescription = null, tint = ConsoleType.GB.brandStyle().accent)
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.n64_tpak_picker_title),
                style = MaterialTheme.typography.titleMedium,
                color = SFPocketColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_close), tint = SFPocketColors.TextPrimary)
            }
        }
        HorizontalDivider(color = SFPocketColors.BorderSubtle)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.n64_tpak_picker_sub),
                style = MaterialTheme.typography.bodySmall,
                color = SFPocketColors.TextSecondary
            )

            if (!linkedTitle.isNullOrBlank()) {
                PocketPanel {
                    PocketActionRow(
                        icon = Icons.Rounded.Eject,
                        title = stringResource(R.string.n64_tpak_unlink),
                        subtitle = "$linkedTitle • ${stringResource(R.string.n64_tpak_unlink_sub)}",
                        iconTint = SFPocketColors.AccentDanger,
                        onClick = onUnlink
                    )
                }
            }

            if (gbGames.size > 8) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.lib_search_games), color = SFPocketColors.TextMuted) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = SFPocketColors.TextSecondary) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                )
            }

            if (filtered.isEmpty()) {
                PocketPanel {
                    Text(
                        text = stringResource(R.string.n64_tpak_picker_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = SFPocketColors.TextSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filtered, key = { "${it.uriString}_${it.crc32}" }) { game ->
                        val isLinked = !linkedTitle.isNullOrBlank() && linkedTitle.equals(game.title, ignoreCase = true)
                        PocketPanel {
                            PocketActionRow(
                                icon = if (isLinked) Icons.Rounded.CheckCircle else Icons.Rounded.VideogameAsset,
                                title = game.title,
                                subtitle = game.console.displayName,
                                badge = if (isLinked) stringResource(R.string.n64_tpak_linked_badge) else null,
                                badgeColor = SFPocketColors.AccentSuccess,
                                badgeOnColor = SFPocketColors.OnAccentSuccess,
                                iconTint = if (isLinked) SFPocketColors.AccentSuccess else ConsoleType.GB.brandStyle().accent,
                                onClick = { onSelectGame(game) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun N64TransferPakRestartModal(
    prefixMessage: String,
    newEffectivePak: Int,
    onRestartNow: () -> Unit,
    onSwitchWithoutRestart: () -> Unit,
    onDismiss: () -> Unit
) {
    val pakLabel = stringResource(
        when (newEffectivePak) {
            0 -> R.string.qm_n64_pak_none
            1 -> R.string.qm_n64_pak_memory
            3 -> R.string.qm_n64_pak_transfer
            else -> R.string.qm_n64_pak_rumble
        }
    )
    val prefix = if (prefixMessage.isNotBlank()) "$prefixMessage\n\n" else ""
    ResponsiveSheetContainer(
        onDismiss = onDismiss,
        maxWidth = 440.dp,
        accentColor = ConsoleType.N64.brandStyle().accent
    ) { _, _ ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.SdCard, contentDescription = null, tint = ConsoleType.N64.brandStyle().accent)
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.n64_tpak_restart_title),
                style = MaterialTheme.typography.titleMedium,
                color = SFPocketColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
        }
        HorizontalDivider(color = SFPocketColors.BorderSubtle)
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.n64_tpak_restart_body, prefix, pakLabel),
                style = MaterialTheme.typography.bodyMedium,
                color = SFPocketColors.TextSecondary,
                lineHeight = 20.sp
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onRestartNow,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SFPocketColors.AccentCyan,
                        contentColor = SFPocketColors.OnAccentCyan
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                ) {
                    Text(stringResource(R.string.n64_tpak_restart_now), fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onSwitchWithoutRestart,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                ) {
                    Text(stringResource(R.string.n64_tpak_restart_later), color = SFPocketColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun N64TransferPakNoSaveModal(
    body: String,
    onDismiss: () -> Unit
) {
    ResponsiveSheetContainer(
        onDismiss = onDismiss,
        maxWidth = 420.dp,
        accentColor = SFPocketColors.AccentGold
    ) { _, _ ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = SFPocketColors.AccentGold)
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.n64_tpak_nosav_title),
                style = MaterialTheme.typography.titleMedium,
                color = SFPocketColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
        }
        HorizontalDivider(color = SFPocketColors.BorderSubtle)
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = SFPocketColors.TextSecondary,
                lineHeight = 20.sp
            )
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SFPocketColors.AccentGold,
                    contentColor = SFPocketColors.OnAccentGold
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
            ) {
                Text(stringResource(R.string.common_close), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun LanguageSelectorModal(
    currentMode: AppLanguageMode,
    onSelect: (AppLanguageMode) -> Unit,
    onDismiss: () -> Unit
) {
    ResponsiveSheetContainer(onDismiss = onDismiss, maxWidth = 380.dp, accentColor = SFPocketColors.AccentCyan) { _, _ ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Translate, contentDescription = null, tint = SFPocketColors.AccentCyan)
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.lang_title),
                style = MaterialTheme.typography.titleMedium,
                color = SFPocketColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_close), tint = SFPocketColors.TextPrimary)
            }
        }
        HorizontalDivider(color = SFPocketColors.BorderSubtle)
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.lang_subtitle),
                style = MaterialTheme.typography.labelMedium,
                color = SFPocketColors.TextSecondary
            )
            PocketPanel {
                AppLanguageMode.entries.forEachIndexed { idx, mode ->
                    if (idx > 0) PocketDivider()
                    val selected = mode == currentMode
                    val label = when (mode) {
                        AppLanguageMode.SYSTEM -> stringResource(R.string.lang_auto)
                        AppLanguageMode.ENGLISH -> stringResource(R.string.lang_en)
                        AppLanguageMode.SPANISH -> stringResource(R.string.lang_es)
                    }
                    PocketActionRow(
                        icon = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.Language,
                        title = label,
                        iconTint = if (selected) SFPocketColors.AccentCyan else SFPocketColors.TextSecondary,
                        badge = if (selected) stringResource(R.string.common_active) else null,
                        onClick = { onSelect(mode) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ScrapeInProgressModal(
    progress: Pair<Int, Int>?,
    onContinueScraping: () -> Unit,
    onCancelAndProceed: () -> Unit
) {
    val cur = progress?.first ?: 0
    val tot = (progress?.second ?: 0).coerceAtLeast(1)
    ResponsiveSheetContainer(onDismiss = onContinueScraping, maxWidth = 420.dp, accentColor = SFPocketColors.AccentGold) { _, _ ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.ImageSearch, contentDescription = null, tint = SFPocketColors.AccentGold)
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.scrape_guard_title),
                style = MaterialTheme.typography.titleMedium,
                color = SFPocketColors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
        }
        HorizontalDivider(color = SFPocketColors.BorderSubtle)
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.scrape_guard_body, cur, tot),
                style = MaterialTheme.typography.bodyMedium,
                color = SFPocketColors.TextSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onContinueScraping,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                ) {
                    Text(stringResource(R.string.scrape_guard_keep), color = SFPocketColors.TextPrimary, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                Button(
                    onClick = onCancelAndProceed,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SFPocketColors.AccentDanger,
                        contentColor = SFPocketColors.OnAccentDanger
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                ) {
                    Text(stringResource(R.string.scrape_guard_cancel), fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun GameActionModal(
    game: GameCartridge,
    isFavorite: Boolean,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    onPinToHomeScreen: () -> Unit
) {
    val style = game.console.brandStyle()
    ResponsiveSheetContainer(onDismiss = onDismiss, maxWidth = 400.dp, accentColor = SFPocketColors.AccentGold) { _, _ ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(style.accent)
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Text(style.shortLabel, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, color = style.onAccent)
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = game.title,
                style = MaterialTheme.typography.titleMedium,
                color = SFPocketColors.TextPrimary,
                maxLines = 2,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_close), tint = SFPocketColors.TextPrimary)
            }
        }
        HorizontalDivider(color = SFPocketColors.BorderSubtle)
        Column(modifier = Modifier.padding(14.dp)) {
            PocketPanel {
                PocketActionRow(
                    icon = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    title = stringResource(if (isFavorite) R.string.game_action_fav_remove else R.string.game_action_fav_add),
                    subtitle = stringResource(if (isFavorite) R.string.game_action_fav_remove_sub else R.string.game_action_fav_add_sub),
                    iconTint = SFPocketColors.AccentGold,
                    badge = if (isFavorite) stringResource(R.string.game_action_gold_badge) else null,
                    badgeColor = SFPocketColors.AccentGold,
                    badgeOnColor = SFPocketColors.OnAccentGold,
                    onClick = onToggleFavorite
                )
                PocketDivider()
                PocketActionRow(
                    icon = Icons.Rounded.AddToHomeScreen,
                    title = stringResource(R.string.game_action_pin_home),
                    subtitle = stringResource(R.string.game_action_pin_home_sub),
                    iconTint = SFPocketColors.AccentCyan,
                    onClick = onPinToHomeScreen
                )
            }
        }
    }
}
