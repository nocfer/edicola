package dev.nocfer.edicola.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nocfer.edicola.R
import dev.nocfer.edicola.Today
import dev.nocfer.edicola.app
import dev.nocfer.edicola.data.SyncPhase
import dev.nocfer.edicola.data.SyncState
import dev.nocfer.edicola.data.ViewMode
import dev.nocfer.edicola.domain.DayKind
import dev.nocfer.edicola.domain.DaySection
import dev.nocfer.edicola.domain.FilterChip
import dev.nocfer.edicola.domain.Ring
import dev.nocfer.edicola.domain.RingState
import dev.nocfer.edicola.domain.TodayCard
import dev.nocfer.edicola.domain.dayHeading
import dev.nocfer.edicola.domain.dayOf
import kotlinx.coroutines.delay

/** Cards that have made their entrance. Each one does it once, however often it is drawn again. */
private val arrived = HashSet<String>()

@Composable
fun TodayScreen(nav: Nav) {
    val app = LocalContext.current.app
    val today by app.today.collectAsStateWithLifecycle()
    val settings by app.prefs.settings.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    val feed = settings.viewMode == ViewMode.FEED
    val filter = today?.model?.chips?.find { it.active }?.publicationId
    val refresh = { if (!app.syncNow(filter)) nav.say(R.string.pubs_error_offline) }
    val padding = screenPadding()
    val direction = LocalLayoutDirection.current

    // The spinner only answers the gesture. The line and the bar under the title tell the rest.
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(pulled) {
        delay(700)
        pulled = false
    }
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(
        pulled, { pulled = true; refresh() }, Modifier.fillMaxSize(), pull, Alignment.TopCenter,
        indicator = {
            PullToRefreshDefaults.Indicator(
                pull, pulled, Modifier.align(Alignment.TopCenter).padding(top = padding.calculateTopPadding()),
                containerColor = palette.glass, color = palette.link,
            )
        },
    ) {
        val now = today
        if (now == null) {
            Column(Modifier.fillMaxSize().padding(padding), Arrangement.spacedBy(16.dp)) {
                Header(stringResource(R.string.today_title)) { ModeSwitch(settings.viewMode) }
                Text(stringResource(R.string.today_loading), color = palette.muted, style = Type.body)
            }
            return@PullToRefreshBox
        }
        // Here and not above: a list with nothing in it yet would forget where it was.
        val feedState = rememberLazyListState()
        val listState = rememberLazyListState()
        val state = if (feed) feedState else listState
        OnTabAgain(nav) { state.animateScrollToItem(0) }
        val model = now.model
        LaunchedEffect(model) { model.cards.forEach { arrived += it.id } }

        // The day in view stays under the clock, not behind it.
        val top = padding.calculateTopPadding() - 16.dp
        val inside = PaddingValues(
            padding.calculateStartPadding(direction), 16.dp, padding.calculateEndPadding(direction), padding.calculateBottomPadding(),
        )
        LazyColumn(Modifier.fillMaxSize().padding(top = top), state, inside, verticalArrangement = Arrangement.spacedBy(if (feed) 12.dp else 0.dp)) {
            item("header") {
                Column(Modifier.animateItem()) {
                    Header(stringResource(R.string.today_title)) { ModeSwitch(settings.viewMode) }
                    Status(settings.lastSyncAt, refresh) { Shortcuts(now, filter, feed, nav) }
                }
            }
            if (feed && model.rings.isNotEmpty()) item("rings") { Rings(model.rings, nav, padding) }
            if (!feed && model.chips.size > 1) item("chips") { Box(Modifier.padding(vertical = 8.dp)) { Chips(model.chips, padding) } }
            if (feed && !online && model.cards.isNotEmpty()) {
                item("hint") { Text(stringResource(R.string.today_covers_stand_in), color = palette.muted, style = Type.caption) }
            }
            when {
                model.cards.isEmpty() -> item("empty") { Empty(now, filter, online, settings.retention.maxAgeDays, refresh, nav) }
                feed -> {
                    itemsIndexed(model.cards, { _, card -> card.id }, { _, _ -> "post" }) { index, card ->
                        Post(card, nav, Modifier.animateItem(fadeInSpec = null).arriving(card.id, index))
                    }
                    item("end") { End(settings.retention.maxAgeDays) }
                }
                else -> {
                    var before = 0
                    for (section in model.sections) {
                        val first = before
                        before += section.cards.size
                        stickyHeader(section.day.toString(), "day") { DayHeading(section) }
                        itemsIndexed(section.cards, { _, card -> card.id }, { _, _ -> "row" }) { index, card ->
                            ItemCard(
                                card.publication.name, ago(card.publishedAt), card.title, card.summary, card.pictureUrl, card.read,
                                card.summaryOnly, stringResource(R.string.today_card_aria, card.title, card.publication.name, ago(card.publishedAt)),
                                Modifier.animateItem(fadeInSpec = null).arriving(card.id, first + index),
                                first = index == 0, last = index == section.cards.lastIndex,
                            ) { nav.open(Reader(card.id)) }
                        }
                    }
                    item("bounded") {
                        val days = settings.retention.maxAgeDays
                        Text(
                            pluralStringResource(R.plurals.today_bounded, days, days), Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            palette.faint, style = Type.caption, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

/** Runs [toTop] when the reader taps the tab they are on. */
@Composable
fun OnTabAgain(nav: Nav, toTop: suspend () -> Unit) {
    val before = remember { nav.toTop }
    LaunchedEffect(nav.toTop) { if (nav.toTop != before) toTop() }
}

/** The first few rise one after the other. From the fifth on a delay would only look slow. */
@Composable
private fun Modifier.arriving(id: String, index: Int): Modifier {
    val fresh = remember(id) { id !in arrived }
    if (!fresh) return this
    val progress = remember(id) { Animatable(0f) }
    LaunchedEffect(id) { progress.animateTo(1f, tween(ARRIVE, minOf(index, 4) * STAGGER, Ease)) }
    return graphicsLayer {
        alpha = progress.value
        translationY = (1 - progress.value) * 14.dp.toPx()
    }
}

@Composable
private fun ModeSwitch(mode: ViewMode) {
    val app = LocalContext.current.app
    val at by animateDpAsState(if (mode == ViewMode.FEED) 46.dp else 0.dp, spring(stiffness = 500f), label = "mode")
    val name = stringResource(R.string.today_view_mode)
    Box(
        Modifier.background(palette.chip, Pill).padding(2.dp)
            .selectableGroup().labelled(name),
    ) {
        Box(Modifier.offset { IntOffset(at.roundToPx(), 0) }.padding(2.dp).size(40.dp).shadow(2.dp, CircleShape).background(palette.glass, CircleShape).background(if (palette.dark) palette.tint else Color.Transparent, CircleShape))
        Row {
            @Composable
            fun Half(own: ViewMode, icon: ImageVector, label: Int) {
                val on = mode == own
                Box(
                    Modifier.size(46.dp, 44.dp).clip(Pill)
                        .selectable(on, role = Role.RadioButton) { app.prefs.update { it.copy(viewMode = own) } }
                        .labelled(stringResource(label)),
                    Alignment.Center,
                ) { Icon(icon, null, Modifier.size(20.dp).offset(x = (-1).dp), if (on) palette.link else palette.muted) }
            }
            Half(ViewMode.LIST, Icons.List, R.string.today_view_list_aria)
            Half(ViewMode.FEED, Icons.Feed, R.string.today_view_feed_aria)
        }
    }
}

/** When the last Sync was, or how far this one is. */
@Composable
private fun Status(lastSyncAt: Long?, refresh: () -> Unit, actions: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    // Read here and not in the screen: it changes with every Article of a Sync.
    val sync by LocalContext.current.app.syncer.state.collectAsStateWithLifecycle()
    val progress = sync.progress
    FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        // Before the first Sync there is nothing to say about the last one.
        // Refreshing is a swipe down, which TalkBack cannot do: there it is an action of this line.
        val name = stringResource(R.string.today_refresh)
        val action = Modifier.semantics { if (!sync.running) customActions = listOf(CustomAccessibilityAction(name) { refresh(); true }) }
        if (sync.running || lastSyncAt != null) Text(syncLine(sync) ?: lastSynced(lastSyncAt), action, color = palette.muted, style = Type.caption)
        actions()
    }
    if (sync.running) {
        val done by animateFloatAsState(if (progress == null || progress.total == 0) 0f else progress.done.toFloat() / progress.total, label = "sync")
        val label = stringResource(R.string.today_refreshing)
        LinearProgressIndicator(
            { done }, Modifier.fillMaxWidth().height(3.dp).labelled(label), palette.link, palette.chip, gapSize = 0.dp, drawStopIndicator = {},
        )
    }
}

/** To put everything behind in one tap, and to get out of a filter that no chip shows. */
@Composable
private fun Shortcuts(today: Today, filter: String?, feed: Boolean, nav: Nav) {
    val app = LocalContext.current.app
    val chip = today.model.chips.find { it.active } ?: return
    val leaving = feed && filter != null
    if (chip.unread == 0 && !leaving) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (leaving) {
            val all = stringResource(R.string.today_show_all)
            SmallAction(all, all) { app.todayFilter.value = null }
        }
        if (chip.unread > 0) {
            val mark = stringResource(R.string.today_mark_all_read)
            SmallAction(mark, "$mark · ${chip.name ?: stringResource(R.string.today_all)}") {
                nav.markAllRead(app.store, filter, chip.name)
            }
        }
    }
}

@Composable
fun lastSynced(at: Long?): String =
    if (at == null) stringResource(R.string.sync_never) else stringResource(R.string.today_updated, ago(at))

/** Null when nothing is running. */
@Composable
fun syncLine(sync: SyncState): String? {
    if (!sync.running) return null
    val progress = sync.progress ?: return stringResource(R.string.sync_running)
    val line = if (progress.phase == SyncPhase.FEEDS) R.string.sync_feeds else R.string.sync_articles
    return stringResource(line, progress.done, progress.total)
}

// ---- Publications: rings in Feed, chips in List ----

/** To the edges of the screen, though the column it is in has margins. On a wide one the bar is at that edge. */
@Composable
private fun Modifier.toTheEdges(): Modifier =
    if (isWide) fillMaxWidth() else requiredWidth(with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() })

@Composable
private fun Rings(rings: List<Ring>, nav: Nav, screen: PaddingValues) {
    val padding = if (isWide) PaddingValues() else screen
    val direction = LocalLayoutDirection.current
    val name = stringResource(R.string.today_rings)
    val row = rememberLazyListState()
    // A Publication switched on lands in its alphabetical place: at rest, the row still starts from the first.
    if (Snapshot.withoutReadObservation { row.firstVisibleItemIndex == 0 && row.firstVisibleItemScrollOffset == 0 }) row.requestScrollToItem(0)
    LazyRow(
        Modifier.toTheEdges().labelled(name), row,
        contentPadding = PaddingValues(
            start = padding.calculateStartPadding(direction),
            end = padding.calculateEndPadding(direction),
        ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { items(rings, { it.publication.publicationId }) { RingItem(it, nav, Modifier.animateItem()) } }
}

@Composable
private fun RingItem(ring: Ring, nav: Nav, modifier: Modifier) {
    val app = LocalContext.current.app
    val publication = ring.publication
    var menu by remember { mutableStateOf(false) }
    var middle by remember { mutableStateOf<Offset?>(null) }
    val state = stringResource(
        when (ring.state) {
            RingState.UNSEEN -> R.string.today_ring_unseen
            RingState.SEEN -> R.string.today_ring_seen
            RingState.NONE -> R.string.today_ring_none
        },
        publication.name,
    )
    val label = if (ring.unread > 0) "$state · ${stringResource(R.string.today_unread_count, ring.unread)}" else state
    val more = stringResource(R.string.today_more_aria, publication.name)
    Box(modifier) {
        Column(
            Modifier.width(74.dp).clip(ControlShape).combinedClickable(
                onLongClickLabel = more, onLongClick = { menu = true },
                onClick = {
                    if (ring.state == RingState.NONE) {
                        app.todayFilter.value = publication.publicationId.takeUnless { ring.active }
                    } else {
                        nav.ring = middle
                        nav.open(Story(publication.publicationId))
                    }
                },
            ).clearAndSetSemantics { contentDescription = label }.padding(vertical = 4.dp),
            Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
        ) {
            val border = when (ring.state) {
                RingState.UNSEEN -> Modifier.border(2.dp, palette.link, CircleShape)
                RingState.SEEN -> Modifier.border(1.dp, palette.hairline, CircleShape)
                RingState.NONE -> Modifier
            }
            Box(
                Modifier.size(62.dp).onGloballyPositioned { middle = it.boundsInWindow().center }.then(border), Alignment.Center,
            ) {
                val none = ring.state == RingState.NONE
                Disc(
                    publication, 52.dp, Modifier.alpha(if (ring.state == RingState.UNSEEN) 1f else .6f),
                    monogramOn = palette.chip.takeIf { none }, ink = if (none) palette.muted else AccentInk,
                )
            }
            Text(
                publication.name, color = if (ring.active) palette.link else if (ring.state == RingState.NONE) palette.faint else palette.text,
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.caption,
            )
        }
        PublicationMenu(menu, publication.publicationId, publication.name, ring.active, ring.unread, nav) { menu = false }
    }
}

@Composable
private fun PublicationMenu(open: Boolean, id: String, name: String, active: Boolean, unread: Int, nav: Nav, close: () -> Unit) {
    val app = LocalContext.current.app
    DropdownMenu(open, close, shape = ControlShape, containerColor = palette.card) {
        @Composable
        fun Entry(text: String, action: () -> Unit) =
            DropdownMenuItem({ Text(text, style = Type.strong, color = palette.text) }, { close(); action() })
        Entry(if (active) stringResource(R.string.today_show_all) else stringResource(R.string.today_filter_to, name)) {
            app.todayFilter.value = id.takeUnless { active }
        }
        if (unread > 0) Entry(stringResource(R.string.today_mark_all_read)) { nav.markAllRead(app.store, id, name) }
    }
}

/** A row of choices that scrolls sideways, with the margins of the [screen]. */
@Composable
fun SideRow(screen: PaddingValues, content: @Composable RowScope.() -> Unit) {
    val padding = if (isWide) PaddingValues() else screen
    val direction = LocalLayoutDirection.current
    Row(
        Modifier.toTheEdges().horizontalScroll(rememberScrollState())
            .padding(start = padding.calculateStartPadding(direction), end = padding.calculateEndPadding(direction)).selectableGroup(),
        Arrangement.spacedBy(8.dp), content = content,
    )
}

@Composable
private fun Chips(chips: List<FilterChip>, screen: PaddingValues) {
    val app = LocalContext.current.app
    // One row, however many there are: the news starts right under it.
    SideRow(screen) {
        for (chip in chips) {
            val ink = if (chip.active) AccentInk else palette.text
            val name = chip.name
            val what = if (name == null) stringResource(R.string.today_filter_all) else stringResource(R.string.today_filter_to, name)
            val label = "$what · ${stringResource(R.string.today_unread_count, chip.unread)}"
            Row(
                Modifier.height(IntrinsicSize.Min).clip(Pill)
                    .background(if (chip.active) palette.accent else palette.chip),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.defaultMinSize(48.dp, 48.dp).selectable(chip.active, role = Role.RadioButton) { app.todayFilter.value = chip.publicationId }
                        .clearAndSetSemantics { contentDescription = label; stateDescription = "" }.padding(16.dp, 8.dp),
                    Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
                ) {
                    Text(name ?: stringResource(R.string.today_all), color = ink, maxLines = 1, style = Type.captionStrong)
                    if (chip.unread > 0) {
                        Text("${chip.unread}", color = if (chip.active) AccentInk else palette.link, style = Type.captionStrong)
                    }
                }
            }
        }
    }
}

// ---- Items ----

@Composable
private fun Post(card: TodayCard, nav: Nav, modifier: Modifier) = Card(modifier) {
    val publication = card.publication
    val photo = usable(card.pictureUrl)
    val open = { nav.open(Reader(card.id)) }
    Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Disc(publication, 32.dp)
        Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
            Text(publication.name, Modifier.weight(1f, false), palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.captionStrong)
            Text(ago(card.publishedAt), color = palette.muted, maxLines = 1, style = Type.caption)
        }
        if (!card.read) UnreadDot()
    }
    val label = stringResource(R.string.today_card_aria, card.title, publication.name, ago(card.publishedAt))
    val unread = stringResource(R.string.today_unread)
    // Never so tall that a wide screen shows only the picture.
    val tallest = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * .7f).toDp() }
    Box(
        Modifier.padding(horizontal = 10.dp).fillMaxWidth().heightIn(max = tallest).aspectRatio(4 / 3f, matchHeightConstraintsFirst = false).clip(ControlShape)
            .clickable(onClick = open).semantics {
                contentDescription = label
                if (!card.read) stateDescription = unread
            },
    ) {
        if (photo != null) Photo(photo, Modifier.fillMaxSize().background(palette.chip)) else Cover(card)
    }
    if (photo != null || card.summary.isNotEmpty() || card.summaryOnly) {
        Column(
            Modifier.fillMaxWidth().clickable(onClick = open).padding(start = 16.dp, end = 16.dp, top = 12.dp),
            Arrangement.spacedBy(6.dp),
        ) {
            if (photo != null) Text(card.title, color = palette.text, style = Type.story)
            if (card.summary.isNotEmpty()) {
                Text(card.summary, color = palette.muted, maxLines = 3, overflow = TextOverflow.Ellipsis, style = Type.body)
            }
            if (card.summaryOnly) SummaryOnlyNote()
        }
    }
    Row(Modifier.fillMaxWidth().padding(4.dp)) { ItemActions(card.id, card.title, card.link, publication.name, card.saved, nav) }
}

/** What stands in for a photo: the Publication's colour and monogram, with the headline on it. */
@Composable
private fun Cover(card: TodayCard) = Box(Modifier.fillMaxSize().background(palette.covers[card.publication.coverIndex - 1])) {
    Watermark(card.publication.monogram, 200, Modifier.align(Alignment.BottomEnd).offset(18.dp, 52.dp))
    Text(
        card.title, Modifier.align(Alignment.BottomStart).padding(20.dp).clearAndSetSemantics {}, AccentInk,
        maxLines = 5, overflow = TextOverflow.Ellipsis, style = Type.title,
    )
}

@Composable
fun Watermark(monogram: String, size: Int, modifier: Modifier) {
    val text = with(LocalDensity.current) { size.dp.toSp() }
    Text(
        monogram, modifier.clearAndSetSemantics {}, AccentInk.copy(alpha = .14f), maxLines = 1, softWrap = false,
        style = Type.title.copy(fontSize = text, lineHeight = text),
    )
}

/** Save, share and open the Original. */
@Composable
private fun RowScope.ItemActions(id: String, title: String, link: String?, publication: String, saved: Boolean, nav: Nav) {
    val context = LocalContext.current
    val saveLabel = stringResource(if (saved) R.string.today_unsave_aria else R.string.today_save_aria, title)
    IconAction(
        if (saved) Icons.BookmarkOn else Icons.Bookmark, saveLabel, Modifier.popping(saved), if (saved) palette.link else palette.muted,
    ) { nav.toggleSaved(context.app.store, id, saved) }
    if (link != null) {
        IconAction(Icons.Share, stringResource(R.string.today_share_aria, title), tint = palette.muted) { context.shareLink(title, link) }
        Spacer(Modifier.weight(1f))
        IconAction(Icons.Original, stringResource(R.string.today_original_aria, title, publication), tint = palette.muted) { nav.original(context, link) }
    }
}

/** A small jump when [value] changes, and not when it is first drawn. */
@Composable
fun Modifier.popping(value: Any): Modifier {
    val scale = remember { Animatable(1f) }
    val first = remember { value }
    var changed by remember { mutableStateOf(false) }
    LaunchedEffect(value) {
        if (value != first) changed = true
        if (!changed) return@LaunchedEffect
        scale.snapTo(.86f)
        scale.animateTo(1f, spring(dampingRatio = .56f, stiffness = Spring.StiffnessMediumLow))
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

fun sheet(first: Boolean, last: Boolean): Shape {
    val top = if (first) 18.dp else 0.dp
    val bottom = if (last) 18.dp else 0.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}

/** An Item in a list, which is one sheet from its [first] to its [last]: Today's, and with [below] Saved's. */
@Composable
fun ItemCard(
    publication: String,
    whenText: String,
    title: String,
    summary: String,
    pictureUrl: String?,
    read: Boolean,
    summaryOnly: Boolean,
    label: String,
    modifier: Modifier = Modifier,
    first: Boolean = true,
    last: Boolean = true,
    below: (@Composable () -> Unit)? = null,
    open: () -> Unit,
) = Column(modifier.fillMaxWidth().clip(sheet(first, last)).background(palette.card)) {
    if (!first) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = palette.hairline)
    val state = listOfNotNull(
        if (read) null else stringResource(R.string.today_unread),
        if (summaryOnly) stringResource(R.string.today_summary_only) else null,
    ).joinToString()
    val picture = usable(pictureUrl)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = open).clearAndSetSemantics {
            contentDescription = label
            if (state.isNotEmpty()) stateDescription = state
        }.padding(16.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (!read) UnreadDot()
                Text(publication, color = palette.text, style = Type.captionStrong)
                Text(whenText, color = palette.muted, style = Type.caption)
            }
            Text(
                title, color = if (read) palette.muted else palette.text,
                style = if (read) Type.lead.copy(fontWeight = FontWeight.Medium) else Type.lead,
            )
            if (summary.isNotEmpty()) {
                Text(summary, color = palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, style = Type.caption)
            }
            if (summaryOnly) SummaryOnlyNote()
        }
        if (picture != null) Photo(picture, Modifier.size(88.dp).clip(ControlShape).background(palette.chip))
    }
    below?.invoke()
}

