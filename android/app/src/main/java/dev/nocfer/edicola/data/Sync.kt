package dev.nocfer.edicola.data

import android.util.Log
import dev.nocfer.edicola.domain.EdicolaException
import dev.nocfer.edicola.domain.Extraction
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.Retention
import dev.nocfer.edicola.domain.articleFromFeed
import dev.nocfer.edicola.domain.extractArticle
import dev.nocfer.edicola.domain.parseFeed
import dev.nocfer.edicola.domain.planArticleFetches
import dev.nocfer.edicola.domain.planFeedFetches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private const val CONCURRENCY = 4

/** Older than this, content is worth a Sync when the app opens. */
const val STALE_MS = 15 * 60 * 1000L

data class SyncSummary(
    val feedsOk: Int = 0,
    val feedsFailed: Int = 0,
    val itemsStored: Int = 0,
    val articlesOk: Int = 0,
    val articlesSummaryOnly: Int = 0,
    val imagesStored: Int = 0,
    val bytesStored: Long = 0,
)

enum class SyncPhase { FEEDS, ARTICLES }

data class SyncProgress(val phase: SyncPhase, val done: Int, val total: Int, val publicationName: String?)

/**
 * One Sync: every Enabled Publication's Feed, then the Articles worth Pre-fetching, then Eviction.
 * What fails is written on its Publication or Item, and the rest goes on. With [only], it is just
 * those Publications.
 */
suspend fun runSync(
    store: Store,
    fetcher: Fetcher,
    limits: Retention,
    only: Set<String>? = null,
    now: () -> Long = System::currentTimeMillis,
    onProgress: (SyncProgress) -> Unit = {},
): SyncSummary = withContext(Dispatchers.Default) {
    val summary = MutableStateFlow(SyncSummary())
    val publications = planFeedFetches(store.enabledPublications().filter { only == null || it.id in only })
    val names = publications.associate { it.id to it.name }
    // By Item id, for this run. The Articles phase looks here before it fetches an Original.
    val feedBodies = ConcurrentHashMap<String, String>()

    pool(publications, SyncPhase.FEEDS, onProgress, { it.name }) { publication ->
        val failure = attempt {
            // The Feed may carry the Articles that are still missing, so then it is needed in full.
            val pending = planArticleFetches(listOf(store.itemsOf(publication.id)), limits, now()).isNotEmpty()
            val page = if (pending) {
                fetcher.textTwice(publication.feedUrl)
            } else {
                fetcher.textTwice(publication.feedUrl, publication.etag, publication.lastModified)
            }
            if (page.text != null) {
                val feed = parseFeed(page.text, publication.feedUrl)
                store.putFeedItems(publication.id, feed.items, now())
                for (item in feed.items) {
                    (item.contentHtml ?: item.summaryHtml)?.let { feedBodies[Store.itemId(publication.id, item)] = it }
                }
                store.trim(publication.id, limits.keepPerPublication)
                summary.update { it.copy(itemsStored = it.itemsStored + feed.items.size) }
            }
            store.feedSynced(publication, now(), page.etag, page.lastModified)
        }
        if (failure == null) {
            summary.update { it.copy(feedsOk = it.feedsOk + 1) }
        } else {
            attempt { store.feedFailed(publication, now(), failure) }
            summary.update { it.copy(feedsFailed = it.feedsFailed + 1) }
        }
    }

    val queue = planArticleFetches(publications.map { store.itemsOf(it.id) }, limits, now())
    pool(queue, SyncPhase.ARTICLES, onProgress, { names[it.publicationId] }) { item ->
        val failure = attempt {
            val fromFeed = feedBodies.remove(item.id)?.let { body ->
                item.link?.let { articleFromFeed(body, it, item.title) }
            }?.takeIf { it.failure == null }
            val stored = store.fetchArticle(item, fetcher, limits, now(), fromFeed)
            summary.update {
                it.copy(
                    articlesOk = it.articlesOk + 1,
                    imagesStored = it.imagesStored + stored.images,
                    bytesStored = it.bytesStored + stored.bytes,
                )
            }
        }
        if (failure != null) {
            // With no connection nothing was learned about the Item.
            attempt { store.markSummaryOnly(item.id, failure, countAttempt = failure != Failure.OFFLINE) }
            summary.update { it.copy(articlesSummaryOnly = it.articlesSummaryOnly + 1) }
        }
    }

    if (publications.isNotEmpty()) {
        attempt {
            store.evict(limits, now())
            store.sweepImages(now())
        }
    }
    summary.value
}

/**
 * Fetches the Article of one Item the reader is looking at. Returns null when it is stored, or else
 * why the Item stays Summary-only.
 */
