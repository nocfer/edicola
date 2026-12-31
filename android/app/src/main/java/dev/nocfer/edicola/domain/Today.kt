package dev.nocfer.edicola.domain

import dev.nocfer.edicola.data.Item
import dev.nocfer.edicola.data.Publication
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Today in both View Modes: `sections` for List, `cards` and `rings` for Feed. Both show the same
 * card objects, so they cannot disagree about an Item. The past ends where Retention ends.
 */

private const val SUMMARY_MAX_CHARS = 160
private const val TITLE_MAX_CHARS = 200

/** How a Publication looks wherever it is named. */
data class Identity(
    val publicationId: String,
    val name: String,
    val monogram: String,
    val logoUrls: List<String>,
    val coverIndex: Int,
)

data class TodayCard(
    val id: String,
    val publication: Identity,
    val title: String,
    /** The Original. */
    val link: String?,
    /** One line. */
    val summary: String,
    val publishedAt: Long,
    /** Null for a Cover. */
    val pictureUrl: String?,
    val read: Boolean,
    val seen: Boolean,
    val saved: Boolean,
    val summaryOnly: Boolean,
)

enum class RingState {
    /** Nothing Unread, so no Story: a tap filters the feed. */
    NONE,

    /** Every Unread Item has had its Frame shown. */
    SEEN,
    UNSEEN,
}

data class Ring(val publication: Identity, val state: RingState, val unread: Int, val active: Boolean)

/** [publicationId] and [name] are null for the chip that shows every Publication. */
data class FilterChip(val publicationId: String?, val name: String?, val unread: Int, val total: Int, val active: Boolean)

enum class DayKind { TODAY, YESTERDAY, OTHER }

data class DaySection(val day: LocalDate, val kind: DayKind, val cards: List<TodayCard>)

data class TodayModel(
    val sections: List<DaySection>,
    val cards: List<TodayCard>,
    val rings: List<Ring>,
    val chips: List<FilterChip>,
    /** Inside the window, before the filter. */
    val itemCount: Int,
    val unreadCount: Int,
)

/** [startIndex] is the first Frame not Seen yet, or 0 to show a Story again. */
data class StoryReel(val publication: Identity, val frames: List<TodayCard>, val startIndex: Int)

/**
 * [publications] are the Enabled ones, in the order the chips and the rings take. A day is a day
 * in [zone], the reader's own.
 */
fun buildTodayModel(
    items: List<Item>,
    publications: List<Publication>,
    filter: String? = null,
    limits: Retention = Retention(),
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
): TodayModel {
    val identities = publications.associate { it.id to identityOf(it) }
    val cutoff = now - limits.maxAgeDays * DAY_MS
    val window = items.filter { it.publicationId in identities && it.publishedAt >= cutoff }
        .groupBy { it.publicationId }
        .mapValues { (_, own) -> own.sortedWith(newestFirst).take(limits.keepPerPublication) }
    val all = window.values.flatten().sortedWith(newestFirst)

    // The counts are of the whole window, so they do not change with the filter.
    val chips = listOf(FilterChip(null, null, all.count { !it.read }, all.size, filter == null)) +
        identities.values.mapNotNull { identity ->
            val own = window[identity.publicationId].orEmpty()
            val active = identity.publicationId == filter
            if (own.isEmpty() && !active) return@mapNotNull null
            FilterChip(identity.publicationId, identity.name, own.count { !it.read }, own.size, active)
        }
    val rings = identities.values.map { identity ->
        val unread = window[identity.publicationId].orEmpty().filter { !it.read }
        val state = when {
            unread.isEmpty() -> RingState.NONE
            unread.all { it.seen } -> RingState.SEEN
            else -> RingState.UNSEEN
        }
        Ring(identity, state, unread.size, identity.publicationId == filter)
    }
    val cards = all.filter { filter == null || it.publicationId == filter }.map { item ->
        TodayCard(
            id = item.id,
            publication = identities.getValue(item.publicationId),
            title = oneLine(item.title, TITLE_MAX_CHARS),
            link = item.link,
            summary = oneLine(item.summaryText),
            publishedAt = item.publishedAt,
            pictureUrl = pictureFor(item.thumbnailUrl),
            read = item.read,
            seen = item.seen,
            saved = item.saved,
            summaryOnly = item.summaryOnly,
        )
    }
    val today = dayOf(now, zone)
    val sections = cards.groupBy { dayOf(it.publishedAt, zone) }.map { (day, ofDay) ->
        val kind = when (day) {
            today -> DayKind.TODAY
            today.minusDays(1) -> DayKind.YESTERDAY
            else -> DayKind.OTHER
        }
        DaySection(day, kind, ofDay)
    }
    return TodayModel(sections, cards, rings, chips, all.size, all.count { !it.read })
}

/** A Publication's Story: one Frame for each Unread card of [model], built with that Publication as its filter. */
fun storyReel(model: TodayModel, publication: Publication): StoryReel {
    val frames = model.cards.filter { !it.read && it.publication.publicationId == publication.id }
    return StoryReel(identityOf(publication), frames, frames.indexOfFirst { !it.seen }.coerceAtLeast(0))
}

fun identityOf(publication: Publication): Identity {
    val name = publication.name.ifBlank { publication.id }
    return Identity(publication.id, name, monogramFor(name), logoCandidates(publication), coverIndexFor(publication.id))
}

fun dayOf(at: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

/** "Monday 5 January", with the year when it is not this one. */
fun dayHeading(day: LocalDate, today: LocalDate, locale: Locale): String {
    val pattern = if (day.year == today.year) "EEEE d MMMM" else "EEEE d MMMM yyyy"
    return day.format(DateTimeFormatter.ofPattern(pattern, locale))
}

/** [text] on one line, cut at the end of a word when it is too long. */
fun oneLine(text: String, max: Int = SUMMARY_MAX_CHARS): String {
    val line = text.squash()
    if (line.length <= max) return line
    val cut = line.take(max)
    val space = cut.lastIndexOf(' ')
    return (if (space > max * 0.6) cut.take(space) else cut).trimEnd { it.isSpace() || it in ",;:.-" } + "…"
}

/** The first Unread card after this Item, or else the first of all. Null when nothing is left. */
fun nextUnread(cards: List<TodayCard>, itemId: String): TodayCard? {
    val at = cards.indexOfFirst { it.id == itemId }
    return (cards.drop(at + 1) + cards.take(maxOf(at, 0))).firstOrNull { !it.read && it.id != itemId }
}

/** At 200 words a minute, and never zero. */
fun minutesToRead(words: Int): Int = maxOf(1, (words + 100) / 200)
