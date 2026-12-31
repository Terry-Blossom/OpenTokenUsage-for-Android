package com.opentokenusage.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentokenusage.android.R
import com.opentokenusage.android.domain.logic.PaceTier
import com.opentokenusage.android.domain.model.AppThemeMode

/**
 * Magentix Studio display serif (Fraunces Light).
 * Missing CJK glyphs automatically fall back to the system Japanese sans font.
 */
val OtuDisplayFont: FontFamily = FontFamily(
    Font(R.font.fraunces_light, FontWeight.Light),
    Font(R.font.fraunces_light, FontWeight.Normal),
    Font(R.font.fraunces_light, FontWeight.Medium),
    Font(R.font.fraunces_light, FontWeight.SemiBold),
)

/** Magentix Studio body & UI grotesque (Hanken Grotesk). */
val OtuSansFont: FontFamily = FontFamily(
    Font(R.font.hanken_grotesk_regular, FontWeight.Normal),
    Font(R.font.hanken_grotesk_medium, FontWeight.Medium),
    Font(R.font.hanken_grotesk_semibold, FontWeight.SemiBold),
    Font(R.font.hanken_grotesk_semibold, FontWeight.Bold),
)

/** Magentix Studio technical monospace (Space Mono) for numbers, %, $, and timers. */
val OtuMonoFont: FontFamily = FontFamily(
    Font(R.font.space_mono_regular, FontWeight.Normal),
    Font(R.font.space_mono_regular, FontWeight.Medium),
    Font(R.font.space_mono_regular, FontWeight.SemiBold),
    Font(R.font.space_mono_regular, FontWeight.Bold),
)

/** Shared tabular-nums monospace style for crisp aligned metric readouts. */
val OtuMonoStyle: TextStyle = TextStyle(
    fontFamily = OtuMonoFont,
    fontFeatureSettings = "tnum",
)

/** Shared Magentix Studio corner radius scale. */
object OtuShapes {
    val chip: RoundedCornerShape = RoundedCornerShape(7.dp)
    val control: RoundedCornerShape = RoundedCornerShape(15.dp)
    val cardCompact: RoundedCornerShape = RoundedCornerShape(16.dp)
    val card: RoundedCornerShape = RoundedCornerShape(22.dp)
    val pill: RoundedCornerShape = RoundedCornerShape(999.dp)
}

/**
 * Applies the faint diffuse ambient shadow from Magentix Studio in light mode.
 * Dark mode stays flat and relies on tonal surface separation + hairline borders.
 */
fun Modifier.otuCardShadow(
    colors: OtuColors,
    shape: Shape = OtuShapes.card,
): Modifier = if (colors.isDark) {
    this
} else {
    this.shadow(
        elevation = 3.dp,
        shape = shape,
        clip = false,
        ambientColor = Color(0x0F0A0A0C),
        spotColor = Color(0x0F0A0A0C),
    )
}

@Immutable
data class OtuColors(
    val isDark: Boolean,
    val background: Color,
    val card: Color,
    val elevatedSurface: Color,
    val border: Color,
    val track: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val onAccent: Color,
    val accentLink: Color,
    val paceGreen: Color,
    val paceYellow: Color,
    val paceRed: Color,
    val warningBg: Color,
    val warningBorder: Color,
) {
    fun paceColor(tier: PaceTier?): Color = when (tier) {
        PaceTier.AHEAD -> paceGreen
        PaceTier.ON_TRACK -> paceYellow
        PaceTier.BEHIND -> paceRed
        null -> textMuted
    }
}

internal val OledDarkOtuColors = OtuColors(
    isDark = true,
    background = Color(0xFF17171A),
    card = Color(0xFF1F1F24),
    elevatedSurface = Color(0xFF2B2B30),
    border = Color(0xFF38383E),
    track = Color(0xFF2B2B30),
    textPrimary = Color(0xFFEDEDEF),
    textSecondary = Color(0xFF98989F),
    textMuted = Color(0xFF98989F),
    accent = Color(0xFFEDEDEF),
    onAccent = Color(0xFF18181B),
    accentLink = Color(0xFF86A8E6),
    paceGreen = Color(0xFF6CCB5F),
    paceYellow = Color(0xFFFCE100),
    paceRed = Color(0xFFFF99A4),
    warningBg = Color(0x1AFF99A4),
    warningBorder = Color(0x55FF99A4),
)

