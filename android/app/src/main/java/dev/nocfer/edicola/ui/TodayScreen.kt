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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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
    val sync by app.syncer.state.collectAsStateWithLifecycle()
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
                containerColor = palette.card, color = palette.accent,
            )
        },
    ) {
        val now = today
        if (now == null) {
            Column(Modifier.fillMaxSize().padding(padding), Arrangement.spacedBy(16.dp)) {
                TodayHeader(settings.viewMode, sync.running, refresh)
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
        LazyColumn(Modifier.fillMaxSize().padding(top = top), state, inside, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item("header") {
                Column(Modifier.animateItem()) {
                    TodayHeader(settings.viewMode, sync.running, refresh)
                    Status(sync, settings.lastSyncAt, Modifier.padding(top = 12.dp))
                }
            }
            if (feed && model.rings.isNotEmpty()) item("rings") { Rings(model.rings, nav, padding) }
            if (!feed && model.chips.size > 1) item("chips") { Chips(model.chips, nav) }
            if (feed && !online && model.cards.isNotEmpty()) {
                item("hint") { Text(stringResource(R.string.today_covers_stand_in), color = palette.muted, style = Type.caption) }
            }
            when {
                model.cards.isEmpty() -> item("empty") { Empty(now, filter, online, sync.running, settings.retention.maxAgeDays, refresh, nav) }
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
private fun TodayHeader(mode: ViewMode, syncing: Boolean, refresh: () -> Unit) = Header(stringResource(R.string.today_title)) {
    ModeSwitch(mode)
    Box(Modifier.size(48.dp).clip(CircleShape).background(palette.card).border(1.dp, palette.hairline, CircleShape)) {
        IconAction(Icons.Refresh, stringResource(R.string.today_refresh), tint = if (syncing) palette.faint else palette.text) {
            if (!syncing) refresh()
        }
    }
}

@Composable
private fun ModeSwitch(mode: ViewMode) {
    val app = LocalContext.current.app
    val at by animateDpAsState(if (mode == ViewMode.FEED) 46.dp else 0.dp, spring(stiffness = 500f), label = "mode")
    val name = stringResource(R.string.today_view_mode)
    Box(
        Modifier.background(palette.chip, Pill).border(1.dp, palette.hairline, Pill).padding(2.dp)
            .selectableGroup().labelled(name),
    ) {
        Box(Modifier.offset { IntOffset(at.roundToPx(), 0) }.size(44.dp).background(palette.text, CircleShape))
        Row {
            @Composable
            fun Half(own: ViewMode, icon: ImageVector, label: Int) {
                val on = mode == own
                Box(
                    Modifier.size(46.dp, 44.dp).clip(Pill)
                        .selectable(on, role = Role.RadioButton) { app.prefs.update { it.copy(viewMode = own) } }
                        .labelled(stringResource(label)),
                    Alignment.Center,
                ) { Icon(icon, null, Modifier.size(20.dp).offset(x = (-1).dp), if (on) palette.bg else palette.muted) }
            }
            Half(ViewMode.LIST, Icons.List, R.string.today_view_list_aria)
            Half(ViewMode.FEED, Icons.Feed, R.string.today_view_feed_aria)
        }
    }
}

/** When the last Sync was, or how far this one is. */
@Composable
private fun Status(sync: SyncState, lastSyncAt: Long?, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(8.dp)) {
    val progress = sync.progress
    Text(syncLine(sync) ?: lastSynced(lastSyncAt), color = palette.muted, style = Type.caption)
    if (sync.running) {
        val done by animateFloatAsState(if (progress == null || progress.total == 0) 0f else progress.done.toFloat() / progress.total, label = "sync")
        val label = stringResource(R.string.today_refreshing)
        LinearProgressIndicator(
            { done }, Modifier.fillMaxWidth().height(3.dp).labelled(label), palette.accent, palette.chip, gapSize = 0.dp, drawStopIndicator = {},
        )
    }
}

@Composable
fun lastSynced(at: Long?): String =
    "${stringResource(R.string.sync_last_synced)} ${if (at == null) stringResource(R.string.sync_never) else ago(at)}"

/** Null when nothing is running. */
@Composable
fun syncLine(sync: SyncState): String? {
    if (!sync.running) return null
    val progress = sync.progress ?: return stringResource(R.string.sync_running)
    val line = if (progress.phase == SyncPhase.FEEDS) R.string.sync_feeds else R.string.sync_articles
    return stringResource(line, progress.done, progress.total)
}

// ---- Publications: rings in Feed, chips in List ----

@Composable
private fun Rings(rings: List<Ring>, nav: Nav, padding: PaddingValues) {
    // To the edges of the screen, though the column it is in has margins.
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val direction = LocalLayoutDirection.current
    val name = stringResource(R.string.today_rings)
    val row = rememberLazyListState()
    // A Publication switched on lands in its alphabetical place: at rest, the row still starts from the first.
    if (Snapshot.withoutReadObservation { row.firstVisibleItemIndex == 0 && row.firstVisibleItemScrollOffset == 0 }) row.requestScrollToItem(0)
    LazyRow(
        Modifier.requiredWidth(width).labelled(name), row,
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
                RingState.UNSEEN -> Modifier.border(2.dp, palette.accent, CircleShape)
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
                publication.name, color = if (ring.active) palette.accent else if (ring.state == RingState.NONE) palette.faint else palette.text,
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.caption,
            )
        }
        Box(Modifier.offset(38.dp, 34.dp)) {
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { menu = true }.labelled(more), Alignment.Center) {
                Box(Modifier.size(24.dp).background(palette.card, CircleShape).border(1.dp, palette.hairline, CircleShape), Alignment.Center) {
                    Icon(Icons.More, null, Modifier.size(14.dp), palette.muted)
                }
            }
            PublicationMenu(menu, publication.publicationId, publication.name, ring.active, ring.unread, nav) { menu = false }
        }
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

@Composable
private fun Chips(chips: List<FilterChip>, nav: Nav) {
    val app = LocalContext.current.app
    FlowRow(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        for (chip in chips) {
            var menu by remember(chip.publicationId) { mutableStateOf(false) }
            val ink = if (chip.active) palette.bg else palette.text
            val name = chip.name
            val what = if (name == null) stringResource(R.string.today_filter_all) else stringResource(R.string.today_filter_to, name)
            val label = "$what · ${stringResource(R.string.today_unread_count, chip.unread)}"
            Row(
                Modifier.height(IntrinsicSize.Min).clip(Pill)
                    .background(if (chip.active) palette.text else palette.chip).border(1.dp, palette.hairline, Pill),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.defaultMinSize(48.dp, 48.dp).selectable(chip.active, role = Role.RadioButton) { app.todayFilter.value = chip.publicationId }
                        .clearAndSetSemantics { contentDescription = label; stateDescription = "" }.padding(16.dp, 8.dp),
                    Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
                ) {
                    Text(name ?: stringResource(R.string.today_all), Modifier.weight(1f, false), ink, style = Type.captionStrong)
                    if (chip.unread > 0) {
                        if (chip.active) Count(chip.unread, fill = palette.bg, ink = palette.text) else Count(chip.unread)
                    }
                }
                if (name != null && chip.unread > 0) {
                    Box(Modifier.width(1.dp).height(48.dp).background(palette.hairline))
                    Box {
                        IconAction(Icons.More, stringResource(R.string.today_more_aria, name), tint = ink) { menu = true }
                        PublicationMenu(menu, chip.publicationId!!, name, chip.active, chip.unread, nav) { menu = false }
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
    // Square, but never so tall that a wide screen shows only the picture.
    val tallest = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * .7f).toDp() }
    Box(
        Modifier.fillMaxWidth().heightIn(max = tallest).aspectRatio(1f, matchHeightConstraintsFirst = false).clipToBounds()
            .clickable(onClick = open).semantics {
                contentDescription = label
                if (!card.read) stateDescription = unread
            },
    ) {
        if (photo != null) Photo(photo, Modifier.fillMaxSize().background(palette.chip)) else Cover(card)
        if (card.summaryOnly) SummaryOnlyTag(Modifier.padding(12.dp), AccentInk, ScrimFlat)
    }
    Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) { ItemActions(card.id, card.title, card.link, publication.name, card.saved, nav) }
    if (photo != null || card.summary.isNotEmpty()) {
        Column(
            Modifier.fillMaxWidth().clickable(onClick = open).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            Arrangement.spacedBy(6.dp),
        ) {
            if (photo != null) Text(card.title, color = palette.text, style = Type.lead)
            if (card.summary.isNotEmpty()) {
                Text(card.summary, color = palette.muted, maxLines = 3, overflow = TextOverflow.Ellipsis, style = Type.body)
            }
        }
    }
}

/** What stands in for a photo: the Publication's colour and monogram, with the headline on it. */
@Composable
private fun Cover(card: TodayCard) = Box(Modifier.fillMaxSize().background(palette.covers[card.publication.coverIndex - 1])) {
    Watermark(card.publication.monogram, 200, Modifier.align(Alignment.BottomEnd).offset(18.dp, 52.dp))
    Text(
        card.title, Modifier.align(Alignment.BottomStart).padding(20.dp).clearAndSetSemantics {}, AccentInk,
        maxLines = 7, overflow = TextOverflow.Ellipsis, style = Type.title,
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
private fun ItemActions(id: String, title: String, link: String?, publication: String, saved: Boolean, nav: Nav) {
    val context = LocalContext.current
    val saveLabel = stringResource(if (saved) R.string.today_unsave_aria else R.string.today_save_aria, title)
    IconAction(
        if (saved) Icons.BookmarkOn else Icons.Bookmark, saveLabel, Modifier.popping(saved), if (saved) palette.accent else palette.text,
    ) { nav.toggleSaved(context.app.store, id, saved) }
    if (link != null) {
        IconAction(Icons.Share, stringResource(R.string.today_share_aria, title)) { context.shareLink(title, link) }
        IconAction(Icons.Original, stringResource(R.string.today_original_aria, title, publication)) { nav.original(context, link) }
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

/** An Item in a list: Today's, and with [below] Saved's. */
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
    below: (@Composable () -> Unit)? = null,
    open: () -> Unit,
) = Card(modifier) {
    val unread = stringResource(R.string.today_unread)
    val picture = usable(pictureUrl)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = open).clearAndSetSemantics {
            contentDescription = label
            if (!read) stateDescription = unread
        }.padding(16.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (!read) UnreadDot()
                Text(publication, color = palette.text, style = Type.captionStrong)
                Text(whenText, color = palette.muted, style = Type.caption)
                if (summaryOnly) SummaryOnlyTag()
            }
            Text(
                title, color = if (read) palette.muted else palette.text,
                style = if (read) Type.lead.copy(fontWeight = FontWeight.Medium) else Type.lead,
            )
            if (summary.isNotEmpty()) {
                Text(summary, color = palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, style = Type.caption)
            }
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
private fun Empty(today: Today, filter: String?, online: Boolean, syncing: Boolean, days: Int, refresh: () -> Unit, nav: Nav) {
    val publications = today.publications
    val sync = @Composable {
        Action(stringResource(if (syncing) R.string.sync_running else R.string.sync_now), look = Look.PRIMARY, enabled = !syncing, onClick = refresh)
    }
    when {
        publications.isEmpty() -> Notice(stringResource(R.string.today_placeholder)) {
            Action(stringResource(R.string.today_choose_publications), look = Look.PRIMARY) { nav.tab(PublicationsTab) }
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
