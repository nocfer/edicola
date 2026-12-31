package dev.nocfer.edicola.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * Any real-world Feed becomes a Feed with Items. The format is told from the content, never from
 * the address or the content type. The HTML in the result is the publisher's own: it goes through
 * `sanitizeSummary` or `articleFromFeed` before it is stored.
 */

data class Feed(
    val title: String,
    val siteUrl: String?,
    val description: String?,
    val language: String?,
    val format: Format,
    val items: List<FeedItem>,
) {
    enum class Format { RSS2, ATOM, RDF, JSON }
}

data class FeedItem(
    /** The Feed's own id, or else a stable hash. Unique only inside its Feed. */
    val id: String,
    val title: String,
    val link: String?,
    val publishedAt: Long?,
    val summaryHtml: String?,
    /** The full content, or null when the Feed is Truncated. */
    val contentHtml: String?,
    val thumbnailUrl: String?,
    val author: String?,
)

class FeedParseException(val reason: Reason, message: String) :
    EdicolaException(
        if (reason == Reason.MALFORMED_XML || reason == Reason.MALFORMED_JSON) Failure.MALFORMED_FEED else Failure.NOT_A_FEED,
        message,
    ) {
    enum class Reason { EMPTY, UNKNOWN_FORMAT, UNKNOWN_ROOT, MALFORMED_XML, MALFORMED_JSON, NOT_A_FEED }
}

private val HTML_PAGE = Regex("^(?:<!doctype[$WS]+html[$WS>]|<html[$WS>])", RegexOption.IGNORE_CASE)

/** [url] is where the Feed came from: relative links start there. */
fun parseFeed(text: String, url: String): Feed {
    val source = text.trimStart { it.isSpace() || it == '\u200B' }
    if (source.isEmpty()) throw FeedParseException(FeedParseException.Reason.EMPTY, "The Feed is empty")
    if (source[0] == '{') return parseJsonFeed(source, url)
    if (source[0] != '<') {
        throw FeedParseException(FeedParseException.Reason.UNKNOWN_FORMAT, "Neither XML nor JSON")
    }
    if (HTML_PAGE.containsMatchIn(source)) {
        throw FeedParseException(FeedParseException.Reason.UNKNOWN_ROOT, "An HTML page, not a Feed")
    }
    val root = parseXml(source)
    return when (root.tag().localName().lowercase()) {
        "rss" -> parseRss(root, url, Feed.Format.RSS2)
        "rdf" -> parseRss(root, url, Feed.Format.RDF)
        "feed" -> parseAtom(root, url)
        else -> throw FeedParseException(FeedParseException.Reason.UNKNOWN_ROOT, "Unknown root <${root.tagName()}>")
    }
}

// ---- Finding a Feed ----

data class FeedCandidate(
    val url: String,
    val title: String?,
    /** True for a usual place to look, returned when the page names no Feed. */
    val guess: Boolean,
)

private val FALLBACK_PATHS = listOf("/feed", "/rss", "/feed.xml", "/atom.xml", "/index.xml", "/rss.xml")
private val FEED_TYPES = setOf(
    "application/rss+xml", "application/atom+xml", "application/feed+json", "application/rdf+xml", "text/xml",
    "application/xml",
)
private val JSON_FEED_ADDRESS = Regex("feed|\\.json(?:$|\\?)", RegexOption.IGNORE_CASE)

/** The Feeds a site's page names in its `<link rel="alternate">`, or else the places to try. */
fun discoverFeeds(html: String, url: String): List<FeedCandidate> {
    val document = parseHtml(html)
    val base = document.all("base").firstOrNull { it.hasAttr("href") }?.let { resolveUrl(it.attr("href"), url) } ?: url
    val found = document.all("link").mapNotNull { link ->
        if ("alternate" !in link.attr("rel").lowercase().split(' ', '\t', '\n')) return@mapNotNull null
        val href = link.attr("href")
        val type = link.attr("type").lowercase().substringBefore(';').strip()
        // Plain JSON is more often a site's API than its Feed.
        val isFeed = type in FEED_TYPES || (type == "application/json" && JSON_FEED_ADDRESS.containsMatchIn(href))
        val address = if (isFeed) resolveUrl(href, base) else null
        address?.let { FeedCandidate(it, link.attr("title").squash().ifEmpty { null }, guess = false) }
    }.distinctBy { it.url }
    if (found.isNotEmpty()) return found
    val origin = originOf(url) ?: return emptyList()
    return FALLBACK_PATHS.map { FeedCandidate(origin + it, null, guess = true) }
}

