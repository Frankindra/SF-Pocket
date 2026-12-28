package com.retrosnes.emulator.ui.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.retrosnes.emulator.R
import com.retrosnes.emulator.gl.AspectRatio
import com.retrosnes.emulator.gl.ShaderType
import com.retrosnes.emulator.input.SkinTheme
import com.retrosnes.emulator.library.ConsoleType
import com.retrosnes.emulator.ui.AppLanguageMode

enum class QuickMenuTab(val labelRes: Int) {
    GAME(R.string.qm_tab_game),
    CONTROLS(R.string.qm_tab_controls),
    VIDEO(R.string.qm_tab_video),
    MULTIPLAYER(R.string.qm_tab_multi),
    SYSTEM(R.string.qm_tab_settings)
}

data class QuickMenuCallbacks(
    val onDismiss: () -> Unit,
    val onSaveState: () -> Unit,
    val onLoadState: () -> Unit,
    val onSaveStateSlot: (Int) -> Unit = { onSaveState() },
    val onLoadStateSlot: (Int) -> Unit = { onLoadState() },
    val onToggleFastForward: (Boolean) -> Unit = {},
    val onCycleFastForward: () -> Unit = {},
    val onResetGame: () -> Unit,
    val onOpenLibrary: () -> Unit,
    val onExitApp: () -> Unit = {},
    val onOpenCheats: () -> Unit,
    val onOpenAchievements: () -> Unit,
    val onOpenPkVault: () -> Unit,
    val onOpenDiscControl: () -> Unit,
    val onOpenTamagotchi: () -> Unit,
    val onToggleTamagotchiOverlay: (Boolean) -> Unit,
    val onCaptureCover: () -> Unit,
    val onEditLayout: () -> Unit,
    val onResetLayout: () -> Unit,
    val onRemapGamepad: () -> Unit,
    val onToggleHideControls: (Boolean) -> Unit,
    val onSelectTheme: (SkinTheme) -> Unit,
    val onSelectShader: (ShaderType) -> Unit,
    val onSelectAspect: (AspectRatio) -> Unit,
    val onOpenPsxResolution: () -> Unit,
    val onSelectPsxResolution: (Int) -> Unit = {},
    val onSelectN64Resolution: (Int) -> Unit = {},
    val onSelectNdsResolution: (Int) -> Unit = {},
    val onOpenNdsLanguage: () -> Unit,
    val onSelectPspResolution: (Int) -> Unit = {},
    val onTogglePspAutoFrameskip: (Boolean) -> Unit = {},
    val onOpenPspLanguage: () -> Unit = {},
    val onSelect3dsResolution: (Int) -> Unit = {},
    val onOpen3dsRegion: () -> Unit = {},
    val onOpen3dsLanguage: () -> Unit = {},
    val onOpen3dsMiiProfile: () -> Unit = {},
    val onSelect3dsDriverMode: (String) -> Unit = {},
    val onToggle3dsSwapScreens: (Boolean) -> Unit = {},
    val onClearN64ShaderCache: () -> Unit = {},
    val onClear3dsShaderCache: () -> Unit = {},
    val onToggleZapper: (Boolean) -> Unit,
    val onToggleMouse: (Boolean) -> Unit,
    val onToggleSolar: (Boolean) -> Unit,
    val onSolarLevelChange: (Int) -> Unit = {},
    val onToggleTilt: (Boolean) -> Unit,
    val onToggleMic: (Boolean) -> Unit,
    val onCycleGbPalette: () -> Unit = {},
    val onSyncGbRtc: () -> Unit = {},
    val onToggleGbRumble: (Boolean) -> Unit = {},
    val onToggleGbPrinter: (Boolean) -> Unit = {},
    val onTogglePsxDualAnalog: (Boolean) -> Unit = {},
    val onToggleN64DpadMode: (Boolean) -> Unit = {},
    val onSelectN64PakPref: (String) -> Unit = {},
    val onOpenN64TransferPakPicker: () -> Unit = {},
    val onSelectNdsMpProfile: (Int) -> Unit = {},
    val onOpenLocalLink: () -> Unit,
    val onOpenWifiPinRoom: () -> Unit,
    val onVolumeChange: (Int) -> Unit,
    val onToggleHaptic: (Boolean) -> Unit,
    val onCycleHud: () -> Unit,
    val onOpenAbout: () -> Unit = {}
)

data class SaveStateSlotInfo(
    val slot: Int,
    val exists: Boolean,
    val timestampMs: Long = 0L,
    val thumbnailPath: String? = null
)

