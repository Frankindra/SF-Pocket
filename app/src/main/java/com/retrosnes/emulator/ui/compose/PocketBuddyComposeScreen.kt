package com.retrosnes.emulator.ui.compose

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.retrosnes.emulator.R
import com.superfrank.pocketbuddy.TamaHatGear
import com.superfrank.pocketbuddy.TamaSpriteCatalog
import com.superfrank.pocketbuddy.TamagotchiOverlayWidget
import kotlinx.coroutines.delay
import kotlin.random.Random

private enum class BuddyTab(val labelRes: Int) {
    CARE(R.string.buddy_tab_care),
    GAMES(R.string.buddy_tab_games),
    STYLE(R.string.buddy_tab_style)
}

@Composable
private fun localizedHatName(hat: TamaHatGear): String = when (hat) {
    TamaHatGear.NONE -> stringResource(R.string.hat_none)
    TamaHatGear.HAT_PLUMBER_CAP -> stringResource(R.string.hat_cap)
    TamaHatGear.HAT_HERO_HOOD -> stringResource(R.string.hat_hood)
    TamaHatGear.HAT_SPACE_HELMET -> stringResource(R.string.hat_helmet)
    TamaHatGear.HAT_TRAINER_CAP -> stringResource(R.string.hat_sport_cap)
    TamaHatGear.HAT_SONIC_QUILLS -> stringResource(R.string.hat_spikes)
    TamaHatGear.HAT_KIRBY_CHEF -> stringResource(R.string.hat_chef)
    TamaHatGear.HAT_ROYAL_CROWN -> stringResource(R.string.hat_crown)
    TamaHatGear.GEAR_SHADES -> stringResource(R.string.hat_shades)
}

@Composable
private fun localizedStageLabel(level: Int): String = when {
    level >= 15 -> stringResource(R.string.buddy_stage_5)
    level >= 10 -> stringResource(R.string.buddy_stage_4)
    level >= 6 -> stringResource(R.string.buddy_stage_3)
    level >= 3 -> stringResource(R.string.buddy_stage_2)
    else -> stringResource(R.string.buddy_stage_1)
}

private class PocketBuddyLcdView(
    context: Context,
    private val widget: TamagotchiOverlayWidget
) : View(context) {
    private val rect = RectF()
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        widget.drawMiniVmu(canvas, rect, alphaFloat = 1f, crystalTintColor = null, isClassicMonitor = false)
    }
}

/**
 * Unified "Pocket Buddy" hub (Obsidian & Crystal, EN base + ES).
 * 100% silent during gameplay; care, progression, monochrome-accurate accessories,
 * and 2 clear touch mini-games live exclusively inside this hub.
 */