// ---- XML ----

private val NAMESPACES = mapOf(
    "atom" to "http://www.w3.org/2005/Atom",
    "content" to "http://purl.org/rss/1.0/modules/content/",
    "dc" to "http://purl.org/dc/elements/1.1/",
    "dcterms" to "http://purl.org/dc/terms/",
    "media" to "http://search.yahoo.com/mrss/",
    "itunes" to "http://www.itunes.com/dtds/podcast-1.0.dtd",
)

private val CDATA_OR_BARE_AMPERSAND =
    Regex("(?s)<!\\[CDATA\\[.*?\\]\\]>|&(?!(?:[A-Za-z][A-Za-z0-9._-]*|#[0-9]+|#x[0-9A-Fa-f]+);)")

/**
 * jsoup's XML parser: the same one on every device, with no external entities to fetch. It forgives
 * undeclared prefixes; control characters and bare `&` are repaired first, or `&copy=1` in an
 * address would become a sign.
 */
private fun parseXml(source: String): Element {
    val repaired = source.replace("\r\n", "\n")
        .filterNot { (it < ' ' && it != '\t' && it != '\n' && it != '\r') || it == '\uFFFE' || it == '\uFFFF' }
        .replace(CDATA_OR_BARE_AMPERSAND) { if (it.value == "&") "&amp;" else it.value }
    if (!isBalanced(repaired)) {
        throw FeedParseException(FeedParseException.Reason.MALFORMED_XML, "The XML is cut off or its tags do not match")
    }
    val document = Jsoup.parse(repaired, "", Parser.xmlParser())
    document.outputSettings().prettyPrint(false)
    return document.firstElementChild()
        ?: throw FeedParseException(FeedParseException.Reason.MALFORMED_XML, "No root element")
}

/** Every tag is closed in turn. jsoup would guess, and store half a Feed as if it were whole. */
private fun isBalanced(xml: String): Boolean {
    val open = ArrayDeque<String>()
    var i = xml.indexOf('<')
    while (i != -1) {
        val end = when {
            xml.startsWith("<!--", i) -> xml.indexOf("-->", i + 4)
            xml.startsWith("<![CDATA[", i) -> xml.indexOf("]]>", i)
            xml.startsWith("<?", i) -> xml.indexOf("?>", i)
            else -> endOfTag(xml, i)
        }
        if (end == -1) return false
        if (xml[i + 1] == '/') {
            if (open.removeLastOrNull() != xml.substring(i + 2, end).strip()) return false
        } else if (xml[i + 1] != '!' && xml[i + 1] != '?' && xml[end - 1] != '/') {
            open += xml.substring(i + 1, end).takeWhile { !it.isSpace() }
        }
        i = xml.indexOf('<', end)
    }
    return open.isEmpty()
}

/** The `>` that ends the tag at [start]: one inside quotes, or inside a DOCTYPE's brackets, does not. */
private fun endOfTag(xml: String, start: Int): Int {
    var quote: Char? = null
    var brackets = 0
    for (i in start until xml.length) {
        val char = xml[i]
        when {
            quote != null -> if (char == quote) quote = null
            char == '"' || char == '\'' -> quote = char
            char == '[' -> brackets++
            char == ']' -> brackets--
            char == '>' && brackets <= 0 -> return i
        }
    }
    return -1
}

