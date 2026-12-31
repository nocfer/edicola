package dev.nocfer.edicola.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import android.os.Bundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nocfer.edicola.R
import dev.nocfer.edicola.app
import dev.nocfer.edicola.domain.DAY_MS
import dev.nocfer.edicola.domain.Failure
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Wider than this, lines are too long to read. */
val MEASURE = 720.dp

/** Room for a floating bar and the space around it. */
private val BAR = 88.dp

/** The space around a screen's content: the edges of the display, the bar below, and the middle of a wide one. */
@Composable
fun screenPadding(measure: Dp = MEASURE): PaddingValues {
    val edges = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val side = ((width - measure) / 2).coerceAtLeast(16.dp)
    return PaddingValues(
        start = maxOf(side, edges.calculateStartPadding(direction) + 16.dp),
        end = maxOf(side, edges.calculateEndPadding(direction) + 16.dp),
        top = edges.calculateTopPadding() + 16.dp,
        bottom = edges.calculateBottomPadding() + BAR,
    )
}

/** The title of a screen, whether there is a connection, and its main action. */
@Composable
fun Header(title: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    val online by LocalContext.current.app.online.collectAsStateWithLifecycle()
    FlowRow(
        modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f).semantics { heading() }, palette.text, style = Type.title)
        if (!online) OfflineTag(Modifier.align(Alignment.CenterVertically))
        Row(Modifier.heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically, trailing)
    }
}

@Composable
fun OfflineTag(modifier: Modifier = Modifier) = Text(
    stringResource(R.string.app_offline), modifier.background(palette.chip, Pill).padding(12.dp, 5.dp),
    palette.muted, style = Type.caption,
)

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().clip(CardShape).background(palette.card).border(1.dp, palette.hairline, CardShape), content = content,
)

/** A card with a heading in small capitals. */
@Composable
fun Section(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Card(modifier) {
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Label(title, Modifier.semantics { heading() })
        content()
    }
}

@Composable
fun Label(text: String, modifier: Modifier = Modifier, color: Color = palette.muted) =
    Text(text.uppercase(LocalContext.current.app.locale), modifier, color, style = Type.label)

enum class Look { PRIMARY, PLAIN, DANGER }

@Composable
fun Action(
    text: String,
    modifier: Modifier = Modifier,
    look: Look = Look.PLAIN,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    shape: Shape = ControlShape,
    onClick: () -> Unit,
) {
    val ink = when (look) {
        Look.PRIMARY -> AccentInk
        Look.PLAIN -> palette.text
        Look.DANGER -> palette.link
    }
    val fill = when (look) {
        Look.PRIMARY -> palette.accent
        Look.PLAIN -> palette.chip
        Look.DANGER -> Color.Transparent
    }
    val line = when (look) {
        Look.PRIMARY -> null
        Look.PLAIN -> palette.hairline
        Look.DANGER -> palette.accent
    }
    TextButton(
        onClick, modifier.heightIn(min = 48.dp), enabled, shape,
        ButtonDefaults.textButtonColors(fill, ink, fill.copy(alpha = fill.alpha * .55f), ink.copy(alpha = .55f)),
        border = line?.let { BorderStroke(1.dp, it) }, contentPadding = PaddingValues(16.dp, 8.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 8.dp).size(20.dp))
        Text(text, style = Type.strong, textAlign = TextAlign.Center)
    }
}

/** A small button inside a card, with a full touch target. */
@Composable
fun SmallAction(text: String, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) = Surface(
    onClick, modifier.labelled(label), shape = Pill, color = Color.Transparent, contentColor = palette.muted,
    border = BorderStroke(1.dp, palette.hairline),
) { Text(text, Modifier.padding(12.dp, 6.dp), style = Type.caption) }

@Composable
fun IconAction(icon: ImageVector, label: String, modifier: Modifier = Modifier, tint: Color = palette.text, onClick: () -> Unit) =
    Surface(onClick, modifier.size(48.dp).labelled(label), shape = CircleShape, color = Color.Transparent, contentColor = tint) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(22.dp)) }
    }

/** One of a few choices, or one that is on or off. */
@Composable
fun Chip(text: String, on: Boolean, modifier: Modifier = Modifier, role: Role = Role.Checkbox, onClick: () -> Unit) = Box(
    modifier.defaultMinSize(48.dp, 48.dp).clip(Pill).background(if (on) palette.text else palette.chip)
        .border(1.dp, palette.hairline, Pill).toggleable(on, role = role) { onClick() }.padding(16.dp, 8.dp),
    Alignment.Center,
) { Text(text, color = if (on) palette.bg else palette.text, style = Type.captionStrong) }

/** How many are Unread. */
@Composable
fun Count(count: Int, modifier: Modifier = Modifier, fill: Color = palette.accent, ink: Color = AccentInk) = Box(
    modifier.defaultMinSize(20.dp, 20.dp).background(fill, Pill).padding(horizontal = 5.dp), Alignment.Center,
) { Text("$count", color = ink, style = Type.tab) }

