package com.retrosnes.emulator.ui.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Franja temática superior que cubre el área de barra de estado / notch (camera cutout)
 * con degradado Obsidian & Crystal y una línea sutil de acento para que la UI nunca se vea cortada.
 */
@Composable
fun PocketCutoutHeaderStrip(
    accentColor: Color = SFPocketColors.AccentCyan,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        SFPocketColors.SurfaceCard,
                        SFPocketColors.SurfaceCanvas
                    )
                )
            )
    ) {
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars.union(WindowInsets.displayCutout))
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            accentColor.copy(alpha = 0.55f),
                            accentColor,
                            accentColor.copy(alpha = 0.55f),
                            Color.Transparent
                        )
                    )
                )
        )
    }
}

/**
 * Contenedor modal responsivo seguro para Vertical, 1:1, 4:3 y Horizontal panorámico.
 * Garantiza que nunca se recorten encabezados ni botones de acción ni los tape el notch.
 */
@Composable
fun ResponsiveSheetContainer(
    onDismiss: () -> Unit,
    maxWidth: Dp = 620.dp,
    accentColor: Color = SFPocketColors.AccentCyan,
    content: @Composable ColumnScope.(isCompactHeight: Boolean, isSquareOrWide: Boolean) -> Unit
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(SFPocketColors.Scrim)
            .clickable(onClick = onDismiss)
            .windowInsetsPadding(WindowInsets.displayCutout)
            .systemBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        val isCompactHeight = maxHeight < 520.dp
        val isSquareOrWide = maxWidth > 0.dp && (this.maxWidth / this.maxHeight) >= 0.85f
        val sheetMaxW = minOf(this.maxWidth, maxWidth)
        val sheetMaxH = this.maxHeight * if (isCompactHeight) 0.96f else 0.92f

        Surface(
            modifier = Modifier
                .widthIn(max = sheetMaxW)
                .fillMaxWidth()
                .heightIn(max = sheetMaxH)
                .clickable(enabled = false, onClick = {}),
            shape = RoundedCornerShape(20.dp),
            color = SFPocketColors.SurfaceSheet,
            border = BorderStroke(1.dp, SFPocketColors.BorderSubtle),
            tonalElevation = 8.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    accentColor.copy(alpha = 0.15f),
                                    accentColor,
                                    accentColor.copy(alpha = 0.15f)
                                )
                            )
                        )
                )
                content(isCompactHeight, isSquareOrWide)
            }
        }
    }
}

@Composable
fun PocketSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = SFPocketColors.TextMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(top = 12.dp, bottom = 6.dp, start = 4.dp)
    )
}

@Composable
fun PocketPanel(
    modifier: Modifier = Modifier,
    borderColor: Color = SFPocketColors.BorderSubtle,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = SFPocketColors.SurfaceCard,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun PocketActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    badge: String? = null,
    iconTint: Color = SFPocketColors.AccentCyan,
    badgeColor: Color = SFPocketColors.AccentCyan,
    badgeOnColor: Color = SFPocketColors.OnAccentCyan,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconTint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = iconTint,
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = SFPocketColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = SFPocketColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (!badge.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeColor)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = badge,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeOnColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun PocketToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    iconTint: Color = SFPocketColors.AccentCyan,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconTint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = iconTint,
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = SFPocketColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = SFPocketColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = SFPocketColors.OnAccentCyan,
                checkedTrackColor = SFPocketColors.AccentCyan,
                uncheckedThumbColor = SFPocketColors.TextSecondary,
                uncheckedTrackColor = SFPocketColors.SurfaceElevated,
                uncheckedBorderColor = SFPocketColors.BorderStrong
            )
        )
    }
}

@Composable
fun PocketDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 14.dp),
        thickness = 1.dp,
        color = SFPocketColors.BorderSubtle
    )
}

@Composable
fun PocketBadgeChip(
    label: String,
    selected: Boolean,
    accentColor: Color = SFPocketColors.AccentCyan,
    onAccentColor: Color = SFPocketColors.OnAccentCyan,
    countBadge: Int? = null,
    onClick: () -> Unit
) {
    val bg = if (selected) accentColor else SFPocketColors.SurfaceElevated
    val fg = if (selected) onAccentColor else SFPocketColors.TextPrimary
    val border = if (selected) accentColor else SFPocketColors.BorderSubtle

    Surface(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = bg,
        border = BorderStroke(1.dp, border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (countBadge != null && countBadge > 0) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) fg.copy(alpha = 0.20f) else SFPocketColors.SurfaceCard)
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = countBadge.toString(),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (selected) fg else SFPocketColors.TextSecondary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
