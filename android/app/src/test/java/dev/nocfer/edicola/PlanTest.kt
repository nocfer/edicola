package dev.nocfer.edicola

import dev.nocfer.edicola.data.Item
import dev.nocfer.edicola.domain.CatalogEntry
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.MAX_ARTICLE_ATTEMPTS
import dev.nocfer.edicola.domain.MIB
import dev.nocfer.edicola.domain.Origin
import dev.nocfer.edicola.domain.Retention
import dev.nocfer.edicola.domain.clampPosition
import dev.nocfer.edicola.domain.coverIndexFor
import dev.nocfer.edicola.domain.customPublicationId
import dev.nocfer.edicola.domain.groupByNation
import dev.nocfer.edicola.domain.guessOrigin
import dev.nocfer.edicola.domain.inferNations
import dev.nocfer.edicola.domain.isAtEnd
import dev.nocfer.edicola.domain.isWorthRestoring
import dev.nocfer.edicola.domain.logoCandidates
import dev.nocfer.edicola.domain.mergeCatalog
import dev.nocfer.edicola.domain.monogramFor
import dev.nocfer.edicola.domain.nationsOf
import dev.nocfer.edicola.domain.parseCatalog
import dev.nocfer.edicola.domain.pictureFor
import dev.nocfer.edicola.domain.planArticleFetches
import dev.nocfer.edicola.domain.planEviction
import dev.nocfer.edicola.domain.planFeedFetches
import dev.nocfer.edicola.domain.planItemTrim
import dev.nocfer.edicola.domain.readingPositionOf
import dev.nocfer.edicola.domain.scrollTargetFor
import dev.nocfer.edicola.domain.search
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 1_770_000_000_000L

/** What a Sync fetches, what Eviction deletes, the Catalog, the Cover and the Reading Position. */
class PlanTest {
    private fun aged(id: String, days: Number, publicationId: String = "p") =
        item(id, NOW - (days.toDouble() * DAY).toLong(), publicationId)

    private fun some(publicationId: String, count: Int) =
        List(count) { item("$publicationId-${"%02d".format(it)}", NOW - it * HOUR, publicationId) }

    private fun articles(vararg lanes: List<Item>, limits: Retention = Retention()) =
        planArticleFetches(lanes.toList(), limits, NOW).map { it.id }

    // ---- Sync plan ----

    @Test fun feedsLeastRecentlySyncedFirst() {
        val publications = listOf(
            publication("c", "Corriere").copy(lastSyncedAt = NOW - DAY),
            publication("g", "Guardian").copy(lastSyncedAt = NOW - 3 * DAY),
            publication("r", "Repubblica"),
            publication("f", "FT").copy(lastSyncedAt = NOW - 3 * DAY),
            publication("s", "Sole 24 Ore"),
            publication("b", "Same").copy(lastSyncedAt = NOW),
            publication("a", "Same").copy(lastSyncedAt = NOW),
        )
        assertEquals(listOf("r", "s", "f", "g", "c", "a", "b"), planFeedFetches(publications).map { it.id })
    }

    @Test fun articlesTakeTurnsUpToTheCap() {
        val queue = articles(some("a", 1), some("b", 5), some("c", 20))
        assertEquals(
            listOf("a-00", "b-00", "c-00", "b-01", "c-01", "b-02", "c-02", "b-03", "c-03", "b-04", "c-04") +
                listOf("c-05", "c-06", "c-07", "c-08", "c-09"),
            queue,
        )
        assertEquals(
            listOf("b-00", "a-00", "b-01", "a-01"),
            articles(some("b", 4), some("a", 4), limits = Retention(prefetchPerPublication = 2)),
        )
        assertEquals(emptyList<String>(), articles(some("a", 3), limits = Retention(prefetchPerPublication = 0)))
        assertEquals(emptyList<String>(), articles())
        assertEquals(listOf("b-00"), articles(emptyList(), some("b", 1), emptyList()))
    }

    @Test fun articlesNewestFirstWithTiesById() {
        val same = listOf("z", "m", "a").map { item(it, NOW) }
        assertEquals(listOf("a", "m", "z"), articles(same))
        assertEquals(listOf("a", "m", "z"), articles(same.reversed()))
        assertEquals(listOf("a-00", "a-01"), articles(some("a", 4).reversed(), limits = Retention(prefetchPerPublication = 2)))
    }