@Composable
private fun DayHeading(section: DaySection) {
    val app = LocalContext.current.app
    val text = when (section.kind) {
        DayKind.TODAY -> stringResource(R.string.today_today)
        DayKind.YESTERDAY -> stringResource(R.string.today_yesterday)
        DayKind.OTHER -> dayHeading(section.day, dayOf(LocalNow.current), app.locale)
    }
    Label(text, Modifier.fillMaxWidth().background(palette.bg).padding(vertical = 8.dp).semantics { heading() })
}

// ---- The end, and nothing at all ----

@Composable
private fun End(days: Int) = Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
    Text(stringResource(R.string.today_caught_up), color = palette.text, style = Type.lead, textAlign = TextAlign.Center)
    Text(pluralStringResource(R.plurals.today_caught_up_days, days, days), color = palette.faint, style = Type.caption)
}

@Composable
private fun Empty(today: Today, filter: String?, online: Boolean, days: Int, refresh: () -> Unit, nav: Nav) {
    val publications = today.publications
    val state by LocalContext.current.app.syncer.state.collectAsStateWithLifecycle()
    val syncing = state.running
    val sync = @Composable {
        Action(stringResource(if (syncing) R.string.sync_running else R.string.sync_now), look = Look.PRIMARY, enabled = !syncing, onClick = refresh)
    }
    when {
        publications.isEmpty() -> Notice(stringResource(R.string.today_placeholder)) {
            val app = LocalContext.current.app
            Action(stringResource(R.string.today_choose_for_me), look = Look.PRIMARY) { nav.save { app.startWithNewspapers() } }
            Action(stringResource(R.string.today_choose_publications)) { nav.tab(PublicationsTab) }
        }
        filter != null -> Notice(
            pluralStringResource(R.plurals.today_empty_filter, days, publications.first { it.id == filter }.name, days),
        )
        !online -> Notice(stringResource(R.string.today_offline_empty))
        publications.all { it.lastSyncedAt == null } -> Notice(stringResource(R.string.today_never_synced), action = sync)
        // A Sync in which every Publication failed looks like a quiet news day, unless it says so.
        publications.all { it.lastError != null } -> Notice(stringResource(R.string.today_all_failed), action = sync)
        else -> Notice(stringResource(R.string.today_empty), action = sync)
    }
}
