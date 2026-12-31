package dev.nocfer.edicola.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nocfer.edicola.App
import dev.nocfer.edicola.ArticleRequest
import dev.nocfer.edicola.R
import dev.nocfer.edicola.app
import dev.nocfer.edicola.data.Article
import dev.nocfer.edicola.data.Item
import dev.nocfer.edicola.domain.Block
import dev.nocfer.edicola.domain.Cell
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.MAX_ARTICLE_ATTEMPTS
import dev.nocfer.edicola.domain.articleBlocks
import dev.nocfer.edicola.domain.isWorthRestoring
import dev.nocfer.edicola.domain.minutesToRead
import dev.nocfer.edicola.domain.nextUnread
import dev.nocfer.edicola.domain.readingPositionOf
import dev.nocfer.edicola.domain.scrollTargetFor
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** An Item ready to draw. [body] is its Article, or else its Summary. */
private class Opened(val item: Item, val publication: String, val article: Article?, val body: List<Block>, val sizes: ImageSizes)

/** Nothing read yet, no such Item, or the Item. */
private sealed interface Reading {
    data object Loading : Reading
    data object Missing : Reading
    class Ready(val opened: Opened) : Reading
}

private fun App.reading(itemId: String): Flow<Reading> {
    // Parsed once for each Article, and not again when the Item's Reading Position is written.
    val article = store.article(itemId).distinctUntilChanged().map { article ->
        article?.let { Triple(it, articleBlocks(it.html), sizesOf(articleBlocks(it.html))) }
    }
    return combine(store.item(itemId).distinctUntilChanged(), article, store.publications) { item, parsed, entries ->
        if (item == null) return@combine Reading.Missing
        val publication = entries.find { it.publication.id == item.publicationId }?.publication?.name ?: item.publicationId
        val blocks = parsed?.second ?: articleBlocks(item.summaryHtml)
        Reading.Ready(Opened(item, publication, parsed?.first, blocks, parsed?.third.orEmpty()))
    }.flowOn(Dispatchers.IO)
}

/** The sizes of the stored images, so that the text does not move when they appear. */
private fun App.sizesOf(blocks: List<Block>): ImageSizes = imagesIn(blocks).mapNotNull { url ->
    val file = store.imageFile(url) ?: return@mapNotNull null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth > 0 && bounds.outHeight > 0) url to (bounds.outWidth to bounds.outHeight) else null
}.toMap()

private fun imagesIn(blocks: List<Block>): List<String> = blocks.flatMap { block ->
    when (block) {
        is Block.Image -> listOf(block.url)
        is Block.Quote -> imagesIn(block.blocks)
        is Block.Bullets -> block.items.flatMap(::imagesIn)
        is Block.Table -> block.rows.flatten().map(Cell::blocks).flatMap(::imagesIn)
        else -> emptyList()
    }
}

@Composable
fun ReaderScreen(key: Reader, nav: Nav) {
    val app = LocalContext.current.app
    val reading by produceState<Reading>(Reading.Loading, key) {
        app.reading(key.itemId).collect {
            // An Item Evicted while it is read stays on the screen until the reader leaves.
            if (it !is Reading.Missing || value !is Reading.Ready) value = it
        }
    }
    LaunchedEffect(key) { app.scope.launch { app.store.markRead(key.itemId) } }

    Box(Modifier.fillMaxSize()) {
        when (val now = reading) {
            Reading.Loading -> {
                // It almost always takes less than the screen does to arrive, and then the words would only flash.
                val late by produceState(false) {
                    delay(400)
                    value = true
                }
                if (late) Text(stringResource(R.string.reader_loading), Modifier.padding(screenPadding()), palette.muted, style = Type.body)
            }
            Reading.Missing -> Notice(stringResource(R.string.reader_missing), Modifier.padding(screenPadding())) {
                Action(stringResource(R.string.reader_to_today), look = Look.PRIMARY) { nav.tab(TodayTab) }
            }
            is Reading.Ready -> ItemPage(now.opened, nav)
        }
        ReaderBar((reading as? Reading.Ready)?.opened?.item, nav) { nav.close(key) }
    }
}

