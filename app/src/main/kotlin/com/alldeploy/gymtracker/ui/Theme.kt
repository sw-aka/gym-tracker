package com.alldeploy.gymtracker.ui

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
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alldeploy.gymtracker.R
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/*
 * Visual identity: iron and chalk.
 *
 * Dark is the main theme: slate surfaces, chalk-white text, and one accent
 * taken from a 15 kg competition plate (yellow). Light is the same idea on
 * chalk-white paper with slate ink. Green and red are kept for "went up"
 * and "went down" only. Headings and numbers use Barlow Semi Condensed,
 * the kind of lettering stamped on plates; running text uses Barlow.
 */

/** Colours Material's scheme has no role for. Read with [gymColors]. */
@Immutable
data class GymColors(
    /** Fill of the one main action on a screen, the same yellow in both themes. */
    val accent: Color,
    val onAccent: Color,
    /** A weight that went up. */
    val up: Color,
    /** A weight that went down. */
    val down: Color,
    /** Line colours for charts with several exercises, in plate order. */
    val series: List<Color>,
    val isDark: Boolean,
)

private val PlateYellow = Color(0xFFF4B942)
private val Ink = Color(0xFF14181D)

private val DarkGymColors = GymColors(
    accent = PlateYellow,
    onAccent = Color(0xFF241800),
    up = Color(0xFF7FD4A0),
    down = Color(0xFFFF8F85),
    series = listOf(
        Color(0xFFF4B942), Color(0xFF7FB2E5), Color(0xFF7FD4A0), Color(0xFFFF8F85),
        Color(0xFFC6A5F0), Color(0xFF6FD6D2), Color(0xFFF0A36B), Color(0xFFB9C2CC),
    ),
    isDark = true,
)

private val LightGymColors = GymColors(
    accent = PlateYellow,
    onAccent = Color(0xFF241800),
    up = Color(0xFF1B7A46),
    down = Color(0xFFB3261E),
    series = listOf(
        Color(0xFFB07A00), Color(0xFF1F6FB5), Color(0xFF1B7A46), Color(0xFFB3261E),
        Color(0xFF6B45B0), Color(0xFF0E7C78), Color(0xFFB5561A), Color(0xFF55606B),
    ),
    isDark = false,
)

private val LocalGymColors = staticCompositionLocalOf { DarkGymColors }

/** The app's extra colours for the current theme. */
val gymColors: GymColors
    @Composable @ReadOnlyComposable get() = LocalGymColors.current

private val DarkScheme = darkColorScheme(
    primary = PlateYellow,
    onPrimary = Color(0xFF241800),
    primaryContainer = Color(0xFF4A3608),
    onPrimaryContainer = Color(0xFFFFE2A8),
    secondary = Color(0xFF9DB9D6),
    onSecondary = Color(0xFF0F2233),
    secondaryContainer = Color(0xFF26333F),
    onSecondaryContainer = Color(0xFFD5E4F2),
    tertiary = Color(0xFF7FD4A0),
    onTertiary = Color(0xFF06311A),
    tertiaryContainer = Color(0xFF1B3A29),
    onTertiaryContainer = Color(0xFFBFEFD0),
    error = Color(0xFFFF8F85),
    onError = Color(0xFF4A0A05),
    errorContainer = Color(0xFF5A211C),
    onErrorContainer = Color(0xFFFFDAD5),
    background = Ink,
    onBackground = Color(0xFFEDEAE3),
    surface = Ink,
    onSurface = Color(0xFFEDEAE3),
    surfaceVariant = Color(0xFF262D36),
    onSurfaceVariant = Color(0xFFA3ABB5),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFFEDEAE3),
    inverseOnSurface = Color(0xFF1B2027),
    inversePrimary = Color(0xFF7A5200),
    outline = Color(0xFF55606B),
    outlineVariant = Color(0xFF2A323B),
    scrim = Color(0xFF000000),
    surfaceDim = Color(0xFF101317),
    surfaceBright = Color(0xFF2F3742),
    surfaceContainerLowest = Color(0xFF101317),
    surfaceContainerLow = Color(0xFF191D23),
    surfaceContainer = Color(0xFF1E242B),
    surfaceContainerHigh = Color(0xFF262D36),
    surfaceContainerHighest = Color(0xFF2F3742),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF7A5200),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFE2A8),
    onPrimaryContainer = Color(0xFF261900),
    secondary = Color(0xFF3F5A73),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE7F1),
    onSecondaryContainer = Color(0xFF14212D),
    tertiary = Color(0xFF1B7A46),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCDEFD9),
    onTertiaryContainer = Color(0xFF062A16),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD5),
    onErrorContainer = Color(0xFF410E0B),
    background = Color(0xFFF4F5F6),
    onBackground = Color(0xFF171B20),
    surface = Color(0xFFF4F5F6),
    onSurface = Color(0xFF171B20),
    surfaceVariant = Color(0xFFE2E6EA),
    onSurfaceVariant = Color(0xFF55606B),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFF262D36),
    inverseOnSurface = Color(0xFFEDEAE3),
    inversePrimary = PlateYellow,
    outline = Color(0xFF7D8791),
    outlineVariant = Color(0xFFCBD2D9),
    scrim = Color(0xFF000000),
    surfaceDim = Color(0xFFD9DEE3),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFECEFF2),
    surfaceContainerHigh = Color(0xFFE4E8EC),
    surfaceContainerHighest = Color(0xFFDCE1E6),
)