data class QuickMenuSnapshot(
    val console: ConsoleType,
    val gameTitle: String,
    val formFactorLabel: String,
    val isRomLoaded: Boolean,
    val isFastForward: Boolean = false,
    val fastForwardMultiplier: Int = 1,
    val isPkVaultCompatible: Boolean = false,
    val currentThemeId: String,
    val currentShader: ShaderType,
    val currentAspect: AspectRatio,
    val controlsHidden: Boolean,
    val tamagotchiVisible: Boolean,
    val zapperActive: Boolean,
    val mouseActive: Boolean,
    val solarActive: Boolean,
    val solarLevel: Int = 5,
    val tiltActive: Boolean,
    val micActive: Boolean,
    val gbPaletteName: String = "",
    val gbRumbleEnabled: Boolean = true,
    val gbPrinterEnabled: Boolean = false,
    val psxDualAnalogActive: Boolean = false,
    val psxCurrentDisc: Int = 1,
    val psxTotalDiscs: Int = 1,
    val n64DpadActive: Boolean = false,
    val n64PakPref: String = "auto",
    val n64EffectivePak: Int = 2,
    val n64TransferPakTitle: String? = null,
    val n64TransferPakInUse: Boolean = false,
    val ndsMpProfile: Int = 0,
    val n64Resolution: Int = 1,
    val psxResolution: Int = 1,
    val ndsResolution: Int = 1,
    val pspResolution: Int = 1,
    val pspAutoFrameskip: Boolean = false,
    val pspLanguage: String = "automatic",
    val n3dsResolution: Int = 1,
    val n3dsRegionLabel: String = "Auto",
    val n3dsLanguageLabel: String = "English",
    val n3dsMiiName: String = "SF-EMU",
    val n3dsDriverMode: String = "auto",
    val n3dsActiveDriverLabel: String = "System Vulkan",
    val n3dsSwapScreens: Boolean = false,
    val volumePercent: Int,
    val hapticEnabled: Boolean,
    val hudVisible: Boolean = false,
    val isLinkActive: Boolean,
    val stateSlots: List<SaveStateSlotInfo> = emptyList()
)

/**
 * Unified Quick Menu in Jetpack Compose ("Obsidian & Crystal", English base + Spanish).
 */