/** [name] is `local` or `prefix:local`; a prefix matches by itself or by the namespace it stands for. */
private fun matches(element: Element, name: String): Boolean {
    val tag = element.tag()
    if (tag.localName() != name.substringAfter(':')) return false
    val prefix = name.substringBefore(':', "")
    return tag.prefix() == prefix || (prefix.isNotEmpty() && tag.namespace() == NAMESPACES[prefix])
}

private fun Element.kids(name: String): List<Element> = children().filter { matches(it, name) }

private fun Element?.kid(name: String): Element? = this?.children()?.firstOrNull { matches(it, name) }

private fun Element?.field(name: String): String = kid(name)?.textContent().orEmpty()

/** Descendants with this name, but none inside another one. */
private fun Element.entries(name: String): List<Element> =
    children().flatMap { if (matches(it, name)) listOf(it) else it.entries(name) }

private fun parseRss(root: Element, url: String, format: Feed.Format): Feed {
    val channel = root.kid("channel") ?: root
    val siteUrl = resolveUrl(channel.field("link"), url) ?: atomLink(channel, url) ?: originOf(url)
    val language = if (format == Feed.Format.RDF) arrayOf("dc:language", "language") else arrayOf("language", "dc:language")
    return Feed(
        title = plainText(channel.field("title")).ifEmpty { hostOf(url) },
        siteUrl = siteUrl,
        description = plainText(channel.field("description")).ifEmpty { null },
        language = language.firstNotNullOfOrNull { channel.field(it).squash().ifEmpty { null } }
            ?: root.attr("xml:lang").ifEmpty { null },
        format = format,
        items = root.entries("item").mapIndexed { i, item -> rssItem(item, siteUrl ?: url, i) }.distinctBy { it.id },
    )
}

private fun rssItem(element: Element, base: String, index: Int): FeedItem {
    val guid = element.field("guid").squash()
    val guidIsLink = element.kid("guid")?.attr("isPermaLink") != "false" &&
        (guid.startsWith("http://", ignoreCase = true) || guid.startsWith("https://", ignoreCase = true))
    val link = resolveUrl(element.field("link"), base)
        ?: atomLink(element, base)
        ?: (if (guidIsLink) resolveUrl(guid, base) else null)
        ?: resolveUrl(element.attr("rdf:about"), base)
    val title = plainText(element.field("title"))
    val summary = rawHtml(element.field("description"))
    val content = rawHtml(element.field("content:encoded"))
    return FeedItem(
        id = guid.ifEmpty { element.field("atom:id").strip() }.ifEmpty { stableId(link, title, summary ?: content, index) },
        title = title,
        link = link,
        publishedAt = element.date(
            "pubDate", "dc:date", "atom:published", "atom:updated", "dcterms:issued", "dcterms:created", "dcterms:modified",
        ),
        summaryHtml = summary,
        contentHtml = content,
        thumbnailUrl = mediaThumbnail(element, link ?: base) ?: firstImage(content ?: summary, link ?: base),
        author = personName(element.field("dc:creator")) ?: personName(element.field("author"))
            ?: personName(element.field("itunes:author")),
    )
}

private fun parseAtom(root: Element, url: String): Feed {
    val base = resolveUrl(root.attr("xml:base"), url) ?: url
    val siteUrl = atomLink(root, base) ?: originOf(url)
    val author = personName(root.kid("author").field("name"))
    return Feed(
        title = atomText(root.kid("title")).ifEmpty { hostOf(url) },
        siteUrl = siteUrl,
        description = atomText(root.kid("subtitle")).ifEmpty { atomText(root.kid("tagline")) }.ifEmpty { null },
        language = root.attr("xml:lang").ifEmpty { root.field("dc:language").squash() }.ifEmpty { null },
        format = Feed.Format.ATOM,
        items = root.entries("entry").mapIndexed { i, entry -> atomEntry(entry, siteUrl ?: base, author, i) }
            .distinctBy { it.id },
    )
}