    @Test fun aSummaryOnlyItemIsTriedAgainUntilItsAttemptsRunOut() {
        fun failed(id: String, failure: Failure, attempts: Int) = item(id, NOW).copy(failure = failure, attempts = attempts)
        val items = listOf(
            failed("fresh", Failure.TOO_SHORT, 0),
            failed("last", Failure.TOO_SHORT, MAX_ARTICLE_ATTEMPTS - 1),
            failed("spent", Failure.TOO_SHORT, MAX_ARTICLE_ATTEMPTS),
            failed("blocked", Failure.BLOCKED, 1),
            failed("no-link", Failure.NO_LINK, 0),
            failed("gone", Failure.NOT_FOUND, 0),
            item("has", NOW).copy(hasArticle = true),
        )
        assertEquals(listOf("blocked", "fresh", "last"), articles(items))
    }

    @Test fun itemsAboutToBeEvictedAreNotFetched() {
        assertEquals(listOf("fresh"), articles(listOf(aged("fresh", 2), aged("stale", 70))))
    }

    // ---- Retention ----

    @Test fun defaultsAndBounds() {
        assertEquals(Retention(30, 500 * MIB, 5 * MIB, 50, 10), Retention())
        assertEquals(Retention(), Retention().inBounds())
        val low = Retention(-1, -1, -1, -1, -1).inBounds()
        val high = Retention(Int.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE).inBounds()
        assertEquals(low, low.inBounds())
        assertTrue(low.maxAgeDays >= 1 && low.keepPerPublication >= 1 && high.maxAgeDays == 365)
        assertTrue(Retention().shrinksTo(Retention(maxAgeDays = 7)))
        assertFalse(Retention().shrinksTo(Retention(maxAgeDays = 60, prefetchPerPublication = 1, maxImageBytesPerArticle = 1)))
    }

    @Test fun trimKeepsTheNewestOfEachPublicationAndEverySavedItem() {
        val items = listOf(aged("p-3", 3), aged("p-0", 0), aged("p-4", 4), aged("p-1", 1), aged("p-2", 2))
        assertEquals(listOf("p-4", "p-3", "p-2"), planItemTrim(items, 2))
        val saved = listOf(
            aged("new", 0), aged("keep", 1), aged("trim", 2), aged("old", 5).copy(saved = true), aged("top", 0.5).copy(saved = true),
        )
        assertEquals(listOf("trim"), planItemTrim(saved, 2))
        val two = listOf(0, 1, 9).map { aged("a-$it", it, "a") } + listOf(0, 1, 5, 7).map { aged("b-$it", it, "b") }
        assertEquals(listOf("a-9", "b-7", "b-5"), planItemTrim(two, 2))
        val ties = listOf(aged("c", 1), aged("a", 1), aged("b", 1), aged("newest", 0))
        assertEquals(listOf("b", "c"), planItemTrim(ties, 2))
        assertEquals(listOf("b", "c"), planItemTrim(ties.reversed(), 2))
    }

    private fun evict(items: List<Item>, limits: Retention = Retention(), vararg megabytes: Pair<String, Int>) =
        planEviction(items, megabytes.associate { it.first to it.second * MIB }, limits, NOW)

    @Test fun evictionByAgeThenBySize() {
        assertEquals(listOf("older", "old"), evict(listOf(aged("fresh", 1), aged("old", 31), aged("older", 40))))
        val days = listOf(1, 5, 10, 20, 45).map { aged("d$it", it) }
        val tens = days.map { it.id to 10 }.toTypedArray()
        assertEquals(listOf("d45", "d20", "d10"), evict(days, Retention(maxTotalBytes = 25 * MIB), *tens))
        assertEquals(emptyList<String>(), evict(listOf(aged("a", 1), aged("b", 2)), Retention(), "a" to 1, "b" to 1))
    }

    @Test fun evictionNeverTakesSavedItems() {
        val items = listOf(aged("saved-old", 90).copy(saved = true), aged("saved-big", 1).copy(saved = true), aged("fresh", 1))
        assertEquals(
            listOf("fresh"),
            evict(items, Retention(maxTotalBytes = 50 * MIB), "saved-old" to 1, "saved-big" to 100, "fresh" to 1),
        )
    }

    @Test fun evictionForSpaceSkipsWhatTakesNone() {
        val items = listOf(aged("bare", 20), aged("big-a", 2), aged("big-b", 1))
        assertEquals(listOf("big-a"), evict(items, Retention(maxTotalBytes = 40 * MIB), "big-a" to 30, "big-b" to 30))
    }