@Composable
fun QuickMenuCompose(
    snapshot: QuickMenuSnapshot,
    currentLanguageMode: AppLanguageMode = AppLanguageMode.SYSTEM,
    onSelectLanguageMode: (AppLanguageMode) -> Unit = {},
    callbacks: QuickMenuCallbacks
) {
    var selectedTab by remember { mutableStateOf(QuickMenuTab.GAME) }
    val visibleTabs = remember(snapshot.console) {
        QuickMenuTab.entries.filterNot {
            it == QuickMenuTab.MULTIPLAYER &&
                (snapshot.console == ConsoleType.PSP || snapshot.console == ConsoleType.N3DS)
        }
    }
    LaunchedEffect(visibleTabs) {
        if (selectedTab !in visibleTabs) {
            selectedTab = QuickMenuTab.GAME
        }
    }
    val brand = snapshot.console.brandStyle()

    ResponsiveSheetContainer(
        onDismiss = callbacks.onDismiss,
        maxWidth = 600.dp,
        accentColor = brand.accent
    ) { _, _ ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(brand.accent)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = brand.shortLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = brand.onAccent,
                    maxLines = 1
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = snapshot.gameTitle.ifBlank { stringResource(R.string.qm_default_title) },
                    style = MaterialTheme.typography.titleMedium,
                    color = SFPocketColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.qm_profile_label, snapshot.formFactorLabel),
                    style = MaterialTheme.typography.labelMedium,
                    color = SFPocketColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = callbacks.onDismiss) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.common_close),
                    tint = SFPocketColors.TextPrimary
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            visibleTabs.forEach { tab ->
                PocketBadgeChip(
                    label = stringResource(tab.labelRes),
                    selected = selectedTab == tab,
                    accentColor = SFPocketColors.AccentCyan,
                    onAccentColor = SFPocketColors.OnAccentCyan,
                    onClick = { selectedTab = tab }
                )
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(top = 8.dp),
            thickness = 1.dp,
            color = SFPocketColors.BorderSubtle
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            when (selectedTab) {
                QuickMenuTab.GAME -> GameTabContent(snapshot, callbacks)
                QuickMenuTab.CONTROLS -> ControlsTabContent(snapshot, callbacks)
                QuickMenuTab.VIDEO -> VideoTabContent(snapshot, callbacks)
                QuickMenuTab.MULTIPLAYER -> MultiplayerTabContent(snapshot, callbacks)
                QuickMenuTab.SYSTEM -> SystemTabContent(snapshot, currentLanguageMode, onSelectLanguageMode, callbacks)
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun GameTabContent(s: QuickMenuSnapshot, cb: QuickMenuCallbacks) {
    if (s.isRomLoaded) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickTileButton(
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.FastForward,
                label = stringResource(
                    when (s.fastForwardMultiplier) {
                        4 -> R.string.qm_ff_4x
                        2 -> R.string.qm_ff_2x
                        else -> R.string.qm_ff_1x
                    }
                ),
                accent = when (s.fastForwardMultiplier) {
                    4 -> SFPocketColors.AccentGold
                    2 -> SFPocketColors.AccentSuccess
                    else -> SFPocketColors.AccentCyan
                },
                onClick = cb.onCycleFastForward
            )
            QuickTileButton(
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.Refresh,
                label = stringResource(R.string.common_reset),
                accent = SFPocketColors.AccentGold,
                onClick = cb.onResetGame
            )
        }

        PocketSectionTitle(stringResource(R.string.qm_slots_title))
        PocketPanel {
            (0..2).forEach { slot ->
                if (slot > 0) PocketDivider()
                val slotInfo = s.stateSlots.firstOrNull { it.slot == slot }
                    ?: SaveStateSlotInfo(slot = slot, exists = false)
                val thumbBmp by produceState<Bitmap?>(
                    initialValue = null,
                    key1 = slotInfo.thumbnailPath,
                    key2 = slotInfo.timestampMs
                ) {
                    val path = slotInfo.thumbnailPath
                    value = if (slotInfo.exists && !path.isNullOrBlank()) {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val f = File(path)
                                if (f.exists() && f.length() > 0L) BitmapFactory.decodeFile(f.absolutePath) else null
                            }.getOrNull()
                        }
                    } else null
                }
                val dateLabel = remember(slotInfo.exists, slotInfo.timestampMs) {
                    if (slotInfo.exists && slotInfo.timestampMs > 0L) {
                        runCatching {
                            SimpleDateFormat("dd MMM • HH:mm", Locale.getDefault()).format(Date(slotInfo.timestampMs))
                        }.getOrDefault("")
                    } else ""
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 64.dp, height = 42.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (slotInfo.exists) SFPocketColors.SurfaceElevated
                                else SFPocketColors.SurfaceCanvas.copy(alpha = 0.7f)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        val bmp = thumbBmp
                        if (bmp != null && !bmp.isRecycled) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = stringResource(R.string.qm_slot_n, slot + 1),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else if (slotInfo.exists) {
                            Icon(
                                imageVector = Icons.Rounded.Bookmark,
                                contentDescription = null,
                                tint = SFPocketColors.AccentCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.CropFree,
                                contentDescription = null,
                                tint = SFPocketColors.TextMuted.copy(alpha = 0.5f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.qm_slot_n, slot + 1),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (slotInfo.exists) SFPocketColors.TextPrimary else SFPocketColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (slotInfo.exists) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(SFPocketColors.AccentCyan)
                                )
                            }
                        }
                        Text(
                            text = when {
                                !slotInfo.exists -> stringResource(R.string.qm_slot_empty)
                                dateLabel.isNotBlank() -> dateLabel
                                else -> stringResource(R.string.qm_slot_occupied)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            color = if (slotInfo.exists) SFPocketColors.AccentCyan.copy(alpha = 0.9f) else SFPocketColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FilledTonalButton(
                        onClick = { cb.onSaveStateSlot(slot) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = SFPocketColors.AccentCyan.copy(alpha = 0.16f),
                            contentColor = SFPocketColors.AccentCyan
                        ),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.heightIn(min = 34.dp)
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.common_save), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    FilledTonalButton(
                        onClick = { cb.onLoadStateSlot(slot) },
                        enabled = slotInfo.exists,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = SFPocketColors.AccentSuccess.copy(alpha = 0.16f),
                            contentColor = SFPocketColors.AccentSuccess,
                            disabledContainerColor = SFPocketColors.SurfaceElevated.copy(alpha = 0.45f),
                            disabledContentColor = SFPocketColors.TextMuted.copy(alpha = 0.55f)
                        ),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.heightIn(min = 34.dp)
                    ) {
                        Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.common_load), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    PocketSectionTitle(stringResource(R.string.qm_tools_title))
    PocketPanel {
        if (s.console == ConsoleType.PSX) {
            PocketActionRow(
                icon = Icons.Rounded.Album,
                title = stringResource(R.string.qm_psx_disc),
                subtitle = stringResource(R.string.qm_psx_disc_sub, s.psxCurrentDisc, s.psxTotalDiscs.coerceAtLeast(1)),
                badge = "${s.psxCurrentDisc}/${s.psxTotalDiscs.coerceAtLeast(1)}",
                iconTint = ConsoleType.PSX.brandStyle().accent,
                onClick = cb.onOpenDiscControl
            )
            PocketDivider()
        }
        PocketActionRow(
            icon = Icons.Rounded.Code,
            title = stringResource(R.string.qm_cheats),
            subtitle = stringResource(R.string.qm_cheats_sub),
            iconTint = SFPocketColors.AccentGold,
            onClick = cb.onOpenCheats
        )
        PocketDivider()
        PocketActionRow(
            icon = Icons.Rounded.EmojiEvents,
            title = stringResource(R.string.qm_achievements),
            subtitle = stringResource(R.string.qm_achievements_sub),
            iconTint = SFPocketColors.AccentGold,
            onClick = cb.onOpenAchievements
        )
        if (s.isPkVaultCompatible) {
            PocketDivider()
            PocketActionRow(
                icon = Icons.Rounded.Inventory2,
                title = stringResource(R.string.qm_pkvault),
                subtitle = stringResource(R.string.qm_pkvault_sub),
                badge = when (s.console) {
                    ConsoleType.N3DS -> "GEN 6-7"
                    ConsoleType.NDS -> "GEN 4-5"
                    else -> "GEN 1-5"
                },
                iconTint = s.console.brandStyle().accent,
                badgeColor = s.console.brandStyle().accent,
                badgeOnColor = s.console.brandStyle().onAccent,
                onClick = cb.onOpenPkVault
            )
        }
        PocketDivider()
        PocketActionRow(
            icon = Icons.Rounded.PhotoCamera,
            title = stringResource(R.string.qm_capture_cover),
            onClick = cb.onCaptureCover
        )
    }

    PocketSectionTitle(stringResource(R.string.qm_buddy_section))
    PocketPanel {
        PocketToggleRow(
            icon = Icons.Rounded.Pets,
            title = stringResource(R.string.qm_buddy_overlay),
            subtitle = stringResource(R.string.qm_buddy_overlay_sub),
            checked = s.tamagotchiVisible,
            iconTint = ConsoleType.GB.brandStyle().accent,
            onCheckedChange = cb.onToggleTamagotchiOverlay
        )
        PocketDivider()
        PocketActionRow(
            icon = Icons.AutoMirrored.Rounded.OpenInNew,
            title = stringResource(R.string.qm_buddy_open),
            subtitle = stringResource(R.string.qm_buddy_open_sub),
            iconTint = ConsoleType.GB.brandStyle().accent,
            onClick = cb.onOpenTamagotchi
        )
    }

    PocketSectionTitle(stringResource(R.string.qm_nav_section))
    PocketPanel {
        PocketActionRow(
            icon = Icons.Rounded.Apps,
            title = stringResource(R.string.qm_back_library),
            subtitle = stringResource(R.string.qm_back_library_sub),
            onClick = cb.onOpenLibrary
        )
        PocketDivider()
        PocketActionRow(
            icon = Icons.Rounded.PowerSettingsNew,
            title = stringResource(R.string.qm_exit_app),
            subtitle = stringResource(R.string.qm_exit_app_sub),
            iconTint = SFPocketColors.AccentDanger,
            onClick = cb.onExitApp
        )
    }
}

@Composable
private fun ControlsTabContent(s: QuickMenuSnapshot, cb: QuickMenuCallbacks) {
    PocketSectionTitle(stringResource(R.string.qm_skins_title, s.console.displayName))
    val themes = remember(s.console) { SkinTheme.getThemesForConsole(s.console) }
    PocketPanel {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            themes.forEach { theme ->
                val isSelected = theme.id == s.currentThemeId
                val swatchColor = Color(theme.primaryColorInt)
                Surface(
                    modifier = Modifier.clickable { cb.onSelectTheme(theme) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) SFPocketColors.SurfaceElevated else SFPocketColors.SurfaceSheet,
                    border = BorderStroke(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) SFPocketColors.AccentCyan else SFPocketColors.BorderSubtle
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(swatchColor)
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = theme.displayName
                                .replace("${s.console.displayName} ", "")
                                .replace(" (Cristal)", ""),
                            fontSize = 11.5.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = SFPocketColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    PocketSectionTitle(stringResource(R.string.qm_layout_section))
    PocketPanel {
        PocketActionRow(
            icon = Icons.Rounded.OpenWith,
            title = stringResource(R.string.qm_edit_touch),
            subtitle = stringResource(R.string.qm_edit_touch_sub, s.formFactorLabel),
            onClick = cb.onEditLayout
        )
        PocketDivider()
        PocketActionRow(
            icon = Icons.Rounded.RestartAlt,
            title = stringResource(R.string.qm_reset_touch),
            iconTint = SFPocketColors.AccentGold,
            onClick = cb.onResetLayout
        )
        PocketDivider()
        PocketToggleRow(
            icon = Icons.Rounded.VisibilityOff,
            title = stringResource(R.string.qm_hide_touch),
            checked = s.controlsHidden,
            onCheckedChange = cb.onToggleHideControls
        )
        PocketDivider()
        PocketActionRow(
            icon = Icons.Rounded.Gamepad,
            title = stringResource(R.string.qm_remap_pad),
            onClick = cb.onRemapGamepad
        )
    }

    PocketSectionTitle(stringResource(R.string.qm_periph_title, s.console.displayName))
    PocketPanel {
        when (s.console) {
            ConsoleType.NES -> {
                PocketToggleRow(Icons.Rounded.GpsFixed, stringResource(R.string.qm_zapper), subtitle = stringResource(R.string.qm_zapper_sub), checked = s.zapperActive, onCheckedChange = cb.onToggleZapper)
            }
            ConsoleType.SNES -> {
                PocketToggleRow(Icons.Rounded.Mouse, stringResource(R.string.qm_snes_mouse), subtitle = stringResource(R.string.qm_snes_mouse_sub), checked = s.mouseActive, onCheckedChange = cb.onToggleMouse)
            }
            ConsoleType.GENESIS -> {
                PocketActionRow(
                    icon = Icons.Rounded.Gamepad,
                    title = stringResource(R.string.qm_genesis_6btn),
                    subtitle = stringResource(R.string.qm_genesis_6btn_sub),
                    badge = "6-BTN",
                    iconTint = ConsoleType.GENESIS.brandStyle().accent,
                    onClick = cb.onEditLayout
                )
            }
            ConsoleType.GB -> {
                PocketActionRow(
                    icon = Icons.Rounded.Palette,
                    title = stringResource(R.string.qm_gb_palette),
                    subtitle = if (s.gbPaletteName.isNotBlank()) stringResource(R.string.qm_gb_palette_active, s.gbPaletteName) else stringResource(R.string.qm_gb_palette_default),
                    iconTint = ConsoleType.GB.brandStyle().accent,
                    onClick = cb.onCycleGbPalette
                )
                PocketDivider()
                PocketActionRow(
                    icon = Icons.Rounded.Schedule,
                    title = stringResource(R.string.qm_gb_rtc),
                    subtitle = stringResource(R.string.qm_gb_rtc_sub),
                    iconTint = SFPocketColors.AccentCyan,
                    onClick = cb.onSyncGbRtc
                )
                PocketDivider()
                PocketToggleRow(Icons.Rounded.Vibration, stringResource(R.string.qm_gb_rumble), checked = s.gbRumbleEnabled, onCheckedChange = cb.onToggleGbRumble)
                PocketDivider()
                PocketToggleRow(Icons.Rounded.Print, stringResource(R.string.qm_gb_printer), checked = s.gbPrinterEnabled, onCheckedChange = cb.onToggleGbPrinter)
            }
            ConsoleType.GBA -> {
                PocketToggleRow(Icons.Rounded.WbSunny, stringResource(R.string.qm_gba_solar_hud), checked = s.solarActive, iconTint = SFPocketColors.AccentGold, onCheckedChange = cb.onToggleSolar)
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.qm_gba_solar_level), style = MaterialTheme.typography.labelMedium, color = SFPocketColors.TextSecondary, modifier = Modifier.weight(1f))
                        Text("${s.solarLevel} / 10", style = MaterialTheme.typography.labelMedium, color = SFPocketColors.AccentGold)
                    }
                    Slider(
                        value = s.solarLevel.toFloat(),
                        onValueChange = { cb.onSolarLevelChange(it.toInt()) },
                        valueRange = 0f..10f,
                        steps = 9,
                        colors = SliderDefaults.colors(
                            thumbColor = SFPocketColors.AccentGold,
                            activeTrackColor = SFPocketColors.AccentGold,
                            inactiveTrackColor = SFPocketColors.SurfaceElevated
                        )
                    )
                }
                PocketDivider()
                PocketToggleRow(Icons.Rounded.ScreenRotation, stringResource(R.string.qm_gba_tilt), checked = s.tiltActive, onCheckedChange = cb.onToggleTilt)
            }
            ConsoleType.PSX -> {
                PocketToggleRow(
                    icon = Icons.Rounded.SportsEsports,
                    title = stringResource(R.string.qm_psx_dualshock),
                    subtitle = stringResource(if (s.psxDualAnalogActive) R.string.qm_psx_dualshock_on else R.string.qm_psx_dualshock_off),
                    checked = s.psxDualAnalogActive,
                    iconTint = ConsoleType.PSX.brandStyle().accent,
                    onCheckedChange = cb.onTogglePsxDualAnalog
                )
            }
            ConsoleType.N64 -> {
                PocketToggleRow(
                    icon = Icons.Rounded.Gamepad,
                    title = stringResource(if (s.n64DpadActive) R.string.qm_n64_dpad_on else R.string.qm_n64_stick_on),
                    subtitle = stringResource(R.string.qm_n64_toggle_sub),
                    checked = s.n64DpadActive,
                    iconTint = ConsoleType.N64.brandStyle().accent,
                    onCheckedChange = cb.onToggleN64DpadMode
                )
                PocketDivider()
                val effectivePakLabel = stringResource(
                    when (s.n64EffectivePak) {
                        0 -> R.string.qm_n64_pak_none
                        1 -> R.string.qm_n64_pak_memory
                        3 -> R.string.qm_n64_pak_transfer
                        else -> R.string.qm_n64_pak_rumble
                    }
                )
                val pakSubtitle = if (s.n64PakPref == "auto") {
                    stringResource(R.string.qm_n64_pak_active_auto, effectivePakLabel)
                } else {
                    effectivePakLabel
                }
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Memory, contentDescription = null, tint = ConsoleType.N64.brandStyle().accent, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.qm_n64_pak_title),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = SFPocketColors.TextPrimary
                            )
                            Text(
                                text = pakSubtitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = SFPocketColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            "auto" to R.string.qm_n64_pak_auto,
                            "rumble" to R.string.qm_n64_pak_rumble,
                            "memory" to R.string.qm_n64_pak_memory,
                            "transfer" to R.string.qm_n64_pak_transfer,
                            "none" to R.string.qm_n64_pak_none
                        ).forEach { (prefKey, labelRes) ->
                            PocketBadgeChip(
                                label = stringResource(labelRes),
                                selected = s.n64PakPref == prefKey,
                                accentColor = ConsoleType.N64.brandStyle().accent,
                                onAccentColor = ConsoleType.N64.brandStyle().onAccent,
                                onClick = { cb.onSelectN64PakPref(prefKey) }
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.qm_n64_exp_pak_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = SFPocketColors.TextMuted,
                        lineHeight = 14.sp
                    )
                }
                PocketDivider()
                val linkedTitle = s.n64TransferPakTitle
                val hasLinked = !linkedTitle.isNullOrBlank()
                PocketActionRow(
                    icon = Icons.Rounded.SdCard,
                    title = stringResource(R.string.qm_n64_tpak_title),
                    subtitle = if (hasLinked) linkedTitle else stringResource(R.string.qm_n64_tpak_empty),
                    badge = if (hasLinked) stringResource(if (s.n64TransferPakInUse) R.string.qm_n64_tpak_in_use else R.string.qm_n64_tpak_standby) else null,
                    badgeColor = if (s.n64TransferPakInUse) SFPocketColors.AccentSuccess else SFPocketColors.AccentGold,
                    badgeOnColor = if (s.n64TransferPakInUse) SFPocketColors.OnAccentSuccess else SFPocketColors.OnAccentGold,
                    iconTint = if (hasLinked) SFPocketColors.AccentSuccess else ConsoleType.GB.brandStyle().accent,
                    onClick = cb.onOpenN64TransferPakPicker
                )
                PocketDivider()
                PocketActionRow(
                    icon = Icons.Rounded.Groups,
                    title = stringResource(R.string.qm_n64_4p),
                    subtitle = stringResource(R.string.qm_n64_4p_sub),
                    badge = "4P • Z-SAFE",
                    iconTint = SFPocketColors.AccentSuccess,
                    badgeColor = SFPocketColors.AccentSuccess,
                    badgeOnColor = SFPocketColors.OnAccentSuccess,
                    onClick = cb.onRemapGamepad
                )
            }
            ConsoleType.NDS -> {
                PocketToggleRow(Icons.Rounded.Mic, stringResource(R.string.qm_nds_mic), checked = s.micActive, onCheckedChange = cb.onToggleMic)
                PocketDivider()
                PocketActionRow(
                    icon = Icons.Rounded.Language,
                    title = stringResource(R.string.qm_nds_lang),
                    iconTint = ConsoleType.NDS.brandStyle().accent,
                    onClick = cb.onOpenNdsLanguage
                )
                PocketDivider()
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(
                        text = stringResource(R.string.qm_nds_mp_profile),
                        style = MaterialTheme.typography.labelMedium,
                        color = SFPocketColors.TextSecondary
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            0 to R.string.qm_nds_mp_std,
                            1 to R.string.qm_nds_mp_fast,
                            2 to R.string.qm_nds_mp_acc
                        ).forEach { (id, labelRes) ->
                            PocketBadgeChip(
                                label = stringResource(labelRes),
                                selected = s.ndsMpProfile == id,
                                accentColor = ConsoleType.NDS.brandStyle().accent,
                                onAccentColor = ConsoleType.NDS.brandStyle().onAccent,
                                onClick = { cb.onSelectNdsMpProfile(id) }
                            )
                        }
                    }
                }
            }
            ConsoleType.PSP -> {
                PocketActionRow(
                    icon = Icons.Rounded.Language,
                    title = stringResource(R.string.qm_psp_lang),
                    badge = s.pspLanguage,
                    iconTint = ConsoleType.PSP.brandStyle().accent,
                    onClick = cb.onOpenPspLanguage
                )
            }
            ConsoleType.N3DS -> {
                PocketToggleRow(
                    icon = Icons.Rounded.SwapVert,
                    title = stringResource(R.string.qm_3ds_swap_screens),
                    checked = s.n3dsSwapScreens,
                    iconTint = ConsoleType.N3DS.brandStyle().accent,
                    onCheckedChange = cb.onToggle3dsSwapScreens
                )
                PocketDivider()
                PocketActionRow(
                    icon = Icons.Rounded.Public,
                    title = stringResource(R.string.qm_3ds_region),
                    badge = s.n3dsRegionLabel,
                    iconTint = ConsoleType.N3DS.brandStyle().accent,
                    onClick = cb.onOpen3dsRegion
                )
                PocketDivider()
                PocketActionRow(
                    icon = Icons.Rounded.Language,
                    title = stringResource(R.string.qm_3ds_lang),
                    badge = s.n3dsLanguageLabel,
                    iconTint = ConsoleType.N3DS.brandStyle().accent,
                    onClick = cb.onOpen3dsLanguage
                )
                PocketDivider()
                PocketActionRow(
                    icon = Icons.Rounded.Face,
                    title = stringResource(R.string.qm_3ds_mii_profile),
                    badge = s.n3dsMiiName,
                    iconTint = ConsoleType.N3DS.brandStyle().accent,
                    onClick = cb.onOpen3dsMiiProfile
                )
            }
        }
    }
}