private fun atomEntry(element: Element, feedBase: String, feedAuthor: String?, index: Int): FeedItem {
    val base = resolveUrl(element.attr("xml:base"), feedBase) ?: feedBase
    val link = atomLink(element, base)
    val title = atomText(element.kid("title"))
    val summary = atomHtml(element.kid("summary"))
    val content = atomHtml(element.kid("content"))
    val enclosure = element.kids("link").firstNotNullOfOrNull {
        val isImage = it.attr("rel").equals("enclosure", ignoreCase = true) && isImageType(it.attr("type"))
        if (isImage) resolveUrl(it.attr("href"), link ?: base) else null
    }
    return FeedItem(
        id = element.field("id").strip().ifEmpty { stableId(link, title, summary ?: content, index) },
        title = title,
        link = link,
        publishedAt = element.date("published", "issued", "updated", "modified", "dc:date"),
        summaryHtml = summary,
        contentHtml = content,
        thumbnailUrl = mediaThumbnail(element, link ?: base) ?: enclosure ?: firstImage(content ?: summary, link ?: base),
        author = personName(element.kid("author").field("name")) ?: personName(element.field("dc:creator")) ?: feedAuthor,
    )
}

private fun atomText(element: Element?): String = when {
    element == null -> ""
    element.attr("type").equals("xhtml", ignoreCase = true) -> element.textContent().squash()
    else -> plainText(element.textContent())
}

private fun atomHtml(element: Element?): String? {
    if (element == null) return null
    val text = element.textContent()
    return when (element.attr("type").lowercase()) {
        "xhtml" -> rawHtml((element.children().firstOrNull { it.tag().localName() == "div" } ?: element).html())
        "html", "text/html" -> rawHtml(text)
        else -> rawHtml(escapeHtml(text))
    }
}

private fun atomLink(element: Element, base: String): String? {
    val links = (element.kids("link") + element.kids("atom:link"))
        .filter { it.hasAttr("href") && it.attr("rel").ifEmpty { "alternate" }.equals("alternate", ignoreCase = true) }
    val best = links.firstOrNull { it.attr("type").ifEmpty { "text/html" }.startsWith("text/html", ignoreCase = true) }
    return resolveUrl((best ?: links.firstOrNull())?.attr("href"), base)
}

// ---- JSON Feed ----

private fun parseJsonFeed(source: String, url: String): Feed {
    val data = try {
        Json.parseToJsonElement(source)
    } catch (e: IllegalArgumentException) {
        throw FeedParseException(FeedParseException.Reason.MALFORMED_JSON, "Malformed JSON: ${e.message?.take(200)}")
    } as? JsonObject
    if (data == null || (data["items"] !is JsonArray && "jsonfeed.org" !in data.string("version"))) {
        throw FeedParseException(FeedParseException.Reason.NOT_A_FEED, "Not a JSON Feed")
    }
    val siteUrl = resolveUrl(data.string("home_page_url"), url) ?: originOf(url)
    val author = jsonAuthor(data)
    return Feed(
        title = plainText(data.string("title")).ifEmpty { hostOf(url) },
        siteUrl = siteUrl,
        description = plainText(data.string("description")).ifEmpty { null },
        language = data.string("language").squash().ifEmpty { null },
        format = Feed.Format.JSON,
        items = (data["items"] as? JsonArray).orEmpty()
            .mapIndexedNotNull { i, item -> (item as? JsonObject)?.let { jsonItem(it, siteUrl ?: url, author, i) } }
            .distinctBy { it.id },
    )
}