@Composable
fun PocketBuddyComposeScreen(
    widget: TamagotchiOverlayWidget,
    overlayVisible: Boolean,
    onToggleOverlayVisible: (Boolean) -> Unit,
    onClose: () -> Unit
) {
    val engine = widget.engine
    var selectedTab by remember { mutableStateOf(BuddyTab.CARE) }
    var tick by remember { mutableIntStateOf(0) }
    var lcdRef by remember { mutableStateOf<PocketBuddyLcdView?>(null) }

    LaunchedEffect(engine) {
        while (true) {
            engine.update(System.currentTimeMillis())
            lcdRef?.invalidate()
            delay(90L)
        }
    }

    val species = remember(tick, engine.speciesId) {
        TamaSpriteCatalog.ALL_SPECIES.getOrNull(engine.speciesId) ?: TamaSpriteCatalog.ALL_SPECIES.first()
    }
    val energyPct = engine.energyPercent.coerceIn(0, 100)
    val moodPct = ((engine.happiness / 4f) * 100f).toInt().coerceIn(0, 100)
    val hygienePct = (((4 - engine.poopCount).coerceIn(0, 4) / 4f) * 100f).toInt()
    val healthPct = (if (engine.isSick) (engine.healthHearts * 18) else (engine.healthHearts * 25)).coerceIn(0, 100)
    val xpTarget = engine.xpToNextLevel().coerceAtLeast(1)
    val xpRatio = (engine.xp.toFloat() / xpTarget.toFloat()).coerceIn(0f, 1f)

    ResponsiveSheetContainer(
        onDismiss = onClose,
        maxWidth = 560.dp,
        accentColor = Color(0xFFA3E635)
    ) { _, _ ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Pets,
                contentDescription = null,
                tint = Color(0xFFA3E635),
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${species.name} • ${localizedStageLabel(engine.level)}",
                    style = MaterialTheme.typography.titleMedium,
                    color = SFPocketColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.buddy_level, engine.level, engine.xp, xpTarget),
                    style = MaterialTheme.typography.labelMedium,
                    color = SFPocketColors.TextSecondary,
                    maxLines = 1
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(SFPocketColors.AccentGold.copy(alpha = 0.16f))
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    text = stringResource(R.string.buddy_bits, engine.gotchiPoints),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = SFPocketColors.AccentGold,
                    maxLines = 1
                )
            }
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_close), tint = SFPocketColors.TextPrimary)
            }
        }

        LinearProgressIndicator(
            progress = { xpRatio },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(4.dp)),
            color = Color(0xFFA3E635),
            trackColor = SFPocketColors.SurfaceElevated
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BuddyTab.entries.forEach { tab ->
                PocketBadgeChip(
                    label = stringResource(tab.labelRes),
                    selected = selectedTab == tab,
                    accentColor = Color(0xFFA3E635),
                    onAccentColor = Color(0xFF142402),
                    onClick = { selectedTab = tab }
                )
            }
        }

        HorizontalDivider(color = SFPocketColors.BorderSubtle)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (selectedTab) {
                BuddyTab.CARE -> {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(152.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = SFPocketColors.SurfaceCard,
                        border = BorderStroke(1.dp, Color(0xFFA3E635).copy(alpha = 0.45f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            AndroidView(
                                factory = { ctx ->
                                    PocketBuddyLcdView(ctx, widget).also { lcdRef = it }
                                },
                                modifier = Modifier
                                    .widthIn(max = 220.dp)
                                    .fillMaxHeight()
                                    .clickable {
                                        engine.notifyPetTouched(isSwipe = false)
                                        tick++
                                    }
                            )
                        }
                    }

                    PocketPanel {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            BuddyStatBar(stringResource(R.string.buddy_stat_energy), energyPct, SFPocketColors.AccentCyan)
                            BuddyStatBar(stringResource(R.string.buddy_stat_mood), moodPct, SFPocketColors.AccentGold)
                            BuddyStatBar(stringResource(R.string.buddy_stat_hygiene), hygienePct, Color(0xFF38BDF8))
                            BuddyStatBar(stringResource(R.string.buddy_stat_health), healthPct, if (engine.isSick) SFPocketColors.AccentDanger else SFPocketColors.AccentSuccess)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BuddyActionTile(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Rounded.Restaurant,
                            label = stringResource(R.string.buddy_act_feed),
                            accent = SFPocketColors.AccentGold,
                            onClick = {
                                engine.feedMeal()
                                tick++
                            }
                        )
                        BuddyActionTile(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Rounded.CleaningServices,
                            label = stringResource(R.string.buddy_act_clean),
                            accent = Color(0xFF38BDF8),
                            onClick = {
                                engine.cleanRoom()
                                tick++
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BuddyActionTile(
                            modifier = Modifier.weight(1f),
                            icon = if (engine.isSleeping) Icons.Rounded.WbSunny else Icons.Rounded.Bedtime,
                            label = stringResource(if (engine.isSleeping) R.string.buddy_act_wake else R.string.buddy_act_rest),
                            accent = SFPocketColors.AccentCyan,
                            onClick = {
                                engine.toggleSleepRest()
                                tick++
                            }
                        )
                        BuddyActionTile(
                            modifier = Modifier.weight(1f),
                            icon = Icons.Rounded.MedicalServices,
                            label = stringResource(R.string.buddy_act_heal),
                            accent = SFPocketColors.AccentSuccess,
                            onClick = {
                                engine.healPet()
                                tick++
                            }
                        )
                    }

                    PocketPanel {
                        PocketToggleRow(
                            icon = Icons.Rounded.Visibility,
                            title = stringResource(R.string.buddy_overlay_title),
                            subtitle = stringResource(R.string.buddy_overlay_sub),
                            checked = overlayVisible,
                            iconTint = Color(0xFFA3E635),
                            onCheckedChange = onToggleOverlayVisible
                        )
                    }
                }

                BuddyTab.GAMES -> {
                    BitCatcherMiniGame(
                        onFinished = { _, bits, xpGain ->
                            if (bits > 0 || xpGain > 0) {
                                engine.rewardBits(amount = bits, xpGain = xpGain)
                                tick++
                            }
                        }
                    )
                    RetroMemoryMiniGame(
                        onRoundWon = { bits, xpGain ->
                            engine.rewardBits(amount = bits, xpGain = xpGain)
                            tick++
                        }
                    )
                }

                BuddyTab.STYLE -> {
                    PocketSectionTitle(stringResource(R.string.buddy_accessories))
                    PocketPanel {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TamaHatGear.entries.forEach { hat ->
                                PocketBadgeChip(
                                    label = localizedHatName(hat),
                                    selected = engine.equippedHatGear == hat,
                                    accentColor = SFPocketColors.AccentCyan,
                                    onAccentColor = SFPocketColors.OnAccentCyan,
                                    onClick = {
                                        engine.equipHatGear(hat)
                                        tick++
                                    }
                                )
                            }
                        }
                    }

                    PocketSectionTitle(stringResource(R.string.buddy_companions))
                    PocketPanel {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val chunks = TamaSpriteCatalog.ALL_SPECIES.chunked(3)
                            chunks.forEach { row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    row.forEach { sp ->
                                        val isCurrent = sp.id == engine.speciesId
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 42.dp)
                                                .clickable {
                                                    engine.selectSpecies(sp.id)
                                                    tick++
                                                },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (isCurrent) Color(0xFFA3E635) else SFPocketColors.SurfaceElevated,
                                            border = BorderStroke(
                                                1.dp,
                                                if (isCurrent) Color(0xFFA3E635) else SFPocketColors.BorderSubtle
                                            )
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .padding(horizontal = 6.dp, vertical = 8.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = sp.name,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isCurrent) Color(0xFF142402) else SFPocketColors.TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                    repeat(3 - row.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun BuddyStatBar(label: String, percent: Int, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = SFPocketColors.TextPrimary, modifier = Modifier.weight(1f))
            Text("$percent%", style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.Bold)
        }
        LinearProgressIndicator(
            progress = { (percent / 100f).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(6.dp)),
            color = color,
            trackColor = SFPocketColors.SurfaceElevated
        )
    }
}

@Composable
private fun BuddyActionTile(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    accent: Color,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = SFPocketColors.SurfaceCard,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = label, tint = accent, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = SFPocketColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun BitCatcherMiniGame(
    onFinished: (score: Int, bits: Int, xp: Int) -> Unit
) {
    var running by remember { mutableStateOf(false) }
    var timeLeft by remember { mutableIntStateOf(20) }
    var activeLane by remember { mutableIntStateOf(0) }
    var score by remember { mutableIntStateOf(0) }
    var lastEarned by remember { mutableStateOf<Triple<Int, Int, Int>?>(null) }

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        timeLeft = 20
        score = 0
        activeLane = Random.nextInt(4)
        var elapsedMs = 0
        while (running && elapsedMs < 20_000) {
            delay(1000L)
            elapsedMs += 1000
            timeLeft = ((20_000 - elapsedMs) / 1000).coerceAtLeast(0)
            activeLane = Random.nextInt(4)
        }
        if (running) {
            running = false
            val earnedBits = (score * 2).coerceAtLeast(0)
            val earnedXp = (score * 3).coerceAtLeast(0)
            lastEarned = Triple(score, earnedBits, earnedXp)
            onFinished(score, earnedBits, earnedXp)
        }
    }

    PocketPanel {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = SFPocketColors.AccentGold, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.buddy_game1_title), style = MaterialTheme.typography.titleMedium, color = SFPocketColors.TextPrimary)
                    val subtitle = when {
                        running -> stringResource(R.string.buddy_game1_running, timeLeft, score)
                        lastEarned != null -> stringResource(R.string.buddy_game1_done, lastEarned!!.first, lastEarned!!.second, lastEarned!!.third)
                        else -> stringResource(R.string.buddy_game1_idle)
                    }
                    Text(subtitle, style = MaterialTheme.typography.labelMedium, color = SFPocketColors.TextSecondary)
                }
                if (!running) {
                    Button(
                        onClick = {
                            lastEarned = null
                            running = true
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SFPocketColors.AccentGold,
                            contentColor = SFPocketColors.OnAccentGold
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.heightIn(min = 36.dp)
                    ) {
                        Text(stringResource(R.string.common_play), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                (0..3).forEach { lane ->
                    val lit = running && activeLane == lane
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .clickable(enabled = running) {
                                if (lane == activeLane) {
                                    score++
                                    activeLane = Random.nextInt(4)
                                }
                            },
                        shape = RoundedCornerShape(12.dp),
                        color = if (lit) SFPocketColors.AccentGold else SFPocketColors.SurfaceElevated,
                        border = BorderStroke(
                            width = if (lit) 2.dp else 1.dp,
                            color = if (lit) Color(0xFFFFF1A8) else SFPocketColors.BorderSubtle
                        )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (lit) Icons.Rounded.Star else Icons.Rounded.Circle,
                                contentDescription = null,
                                tint = if (lit) SFPocketColors.OnAccentGold else SFPocketColors.TextMuted.copy(alpha = 0.4f),
                                modifier = Modifier.size(if (lit) 26.dp else 12.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RetroMemoryMiniGame(
    onRoundWon: (bits: Int, xp: Int) -> Unit
) {
    val pads = listOf(
        Color(0xFF00E5FF) to stringResource(R.string.buddy_pad_cyan),
        Color(0xFFF5B800) to stringResource(R.string.buddy_pad_gold),
        Color(0xFF22C55E) to stringResource(R.string.buddy_pad_green),
        Color(0xFFF87171) to stringResource(R.string.buddy_pad_coral)
    )
    var sequence by remember { mutableStateOf(listOf<Int>()) }
    var inputIndex by remember { mutableIntStateOf(0) }
    var litPad by remember { mutableIntStateOf(-1) }
    var showingSequence by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf(false) }
    var statusCode by remember { mutableIntStateOf(0) } // 0=idle,1=watch,2=turn,3=win,4=lose
    var statusArg1 by remember { mutableIntStateOf(0) }
    var statusArg2 by remember { mutableIntStateOf(0) }
    var playTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(playTrigger) {
        if (!active || sequence.isEmpty()) return@LaunchedEffect
        showingSequence = true
        statusCode = 1
        statusArg1 = sequence.size
        delay(450L)
        for (idx in sequence) {
            litPad = idx
            delay(420L)
            litPad = -1
            delay(200L)
        }
        showingSequence = false
        inputIndex = 0
        statusCode = 2
        statusArg1 = sequence.size
    }

    val statusText = when (statusCode) {
        1 -> stringResource(R.string.buddy_game2_watch, statusArg1)
        2 -> stringResource(R.string.buddy_game2_turn, statusArg1)
        3 -> stringResource(R.string.buddy_game2_win, statusArg1, statusArg2)
        4 -> stringResource(R.string.buddy_game2_lose, statusArg1)
        else -> stringResource(R.string.buddy_game2_idle)
    }

    PocketPanel {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.GridView, contentDescription = null, tint = SFPocketColors.AccentCyan, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.buddy_game2_title), style = MaterialTheme.typography.titleMedium, color = SFPocketColors.TextPrimary)
                    Text(statusText, style = MaterialTheme.typography.labelMedium, color = SFPocketColors.TextSecondary)
                }
                Button(
                    onClick = {
                        active = true
                        sequence = listOf(Random.nextInt(4))
                        playTrigger++
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SFPocketColors.AccentCyan,
                        contentColor = SFPocketColors.OnAccentCyan
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 36.dp)
                ) {
                    Text(
                        stringResource(if (active) R.string.buddy_game2_restart else R.string.common_play),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                pads.forEachIndexed { idx, (padColor, label) ->
                    val isLit = litPad == idx
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .clickable(enabled = active && !showingSequence) {
                                if (idx == sequence.getOrNull(inputIndex)) {
                                    inputIndex++
                                    if (inputIndex >= sequence.size) {
                                        val round = sequence.size
                                        val bits = 4 + round
                                        onRoundWon(bits, 8 + round * 2)
                                        statusCode = 3
                                        statusArg1 = round
                                        statusArg2 = bits
                                        sequence = sequence + Random.nextInt(4)
                                        playTrigger++
                                    }
                                } else {
                                    statusCode = 4
                                    statusArg1 = (sequence.size - 1).coerceAtLeast(0)
                                    active = false
                                    sequence = emptyList()
                                }
                            },
                        shape = RoundedCornerShape(12.dp),
                        color = if (isLit) padColor else padColor.copy(alpha = 0.22f),
                        border = BorderStroke(
                            width = if (isLit) 2.dp else 1.dp,
                            color = padColor.copy(alpha = if (isLit) 1f else 0.55f)
                        )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isLit) Color(0xFF06121A) else SFPocketColors.TextPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
