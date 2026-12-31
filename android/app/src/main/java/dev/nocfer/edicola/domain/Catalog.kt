package dev.nocfer.edicola.domain

import dev.nocfer.edicola.data.Publication
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** `data/catalog.json`, the same file the PWA ships (ADR-0005). */
@Serializable
data class Catalog(val categories: List<String>, val publications: List<CatalogPublication>)

@Serializable
data class CatalogPublication(
    val id: String,
    val name: String,
    val country: String,
    val language: String,
    val category: String,
    val feedUrl: String,
    val siteUrl: String,
    val logoUrl: String? = null,
    val truncated: Boolean,
    val note: String? = null,
)

private val json = Json { ignoreUnknownKeys = true }

fun parseCatalog(text: String): Catalog = json.decodeFromString(text)

/** A Publication as the Publications screen shows it. */
data class CatalogEntry(
    val publication: Publication,
    /** False for a Custom Publication, and for one that left the Catalog while it was Enabled. */
    val inCatalog: Boolean,
    val note: String? = null,
)

/**
 * The Catalog with the reader's own rows. The Catalog wins on what a Publication is and the row on
 * what the reader did with it, so a Feed that moved is followed after an update of the app.
 */
fun mergeCatalog(catalog: Catalog, rows: List<Publication>): List<CatalogEntry> {
    val byId = rows.associateBy { it.id }
    val shipped = catalog.publications.map {
        val row = byId[it.id]
        val sameFeed = row?.feedUrl == it.feedUrl
        CatalogEntry(
            Publication(
                id = it.id, name = it.name, country = it.country, language = it.language, category = it.category,
                feedUrl = it.feedUrl, siteUrl = it.siteUrl, logoUrl = it.logoUrl, truncated = it.truncated,
                custom = false, enabled = row?.enabled == true, lastSyncedAt = row?.lastSyncedAt,
                lastError = row?.lastError,
                // They describe one address, and mean nothing at another.
                etag = if (sameFeed) row.etag else null,
                lastModified = if (sameFeed) row.lastModified else null,
            ),
            inCatalog = true,
            note = it.note,
        )
    }
    val ids = catalog.publications.mapTo(HashSet()) { it.id }
    return shipped + rows.filter { it.id !in ids && (it.custom || it.enabled) }.map { CatalogEntry(it, inCatalog = false) }
}

/** The Nations of these entries, in the order they appear. */
fun nationsOf(entries: List<CatalogEntry>): List<String> =
    entries.map { it.publication.country }.filter { it.isNotEmpty() }.distinct()

data class NationGroup(val country: String, val groups: List<CategoryGroup>)

/** [category] is null for the reader's Custom Publications, which come last. */
data class CategoryGroup(val category: String?, val publications: List<CatalogEntry>)

fun groupByNation(entries: List<CatalogEntry>, categories: List<String>): List<NationGroup> {
    fun rank(category: String?) = when (category) {
        null -> categories.size + 1
        in categories -> categories.indexOf(category)
        else -> categories.size
    }
    return entries.groupBy { it.publication.country }.map { (country, ofNation) ->
        val groups = ofNation.groupBy { entry -> entry.publication.category.takeUnless { entry.publication.custom } }
        NationGroup(
            country,
            groups.map { (category, of) -> CategoryGroup(category, of) }
                .sortedWith(compareBy({ rank(it.category) }, { it.category })),
        )
    }
}

/** What the reader typed, in a name or a site. Names that start with it come first. */
fun search(entries: List<CatalogEntry>, typed: String): List<CatalogEntry> {
    val wanted = plain(typed.trim()).replaceFirst(ADDRESS_START, "").trimEnd('/')
    if (wanted.isEmpty()) return emptyList()
    return entries.filter { (it) -> wanted in plain(it.name) || wanted in plain(it.siteUrl.ifEmpty { it.feedUrl }) }
        .sortedWith(compareBy({ !plain(it.publication.name).startsWith(wanted) }, { plain(it.publication.name) }))
}

private val ADDRESS_START = Regex("^(https?://)?(www\\.)?")

// ---- First run ----

/** What the app itself speaks. */
enum class Language(val tag: String) { ENGLISH("en-GB"), ITALIAN("it-IT") }

/** The Nation a language stands for when its locale names none. */
private val LANGUAGE_NATION = mapOf("it" to "IT", "en" to "GB")
private val REGION = Regex("[a-z]{2}")

private fun regionOf(parts: List<String>): String? = parts.drop(1).firstOrNull(REGION::matches)?.uppercase()

/**
 * The Nations to start with, from the device's locales (ADR-0006). A locale that points nowhere in
 * the Catalog shows every Nation, which is better than an empty screen. The Language needs no guess:
 * Android takes the first one of the device that the app has, or else English.
 */
fun inferNations(locales: List<String>, available: List<String>): List<String> {
    val tags = locales.map { it.strip().lowercase().split('-', '_') }
    val nations = tags.flatMap { listOf(regionOf(it), LANGUAGE_NATION[it[0]]) }.filter { it in available }.filterNotNull()
    return nations.distinct().ifEmpty { available }
}

// ---- Custom Publications ----

/** The colon keeps it apart from every Catalog id, and the same Feed always gets the same one. */
fun customPublicationId(feedUrl: String): String = "custom:" + fnv1a(feedUrl.strip())

data class Origin(val country: String, val language: String)

/** Nation and language of a Feed from what it declares, for the reader to correct in the form. */
fun guessOrigin(feedLanguage: String?, fallbackCountry: String = "GB", fallbackLanguage: String = "en"): Origin {
    val parts = feedLanguage.orEmpty().strip().lowercase().split('-', '_')
    val language = parts[0].takeIf { it.length in 2..3 && it.all { char -> char in 'a'..'z' } } ?: fallbackLanguage.lowercase()
    return Origin(regionOf(parts) ?: LANGUAGE_NATION[language] ?: fallbackCountry.uppercase(), language)
}
