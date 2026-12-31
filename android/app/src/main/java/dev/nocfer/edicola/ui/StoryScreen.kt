package dev.nocfer.edicola.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateInt
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import dev.nocfer.edicola.App
import dev.nocfer.edicola.R
import dev.nocfer.edicola.app
import dev.nocfer.edicola.domain.StoryReel
import dev.nocfer.edicola.domain.TodayCard
import dev.nocfer.edicola.domain.buildTodayModel
import dev.nocfer.edicola.domain.coverIndexFor
import dev.nocfer.edicola.domain.storyReel
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Night = Color(0xFF0F1115)

/**
 * The Unread Items of a Publication. With [ids] it is the reel those were, though some are Read by
 * now: coming back from the Reader, the Frames are where they were.
 */
private suspend fun App.reelOf(publicationId: String, ids: List<String>?): StoryReel? = withContext(Dispatchers.Default) {
    val publication = store.publications.first().find { it.publication.id == publicationId }?.publication ?: return@withContext null
    val model = buildTodayModel(store.itemsOf(publicationId), listOf(publication), publicationId, prefs.settings.value.retention)
    val reel = storyReel(model, publication)
    if (ids == null) reel else reel.copy(frames = model.cards.filter { it.id in ids })
}

@Composable
fun StoryScreen(key: Story, nav: Nav) {
    val app = LocalContext.current.app
    var ids by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var index by rememberSaveable { mutableIntStateOf(0) }
    var done by rememberSaveable { mutableStateOf(false) }
    val reel by produceState<StoryReel?>(null, key) {
        val known = ids
        val loaded = app.reelOf(key.publicationId, known)
        if (loaded == null) {
            nav.close(key)
            return@produceState
        }
        if (known == null) {
            ids = loaded.frames.map { it.id }
            index = loaded.startIndex
        }
        value = loaded
    }

    // It leaves the ring as a disc in the Publication's colour, and is the dark player when it arrives.
    val transition = LocalNavAnimatedContentScope.current.transition
    LightSystemBars(transition.targetState == EnterExitState.Visible)
    val corners by transition.animateInt({ tween(SLOW, easing = Ease) }, "corners") { if (it == EnterExitState.Visible) 0 else 50 }
    val cover = palette.covers[coverIndexFor(key.publicationId) - 1]
    val ground by transition.animateColor({ tween(SLOW, easing = Ease) }, "ground") { if (it == EnterExitState.Visible) Night else cover }
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(corners)).background(ground)) {
        val now = reel ?: return@Box
        if (now.frames.isEmpty()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), Arrangement.spacedBy(16.dp)) {
                Identity(now, null, null) { nav.close(key) }
                Panel(null, stringResource(R.string.story_empty, now.publication.name)) {
                    Action(stringResource(R.string.story_back_to_today), Modifier.fillMaxWidth(), Look.PRIMARY) { nav.close(key) }
                }
            }
            return@Box
        }
        val at = index.coerceIn(now.frames.indices)
        val frame = now.frames[at]
        LaunchedEffect(frame.id) { app.scope.launch { app.store.markSeen(frame.id) } }
        Preload(listOfNotNull(now.frames.getOrNull(at + 1), now.frames.getOrNull(at - 1)))
        Player(
            now, at, done,
            step = { by -> if (at + by > now.frames.lastIndex) done = true else index = (at + by).coerceAtLeast(0) },
            read = { nav.open(Reader(frame.id)) },
            close = { nav.close(key) },
        )
        AnimatedVisibility(done, enter = fadeIn(tween(MEDIUM)), exit = fadeOut(tween(MEDIUM))) {
            Box(Modifier.fillMaxSize().background(ScrimFlat).clickable(remember { MutableInteractionSource() }, null) {}) {
                Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp, 72.dp)) {
                    val name = now.publication.name
                    Panel(
                        stringResource(R.string.story_end_title),
                        pluralStringResource(R.plurals.story_end_body, now.frames.size, now.frames.size, name),
                    ) {
                        Action(stringResource(R.string.story_back_to_today), Modifier.fillMaxWidth(), Look.PRIMARY) { nav.close(key) }
                        Action(stringResource(R.string.today_filter_to, name), Modifier.fillMaxWidth()) {
                            app.todayFilter.value = key.publicationId
                            nav.close(key)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Player(reel: StoryReel, index: Int, done: Boolean, step: (Int) -> Unit, read: () -> Unit, close: () -> Unit) {
    val frame = reel.frames[index]
    val steps by rememberUpdatedState(step)
    val reads by rememberUpdatedState(read)
    val closes by rememberUpdatedState(close)
    val gestures = Modifier.pointerInput(done) {
        if (done) return@pointerInput
        var travel = Offset.Zero
        detectDragGestures({ travel = Offset.Zero }, onDragEnd = {
            val far = 60.dp.toPx()
            val sideways = abs(travel.x) > abs(travel.y)
            when {
                sideways && travel.x < -far -> steps(1)
                sideways && travel.x > far -> steps(-1)
                !sideways && travel.y > far -> closes()
                !sideways && travel.y < -far -> reads()
            }
        }) { _, by -> travel += by }
    }
    Column(Modifier.fillMaxSize().then(gestures)) {
        Column(Modifier.background(Night).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
            Pips(index, reel.frames.size)
            Identity(reel, frame, index, close)
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            // The one before stays under it, or every tap would blink black.
            AnimatedContent(
                frame, contentKey = { it.id }, label = "frame",
                transitionSpec = {
                    fadeIn(tween(MEDIUM, easing = Ease)) + scaleIn(tween(320, easing = Ease), .96f) togetherWith
                        ExitTransition.KeepUntilTransitionsFinished
                },
            ) { Frame(it) }
            Row(Modifier.fillMaxSize()) {
                Zone(R.string.story_previous, index > 0) { step(-1) }
                Box(Modifier.weight(1f))
                Zone(R.string.story_next, true) { step(1) }
            }
            // In the few lines a phone on its side has, the headline is worth more than the Summary.
            val low = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 480.dp
            Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().widthIn(max = MEASURE).padding(horizontal = 16.dp)) {
                Column(
                    Modifier.weight(1f, false).padding(4.dp).padding(bottom = if (low) 12.dp else 0.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        frame.title, Modifier.weight(1f, false).semantics { heading() }, AccentInk, maxLines = if (low) 2 else 3,
                        overflow = TextOverflow.Ellipsis, style = Type.title,
                    )
                    if (frame.summary.isNotEmpty()) {
                        Text(frame.summary, color = AccentInk, maxLines = if (low) 1 else 3, overflow = TextOverflow.Ellipsis, style = Type.body)
                    }
                    if (frame.summaryOnly) SummaryOnlyNote(ink = AccentInk)
                }
                if (!low) Icon(Icons.Up, null, Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp, bottom = 4.dp).size(20.dp), AccentInk)
                Action(
                    stringResource(if (frame.summaryOnly) R.string.story_read_summary else R.string.story_read),
                    Modifier.fillMaxWidth().padding(bottom = 16.dp), Look.PRIMARY, onClick = read,
                )
            }
        }
    }
}

@Composable
private fun Frame(frame: TodayCard) {
    val photo = usable(frame.pictureUrl)
    val cover = palette.covers[frame.publication.coverIndex - 1]
    Box(
        Modifier.fillMaxSize().background(if (photo == null) cover else Night),
    ) {
        if (photo != null) {
            Photo(photo, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, .42f to ScrimFlat, .72f to ScrimInk, 1f to ScrimInk)))
        } else {
            Watermark(frame.publication.monogram, 300, Modifier.align(Alignment.BottomEnd).offset(40.dp, (-96).dp))
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.6f)
                    .background(Brush.verticalGradient(0f to Color.Transparent, .55f to ScrimFlat.copy(alpha = .54f), 1f to ScrimFlat)),
            )
        }
    }
}