@Composable
fun SummaryOnlyTag(modifier: Modifier = Modifier, ink: Color = palette.muted, fill: Color = Color.Transparent) = Text(
    stringResource(R.string.today_summary_only),
    modifier.background(fill, Pill).border(1.dp, ink.copy(alpha = ink.alpha * .6f), Pill).padding(8.dp, 2.dp), ink, style = Type.tab,
)

@Composable
fun UnreadDot(modifier: Modifier = Modifier) = Box(modifier.size(7.dp).background(palette.accent, CircleShape))

/** What a screen says when it has nothing to list, and the way on. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) = Card(modifier) {
    Column(
        Modifier.fillMaxWidth().padding(24.dp, 32.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally,
    ) {
        Text(text, Modifier.widthIn(max = 420.dp), palette.muted, style = Type.body, textAlign = TextAlign.Center)
        action()
    }
}

/** The floating capsule: the tabs, and in the Reader its actions. */
@Composable
fun BoxScope.Bar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(
    modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).widthIn(max = 460.dp)
        .shadow(if (palette.dark) 0.dp else 10.dp, Pill, ambientColor = Color(0x483C2814), spotColor = Color(0x483C2814))
        .clip(Pill).background(palette.glass).border(1.dp, palette.hairline, Pill).padding(horizontal = 12.dp),
    content = content,
)

@Composable
fun RowScope.BarItem(icon: ImageVector, text: String, color: Color, modifier: Modifier) {
    val density = LocalDensity.current
    val large = density.fontScale > 1
    Column(
        // Shares the width when the words are too long for it, as with the largest text sizes.
        Modifier.weight(1f, fill = false).then(modifier).defaultMinSize(56.dp, 56.dp).padding(if (large) 4.dp else 10.dp, 6.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(24.dp), color)
        // Grows only as far as every label still fits whole, like Material's own navigation bar.
        CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.1f))) {
            Text(text, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.tab)
        }
    }
}

fun Modifier.labelled(label: String) = semantics { contentDescription = label }

// ---- Words ----

/** "5 minutes ago", "yesterday", "now": the largest unit that fits, rounded, as in the PWA. */
fun relativeTime(at: Long, now: Long, locale: Locale): String {
    val units = listOf(
        365 * DAY_MS to RelativeDateTimeFormatter.RelativeDateTimeUnit.YEAR,
        30 * DAY_MS to RelativeDateTimeFormatter.RelativeDateTimeUnit.MONTH,
        7 * DAY_MS to RelativeDateTimeFormatter.RelativeDateTimeUnit.WEEK,
        DAY_MS to RelativeDateTimeFormatter.RelativeDateTimeUnit.DAY,
        3_600_000L to RelativeDateTimeFormatter.RelativeDateTimeUnit.HOUR,
        60_000L to RelativeDateTimeFormatter.RelativeDateTimeUnit.MINUTE,
    )
    val formatter = RelativeDateTimeFormatter.getInstance(
        ULocale.forLocale(locale), null, RelativeDateTimeFormatter.Style.LONG, DisplayContext.CAPITALIZATION_NONE,
    )
    val difference = at - now
    val (size, unit) = units.firstOrNull { abs(difference) >= it.first }
        ?: return formatter.format(0.0, RelativeDateTimeFormatter.RelativeDateTimeUnit.SECOND)
    return formatter.format((difference.toDouble() / size).roundToInt().toDouble(), unit)
}

@Composable
fun ago(at: Long): String = relativeTime(at, maxOf(at, LocalNow.current), LocalContext.current.app.locale)

/** The time to count from. It moves on every minute, so no "5 minutes ago" grows old on the screen. */
val LocalNow = compositionLocalOf { System.currentTimeMillis() }

/** The one sentence for a Publication, or for an address the reader typed. */
fun publicationError(failure: Failure): Int = when (failure) {
    Failure.OFFLINE -> R.string.pubs_error_offline
    Failure.UNREACHABLE -> R.string.error_unreachable
    Failure.TIMEOUT -> R.string.pubs_error_timeout
    Failure.BLOCKED -> R.string.pubs_error_blocked
    Failure.NOT_FOUND -> R.string.pubs_error_not_found
    Failure.TOO_LARGE -> R.string.pubs_error_too_large
    Failure.NOT_A_FEED, Failure.MALFORMED_FEED -> R.string.pubs_error_no_feed
    Failure.INVALID_ADDRESS, Failure.NO_LINK -> R.string.pubs_error_invalid_url
    Failure.TOO_SHORT, Failure.NO_CONTENT, Failure.INTERNAL -> R.string.pubs_error_unknown
}

// ---- Out of the app ----

/** The Original or a link of an Article, in the reader's browser. False when no app can open it. */
fun Context.openLink(url: String): Boolean = try {
    // This one extra is what makes it a Custom Tab, in the browsers that have them.
    val customTab = Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) }
    startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).putExtras(customTab))
    true
} catch (_: ActivityNotFoundException) {
    false
}

fun Context.shareLink(title: String, link: String) = startActivity(
    Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link).putExtra(Intent.EXTRA_SUBJECT, title),
        null,
    ),
)
