package dev.nocfer.edicola

import android.content.Context
import androidx.room.Room
import dev.nocfer.edicola.data.EdicolaDatabase
import dev.nocfer.edicola.data.Item
import dev.nocfer.edicola.data.Prefs
import dev.nocfer.edicola.data.Publication
import dev.nocfer.edicola.data.Store
import dev.nocfer.edicola.data.SyncPhase
import dev.nocfer.edicola.data.SyncProgress
import dev.nocfer.edicola.data.SyncSummary
import dev.nocfer.edicola.data.Syncer
import dev.nocfer.edicola.data.Theme
import dev.nocfer.edicola.data.ViewMode
import dev.nocfer.edicola.data.fetchArticleNow
import dev.nocfer.edicola.data.runSync
import dev.nocfer.edicola.domain.Catalog
import dev.nocfer.edicola.domain.CatalogEntry
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.Retention
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList

/** The whole pipeline over the real database. Only the web is made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class SyncTest {
    private val context = RuntimeEnvironment.getApplication()
    private val database = Room.inMemoryDatabaseBuilder(context, EdicolaDatabase::class.java).allowMainThreadQueries().build()
    private val db = database.db()
    private val images = File(context.filesDir, "images")
    private val store = Store(database, images, Catalog(emptyList(), emptyList()))

    /** The day the fixtures were captured. */
    private var now = Instant.parse("2026-09-07T12:00:00Z").toEpochMilli()

    private val ansa = publication("ansa", "ANSA", "https://www.ansa.it/sito/ansait_rss.xml")
    private val bbc = publication("bbc-news", "BBC News", "https://feeds.bbci.co.uk/news/rss.xml")
    private val own = publication("own", "Own", "https://feed.test/rss")

    private val ansaFeed = Answer(fixture("feeds/rss2-empty-channel-link-ansa.xml"))
    private val bbcFeed = Answer(fixture("feeds/rss2-media-thumbnail-bbc-news.xml"))
    private val longArticle = Answer(fixture("articles/bbc-news-long-article.html"))
    private val teaser = Answer(fixture("articles/thetimes-paywall-teaser.html"))

    @Before fun clean() {
        images.deleteRecursively()
    }

    @After fun close() = database.close()

    private fun enable(vararg publications: Publication) = runBlocking { publications.forEach { db.putPublication(it) } }

    private fun sync(
        web: FakeWeb,
        limits: Retention = Retention(),
        only: Set<String>? = null,
        onProgress: (SyncProgress) -> Unit = {},
    ): SyncSummary = runBlocking { runSync(store, web.fetcher, limits, only, { now }, onProgress) }

    private fun rows(): List<Item> = runBlocking { db.itemRows() }

    private fun publicationRow(id: String) = runBlocking { db.publication(id)!! }

    private fun articleOf(id: String) = runBlocking { db.article(id).first() }

    /** Pictures for image addresses, [article] for every other page. */
    private fun web(vararg feeds: Pair<Publication, Answer>, article: Answer? = teaser) = FakeWeb { request ->
        val url = request.url.toString()
        feeds.firstOrNull { it.first.feedUrl == url }?.second
            ?: if (Regex("\\.(jpg|png|webp)|ichef").containsMatchIn(url)) picture(512) else article
    }

    // ---- Items ----

    @Test fun itemsAreStoredWithTheirDates() {
        enable(ansa)
        val summary = sync(web(ansa to ansaFeed))
        assertEquals(Triple(1, 0, 3), Triple(summary.feedsOk, summary.feedsFailed, summary.itemsStored))
        assertEquals(3, rows().size)
        for (item in rows()) {
            assertEquals("ansa:${item.feedItemId}", item.id)
            assertFalse(item.read || item.saved || item.hasArticle)
            assertTrue(item.publishedAt < now)
        }
        assertEquals(now, publicationRow("ansa").lastSyncedAt)
    }

    @Test fun anUndatedItemKeepsTheDayItWasFirstSeen() {
        enable(own)
        val undated = Answer(fixture("feeds/rdf-rss10-slashdot.xml").replace(Regex("<dc:date>[^<]*</dc:date>"), ""))
        sync(web(own to undated))
        assertTrue(rows().isNotEmpty() && rows().all { it.publishedAt == now })
        val first = now
        now += DAY
        sync(web(own to undated))
        assertTrue(rows().all { it.publishedAt == first })
    }

    @Test fun summariesAreSanitizedBeforeStorage() {
        enable(ansa)
        sync(web(ansa to Answer(fixture("sync/rss2-injected-markup-summary-ansa.xml"))))
        val item = rows().single { "Koreeda" in it.summaryText }
        assertFalse(Regex("<script|<iframe|<img|onerror|onclick|javascript:|class=|style=").containsMatchIn(item.summaryHtml))
        assertTrue("In concorso anche Koreeda" in item.summaryHtml)
        assertFalse('<' in item.summaryText)
    }

    @Test fun aSecondSyncKeepsWhatIsTheReaders() = runBlocking {
        enable(ansa)
        sync(web(ansa to ansaFeed))
        val id = rows().first().id
        store.markRead(id)
        store.markSeen(id)
        store.setSaved(id, true, now = 77)
        store.setReadingPosition(id, 0.42f)
        val before = store.item(id).first()!!
        now += HOUR
        sync(web(ansa to Answer(fixture("feeds/rss2-empty-channel-link-ansa.xml").replace(before.title, "Changed"))))
        assertEquals(3, rows().size)
        val after = store.item(id).first()!!
        assertEquals(before.copy(title = after.title, attempts = 2), after)
        assertEquals(listOf(true, true, true, 77L, 0.42f), listOf(after.read, after.seen, after.saved, after.savedAt, after.readingPosition))
    }

    // ---- Articles ----

    @Test fun preFetchStopsAtTheCap() {
        enable(bbc)
        val web = web(bbc to Answer(fixture("sync/rss2-twelve-items-bbc-news.xml")))
        assertEquals(10, sync(web).articlesSummaryOnly)
        assertEquals(12, rows().size)
        assertEquals(10, web.asked.count { it != bbc.feedUrl })
    }

    @Test fun aThinOriginalLeavesTheItemSummaryOnly() {
        enable(ansa)
        val web = web(ansa to ansaFeed)
        repeat(4) { sync(web) }
        for (item in rows()) assertEquals(Triple(Failure.TOO_SHORT, 3, false), Triple(item.failure, item.attempts, item.hasArticle))
        assertEquals("three attempts for each Item, and no more", 9, web.asked.count { it != ansa.feedUrl })
    }

    @Test fun anArticleIsStoredWithItsImages() {
        enable(bbc)
        val summary = sync(web(bbc to bbcFeed, article = longArticle))
        assertEquals(4, summary.articlesOk)
        assertTrue(rows().all { it.hasArticle && !it.summaryOnly })
        val article = articleOf(rows().first().id)!!
        assertEquals(881, article.wordCount)
        assertFalse(Regex("<script|onerror=|\\sclass=").containsMatchIn(article.html))
        val urls = runBlocking { db.imageUrls() }
        assertEquals(4, urls.size)
        assertTrue(urls.all { store.imageFile(it)!!.length() == 512L })
        assertEquals("the four Items share the files", 4, images.listFiles()!!.size)
        assertEquals(16, summary.imagesStored)
    }

    @Test fun imagesStopAtTheBudget() {
        enable(bbc)
        val web = FakeWeb { request ->
            val url = request.url.toString()
            when {
                url == bbc.feedUrl -> bbcFeed
                "ichef" in url || url.endsWith(".png") -> picture(400)
                else -> longArticle
            }
        }
        val summary = sync(web, Retention(prefetchPerPublication = 1, maxImageBytesPerArticle = 900))
        assertEquals(1 to 2, summary.articlesOk to summary.imagesStored)
    }

    @Test fun anImageThatFailsCostsOnlyItself() {
        enable(bbc)
        val web = FakeWeb { if (it.url.toString() == bbc.feedUrl) bbcFeed else if ("ichef" in it.url.host) null else longArticle }
        assertEquals(4, sync(web).articlesOk)
    }

    // ---- Failures ----

    @Test fun aFeedThatFailsDoesNotEndTheRun() {
        enable(bbc, ansa)
        val web = web(ansa to ansaFeed, bbc to Answer(status = 500))
        val summary = sync(web)
        assertEquals(1 to 1, summary.feedsOk to summary.feedsFailed)
        assertEquals(Failure.BLOCKED, publicationRow("bbc-news").lastError)
        assertEquals(now, publicationRow("bbc-news").lastSyncedAt)
        assertNull(publicationRow("ansa").lastError)
        assertEquals("one retry", 2, web.asked.count { it == bbc.feedUrl })
        sync(web(bbc to bbcFeed, ansa to ansaFeed))
        assertNull(publicationRow("bbc-news").lastError)
    }

    @Test fun aPageInPlaceOfAFeed() {
        enable(ansa)
        sync(web(ansa to Answer(fixture("feeds/html-no-alternate-links-example-com.html"))))
        assertEquals(Failure.NOT_A_FEED, publicationRow("ansa").lastError)
    }

    @Test fun anOriginalThatIsGoneIsNotAskedForAgain() {
        enable(ansa)
        val web = web(ansa to ansaFeed, article = null)
        repeat(2) { sync(web) }
        assertTrue(rows().all { it.failure == Failure.NOT_FOUND })
        assertEquals(3, web.asked.count { it != ansa.feedUrl })
    }

    @Test fun beingOfflineCostsNoAttempt() {
        enable(ansa)
        val web = web(ansa to ansaFeed, article = Answer(status = 0))
        web.online = false
        sync(web)
        assertTrue(rows().all { it.failure == Failure.OFFLINE && it.attempts == 0 })
    }

    // ---- A Feed that did not change ----

    @Test fun anUnchangedFeedIsASuccessAndPendingArticlesStillCome() {
        enable(bbc)
        val versioned = Answer(fixture("feeds/rss2-media-thumbnail-bbc-news.xml"), mapOf("ETag" to "v1"))
        val web = FakeWeb { request ->
            val url = request.url.toString()
            when {
                url != bbc.feedUrl -> if ("ichef" in url || url.endsWith(".png")) picture(9) else longArticle
                request.header("If-None-Match") == "v1" -> Answer(status = 304)
                else -> versioned
            }
        }
        sync(web, Retention(prefetchPerPublication = 2))
        assertEquals(2, rows().count { it.hasArticle })
        assertEquals("v1", publicationRow("bbc-news").etag)

        // Two are still missing, and the Feed may carry them, so it is read in full.
        now += HOUR
        assertEquals(2, sync(web, Retention(prefetchPerPublication = 2)).articlesOk)
        assertTrue(rows().all { it.hasArticle })

        now += HOUR
        val before = web.requests.size
        val summary = sync(web)
        assertEquals(1 to 0, summary.feedsOk to summary.feedsFailed)
        assertEquals("v1", web.requests.last().header("If-None-Match"))
        assertEquals(before + 1, web.requests.size)
        assertEquals(now, publicationRow("bbc-news").lastSyncedAt)
        assertEquals("the version outlives a 304", "v1", publicationRow("bbc-news").etag)

        runBlocking { store.forgetFeedVersions() }
        sync(web)
        assertNull(web.requests.last().header("If-None-Match"))
    }

    // ---- Progress and scope ----

    @Test fun progressCountsBothPhases() {
        enable(ansa)
        val events = CopyOnWriteArrayList<SyncProgress>()
        sync(web(ansa to ansaFeed), onProgress = { events += it })
        assertEquals(listOf(0, 1), events.filter { it.phase == SyncPhase.FEEDS }.map { it.done })
        assertEquals(setOf(0, 1, 2, 3), events.filter { it.phase == SyncPhase.ARTICLES }.map { it.done }.toSet())
        assertEquals(3 to "ANSA", events.last().total to events.last().publicationName)
    }

    @Test fun aSyncOfSomePublicationsLeavesTheOthers() {
        enable(ansa, bbc, own.copy(enabled = false))
        val web = web(ansa to ansaFeed, bbc to bbcFeed)
        assertEquals(1, sync(web, only = setOf("ansa")).feedsOk)
        assertNull(publicationRow("bbc-news").lastSyncedAt)
        sync(web)
        assertTrue(own.feedUrl !in web.asked)
        assertEquals(SyncSummary(), sync(web, only = setOf("nobody")))
    }

    // ---- The Article a Feed carries ----

    private fun ownFeed(vararg ageDays: Int, body: String = "<p>${"parola ".repeat(260)}</p>", inDescription: Boolean = false) =
        Answer(
            ageDays.withIndex().joinToString(
                "", "<rss version=\"2.0\"><channel><title>Own</title><link>https://feed.test</link>", "</channel></rss>",
            ) { (n, age) ->
                val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(now - age * DAY).atOffset(ZoneOffset.UTC))
                val full = "<![CDATA[$body]]>"
                "<item><title>Item $n</title><link>https://feed.test/$n</link><guid>item-$n</guid><pubDate>$date</pubDate>" +
                    if (inDescription) "<description>$full</description></item>"
                    else "<description>A teaser.</description><content:encoded>$full</content:encoded></item>"
            },
        )

    @Test fun aFeedThatCarriesTheArticleSavesTheRequest() {
        for (inDescription in listOf(false, true)) {
            enable(own)
            val web = web(own to ownFeed(0, 1, inDescription = inDescription))
            assertEquals(2, sync(web).articlesOk)
            assertEquals(listOf(own.feedUrl), web.asked)
            assertEquals(260, articleOf("own:item-0")!!.wordCount)
            runBlocking { store.clearContent() }
        }
    }

    @Test fun aThinFeedBodyLeadsToTheOriginal() {
        enable(own)
        val web = web(own to ownFeed(0, body = "<p>Three words only.</p>"), article = longArticle)
        assertEquals(1, sync(web).articlesOk)
        assertTrue("https://feed.test/0" in web.asked)
    }

    @Test fun bothSourcesShareOneBudgetAndTheAgeLimit() {
        enable(own)
        sync(web(own to ownFeed(0, 1, 2, 3, 4, 5, 6, 7), article = longArticle), Retention(prefetchPerPublication = 3))
        assertEquals(3, rows().count { it.hasArticle })
        runBlocking { store.clearContent() }
        sync(web(own to ownFeed(1, 70, 80)))
        assertEquals("Eviction took the old ones", listOf("own:item-0"), rows().map { it.id })
    }

    // ---- One Article on demand ----

    @Test fun theReaderCanAskAgain() = runBlocking {
        enable(ansa)
        sync(web(ansa to ansaFeed))
        val item = rows().first()
        assertEquals(Failure.BLOCKED, fetchArticleNow(item, store, web(article = Answer(status = 403)).fetcher, Retention()))
        assertEquals(1 to Failure.BLOCKED, store.item(item.id).first()!!.let { it.attempts to it.failure })
        assertNull(fetchArticleNow(item, store, web(article = longArticle).fetcher, Retention()))
        assertTrue(store.item(item.id).first()!!.hasArticle)
        assertEquals(Failure.NO_LINK, fetchArticleNow(rows().last().copy(link = null), store, web().fetcher, Retention()))
    }

    // ---- Eviction and storage ----

    @Test fun evictionDeletesFilesNobodyElseUses() = runBlocking {
        enable(bbc)
        sync(web(bbc to bbcFeed, article = longArticle))
        val (first, second) = rows()
        store.setSaved(first.id, true)
        assertEquals("all but the Saved one", 3, store.evict(Retention(), now + 60 * DAY))
        assertEquals(listOf(first.id), rows().map { it.id })
        assertNull(articleOf(second.id))
        assertEquals("the Saved Article still has its pictures", 4, images.listFiles()!!.size)
        store.setSaved(first.id, false)
        store.evict(Retention(), now + 60 * DAY)
        assertEquals(0, images.listFiles()!!.size)
    }

    @Test fun aLargeEvictionGoesInBatches() = runBlocking {
        store.putFeedItems("p", (0 until 120).map { feedItem("$it") }, now - 40 * DAY)
        assertEquals(120, store.evict(Retention(keepPerPublication = 500), now))
        assertEquals(0, rows().size)
    }

    private fun feedItem(id: String) =
        dev.nocfer.edicola.domain.FeedItem(id, "Title", null, null, null, null, null, null)

    @Test fun orphanFilesGoAfterADay() = runBlocking {
        enable(bbc)
        sync(web(bbc to bbcFeed, article = longArticle))
        val orphan = File(images, "orphan").apply { writeText("x") }
        store.sweepImages()
        assertTrue(orphan.exists())
        images.listFiles()!!.forEach { it.setLastModified(System.currentTimeMillis() - 2 * DAY) }
        store.sweepImages()
        assertFalse(orphan.exists())
        assertEquals(4, images.listFiles()!!.size)
    }

    @Test fun freeingSpaceKeepsWhatIsSaved() = runBlocking {
        enable(bbc)
        sync(web(bbc to bbcFeed, article = longArticle))
        val kept = rows().first().id
        store.setSaved(kept, true)
        store.freeSpace()
        val usage = store.usage.first()
        assertEquals(listOf(kept), rows().map { it.id })
        // All four pictures are in the Article that stays.
        assertEquals(listOf(1, 4, 4), listOf(usage.articles, usage.images, images.listFiles()!!.size))
    }

    @Test fun clearingKeepsThePublications() = runBlocking {
        enable(bbc)
        sync(web(bbc to bbcFeed, article = longArticle))
        val usage = store.usage.first()
        assertEquals(listOf(4, 4, 4), listOf(usage.items, usage.articles, usage.images))
        assertEquals(4 * 512L, usage.imageBytes)
        store.clearContent()
        assertEquals(0 to false, rows().size to images.exists())
        assertEquals(bbc, publicationRow("bbc-news"))
        store.reset()
        assertNull(db.publication("bbc-news"))
    }

    // ---- The reader's own ----

    @Test fun savedReadAndSeen() = runBlocking {
        enable(ansa, bbc)
        sync(web(ansa to ansaFeed, bbc to bbcFeed))
        val (a, b) = rows().filter { it.publicationId == "ansa" }
        store.setSaved(a.id, true, now = 1)
        store.setSaved(b.id, true, now = 2)
        assertEquals(listOf(b.id, a.id), store.savedItems.first().map { it.id })
        store.setSaved(b.id, false)
        assertNull(store.item(b.id).first()!!.savedAt)

        store.markSeen(a.id)
        assertEquals(mapOf("ansa" to 3, "bbc-news" to 4), store.unreadCounts.first())
        val changed = store.markAllRead("ansa")
        assertEquals(3, changed.size)
        assertEquals(0, store.markAllRead("ansa").size)
        store.markUnread(changed)
        assertEquals(changed.toSet(), store.markAllRead("ansa").toSet())
        assertEquals(mapOf("bbc-news" to 4), store.unreadCounts.first())
        assertTrue(store.item(a.id).first()!!.saved)

        for ((given, kept) in listOf(0.5f to 0.5f, -1f to 0f, Float.NaN to 0f, 0.99f to 0f)) {
            store.setReadingPosition(a.id, given)
            assertEquals(kept, store.item(a.id).first()!!.readingPosition)
        }
        store.markSeen("gone")
    }

    @Test fun customPublications() = runBlocking {
        val added = store.addCustomPublication(" https://www.blog.test/atom.xml ", "", "it", "IT", null, true)
        assertEquals(listOf("blog.test", "IT", "it", "https://www.blog.test"), listOf(added.name, added.country, added.language, added.siteUrl))
        val again = store.addCustomPublication("https://www.blog.test/atom.xml", "A Blog", "IT", "it", null, false)
        assertEquals(added.id, again.id)
        assertEquals("A Blog", store.publications.first().single().publication.name)
        assertFails(Failure.INVALID_ADDRESS) { store.addCustomPublication("nonsense", "", "IT", "it", null, true) }

        store.setEnabled(CatalogEntry(again, inCatalog = false), false)
        assertTrue(store.enabledPublications().isEmpty())
        db.putPublication(publication("ansa").copy(custom = false))
        assertFalse(store.removeCustomPublication("ansa"))
        assertTrue(store.removeCustomPublication(added.id))
    }

    @Test fun settingsSurviveARestart() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = Prefs(context)
        assertEquals(ViewMode.FEED to Theme.SYSTEM, prefs.settings.value.viewMode to prefs.settings.value.theme)
        assertNull(prefs.settings.value.nations)
        prefs.update { it.copy(viewMode = ViewMode.LIST, nations = listOf("IT", "GB"), retention = Retention(maxAgeDays = 9999), lastSyncAt = 5) }
        assertEquals(prefs.settings.value, Prefs(context).settings.value)
        assertEquals(365, prefs.settings.value.retention.maxAgeDays)
        assertThrows(IllegalArgumentException::class.java) { prefs.update { it.copy(nations = emptyList()) } }
    }

    // ---- One Sync at a time ----

    @Test fun theSameSyncIsJoinedAndADifferentOneWaits() = runBlocking {
        val started = CopyOnWriteArrayList<Set<String>?>()
        val gate = CompletableDeferred<Unit>()
        val syncer = Syncer(CoroutineScope(SupervisorJob() + Dispatchers.Default)) { only, _ ->
            started += only
            gate.await()
            SyncSummary(feedsOk = started.size)
        }
        val all = syncer.sync()
        assertSame(all, syncer.sync())
        assertSame("no Publication named means every one", all, syncer.sync(emptySet()))
        val one = syncer.sync(setOf("a"))
        assertNotSame(all, one)
        assertSame(one, syncer.sync(setOf("a")))
        val allAgain = syncer.sync()
        assertNotSame("the first one may have passed its Feeds already", all, allAgain)
        while (!syncer.state.value.running) Thread.sleep(1)
        assertEquals(1, started.size)
        gate.complete(Unit)
        allAgain.await()
        assertEquals(listOf(null, setOf("a"), null), started.toList())
        assertEquals(3, syncer.state.value.lastSummary?.feedsOk)
        assertFalse(syncer.state.value.running)
        assertNotSame(allAgain, syncer.sync())
    }

    @Test fun aFailedSyncDoesNotBlockTheNext() = runBlocking {
        var fail = true
        val syncer = Syncer(CoroutineScope(SupervisorJob() + Dispatchers.Default)) { _, _ ->
            if (fail) error("broken") else SyncSummary(feedsOk = 1)
        }
        assertThrows(IllegalStateException::class.java) { runBlocking { syncer.sync().await() } }
        fail = false
        assertEquals(1, syncer.sync().await().feedsOk)
    }

    @Test fun clearingCancelsTheSyncInFlight() = runBlocking {
        val syncer = Syncer(CoroutineScope(SupervisorJob() + Dispatchers.Default)) { _, _ -> CompletableDeferred<SyncSummary>().await() }
        val sync = syncer.sync()
        while (!syncer.state.value.running) Thread.sleep(1)
        syncer.alone(cancel = true) { assertTrue(sync.isCancelled) }
        assertFalse(syncer.state.value.running)
    }
}