/** A side of the Frame, which a tap uses to move. */
@Composable
private fun RowScope.Zone(label: Int, enabled: Boolean, move: () -> Unit) = Box(
    Modifier.weight(1f).fillMaxHeight().clickable(remember { MutableInteractionSource() }, null, enabled, role = Role.Button, onClick = move)
        .labelled(stringResource(label)),
)

@Composable
private fun Pips(index: Int, count: Int) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(if (count > 20) 2.dp else 4.dp)) {
    repeat(count) { pip ->
        val filled by animateFloatAsState(if (pip <= index) 1f else 0f, tween(320, easing = Ease), label = "pip")
        Box(Modifier.weight(1f).height(3.dp).clip(Pill).background(AccentInk.copy(alpha = .25f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(filled).background(AccentInk))
        }
    }
}

@Composable
private fun Identity(reel: StoryReel, frame: TodayCard?, index: Int?, close: () -> Unit) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Disc(reel.publication, 32.dp)
        // One line, or two when the text is large: the way out always keeps its place.
        FlowRow(Modifier.weight(1f), Arrangement.SpaceBetween) {
            Text(reel.publication.name, Modifier.padding(end = 8.dp), AccentInk, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.captionStrong)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (frame != null) Text(ago(frame.publishedAt), color = AccentInk.copy(alpha = .8f), maxLines = 1, style = Type.caption)
                if (index != null) {
                    // Short, so that it fits at the largest text size too.
                    val position = stringResource(R.string.story_position, index + 1, reel.frames.size)
                    Text(
                        "${index + 1}/${reel.frames.size}", Modifier.semantics { contentDescription = position },
                        AccentInk.copy(alpha = .8f), maxLines = 1, style = Type.caption,
                    )
                }
            }
        }
        IconAction(Icons.Close, stringResource(R.string.story_close), Modifier.offset(x = 12.dp), AccentInk, close)
    }

/** The end of a reel, or a reel with nothing in it. It never goes on to another one by itself. */
@Composable
private fun Panel(title: String?, body: String, actions: @Composable () -> Unit) = EdicolaTheme(dark = true) {
    Column(
        Modifier.widthIn(max = 420.dp).fillMaxWidth().background(ScrimInk, CardShape).border(1.dp, AccentInk.copy(alpha = .2f), CardShape)
            .padding(24.dp).semantics { paneTitle = title ?: body },
        Arrangement.spacedBy(8.dp),
    ) {
        if (title != null) Text(title, Modifier.semantics { heading() }, AccentInk, style = Type.title)
        Text(body, Modifier.padding(bottom = 8.dp), AccentInk.copy(alpha = .8f), style = Type.body)
        actions()
    }
}

@Composable
private fun Preload(frames: List<TodayCard>) {
    val context = LocalContext.current
    val window = LocalWindowInfo.current.containerSize
    LaunchedEffect(frames) {
        for (url in frames.mapNotNull { it.pictureUrl }) {
            SingletonImageLoader.get(context).enqueue(ImageRequest.Builder(context).data(url).size(window.width, window.height).build())
        }
    }
}

/** The player is dark, so the clock over it is light, whatever the theme. */
@Composable
private fun LightSystemBars(showing: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window, showing) {
        if (!showing) return@DisposableEffect onDispose {}
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val before = bars.isAppearanceLightStatusBars to bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        onDispose {
            bars.isAppearanceLightStatusBars = before.first
            bars.isAppearanceLightNavigationBars = before.second
        }
    }
}
