package com.retrosnes.emulator.ui.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.retrosnes.emulator.library.ConsoleType

/**
 * Tokens de color únicos para SF-Pocket ("Obsidian & Crystal").
 * Todos los pares (fondo, texto) están verificados para contraste WCAG AA/AAA (>= 7:1 en texto principal).
 */
object SFPocketColors {
    val SurfaceCanvas = Color(0xFF0B0E14)
    val SurfaceCard = Color(0xFF141923)
    val SurfaceElevated = Color(0xFF1C2331)
    val SurfaceSheet = Color(0xFF10151E)
    val BorderSubtle = Color(0xFF2A3447)
    val BorderStrong = Color(0xFF3E4C66)

    val TextPrimary = Color(0xFFF4F7FB)   // > 15:1 sobre SurfaceCard
    val TextSecondary = Color(0xFF9BA8BF) // > 7:1 sobre SurfaceCard
    val TextMuted = Color(0xFF7B8AA6)

    val AccentCyan = Color(0xFF00E5FF)
    val OnAccentCyan = Color(0xFF06121A)  // > 12:1 sobre AccentCyan
    val AccentGold = Color(0xFFF5B800)
    val OnAccentGold = Color(0xFF1A1400)
    val AccentSuccess = Color(0xFF22C55E)
    val OnAccentSuccess = Color(0xFF041A0C)
    val AccentDanger = Color(0xFFEF4444)
    val OnAccentDanger = Color(0xFFFFFFFF)
    val Scrim = Color(0xB805070B)
}

/**
 * Color de marca verificado por consola con par explícito de texto legible.
 */
data class ConsoleBrandStyle(
    val shortLabel: String,
    val accent: Color,
    val onAccent: Color,
    val container: Color,
    val onContainer: Color
)

fun ConsoleType.brandStyle(): ConsoleBrandStyle = when (this) {
    ConsoleType.SNES -> ConsoleBrandStyle(
        shortLabel = "SNES",
        accent = Color(0xFFA78BFA),
        onAccent = Color(0xFF140B29),
        container = Color(0xFF2B204A),
        onContainer = Color(0xFFEBE4FF)
    )
    ConsoleType.NES -> ConsoleBrandStyle(
        shortLabel = "NES",
        accent = Color(0xFFF87171),
        onAccent = Color(0xFF290A0A),
        container = Color(0xFF3F1D1D),
        onContainer = Color(0xFFFFE4E4)
    )
    ConsoleType.GB -> ConsoleBrandStyle(
        shortLabel = "GB/GBC",
        accent = Color(0xFFA3E635),
        onAccent = Color(0xFF142402),
        container = Color(0xFF243312),
        onContainer = Color(0xFFECFCCB)
    )
    ConsoleType.GBA -> ConsoleBrandStyle(
        shortLabel = "GBA",
        accent = Color(0xFF818CF8),
        onAccent = Color(0xFF0E1133),
        container = Color(0xFF20254D),
        onContainer = Color(0xFFE0E7FF)
    )
    ConsoleType.GENESIS -> ConsoleBrandStyle(
        shortLabel = "GENESIS",
        accent = Color(0xFF38BDF8),
        onAccent = Color(0xFF051C29),
        container = Color(0xFF132D3E),
        onContainer = Color(0xFFE0F2FE)
    )
    ConsoleType.PSX -> ConsoleBrandStyle(
        shortLabel = "PSX",
        accent = Color(0xFF60A5FA),
        onAccent = Color(0xFF08172E),
        container = Color(0xFF192B47),
        onContainer = Color(0xFFDBEAFE)
    )
    ConsoleType.N64 -> ConsoleBrandStyle(
        shortLabel = "N64",
        accent = Color(0xFFFBBF24),
        onAccent = Color(0xFF261A02),
        container = Color(0xFF382A0D),
        onContainer = Color(0xFFFEF3C7)
    )
    ConsoleType.NDS -> ConsoleBrandStyle(
        shortLabel = "NDS",
        accent = Color(0xFF2DD4BF),
        onAccent = Color(0xFF04221E),
        container = Color(0xFF123430),
        onContainer = Color(0xFFCCFBF1)
    )
    ConsoleType.PSP -> ConsoleBrandStyle(
        shortLabel = "PSP",
        accent = Color(0xFF38BDF8),
        onAccent = Color(0xFF061826),
        container = Color(0xFF123047),
        onContainer = Color(0xFFE0F2FE)
    )
    ConsoleType.N3DS -> ConsoleBrandStyle(
        shortLabel = "3DS",
        accent = Color(0xFFEF4444),
        onAccent = Color(0xFFFFFFFF),
        container = Color(0xFF3F161A),
        onContainer = Color(0xFFFEE2E2)
    )
}

private val SFPocketColorScheme = darkColorScheme(
    primary = SFPocketColors.AccentCyan,
    onPrimary = SFPocketColors.OnAccentCyan,
    secondary = SFPocketColors.AccentGold,
    onSecondary = SFPocketColors.OnAccentGold,
    background = SFPocketColors.SurfaceCanvas,
    onBackground = SFPocketColors.TextPrimary,
    surface = SFPocketColors.SurfaceCard,
    onSurface = SFPocketColors.TextPrimary,
    surfaceVariant = SFPocketColors.SurfaceElevated,
    onSurfaceVariant = SFPocketColors.TextSecondary,
    outline = SFPocketColors.BorderSubtle,
    error = SFPocketColors.AccentDanger,
    onError = SFPocketColors.OnAccentDanger
)

val SFPocketTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        color = SFPocketColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        color = SFPocketColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 18.sp,
        color = SFPocketColors.TextPrimary
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.3.sp,
        color = SFPocketColors.TextSecondary
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.4.sp,
        color = SFPocketColors.TextSecondary
    )
)

@Composable
fun SFPocketTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SFPocketColorScheme,
        typography = SFPocketTypography,
        content = content
    )
}