suspend fun fetchArticleNow(item: Item, store: Store, fetcher: Fetcher, limits: Retention): Failure? =
    withContext(Dispatchers.Default) {
        val failure = attempt { store.fetchArticle(item, fetcher, limits, System.currentTimeMillis(), null) }
        failure?.also { store.markSummaryOnly(item.id, it, countAttempt = false) }
    }

private class Stored(val images: Int, val bytes: Long)

private suspend fun Store.fetchArticle(
    item: Item,
    fetcher: Fetcher,
    limits: Retention,
    now: Long,
    fromFeed: Extraction?,
): Stored {
    val extraction = fromFeed ?: run {
        val link = item.link ?: throw EdicolaException(Failure.NO_LINK, "No link")
        val page = fetcher.textTwice(link)
        extractArticle(page.text.orEmpty(), page.url)
    }
    extraction.failure?.let { throw EdicolaException(it, "${extraction.wordCount} words") }

    val images = ArrayList<ImageBytes>()
    var left = limits.maxImageBytesPerArticle
    for (url in extraction.imageUrls) {
        if (left <= 0) break
        try {
            val bytes = fetcher.image(url, left)
            // What was downloaded counts, not what is left of it, so shrinking does not mean more traffic.
            images += ImageBytes(url, shrink(bytes))
            left -= bytes.size
        } catch (_: FetchException) {
            // An Article with one picture less still reads.
        }
    }
    val article = Article(
        itemId = item.id,
        title = extraction.title.ifEmpty { item.title },
        byline = extraction.byline,
        html = extraction.html,
        wordCount = extraction.wordCount,
        bytes = extraction.html.toByteArray().size.toLong(),
        extractedAt = now,
    )
    putArticle(article, images)
    return Stored(images.size, article.bytes + images.sumOf { it.bytes.size.toLong() })
}

/** Runs [block] and says why it failed, or null. One bad page must not end a Sync. */
private suspend fun attempt(block: suspend () -> Unit): Failure? = try {
    block()
    null
} catch (e: CancellationException) {
    throw e
} catch (e: EdicolaException) {
    e.failure
} catch (e: Exception) {
    Log.w("Edicola", "Unexpected failure during a Sync", e)
    Failure.INTERNAL
}

/** [CONCURRENCY] at a time and in order, so a slow one does not hold the others up. */
private suspend fun <T> pool(
    queue: List<T>,
    phase: SyncPhase,
    onProgress: (SyncProgress) -> Unit,
    nameOf: (T) -> String?,
    work: suspend (T) -> Unit,
) = coroutineScope {
    val next = AtomicInteger()
    val done = AtomicInteger()
    onProgress(SyncProgress(phase, 0, queue.size, null))
    repeat(minOf(CONCURRENCY, queue.size)) {
        launch {
            while (true) {
                val unit = queue.getOrNull(next.getAndIncrement()) ?: break
                work(unit)
                onProgress(SyncProgress(phase, done.incrementAndGet(), queue.size, nameOf(unit)))
            }
        }
    }
}

/** [progress] is null when no Sync is running. */
data class SyncState(val progress: SyncProgress? = null, val lastSummary: SyncSummary? = null) {
    val running: Boolean get() = progress != null
}

/** Sees to it that one Sync runs at a time in the whole app. */
class Syncer(scope: CoroutineScope, private val run: suspend (Set<String>?, (SyncProgress) -> Unit) -> SyncSummary) {
    private val syncs = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
    private val turn = Mutex()
    private var newest: Pair<Set<String>?, Deferred<SyncSummary>>? = null

    private val mutableState = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = mutableState.asStateFlow()

    /**
     * Starts a Sync of [only] these Publications, or of all. The same request as the newest one
     * joins it, and a different one waits for its turn: joining a narrower Sync would leave out
     * Publications the reader just enabled.
     */
    @Synchronized
    fun sync(only: Set<String>? = null): Deferred<SyncSummary> {
        val scope = only?.ifEmpty { null }
        newest?.let { (asked, sync) -> if (sync.isActive && asked == scope) return sync }
        // Undispatched, so they take their places in the queue in the order they were asked for.
        val sync = syncs.async(start = CoroutineStart.UNDISPATCHED) {
            turn.withLock {
                mutableState.update { it.copy(progress = SyncProgress(SyncPhase.FEEDS, 0, 0, null)) }
                try {
                    val summary = run(scope) { progress -> mutableState.update { it.copy(progress = progress) } }
                    mutableState.update { it.copy(lastSummary = summary) }
                    summary
                } finally {
                    mutableState.update { it.copy(progress = null) }
                }
            }
        }
        newest = scope to sync
        return sync
    }

    /** Runs [work] while no Sync does: after the ones asked for, or in their place when [cancel] is set. */
    suspend fun <T> alone(cancel: Boolean = false, work: suspend () -> T): T {
        if (cancel) syncs.coroutineContext.cancelChildren()
        return turn.withLock { work() }
    }
}