@Composable
private fun VideoTabContent(s: QuickMenuSnapshot, cb: QuickMenuCallbacks) {
    PocketSectionTitle(stringResource(R.string.qm_shaders_title))
    PocketPanel {
        ShaderType.entries.forEachIndexed { idx, shader ->
            if (idx > 0) PocketDivider()
            val selected = shader == s.currentShader
            val shaderLabel = stringResource(
                when (shader) {
                    ShaderType.DEFAULT -> R.string.shader_original
                    ShaderType.DIORAMA_25D -> R.string.shader_diorama
                    ShaderType.SHARP_BILINEAR -> R.string.shader_sharp
                    ShaderType.CRT_SCANLINES -> R.string.shader_crt_scanlines
                    ShaderType.CRT_TRINITRON -> R.string.shader_crt_trinitron
                    ShaderType.HQ2X -> R.string.shader_hq2x
                    ShaderType.LCD_GRID -> R.string.shader_lcd_grid
                    ShaderType.LCD_DMG_GREEN -> R.string.shader_lcd_dmg
                }
            )
            PocketActionRow(
                icon = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.AutoAwesome,
                title = shaderLabel,
                iconTint = if (selected) SFPocketColors.AccentCyan else SFPocketColors.TextSecondary,
                badge = if (selected) stringResource(R.string.common_active) else null,
                onClick = { cb.onSelectShader(shader) }
            )
        }
    }

    PocketSectionTitle(stringResource(R.string.qm_aspect_title))
    PocketPanel {
        AspectRatio.entries.forEachIndexed { idx, ratio ->
            if (idx > 0) PocketDivider()
            val selected = ratio == s.currentAspect
            val ratioLabel = stringResource(
                when (ratio) {
                    AspectRatio.ASPECT_4_3 -> R.string.aspect_native
                    AspectRatio.PIXEL_PERFECT -> R.string.aspect_pixel_perfect
                    AspectRatio.STRETCHED -> R.string.aspect_stretched
                }
            )
            PocketActionRow(
                icon = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.AspectRatio,
                title = ratioLabel,
                iconTint = if (selected) SFPocketColors.AccentCyan else SFPocketColors.TextSecondary,
                badge = if (selected) stringResource(R.string.common_active) else null,
                onClick = { cb.onSelectAspect(ratio) }
            )
        }
    }

    if (s.console == ConsoleType.N64) {
        val brand = ConsoleType.N64.brandStyle()
        PocketSectionTitle(stringResource(R.string.qm_n64_specific))
        PocketPanel {
            ResolutionSelectorRow(
                label = stringResource(R.string.qm_internal_res),
                currentFactor = s.n64Resolution,
                labels = listOf(1 to "1x (240p)", 2 to "2x (480p)", 3 to "3x (720p)"),
                accentColor = brand.accent,
                onAccentColor = brand.onAccent,
                onSelect = cb.onSelectN64Resolution
            )
            Text(
                text = stringResource(R.string.qm_res_restart_hint),
                style = MaterialTheme.typography.labelSmall,
                color = SFPocketColors.TextMuted,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
            )
            PocketDivider()
            PocketActionRow(
                icon = Icons.Rounded.DeleteSweep,
                title = stringResource(R.string.qm_clear_shader_cache),
                subtitle = stringResource(R.string.qm_clear_shader_cache_sub),
                iconTint = brand.accent,
                onClick = cb.onClearN64ShaderCache
            )
        }
    }
    if (s.console == ConsoleType.PSX) {
        val brand = ConsoleType.PSX.brandStyle()
        PocketSectionTitle(stringResource(R.string.qm_psx_specific))
        PocketPanel {
            ResolutionSelectorRow(
                label = stringResource(R.string.qm_psx_res),
                currentFactor = s.psxResolution,
                labels = listOf(1 to "1x (240p)", 2 to "2x (NEON)", 3 to "3x (Hi-Res)"),
                accentColor = brand.accent,
                onAccentColor = brand.onAccent,
                onSelect = cb.onSelectPsxResolution
            )
        }
    }
    if (s.console == ConsoleType.NDS) {
        val brand = ConsoleType.NDS.brandStyle()
        PocketSectionTitle(stringResource(R.string.qm_nds_specific))
        PocketPanel {
            ResolutionSelectorRow(
                label = stringResource(R.string.qm_internal_res),
                currentFactor = s.ndsResolution,
                labels = listOf(1 to "1x", 2 to "2x", 3 to "3x"),
                accentColor = brand.accent,
                onAccentColor = brand.onAccent,
                onSelect = cb.onSelectNdsResolution
            )
        }
    }
    if (s.console == ConsoleType.PSP) {
        val brand = ConsoleType.PSP.brandStyle()
        PocketSectionTitle(stringResource(R.string.qm_psp_specific))
        PocketPanel {
            ResolutionSelectorRow(
                label = stringResource(R.string.qm_psp_res),
                currentFactor = s.pspResolution,
                labels = listOf(
                    1 to stringResource(R.string.qm_psp_res_1x),
                    2 to stringResource(R.string.qm_psp_res_2x),
                    3 to stringResource(R.string.qm_psp_res_3x)
                ),
                accentColor = brand.accent,
                onAccentColor = brand.onAccent,
                onSelect = cb.onSelectPspResolution
            )
            PocketDivider()
            PocketToggleRow(
                icon = Icons.Rounded.FastForward,
                title = stringResource(R.string.qm_psp_auto_frameskip),
                subtitle = stringResource(R.string.qm_psp_auto_frameskip_sub),
                checked = s.pspAutoFrameskip,
                iconTint = brand.accent,
                onCheckedChange = cb.onTogglePspAutoFrameskip
            )
        }
    }
    if (s.console == ConsoleType.N3DS) {
        val brand3ds = ConsoleType.N3DS.brandStyle()
        PocketSectionTitle(stringResource(R.string.qm_3ds_specific))
        PocketPanel {
            ResolutionSelectorRow(
                label = stringResource(R.string.qm_3ds_res),
                currentFactor = s.n3dsResolution,
                labels = listOf(
                    1 to stringResource(R.string.qm_3ds_res_1x),
                    2 to stringResource(R.string.qm_3ds_res_2x),
                    3 to stringResource(R.string.qm_3ds_res_3x)
                ),
                accentColor = brand3ds.accent,
                onAccentColor = brand3ds.onAccent,
                onSelect = cb.onSelect3dsResolution
            )
            Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp)) {
                Text(
                    text = stringResource(R.string.qm_3ds_driver),
                    style = MaterialTheme.typography.labelMedium,
                    color = SFPocketColors.TextSecondary
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PocketBadgeChip(
                        label = stringResource(R.string.qm_3ds_driver_auto),
                        selected = s.n3dsDriverMode != "system",
                        accentColor = brand3ds.accent,
                        onAccentColor = brand3ds.onAccent,
                        onClick = { cb.onSelect3dsDriverMode("auto") }
                    )
                    PocketBadgeChip(
                        label = stringResource(R.string.qm_3ds_driver_system),
                        selected = s.n3dsDriverMode == "system",
                        accentColor = brand3ds.accent,
                        onAccentColor = brand3ds.onAccent,
                        onClick = { cb.onSelect3dsDriverMode("system") }
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.qm_3ds_driver_restart, s.n3dsActiveDriverLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = SFPocketColors.TextSecondary
                )
            }
            PocketDivider()
            PocketActionRow(
                icon = Icons.Rounded.DeleteSweep,
                title = stringResource(R.string.qm_clear_shader_cache),
                subtitle = stringResource(R.string.qm_clear_shader_cache_sub),
                iconTint = brand3ds.accent,
                onClick = cb.onClear3dsShaderCache
            )
        }
    }
}

