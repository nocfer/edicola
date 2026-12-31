package dev.nocfer.edicola.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The colour tokens of the PWA's stylesheet, by the same names. */
@Immutable
class Palette(
    val dark: Boolean,
    val bg: Color,
    val card: Color,
    val hairline: Color,
    val text: Color,
    val muted: Color,
    val faint: Color,
    val accent: Color,
    val link: Color,
    val chip: Color,
    /** The floating bars. Nothing blurs what is behind them, so they hide it, unlike the PWA's glass. */
    val glass: Color,
    val covers: List<Color>,
)

val AccentInk = Color(0xFFFFF8F3)

/** The Story player is dark in both themes, so what it draws with is here and not in the palette. */
val ScrimInk = Color(0xF0121110)
val ScrimFlat = Color(0xB8121110)

private val darkPalette = Palette(
    dark = true,
    bg = Color(0xFF121110),
    card = Color(0xFF1F1C1A),
    hairline = Color(0x14FFFFFF),
    text = Color(0xFFF3EFE9),
    muted = Color(0xFFA39C93),
    faint = Color(0xFF7D766F),
    accent = Color(0xFFE0563A),
    link = Color(0xFFFF8A6A),
    chip = Color(0x0FFFFFFF),
    glass = Color(0xFF282624),
    covers = listOf(0xFF7A2F22, 0xFF6E4A12, 0xFF3F5220, 0xFF1C5147, 0xFF1B4A63, 0xFF34406F, 0xFF563066, 0xFF6F2A4A).map(::Color),
)

private val lightPalette = Palette(
    dark = false,
    bg = Color(0xFFFAF7F2),
    card = Color(0xFFFFFFFF),
    hairline = Color(0x171C1917),
    text = Color(0xFF1C1917),
    muted = Color(0xFF6B645D),
    faint = Color(0xFF928A82),
    accent = Color(0xFFC8422A),
    link = Color(0xFFA83A24),
    chip = Color(0x0D1C1917),
    glass = Color(0xFFFFFDF9),
    covers = listOf(0xFF9C3B2A, 0xFF8D5F18, 0xFF52692A, 0xFF26695C, 0xFF235F7E, 0xFF43518C, 0xFF6C3D84, 0xFF8B365D).map(::Color),
)

private val LocalPalette = staticCompositionLocalOf { darkPalette }

val palette: Palette
    @Composable @ReadOnlyComposable get() = LocalPalette.current

val Pill = RoundedCornerShape(50)
val ControlShape = RoundedCornerShape(12.dp)
val CardShape = RoundedCornerShape(16.dp)

/** The PWA's motion tokens. Android's own "remove animations" setting switches all of them off. */
const val FAST = 120
const val MEDIUM = 200
const val SLOW = 540
const val ARRIVE = 280
const val STAGGER = 40
val Ease = CubicBezierEasing(.2f, .7f, .2f, 1f)

private fun sans(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

/** Serif for what a publisher wrote, sans for what the app says. */
object Type {
    val title = TextStyle(
        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 33.sp,
        letterSpacing = (-.01).em,
    )
    val lead = title.copy(fontSize = 18.sp, lineHeight = 22.sp)
    val body = sans(16, 24)
    val strong = sans(16, 24, FontWeight.SemiBold)
    val caption = sans(13, 19)
    val captionStrong = sans(13, 19, FontWeight.SemiBold)
    val label = sans(13, 19, FontWeight.SemiBold).copy(letterSpacing = .08.em)
    val tab = sans(12, 16, FontWeight.Medium)
    val article = TextStyle(fontFamily = FontFamily.Serif, fontSize = 18.sp, lineHeight = 30.sp, lineBreak = LineBreak.Paragraph)
}

private val typography = Typography(
    headlineSmall = Type.title.copy(fontSize = 22.sp, lineHeight = 27.sp), titleLarge = Type.lead, titleMedium = Type.strong,
    bodyLarge = Type.body, bodyMedium = Type.body, bodySmall = Type.caption, labelLarge = Type.strong,
    labelMedium = Type.captionStrong, labelSmall = Type.tab,
)

// Every role a component here can use is set, or Material's purple shows through somewhere.
private fun Palette.scheme() = (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = accent, onPrimary = AccentInk, primaryContainer = accent, onPrimaryContainer = AccentInk,
    secondary = accent, onSecondary = AccentInk, secondaryContainer = accent, onSecondaryContainer = AccentInk,
    tertiary = accent, onTertiary = AccentInk, tertiaryContainer = accent, onTertiaryContainer = AccentInk,
    error = link, onError = bg, background = bg, onBackground = text, surface = bg, onSurface = text,
    surfaceVariant = card, onSurfaceVariant = muted, surfaceTint = accent, inverseSurface = text, inverseOnSurface = bg,
    inversePrimary = accent, outline = faint, outlineVariant = hairline, surfaceDim = bg, surfaceBright = card,
    surfaceContainerLowest = bg, surfaceContainerLow = card, surfaceContainer = card, surfaceContainerHigh = card,
    surfaceContainerHighest = card,
)

@Composable
fun EdicolaTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val palette = if (dark) darkPalette else lightPalette
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(palette.scheme(), typography = typography, content = content)
    }
}