private fun jsonItem(item: JsonObject, siteBase: String, feedAuthor: String?, index: Int): FeedItem {
    val link = resolveUrl(item.string("url"), siteBase) ?: resolveUrl(item.string("external_url"), siteBase)
    val base = link ?: siteBase
    val title = plainText(item.string("title"))
    val summary = rawHtml(escapeHtml(item.string("summary")))
    val content = rawHtml(item.string("content_html")) ?: rawHtml(textToHtml(item.string("content_text")))
    val attachment = (item["attachments"] as? JsonArray).orEmpty().firstNotNullOfOrNull {
        val file = it as? JsonObject
        if (file != null && isImageType(file.string("mime_type"))) resolveUrl(file.string("url"), base) else null
    }
    return FeedItem(
        id = item.string("id").strip().ifEmpty { stableId(link, title, summary ?: content, index) },
        title = title,
        link = link,
        publishedAt = parseDate(item.string("date_published")) ?: parseDate(item.string("date_modified")),
        summaryHtml = summary,
        contentHtml = content,
        thumbnailUrl = resolveUrl(item.string("image"), base) ?: resolveUrl(item.string("banner_image"), base)
            ?: attachment ?: firstImage(content ?: summary, base),
        author = jsonAuthor(item) ?: feedAuthor,
    )
}

private fun jsonAuthor(from: JsonObject): String? {
    val author: JsonElement? = (from["authors"] as? JsonArray)?.firstOrNull() ?: from["author"]
    return personName((author as? JsonObject)?.string("name").orEmpty())
}