@Composable
private fun ResolutionSelectorRow(
    label: String,
    currentFactor: Int,
    labels: List<Pair<Int, String>>,
    accentColor: Color,
    onAccentColor: Color,
    onSelect: (Int) -> Unit
) {
    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = SFPocketColors.TextSecondary
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            labels.forEach { (factor, text) ->
                PocketBadgeChip(
                    label = text,
                    selected = currentFactor == factor,
                    accentColor = accentColor,
                    onAccentColor = onAccentColor,
                    onClick = { onSelect(factor) }
                )
            }
        }
    }
}

@Composable
private fun MultiplayerTabContent(s: QuickMenuSnapshot, cb: QuickMenuCallbacks) {
    val supportsLocalLink = s.console in listOf(ConsoleType.GB, ConsoleType.GBA, ConsoleType.NDS)
    if (supportsLocalLink) {
        PocketSectionTitle(stringResource(R.string.qm_multi_same_phone))
        PocketPanel {
            PocketActionRow(
                icon = Icons.Rounded.Cable,
                title = stringResource(if (s.isLinkActive) R.string.qm_link_disconnect else R.string.qm_link_local),
                subtitle = stringResource(
                    when (s.console) {
                        ConsoleType.GB -> R.string.qm_link_sub_gb
                        ConsoleType.GBA -> R.string.qm_link_sub_gba
                        else -> R.string.qm_link_sub_nds
                    }
                ),
                badge = if (s.isLinkActive) stringResource(R.string.common_active) else null,
                badgeColor = if (s.isLinkActive) SFPocketColors.AccentDanger else SFPocketColors.AccentCyan,
                badgeOnColor = if (s.isLinkActive) SFPocketColors.OnAccentDanger else SFPocketColors.OnAccentCyan,
                onClick = cb.onOpenLocalLink
            )
        }
    } else {
        PocketSectionTitle(stringResource(R.string.qm_multi_same_phone))
        PocketPanel {
            PocketActionRow(
                icon = Icons.Rounded.Groups,
                title = stringResource(R.string.qm_local_pads),
                subtitle = stringResource(R.string.qm_local_pads_sub),
                onClick = cb.onRemapGamepad
            )
        }
    }

    PocketSectionTitle(stringResource(R.string.qm_multi_wifi))
    PocketPanel {
        PocketActionRow(
            icon = Icons.Rounded.Wifi,
            title = stringResource(R.string.qm_wifi_pin),
            subtitle = stringResource(R.string.qm_wifi_pin_sub),
            onClick = cb.onOpenWifiPinRoom
        )
    }
}