@Composable
private fun ItemPage(opened: Opened, nav: Nav) {
    val context = LocalContext.current
    val app = context.app
    val item = opened.item
    val online by app.online.collectAsStateWithLifecycle()
    val request = app.requests.collectAsStateWithLifecycle().value[item.id]
    val scroll = rememberScrollState()
    KeepReadingPosition(app, item, scroll)

    // One try by itself, and from then on only when the reader asks.
    LaunchedEffect(item.id, online, opened.article == null) {
        if (online && opened.article == null && item.link != null && item.id !in app.requests.value) app.requestArticle(item)
    }
    // Between the end of a request and the Article there is one more read of the database.
    val fetching = opened.article == null && request != null && (request.running || request.failure == null)

    Column(
        // 65 characters of the text's own size.
        Modifier.fillMaxSize().verticalScroll(scroll).padding(screenPadding(measure = 620.dp)), Arrangement.spacedBy(20.dp),
    ) {
        SelectionContainer { Head(opened, online) }
        if (fetching) {
            Card {
                Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), palette.accent, 2.dp, palette.chip)
                    Text(stringResource(R.string.reader_fetching), color = palette.text, style = Type.body)
                }
            }
        }
        if (opened.article == null && opened.body.isEmpty()) {
            Text(stringResource(R.string.reader_no_summary), color = palette.muted, style = Type.body)
        } else {
            if (opened.article == null) Label(stringResource(R.string.reader_summary_title))
            SelectionContainer { Blocks(opened.body, opened.sizes) { nav.original(context, it) } }
        }
        if (opened.article == null && !fetching) Fallback(item, request, online, nav)
        HorizontalDivider(Modifier.padding(top = 12.dp), color = palette.hairline)
        val today by app.today.collectAsStateWithLifecycle()
        val next = if (nav.fromToday) today?.model?.cards?.let { nextUnread(it, item.id) } else null
        FlowRow(
            Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.reader_source, opened.publication), color = palette.muted, style = Type.caption)
        }
        if (next != null) {
            Card(Modifier.clickable(role = Role.Button) { nav.next(next.id) }) {
                Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(4.dp)) {
                    Label(stringResource(R.string.reader_next))
                    Text(next.title, color = palette.text, style = Type.lead)
                    Text("${next.publication.name} · ${ago(next.publishedAt)}", color = palette.muted, style = Type.caption)
                }
            }
        }
    }
}

@Composable
private fun Head(opened: Opened, online: Boolean) {
    val locale = LocalContext.current.app.locale
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            opened.article?.title?.ifBlank { null } ?: opened.item.title, Modifier.semantics { heading() }, palette.text, style = Type.title,
        )
        FlowRow(Modifier, Arrangement.spacedBy(12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            val date = Instant.ofEpochMilli(opened.item.publishedAt).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale))
            Text(stringResource(R.string.reader_source, opened.publication), color = palette.muted, style = Type.caption)
            opened.article?.byline?.ifBlank { null }?.let { Text(it, color = palette.text, style = Type.caption) }
            Text(date, color = palette.muted, style = Type.caption)
            opened.article?.let {
                Text(stringResource(R.string.reader_minutes, minutesToRead(it.wordCount)), color = palette.muted, style = Type.caption)
            }
            if (!online) OfflineTag()
        }
    }
}

/** What to say when there is no Article. */
class Explanation(val head: Int, val body: Int?, val reason: Int?)

/**
 * Only what is known (ADR-0004). An Item no Sync got to is not Summary-only. And that the publisher
 * holds the Article back is a conclusion: it needs a teaser, and either the reader's own try or all
 * of a Sync's, because one site was measured sending the Article and a stub in turns.
 */