private fun JsonObject.string(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

private fun textToHtml(text: String): String = text.split(Regex("\n{2,}")).map { it.strip() }.filter { it.isNotEmpty() }
    .joinToString("\n") { "<p>${escapeHtml(it).replace("\n", "<br>")}</p>" }

// ---- Thumbnails ----

private val NOT_AN_IMAGE = Regex("\\.(mp4|m4v|webm|mov|mp3|m4a|ogg|wav|aac)(?:$|\\?)", RegexOption.IGNORE_CASE)
private val IMAGE_ADDRESS = Regex("\\.(jpe?g|png|gif|webp|avif|svg)(?:$|\\?)", RegexOption.IGNORE_CASE)

/** `media:thumbnail`, then the widest `media:content`, then an image `enclosure`, then `itunes:image`. */
private fun mediaThumbnail(element: Element, base: String): String? {
    val scopes = listOf(element) + element.kids("media:group")
    fun thumbnail(of: Element) = of.kids("media:thumbnail").firstNotNullOfOrNull { resolveUrl(it.attr("url"), base) }
    scopes.firstNotNullOfOrNull(::thumbnail)?.let { return it }

    val images = scopes.flatMap { it.kids("media:content") }.mapNotNull { content ->
        val url = resolveUrl(content.attr("url"), base)
        val medium = content.attr("medium").lowercase()
        val type = content.attr("type")
        val isImage = when {
            url == null -> false
            medium.isNotEmpty() -> medium == "image"
            type.isNotEmpty() -> isImageType(type)
            // The Guardian declares neither.
            else -> !NOT_AN_IMAGE.containsMatchIn(url)
        }
        if (isImage) content to url!! else null
    }
    images.firstNotNullOfOrNull { thumbnail(it.first) }?.let { return it }
    images.maxByOrNull { it.first.attr("width").toDoubleOrNull() ?: 0.0 }?.let { return it.second }

    return element.kids("enclosure").firstNotNullOfOrNull { file ->
        resolveUrl(file.attr("url"), base)?.takeIf { isImageType(file.attr("type")) || IMAGE_ADDRESS.containsMatchIn(it) }
    } ?: element.kids("itunes:image").firstNotNullOfOrNull {
        resolveUrl(it.attr("href").ifEmpty { it.attr("url") }, base)
    }
}

private fun isImageType(type: String) = type.startsWith("image/", ignoreCase = true)

private fun firstImage(html: String?, base: String): String? {
    if (html == null || !html.contains("<img", ignoreCase = true)) return null
    val src = parseHtml(html).all("img").firstOrNull { it.hasAttr("src") }?.attr("src") ?: return null
    return if (src.startsWith("data:", ignoreCase = true)) null else resolveUrl(src, base)
}

// ---- Text ----

/** Feeds put entities, and even `<b>`, in their titles. */
private fun plainText(text: String): String {
    val line = text.squash()
    return if ('<' !in line && '&' !in line) line else parseHtml(line).body().textContent().squash()
}

private val EMAIL_AND_NAME = Regex("^[^$WS]+@[^$WS]+[$WS]*\\((.+)\\)$")
private val EMAIL_AT_END = Regex("[$WS]*<[^>]*@[^>]*>$")

private fun personName(text: String): String? {
    val name = plainText(text)
    val inBrackets = EMAIL_AND_NAME.find(name)?.groupValues?.get(1)
    return (inBrackets ?: name.replace(EMAIL_AT_END, "")).strip().ifEmpty { null }
}

private fun rawHtml(text: String): String? = text.strip().ifEmpty { null }

private fun hostOf(url: String): String = url.toHttpUrlOrNull()?.host.orEmpty()

private fun stableId(link: String?, title: String, body: String?, index: Int): String = "h:" + fnv1a(
    when {
        link != null || title.isNotEmpty() -> "${link.orEmpty()}\n$title"
        body != null -> body.take(2000)
        else -> "#$index"
    },
)

// ---- Dates ----

private fun Element.date(vararg names: String): Long? = names.firstNotNullOfOrNull { parseDate(field(it)) }

private const val ZONE = "(Z|[A-Za-z]{2,5}|[+-][0-9]{2}:?(?:[0-9]{2})?)?"
private val ISO_DATE = Regex(
    "^([0-9]{4})-([0-9]{2})-([0-9]{2})(?:[Tt ]([0-9]{2}):([0-9]{2})(?::([0-9]{2})(?:[.,][0-9]+)?)? ?$ZONE)?$",
)
private val MAIL_DATE = Regex(
    "^(?:[^0-9 ]+ )?([0-9]{1,2})[ -]([A-Za-z]{3})[A-Za-z]*\\.?[ -]([0-9]{2,4})" +
        "(?:,? ([0-9]{1,2}):([0-9]{2})(?::([0-9]{2}))?)? ?$ZONE(?: \\(?[A-Za-z]{3,5}\\)?)?$",
)
private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
private val ZONE_HOURS = mapOf(
    "z" to 0, "ut" to 0, "utc" to 0, "gmt" to 0, "bst" to 1, "cet" to 1, "cest" to 2, "est" to -5, "edt" to -4,
    "cst" to -6, "cdt" to -5, "mst" to -7, "mdt" to -6, "pst" to -8, "pdt" to -7,
)

/** RFC 822 and ISO 8601 dates, and the sloppy forms of both, as epoch milliseconds. */
internal fun parseDate(text: String): Long? {
    val line = text.squash()
    val iso = ISO_DATE.find(line)?.groupValues
    val mail = if (iso == null) MAIL_DATE.find(line)?.groupValues ?: return null else null
    val (year, month, day) = if (iso != null) {
        Triple(iso[1].toInt(), iso[2].toInt(), iso[3].toInt())
    } else {
        val short = mail!![3].toInt()
        val full = if (mail[3].length > 2) short else if (short < 50) 2000 + short else 1900 + short
        Triple(full, MONTHS.indexOf(mail[2].lowercase()) + 1, mail[1].toInt())
    }
    val (hour, minute, second, zone) = (iso ?: mail!!).subList(4, 8)
    return try {
        val local = LocalDateTime.of(
            year, month, day, hour.ifEmpty { "0" }.toInt(), minute.ifEmpty { "0" }.toInt(), second.ifEmpty { "0" }.toInt().coerceAtMost(59),
        )
        val offset: ZoneId = when {
            zone.isNotEmpty() && zone[0] in "+-" -> ZoneOffset.of(zone)
            zone.isNotEmpty() -> ZoneOffset.ofHours(ZONE_HOURS[zone.lowercase()] ?: return null)
            hour.isEmpty() -> ZoneOffset.UTC
            else -> ZoneId.systemDefault()
        }
        local.atZone(offset).toInstant().toEpochMilli()
    } catch (_: DateTimeException) {
        null
    }
}