/** Running text. */
val Barlow = FontFamily(
    Font(R.font.barlow_regular, FontWeight.Normal),
    Font(R.font.barlow_medium, FontWeight.Medium),
    Font(R.font.barlow_semibold, FontWeight.SemiBold),
)

/** Headings and numbers. */
val BarlowCondensed = FontFamily(
    Font(R.font.barlow_semicondensed_medium, FontWeight.Medium),
    Font(R.font.barlow_semicondensed_semibold, FontWeight.SemiBold),
)

private fun heading(size: Int, line: Int) = TextStyle(
    fontFamily = BarlowCondensed, fontWeight = FontWeight.SemiBold,
    fontSize = size.sp, lineHeight = line.sp, fontFeatureSettings = "tnum",
)

private fun body(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = Barlow, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp,
)

private val GymTypography = Typography(
    displayLarge = heading(56, 58),
    displayMedium = heading(46, 48),
    displaySmall = heading(38, 42),
    headlineLarge = heading(34, 38),
    headlineMedium = heading(30, 34),
    headlineSmall = heading(26, 30),
    titleLarge = heading(23, 28),
    titleMedium = body(18, 24, FontWeight.SemiBold),
    titleSmall = body(15, 20, FontWeight.SemiBold),
    bodyLarge = body(17, 26),
    bodyMedium = body(15, 22),
    bodySmall = body(13, 18),
    labelLarge = body(16, 20, FontWeight.SemiBold),
    labelMedium = body(13, 16, FontWeight.Medium),
    labelSmall = body(12, 16, FontWeight.Medium),
)

private val GymShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

/** The values [GymTheme] accepts for `mode`, as stored in settings. */
object ThemeModes {
    const val DARK = "dark"
    const val LIGHT = "light"
    const val SYSTEM = "system"
}

/** True when [mode] resolves to the dark theme right now. */
@Composable
fun isDarkTheme(mode: String): Boolean = when (mode) {
    ThemeModes.LIGHT -> false
    ThemeModes.SYSTEM -> isSystemInDarkTheme()
    else -> true
}

/** App theme. [mode] is one of [ThemeModes]; anything else means dark. */
@Composable
fun GymTheme(mode: String = ThemeModes.DARK, content: @Composable () -> Unit) {
    val dark = isDarkTheme(mode)
    CompositionLocalProvider(LocalGymColors provides if (dark) DarkGymColors else LightGymColors) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = GymTypography,
            shapes = GymShapes,
            content = content,
        )
    }
}

private val SyncTimeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm")

/** Formats a time for the backup status as "EEE d MMM, HH:mm". */
internal fun formatSyncTime(time: OffsetDateTime): String = time.format(SyncTimeFormat)