internal val LightOtuColors = OtuColors(
    isDark = false,
    background = Color(0xFFF8F8F9),
    card = Color(0xFFFFFFFF),
    elevatedSurface = Color(0xFFEDEDF0),
    border = Color(0xFFDCDCE0),
    track = Color(0xFFDCDCE0),
    textPrimary = Color(0xFF18181B),
    textSecondary = Color(0xFF6B6B70),
    textMuted = Color(0xFF6B6B70),
    accent = Color(0xFF18181B),
    onAccent = Color(0xFFF8F8F9),
    accentLink = Color(0xFF3563AD),
    paceGreen = Color(0xFF0F7B0F),
    paceYellow = Color(0xFF9D5D00),
    paceRed = Color(0xFFC42B1C),
    warningBg = Color(0x14C42B1C),
    warningBorder = Color(0x44C42B1C),
)

val LocalOtuColors = staticCompositionLocalOf { OledDarkOtuColors }

/**
 * Resolves whether [AppThemeMode] renders with the dark palette for the current system setting.
 * Shared by the Compose theme, edge-to-edge system bar appearance and home-screen widgets.
 */
internal fun AppThemeMode.isDarkTheme(systemInDark: Boolean): Boolean = when (this) {
    AppThemeMode.OLED_DARK -> true
    AppThemeMode.LIGHT -> false
    AppThemeMode.SYSTEM -> systemInDark
}

/** Returns the shared palette for the given dark/light state so non-Compose widgets reuse it. */
internal fun otuColorsFor(isDark: Boolean): OtuColors = if (isDark) OledDarkOtuColors else LightOtuColors

private val OtuTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = OtuDisplayFont,
        fontWeight = FontWeight.Light,
        fontSize = 24.sp,
        lineHeight = 29.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = OtuDisplayFont,
        fontWeight = FontWeight.Normal,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = OtuSansFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = OtuSansFont,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = OtuSansFont,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = OtuSansFont,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = OtuSansFont,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = OtuSansFont,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    ),
)

private val OtuMaterialShapes = Shapes(
    extraSmall = OtuShapes.chip,
    small = OtuShapes.chip,
    medium = OtuShapes.control,
    large = OtuShapes.card,
    extraLarge = OtuShapes.card,
)

@Composable
fun OpenTokenUsageTheme(
    themeMode: AppThemeMode,
    content: @Composable () -> Unit,
) {
    val useDark = themeMode.isDarkTheme(isSystemInDarkTheme())
    val otuColors = otuColorsFor(useDark)
    val m3Scheme = if (useDark) {
        darkColorScheme(
            primary = otuColors.accent,
            onPrimary = otuColors.onAccent,
            primaryContainer = otuColors.elevatedSurface,
            onPrimaryContainer = otuColors.textPrimary,
            secondary = otuColors.elevatedSurface,
            onSecondary = otuColors.textPrimary,
            secondaryContainer = otuColors.elevatedSurface,
            onSecondaryContainer = otuColors.textPrimary,
            background = otuColors.background,
            onBackground = otuColors.textPrimary,
            surface = otuColors.card,
            onSurface = otuColors.textPrimary,
            surfaceVariant = otuColors.elevatedSurface,
            onSurfaceVariant = otuColors.textSecondary,
            outline = otuColors.border,
            outlineVariant = otuColors.border,
            error = otuColors.paceRed,
            onError = Color(0xFF18181B),
        )
    } else {
        lightColorScheme(
            primary = otuColors.accent,
            onPrimary = otuColors.onAccent,
            primaryContainer = otuColors.elevatedSurface,
            onPrimaryContainer = otuColors.textPrimary,
            secondary = otuColors.elevatedSurface,
            onSecondary = otuColors.textPrimary,
            secondaryContainer = otuColors.elevatedSurface,
            onSecondaryContainer = otuColors.textPrimary,
            background = otuColors.background,
            onBackground = otuColors.textPrimary,
            surface = otuColors.card,
            onSurface = otuColors.textPrimary,
            surfaceVariant = otuColors.elevatedSurface,
            onSurfaceVariant = otuColors.textSecondary,
            outline = otuColors.border,
            outlineVariant = otuColors.border,
            error = otuColors.paceRed,
            onError = Color(0xFFF8F8F9),
        )
    }

    CompositionLocalProvider(LocalOtuColors provides otuColors) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = OtuTypography,
            shapes = OtuMaterialShapes,
            content = content,
        )
    }
}