@Composable
private fun SystemTabContent(
    s: QuickMenuSnapshot,
    currentLanguageMode: AppLanguageMode,
    onSelectLanguageMode: (AppLanguageMode) -> Unit,
    cb: QuickMenuCallbacks
) {
    PocketSectionTitle(stringResource(R.string.lang_title))
    PocketPanel {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Translate, contentDescription = null, tint = SFPocketColors.AccentCyan, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.lang_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppLanguageMode.entries.forEach { mode ->
                    val label = when (mode) {
                        AppLanguageMode.SYSTEM -> stringResource(R.string.lang_auto)
                        AppLanguageMode.ENGLISH -> stringResource(R.string.lang_en)
                        AppLanguageMode.SPANISH -> stringResource(R.string.lang_es)
                    }
                    PocketBadgeChip(
                        label = label,
                        selected = mode == currentLanguageMode,
                        accentColor = SFPocketColors.AccentCyan,
                        onAccentColor = SFPocketColors.OnAccentCyan,
                        onClick = { onSelectLanguageMode(mode) }
                    )
                }
            }
        }
    }

    PocketSectionTitle(stringResource(R.string.qm_audio_title))
    PocketPanel {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, tint = SFPocketColors.AccentCyan, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.qm_master_vol), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("${s.volumePercent}%", style = MaterialTheme.typography.labelMedium, color = SFPocketColors.AccentCyan)
            }
            Slider(
                value = s.volumePercent.toFloat(),
                onValueChange = { cb.onVolumeChange(it.toInt()) },
                valueRange = 0f..100f,
                colors = SliderDefaults.colors(
                    thumbColor = SFPocketColors.AccentCyan,
                    activeTrackColor = SFPocketColors.AccentCyan,
                    inactiveTrackColor = SFPocketColors.SurfaceElevated
                )
            )
        }
    }

    PocketSectionTitle(stringResource(R.string.qm_prefs_title))
    PocketPanel {
        PocketToggleRow(
            icon = Icons.Rounded.Vibration,
            title = stringResource(R.string.qm_haptics),
            checked = s.hapticEnabled,
            onCheckedChange = cb.onToggleHaptic
        )
        PocketDivider()
        PocketActionRow(
            icon = Icons.Rounded.Tune,
            title = stringResource(R.string.qm_hud_bar),
            badge = stringResource(if (s.hudVisible) R.string.common_visible else R.string.common_hidden),
            onClick = cb.onCycleHud
        )
    }

    PocketSectionTitle(stringResource(R.string.about_section_title))
    PocketPanel {
        PocketActionRow(
            icon = Icons.Rounded.Info,
            title = stringResource(R.string.about_row_title),
            subtitle = stringResource(R.string.about_row_sub),
            iconTint = SFPocketColors.AccentCyan,
            onClick = cb.onOpenAbout
        )
    }
}

@Composable
private fun QuickTileButton(
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    accent: Color,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .heightIn(min = 66.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = SFPocketColors.SurfaceCard,
        border = BorderStroke(1.dp, SFPocketColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(imageVector = icon, contentDescription = label, tint = accent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = SFPocketColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
