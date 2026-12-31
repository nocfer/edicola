package dev.nocfer.edicola.domain

import dev.nocfer.edicola.data.Item
import dev.nocfer.edicola.data.Publication
import kotlin.math.roundToLong

const val MIB = 1024L * 1024
const val DAY_MS = 24 * 60 * 60 * 1000L

/** How much stays on the device. The reader can change all of it. */
data class Retention(
    val maxAgeDays: Int = 30,
    val maxTotalBytes: Long = 500 * MIB,
    val maxImageBytesPerArticle: Long = 5 * MIB,
    val keepPerPublication: Int = 50,
    val prefetchPerPublication: Int = 10,
) {
    fun inBounds() = Retention(
        maxAgeDays.coerceIn(MAX_AGE_DAYS),
        maxTotalBytes.coerceIn(MAX_TOTAL_BYTES),
        maxImageBytesPerArticle.coerceIn(MAX_IMAGE_BYTES),
        keepPerPublication.coerceIn(KEEP),
        prefetchPerPublication.coerceIn(PREFETCH),
    )

    /** True when going from this to [next] leaves stored content outside Retention, so Eviction must run. */
    fun shrinksTo(next: Retention): Boolean = next.maxAgeDays < maxAgeDays ||
        next.maxTotalBytes < maxTotalBytes || next.keepPerPublication < keepPerPublication

    companion object {
        val MAX_AGE_DAYS = 1..365
        val MAX_TOTAL_BYTES = 50 * MIB..5120 * MIB
        val MAX_IMAGE_BYTES = 0..50 * MIB
        val KEEP = 10..500
        val PREFETCH = 0..50
    }
}

/**
 * Article fetches a Sync spends on one Item. One Publication was measured serving the Article to
 * three of five identical requests and a stub to the rest, so one attempt is too few.
 */
const val MAX_ARTICLE_ATTEMPTS = 3

val newestFirst: Comparator<Item> = compareByDescending<Item> { it.publishedAt }.thenBy { it.id }
private val oldestFirst: Comparator<Item> = compareBy({ it.publishedAt }, { it.id })

// ---- What a Sync fetches, and in which order ----

/** Least recently synced first, so a Publication that keeps failing does not starve. */
fun planFeedFetches(enabled: List<Publication>): List<Publication> =
    enabled.sortedWith(compareBy<Publication> { it.lastSyncedAt ?: Long.MIN_VALUE }.thenBy { it.name }.thenBy { it.id })

private fun worthAnotherAttempt(item: Item): Boolean = when (item.failure) {
    null -> true
    Failure.NO_LINK, Failure.NOT_FOUND -> false
    else -> item.attempts < MAX_ARTICLE_ATTEMPTS
}

/**
 * The Items to Pre-fetch: the newest of each Publication, then the second newest of each, and so
 * on. Items the same Sync is about to Evict for their age are left out: Wired Italia's Feed is all
 * seventy days old, and its Articles used to be fetched only to be deleted.
 */
fun planArticleFetches(byPublication: List<List<Item>>, limits: Retention, now: Long): List<Item> {
    val cutoff = now - limits.maxAgeDays * DAY_MS
    val lanes = byPublication.map { items ->
        items.filter { !it.hasArticle && worthAnotherAttempt(it) && it.publishedAt >= cutoff }
            .sortedWith(newestFirst)
            .take(limits.prefetchPerPublication)
    }
    return (0 until (lanes.maxOfOrNull { it.size } ?: 0)).flatMap { round -> lanes.mapNotNull { it.getOrNull(round) } }
}

// ---- What falls outside Retention ----

/** The Items beyond the newest [keep] of each Publication, oldest first. Saved ones take no place. */
fun planItemTrim(items: List<Item>, keep: Int): List<String> = items.filter { !it.saved }
    .groupBy { it.publicationId }.values
    .flatMap { it.sortedWith(newestFirst).drop(keep) }
    .sortedWith(oldestFirst).map { it.id }

/**
 * The Items to Evict, in three passes: the count for each Publication, the age, and then the oldest
 * Articles until the rest fits. Saved Items are never in the result, but the space they take counts.
 */
fun planEviction(items: List<Item>, bytesByItem: Map<String, Long>, limits: Retention, now: Long): List<String> {
    val trimmed = planItemTrim(items, limits.keepPerPublication)
    val gone = trimmed.toHashSet()
    val cutoff = now - limits.maxAgeDays * DAY_MS
    val (old, kept) = items.filter { it.id !in gone }.sortedWith(oldestFirst)
        .partition { !it.saved && it.publishedAt < cutoff }

    var stored = kept.sumOf { bytesByItem[it.id] ?: 0 }
    val overweight = ArrayList<String>()
    for (item in kept) {
        if (stored <= limits.maxTotalBytes) break
        val bytes = bytesByItem[item.id] ?: 0
        // Without an Article there is no space to win.
        if (item.saved || bytes <= 0) continue
        overweight += item.id
        stored -= bytes
    }
    return trimmed + old.map { it.id } + overweight
}

// ---- Reading Position ----

/** From here on the Article counts as finished, and opens at the top the next time. */
const val END_POSITION = 0.98f

/** Less than this is a jump of a few pixels, not a place in the text. */
const val MIN_POSITION = 0.02f

fun clampPosition(position: Float): Float = if (position.isNaN()) 0f else position.coerceIn(0f, 1f)

/** The Reading Position after scrolling [scroll] of the [travel] pixels the Article can move. */
fun readingPositionOf(scroll: Float, travel: Float): Float = if (travel <= 0) 0f else clampPosition(scroll / travel)

fun scrollTargetFor(position: Float, travel: Float): Int =
    (clampPosition(position).toDouble() * travel.coerceAtLeast(0f)).roundToLong().toInt()

fun isAtEnd(position: Float): Boolean = clampPosition(position) >= END_POSITION

fun isWorthRestoring(position: Float): Boolean = clampPosition(position) >= MIN_POSITION && !isAtEnd(position)