    @Test fun evictionTrimsFirstSoItsSpaceIsNotPaidForTwice() {
        val items = listOf(aged("a", 4), aged("b", 3), aged("c", 2), aged("d", 1))
        val limits = Retention(keepPerPublication = 2, maxTotalBytes = 25 * MIB)
        assertEquals(listOf("a", "b"), evict(items, limits, "a" to 10, "b" to 10, "c" to 10, "d" to 10))
    }

    // ---- Catalog ----

    private val catalog = parseCatalog(File("../../data/catalog.json").readText())

    private fun merged(vararg rows: dev.nocfer.edicola.data.Publication) = mergeCatalog(catalog, rows.toList())

    private fun List<CatalogEntry>.of(id: String) = single { it.publication.id == id }

    @Test fun theShippedCatalogIsReadable() {
        assertTrue(catalog.publications.size >= 20)
        assertEquals(catalog.publications.size, catalog.publications.distinctBy { it.id }.size)
        assertTrue(catalog.publications.all { it.category in catalog.categories && it.feedUrl.startsWith("https://") })
    }

    @Test fun theCatalogSaysWhatAndTheRowSaysWhatTheReaderDid() {
        assertTrue(merged().none { it.publication.enabled || it.publication.custom || !it.inCatalog })
        val feedUrl = catalog.publications.single { it.id == "bbc-news" }.feedUrl
        val row = publication("bbc-news", "Old name", feedUrl).copy(custom = false, lastSyncedAt = 7, lastError = Failure.BLOCKED, etag = "e")
        val bbc = merged(row).of("bbc-news").publication
        assertEquals("BBC News", bbc.name)
        assertEquals(listOf(true, 7L, Failure.BLOCKED, "e"), listOf(bbc.enabled, bbc.lastSyncedAt, bbc.lastError, bbc.etag))
        val moved = merged(row.copy(feedUrl = "https://old.example/feed")).of("bbc-news").publication
        assertEquals(feedUrl, moved.feedUrl)
        assertNull("the version belongs to the old address", moved.etag)
    }

    @Test fun whatLeftTheCatalogStaysWhileEnabled() {
        val gone = publication("gone", "Gone Daily").copy(custom = false)
        assertFalse(merged(gone).of("gone").inCatalog)
        assertTrue(merged(gone.copy(enabled = false)).none { it.publication.id == "gone" })
        assertEquals("custom:9", merged(publication("custom:9").copy(enabled = false)).last().publication.id)
    }

    @Test fun groupsByNationAndCategory() {
        val entries = merged(
            publication("custom:9"), publication("custom:8").copy(country = "FR"),
            publication("retired").copy(custom = false, category = "gossip"),
        )
        assertEquals(catalog.publications.map { it.country }.distinct() + "FR", nationsOf(entries))
        val italy = groupByNation(entries, catalog.categories).single { it.country == "IT" }
        val categories = italy.groups.map { it.category }
        assertEquals(listOf("gossip", null), categories.takeLast(2))
        assertEquals(categories.dropLast(2).sortedBy { catalog.categories.indexOf(it) }, categories.dropLast(2))
        assertEquals(listOf("custom:9"), italy.groups.last().publications.map { it.publication.id })
    }

    @Test fun searchesNamesAndSites() {
        val entries = merged(publication("custom:9").copy(name = "Il Caffè", siteUrl = "https://www.moka.example/"))
        fun found(typed: String) = search(entries, typed).map { it.publication.id }
        for (typed in listOf("caffe", " CAFFÈ ", "moka", "https://www.moka.example/")) assertEquals(typed, listOf("custom:9"), found(typed))
        assertEquals("bbc-news", found("bbc").first())
        for (typed in listOf("", "  ", "https://", "no such paper")) assertEquals(typed, emptyList<String>(), found(typed))
    }

    @Test fun firstRunFollowsTheLocale() {
        val both = listOf("IT", "GB")
        val cases = mapOf(
            listOf("it-IT", "it", "en-US") to both,
            listOf("it") to listOf("IT"),
            listOf("en-GB") to listOf("GB"),
            listOf("en-US", "en") to listOf("GB"),
            listOf("fr-FR") to both,
            emptyList<String>() to both,
            listOf("en-IT") to both,
            listOf("it-Latn-IT") to listOf("IT"),
        )
        for ((locales, expected) in cases) {
            assertEquals("$locales", expected.toSet(), inferNations(locales, both).toSet())
        }
    }