fun explain(item: Item, asked: Failure?): Explanation {
    val failure = asked ?: item.failure ?: return Explanation(R.string.reader_not_fetched, null, null)
    val settled = asked != null || item.attempts >= MAX_ARTICLE_ATTEMPTS
    val withheld = settled && (failure == Failure.TOO_SHORT || failure == Failure.NO_CONTENT)
    return Explanation(
        R.string.reader_no_article_head,
        if (withheld) R.string.reader_summary_only_body else R.string.reader_fetch_failed,
        when (failure) {
            Failure.NO_CONTENT -> R.string.reader_reason_no_content
            Failure.TOO_SHORT -> R.string.reader_reason_too_short
            Failure.BLOCKED -> R.string.reader_reason_blocked
            Failure.NOT_FOUND -> R.string.reader_reason_not_found
            Failure.OFFLINE -> R.string.reader_reason_offline
            Failure.UNREACHABLE -> R.string.error_unreachable
            Failure.TIMEOUT -> R.string.reader_reason_timeout
            Failure.TOO_LARGE -> R.string.reader_reason_too_large
            Failure.NO_LINK, Failure.INVALID_ADDRESS -> R.string.reader_reason_no_link
            Failure.NOT_A_FEED, Failure.MALFORMED_FEED, Failure.INTERNAL -> null
        },
    )
}

@Composable
private fun Fallback(item: Item, request: ArticleRequest?, online: Boolean, nav: Nav) {
    val context = LocalContext.current
    val why = explain(item, request?.failure)
    Card {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Label(stringResource(why.head))
            why.body?.let { Text(stringResource(it), color = palette.text, style = Type.body) }
            why.reason?.let { Text(stringResource(it), color = palette.muted, style = Type.caption) }
            if (!online) Text(stringResource(R.string.reader_offline), color = palette.muted, style = Type.caption)
            if (item.link != null) {
                FlowRow(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                    Action(stringResource(R.string.reader_original), look = Look.PRIMARY) { nav.original(context, item.link) }
                    if (online) {
                        Action(stringResource(if (request == null) R.string.reader_fetch_article else R.string.today_retry)) {
                            context.app.requestArticle(item)
                        }
                    }
                }
            }
        }
    }
}

/** Goes back to where the reader was, and from then on writes down where they are. */
@Composable
private fun KeepReadingPosition(app: App, item: Item, scroll: ScrollState) {
    // A fraction and not pixels: after a rotation or with larger text the same place is elsewhere.
    var position by rememberSaveable(item.id) { mutableStateOf<Float?>(null) }
    var written by remember(item.id) { mutableStateOf(item.readingPosition) }
    val stored = remember(item.id) { item.readingPosition }

    fun write() {
        val now = position ?: return
        if (now == written) return
        written = now
        app.scope.launch { app.store.setReadingPosition(item.id, now) }
    }
    LaunchedEffect(item.id) {
        val travel = snapshotFlow { scroll.maxValue }.first { it != Int.MAX_VALUE }
        (position ?: stored.takeIf(::isWorthRestoring))?.let { scroll.scrollTo(scrollTargetFor(it, travel.toFloat())) }
        snapshotFlow { scroll.value }.collectLatest {
            position = readingPositionOf(it.toFloat(), scroll.maxValue.toFloat())
            delay(400)
            write()
        }
    }
    LifecycleStartEffect(item.id) { onStopOrDispose { write() } }
}

/** The tabs' capsule, in the tabs' place, with what can be done to this Item. */
@Composable
private fun BoxScope.ReaderBar(item: Item?, nav: Nav, close: () -> Unit) = Bar {
    val context = LocalContext.current
    @Composable
    fun Button(icon: ImageVector, text: Int, on: Boolean = false, action: () -> Unit) = BarItem(
        icon, stringResource(text), on, Modifier.clickable(role = Role.Button, onClick = action),
    )
    Button(Icons.Back, R.string.reader_back, action = close)
    if (item != null) {
        Button(
            if (item.saved) Icons.BookmarkOn else Icons.Bookmark, if (item.saved) R.string.app_saved else R.string.app_save, item.saved,
        ) { nav.toggleSaved(context.app.store, item.id, item.saved) }
        if (item.link != null) {
            Button(Icons.Share, R.string.app_share) { context.shareLink(item.title, item.link) }
            Button(Icons.Original, R.string.reader_original_short) { nav.original(context, item.link) }
        }
    }
}
