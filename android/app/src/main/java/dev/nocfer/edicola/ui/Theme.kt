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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nocfer.edicola.app
import dev.nocfer.edicola.domain.WHITE
import dev.nocfer.edicola.domain.accentOnDark
import dev.nocfer.edicola.domain.accentOnLight
import dev.nocfer.edicola.domain.linkOnDark

/** Neutral greys and one colour, the reader's. Red is only for what went wrong or cannot be undone. */
@Immutable
data class Palette(
    val dark: Boolean,
    val bg: Color,
    val card: Color,
    val hairline: Color,
    val text: Color,
    val muted: Color,
    val faint: Color,
    val chip: Color,
    /** The floating bars. Nothing blurs what is behind them, so they hide it, unlike the PWA's glass. */
    val glass: Color,
    val danger: Color,
    val covers: List<Color>,
    /** What is filled with the reader's colour, under [AccentInk]. */
    val accent: Color = Color.Unspecified,
    /** Text and icons in the reader's colour. */
    val link: Color = Color.Unspecified,
    /** Behind the one that is selected. */
    val tint: Color = Color.Unspecified,
)

val AccentInk = Color.White

/** The Story player is dark in both themes, so what it draws with is here and not in the palette. */
val ScrimInk = Color(0xF00F1115)
val ScrimFlat = Color(0xB80F1115)

private val darkPalette = Palette(
    dark = true,
    bg = Color(0xFF0F1115),
    card = Color(0xFF191C21),
    hairline = Color(0x17FFFFFF),
    text = Color(0xFFECEEF2),
    muted = Color(0xFFA3A9B3),
    faint = Color(0xFF8A909B),
    chip = Color(0x14FFFFFF),
    glass = Color(0xFF24282F),
    danger = Color(0xFFFF8A7A),
    covers = listOf(0xFF74283A, 0xFF6E4A12, 0xFF3F5220, 0xFF1C5147, 0xFF1B4A63, 0xFF34406F, 0xFF563066, 0xFF6F2A4A).map(::Color),
)

private val lightPalette = Palette(
    dark = false,
    bg = Color(0xFFF2F3F6),
    card = Color(0xFFFFFFFF),
    hairline = Color(0x1714171C),
    text = Color(0xFF14171C),
    muted = Color(0xFF585E68),
    faint = Color(0xFF676D78),
    chip = Color(0x0F14171C),
    glass = Color(0xFFFFFFFF),
    danger = Color(0xFFB3261E),
    covers = listOf(0xFF93324A, 0xFF8D5F18, 0xFF52692A, 0xFF26695C, 0xFF235F7E, 0xFF43518C, 0xFF6C3D84, 0xFF8B365D).map(::Color),
)

private fun solid(rgb: Int) = Color(0xFF000000 or rgb.toLong())

/** The palette in the reader's colour, in the shades that can be read on it. */
private fun paletteOf(dark: Boolean, chosen: Int): Palette {
    if (!dark) return solid(accentOnLight(chosen)).let { lightPalette.copy(accent = it, link = it, tint = it.copy(alpha = .1f)) }
    val link = solid(linkOnDark(chosen, darkPalette.card.toArgb() and WHITE))
    return darkPalette.copy(accent = solid(accentOnDark(chosen)), link = link, tint = link.copy(alpha = .16f))
}

private val LocalPalette = staticCompositionLocalOf { darkPalette }

val palette: Palette
    @Composable @ReadOnlyComposable get() = LocalPalette.current

val Pill = RoundedCornerShape(50)
val ControlShape = RoundedCornerShape(12.dp)
val CardShape = RoundedCornerShape(18.dp)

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
    /** Under a photo. */
    val story = title.copy(fontSize = 20.sp, lineHeight = 26.sp)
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
private fun Palette.scheme(inverse: Color) = (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = accent, onPrimary = AccentInk, primaryContainer = accent, onPrimaryContainer = AccentInk,
    secondary = accent, onSecondary = AccentInk, secondaryContainer = accent, onSecondaryContainer = AccentInk,
    tertiary = accent, onTertiary = AccentInk, tertiaryContainer = accent, onTertiaryContainer = AccentInk,
    error = danger, onError = bg, background = bg, onBackground = text, surface = bg, onSurface = text,
    surfaceVariant = card, onSurfaceVariant = muted, surfaceTint = accent, inverseSurface = text, inverseOnSurface = bg,
    inversePrimary = inverse, outline = faint, outlineVariant = hairline, surfaceDim = bg, surfaceBright = card,
    surfaceContainerLowest = bg, surfaceContainerLow = card, surfaceContainer = card, surfaceContainerHigh = card,
    surfaceContainerHighest = card,
)

@Composable
fun EdicolaTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val settings by LocalContext.current.app.prefs.settings.collectAsStateWithLifecycle()
    val chosen = settings.accent
    val palette = remember(dark, chosen) { paletteOf(dark, chosen) }
    val inverse = remember(dark, chosen) { paletteOf(!dark, chosen).link }
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(palette.scheme(inverse), typography = typography, content = content)
    }
}