    @Test fun customPublicationsAndTheirOrigin() {
        val id = customPublicationId("https://example.test/feed.xml")
        assertEquals(id, customPublicationId(" https://example.test/feed.xml "))
        assertTrue(Regex("custom:[0-9a-f]{8}").matches(id))
        assertNotEquals(id, customPublicationId("https://example.test/other.xml"))
        assertEquals(Origin("IT", "it"), guessOrigin("it-IT"))
        assertEquals(Origin("GB", "en"), guessOrigin("en-gb"))
        assertEquals(Origin("IT", "it"), guessOrigin("it"))
        assertEquals(Origin("CA", "fr"), guessOrigin("fr-CA"))
        assertEquals(Origin("IT", "it"), guessOrigin(null, "IT", "it"))
    }

    // ---- Cover ----

    @Test fun monograms() {
        val expected = mapOf(
            "ANSA" to "AN", "la Repubblica" to "RE", "The Guardian" to "GU", "La Stampa" to "ST", "Focus" to "FO",
            "Il Sole 24 Ore" to "SO", "Corriere dello Sport" to "CS", "BBC News" to "BN", "London Review of Books" to "LR",
            "Manchester Evening News" to "ME", "TechRadar" to "TR", "openDemocracy" to "OD", "THE GUARDIAN" to "GU",
            "The" to "TH", "Il" to "IL", "Z" to "Z", "24" to "24", "24 Ore" to "OR", "" to "?", "   " to "?", "—" to "?",
        )
        assertEquals(expected, expected.mapValues { monogramFor(it.key) })
    }

    @Test fun logosBestFirst() {
        val bbc = publication("bbc", siteUrl = "https://www.bbc.co.uk/news").copy(logoUrl = "https://cdn.bbc.test/icon.png")
        val guesses = listOf("https://www.bbc.co.uk/apple-touch-icon.png", "https://www.bbc.co.uk/favicon.ico")
        assertEquals(listOf("https://cdn.bbc.test/icon.png") + guesses, logoCandidates(bbc))
        assertEquals(guesses, logoCandidates(bbc.copy(logoUrl = null)))
        assertEquals(guesses, logoCandidates(bbc.copy(logoUrl = guesses[0])))
        assertEquals(emptyList<String>(), logoCandidates(bbc.copy(logoUrl = null, siteUrl = "not a url")))
    }

    @Test fun coverColoursAreThoseOfThePwa() {
        assertEquals(7, coverIndexFor("bbc-news"))
        assertEquals(5, coverIndexFor("la-repubblica"))
        assertTrue(listOf("ansa", "custom:1758", "").all { coverIndexFor(it) in 1..8 })
    }

    @Test fun pictures() {
        assertEquals("https://pub.test/photo.jpg", pictureFor("https://pub.test/photo.jpg"))
        assertEquals(
            "https://ichef.bbci.co.uk/ace/standard/800/cps/240/a.jpg", pictureFor("https://ichef.bbci.co.uk/ace/standard/240/cps/240/a.jpg"),
        )
        for (none in listOf(null, "", "javascript:alert(1)")) assertNull(pictureFor(none))
    }

    // ---- Reading Position ----

    @Test fun readingPosition() {
        assertEquals(0.5f, readingPositionOf(1100f, 2200f))
        assertEquals(0f, readingPositionOf(100f, 0f))
        assertEquals(1f, readingPositionOf(9999f, 2200f))
        assertEquals(1100, scrollTargetFor(0.5f, 2200f))
        assertEquals(300, scrollTargetFor(0.5f, 600f))
        assertEquals(0, scrollTargetFor(-5f, 600f))
        for (scroll in listOf(0, 380, 1100, 2200)) {
            assertEquals(scroll, scrollTargetFor(readingPositionOf(scroll.toFloat(), 2200f), 2200f))
        }
        assertEquals(listOf(0f, 0f, 1f, 0.25f), listOf(Float.NaN, -3f, 42f, 0.25f).map(::clampPosition))
        assertEquals(listOf(true, true, false, false), listOf(1f, 0.98f, 0.97f, 0f).map(::isAtEnd))
        assertEquals(
            listOf(false, false, true, true, false, false),
            listOf(0f, 0.01f, 0.02f, 0.5f, 0.98f, 1f).map(::isWorthRestoring),
        )
    }
}
