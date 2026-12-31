package dev.nocfer.edicola

import dev.nocfer.edicola.data.Item
import dev.nocfer.edicola.domain.DayKind
import dev.nocfer.edicola.domain.Retention
import dev.nocfer.edicola.domain.RingState
import dev.nocfer.edicola.domain.buildTodayModel
import dev.nocfer.edicola.domain.dayHeading
import dev.nocfer.edicola.domain.identityOf
import dev.nocfer.edicola.domain.minutesToRead
import dev.nocfer.edicola.domain.nextUnread
import dev.nocfer.edicola.domain.oneLine
import dev.nocfer.edicola.domain.storyReel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class TodayTest {
    private val zone = ZoneId.of("Europe/Rome")

    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private val now = at("2026-01-15T12:00:00")
    private val bbc = publication("bbc-news", "BBC News").copy(logoUrl = "https://bbc.test/icon.png")
    private val nature = publication("nature", "Nature", siteUrl = "")

    private fun bbcItem(id: String, publishedAt: Long = now) = item(id, publishedAt, "bbc-news")

    private fun natureItem(id: String, publishedAt: Long = now) = item(id, publishedAt, "nature")

    private fun today(vararg items: Item, filter: String? = null, limits: Retention = Retention(), at: Long = now) =
        buildTodayModel(items.toList(), listOf(bbc, nature), filter, limits, at, zone)

    // ---- Days ----

    @Test fun midnightBelongsToTheNewDay() {
        val sections = today(bbcItem("early", at("2026-01-15T00:00:00")), bbcItem("late", at("2026-01-15T00:00:00") - 1)).sections
        assertEquals(
            listOf(DayKind.TODAY to listOf("early"), DayKind.YESTERDAY to listOf("late")),
            sections.map { section -> section.kind to section.cards.map { it.id } },
        )
        assertEquals(LocalDate.of(2026, 1, 15), sections[0].day)
    }

    @Test fun theSameItemMovesToYesterdayAtMidnight() {
        val item = bbcItem("a", at("2026-01-14T23:59:00"))
        assertEquals(DayKind.TODAY, today(item, at = at("2026-01-14T23:59:30")).sections.single().kind)
        assertEquals(DayKind.YESTERDAY, today(item, at = at("2026-01-15T00:00:30")).sections.single().kind)
    }

    @Test fun headingsFollowTheLanguage() {
        val today = LocalDate.of(2026, 1, 15)
        assertEquals("Monday 12 January", dayHeading(LocalDate.of(2026, 1, 12), today, Locale.UK))
        assertEquals("lunedì 12 gennaio", dayHeading(LocalDate.of(2026, 1, 12), today, Locale.ITALY))
        assertEquals("Sunday 28 December 2025", dayHeading(LocalDate.of(2025, 12, 28), today, Locale.UK))
    }

    // ---- Order and window ----

    @Test fun newestFirstInBothViewModesWithTheSameCards() {
        val model = today(
            bbcItem("old", now - 3 * DAY), bbcItem("new", now - 1000), bbcItem("mid", now - 2 * HOUR), natureItem("day", now - DAY),
        )
        assertEquals(listOf("new", "mid", "day", "old"), model.cards.map { it.id })
        assertEquals(listOf(listOf("new", "mid"), listOf("day"), listOf("old")), model.sections.map { s -> s.cards.map { it.id } })
        model.sections.flatMap { it.cards }.zip(model.cards).forEach { (inList, inFeed) -> assertSame(inList, inFeed) }
        assertEquals(listOf("a", "b", "c"), today(bbcItem("c"), bbcItem("a"), bbcItem("b")).cards.map { it.id })
    }

    @Test fun theWindowIsRetention() {
        val model = today(bbcItem("fresh", now - 29 * DAY), bbcItem("stale", now - 31 * DAY), item("off", now, "not-enabled"))
        assertEquals(listOf("fresh"), model.cards.map { it.id })
        val busy = (0 until 8).flatMap { listOf(bbcItem("b$it", now - it), natureItem("n$it", now - it)) }.toTypedArray()
        assertEquals(
            setOf("b0", "b1", "b2", "n0", "n1", "n2"),
            today(*busy, limits = Retention(keepPerPublication = 3)).cards.map { it.id }.toSet(),
        )
        assertTrue(today().sections.isEmpty())
    }

    // ---- Filter, chips and rings ----

    @Test fun chipsCountTheWholeWindow() {
        val items = arrayOf(bbcItem("a"), bbcItem("b").copy(read = true), natureItem("c"))
        val all = listOf(Triple(null, 2, 3), Triple("bbc-news", 1, 2), Triple("nature", 1, 1))
        for (filter in listOf(null, "nature")) {
            val model = today(*items, filter = filter)
            assertEquals(all, model.chips.map { Triple(it.publicationId, it.unread, it.total) })
            assertEquals(listOf(filter), model.chips.filter { it.active }.map { it.publicationId })
            assertEquals(2 to 3, model.unreadCount to model.itemCount)
        }
        assertEquals(listOf("c"), today(*items, filter = "nature").cards.map { it.id })
        assertEquals(listOf(null, "bbc-news"), today(bbcItem("a")).chips.map { it.publicationId })
        assertEquals(listOf(null, "bbc-news", "nature"), today(bbcItem("a"), filter = "nature").chips.map { it.publicationId })
    }

    @Test fun ringsDimOnSeenAndEndOnRead() {
        fun ring(vararg items: Item) = today(*items).rings.first().let { it.state to it.unread }
        val a = bbcItem("a")
        val b = bbcItem("b")
        assertEquals(RingState.UNSEEN to 2, ring(a, b))
        assertEquals(RingState.UNSEEN to 2, ring(a.copy(seen = true), b))
        assertEquals("Seen is not Read", RingState.SEEN to 2, ring(a.copy(seen = true), b.copy(seen = true)))
        assertEquals(RingState.UNSEEN to 1, ring(a.copy(read = true), b))
        assertEquals(RingState.NONE to 0, ring(a.copy(read = true), b.copy(read = true)))
        assertEquals(RingState.NONE to 0, ring(bbcItem("old", now - 40 * DAY)))
        assertEquals(listOf("bbc-news" to false, "nature" to true), today(a, filter = "nature").rings.map { it.publication.publicationId to it.active })
    }

    // ---- Cards ----

    @Test fun aCardIsReadyToShow() {
        val item = bbcItem("a").copy(title = "  A   headline\nwrapped  ", summaryText = "One.\n\nTwo.", thumbnailUrl = "https://a.test/t.jpg")
        val card = today(item).cards.single()
        assertEquals("A headline wrapped", card.title)
        assertEquals("One. Two.", card.summary)
        assertEquals("https://a.test/t.jpg", card.pictureUrl)
        assertEquals("BN", card.publication.monogram)
        assertEquals(today(item).rings[0].publication, card.publication)
        assertEquals("bbc.test/icon.png", card.publication.logoUrls.first().removePrefix("https://"))
        assertEquals("ghost", identityOf(publication("ghost", "")).name)
    }

    @Test fun oneLineEndsOnAWord() {
        assertEquals("a b", oneLine("  a\n\tb  "))
        val cut = oneLine("word ".repeat(60) + "end")
        assertTrue(cut.length <= 161 && cut.endsWith("word…"))
    }

    // ---- Story ----

    @Test fun aStoryIsThePublicationsUnreadItems() {
        val items = arrayOf(
            bbcItem("read").copy(read = true), bbcItem("a", now - 1).copy(seen = true), bbcItem("b", now - 2).copy(seen = true),
            bbcItem("c", now - 3), bbcItem("d", now - 4), natureItem("n"),
        )
        val reel = storyReel(today(*items, filter = "bbc-news"), bbc)
        assertEquals(listOf("a", "b", "c", "d"), reel.frames.map { it.id })
        assertEquals("it opens at the first Frame not Seen yet", 2, reel.startIndex)
        val again = items.map { it.copy(seen = true) }.toTypedArray()
        assertEquals("nothing new, so it shows again from the top", 0, storyReel(today(*again), bbc).startIndex)
        assertTrue(storyReel(today(), bbc).frames.isEmpty())
    }

    // ---- For the reader in a hurry ----

    @Test fun theNextArticleIsTheNextUnreadOneAndThenStartsOver() {
        val cards = today(bbcItem("a", now), bbcItem("b", now - 1), bbcItem("c", now - 2).copy(read = true), bbcItem("d", now - 3)).cards
        assertEquals("d", nextUnread(cards, "b")?.id)
        assertEquals("a", nextUnread(cards, "d")?.id)
        assertEquals(null, nextUnread(cards.filter { it.id == "a" }, "a"))
    }

    @Test fun readingTakesAtLeastAMinute() {
        assertEquals(listOf(1, 1, 4), listOf(0, 205, 828).map(::minutesToRead))
    }
}
