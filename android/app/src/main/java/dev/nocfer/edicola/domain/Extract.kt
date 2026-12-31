package dev.nocfer.edicola.domain

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.text.Normalizer

/*
 * Extraction (ADR-0004): an Original's HTML becomes an Article, or the Item stays Summary-only.
 * Reader mode only: nothing here tries to get content the publisher withheld from an anonymous
 * visitor. The numbers were measured over the whole Catalog; `src/extract-core.js` tells how.
 */

/** Words a Feed body needs: it is taken instead of the Original, so a blurb must not pass. */
const val MIN_FEED_BODY_WORDS = 200

/** Words an Original needs. Whole wire dispatches start at 70, and paywall teasers end at 66. */
const val MIN_ORIGINAL_WORDS = 70

private const val MAX_INLINE_IMAGE_CHARS = 32 * 1024

/** With a larger share of its text in links, a page is a list of links and not an Article. */
private const val MAX_LINK_DENSITY = 0.5

/** A shorter headline has too little in it to disagree with the text. */
private const val MIN_HEADLINE_WORDS = 4

/** HDblog's footer is 23 words; an Article that goes on after its last rule has 200 or more. */
private const val MAX_FEED_FOOTER_WORDS = 40

/** What was read out of an Original or a Feed body. It is an Article only when [failure] is null. */
data class Extraction(
    val title: String,
    val byline: String?,
    val excerpt: String,
    val html: String,
    val wordCount: Int,
    val imageUrls: List<String>,
    val failure: Failure?,
)

/** What Readability keeps on a short page: the link past the menu, and The Independent's menu and login notes. */
private const val PAGE_FURNITURE = "a[href=#main-content], [data-button-nav], [id^=success-hint]"

/** [html] is an Original as an anonymous visitor gets it, and [url] the address it came from. */
fun extractArticle(html: String, url: String): Extraction {
    val document = parseHtml(html)
    document.select(PAGE_FURNITURE).remove()
    promoteLazyImages(document)
    absolutizeUrls(document, url)
    val documentTitle = document.all("title").firstOrNull()?.textContent()?.squash().orEmpty()

    val parsed = Readability(document).parse()
        ?: return Extraction(documentTitle, null, "", "", 0, emptyList(), Failure.NO_CONTENT)
    val body = sanitize(parsed.content, ARTICLE_TAGS, ARTICLE_ATTRIBUTES)
    val title = parsed.title.squash().ifEmpty { documentTitle }
    val extraction = finish(body, url, title, MIN_ORIGINAL_WORDS)
    return extraction.copy(
        byline = parsed.byline?.squash()?.ifEmpty { null },
        excerpt = parsed.excerpt.orEmpty().squash(),
        failure = extraction.failure
            ?: if (sharesNothingWithHeadline(title, textOf(body))) Failure.NO_CONTENT else null,
    )
}

/**
 * An Article from the body the Feed carried (ADR-0013), with no second request. Readability does
 * not run, because this is already only the Article; [link] is what its relative URLs start from.
 */
fun articleFromFeed(html: String, link: String, title: String): Extraction {
    val document = parseHtml(html)
    decodeTagsLeftAsText(document.body())
    promoteLazyImages(document)
    absolutizeUrls(document, link)
    val body = sanitize(document.body(), ARTICLE_TAGS, ARTICLE_ATTRIBUTES)
    dropFeedFooter(body)
    return finish(body, link, title.squash(), MIN_FEED_BODY_WORDS)
}

/** A Summary, safe to store: text-level tags only. */
fun sanitizeSummary(html: String): String {
    val body = sanitize(parseHtml(html).body(), SUMMARY_TAGS, setOf("href"))
    hardenLinks(body, null)
    return body.html()
}

/** The text of an HTML fragment on one line, with a space where one block ends and the next starts. */
fun toPlainText(html: String): String = if (html.isEmpty()) "" else textOf(parseHtml(html).body())

private fun finish(body: Element, url: String, title: String, minWords: Int): Extraction {
    hardenLinks(body, url)
    val images = filterImages(body, url)
    val text = textOf(body)
    val words = countWords(text)
    val failure = when {
        words == 0 || linkDensity(body, text) > MAX_LINK_DENSITY -> Failure.NO_CONTENT
        words < minWords -> Failure.TOO_SHORT
        else -> null
    }
    return Extraction(title, null, "", body.html(), words, images, failure)
}

// ---- The sanitizer ----

private val ARTICLE_TAGS = setOf(
    "p", "br", "hr", "h1", "h2", "h3", "h4", "h5", "h6", "div", "section", "span", "ul", "ol", "li", "dl", "dt",
    "dd", "em", "strong", "b", "i", "u", "s", "sub", "sup", "small", "mark", "abbr", "cite", "q", "time", "kbd",
    "samp", "var", "del", "ins", "wbr", "a", "img", "figure", "figcaption", "blockquote", "pre", "code", "table",
    "caption", "colgroup", "col", "thead", "tbody", "tfoot", "tr", "th", "td",
)

private val ARTICLE_ATTRIBUTES = setOf(
    "href", "src", "alt", "width", "height", "title", "colspan", "rowspan", "datetime", "lang", "dir",
)

private val SUMMARY_TAGS = setOf("p", "br", "em", "strong", "a", "ul", "ol", "li")

/** What is inside these is code or another document, never text: it goes with the tag. */
private val DROPPED_WITH_CONTENT = setOf(
    "script", "style", "template", "noscript", "iframe", "noembed", "noframes", "svg", "math", "audio", "video",
    "title", "head", "plaintext", "xmp",
)

private val URL_SCHEME = Regex("^([a-z][a-z0-9+.\\-]*):", RegexOption.IGNORE_CASE)
private val NOT_IN_URLS = Regex("[\\x00-\\x20\\x7F-\\xA0$WS]")
private val LINK_SCHEMES = setOf("http", "https", "mailto", "tel")

/**
 * A copy of [source]'s content with nothing in it but [tags] and [attributes]. It copies what is
 * allowed instead of removing what is not, so markup nobody thought of cannot get through.
 */
private fun sanitize(source: Element, tags: Set<String>, attributes: Set<String>): Element {
    val root = parseHtml("").body()
    fun copy(from: Node, to: Element) {
        for (child in from.childNodes()) {
            if (child is TextNode) {
                to.appendChild(TextNode(child.wholeText))
            } else if (child is Element) {
                val name = child.normalName()
                if (name in DROPPED_WITH_CONTENT) continue
                if (name !in tags) {
                    copy(child, to)
                    continue
                }
                val clean = to.appendElement(name)
                for (attribute in child.attributes()) {
                    val key = attribute.key.lowercase()
                    if (key in attributes && isSafe(name, key, attribute.value)) clean.attr(key, attribute.value)
                }
                copy(child, clean)
            }
        }
    }
    copy(source, root)
    return root
}

private fun isSafe(tag: String, key: String, value: String): Boolean {
    if (key != "href" && key != "src") return true
    // Browsers skip control characters inside a scheme, and so must the check.
    val url = value.replace(NOT_IN_URLS, "")
    val scheme = URL_SCHEME.find(url)?.groupValues?.get(1)?.lowercase() ?: return true
    return scheme in LINK_SCHEMES || (tag == "img" && url.startsWith("data:image/", ignoreCase = true))
}

// ---- Before Readability ----

/** A closing tag inside text means a body whose own markup was escaped. An opening one may be prose. */
private val TAG_LEFT_AS_TEXT = Regex("</[a-z][a-z0-9]*>", RegexOption.IGNORE_CASE)

/** HDblog escapes the tags inside its CDATA too. Code keeps its tags: there they are the text. */
private fun decodeTagsLeftAsText(body: Element) {
    fun walk(parent: Element) {
        for (child in parent.childNodes().toList()) {
            if (child is TextNode && TAG_LEFT_AS_TEXT.containsMatchIn(child.wholeText)) {
                for (node in parseHtml(child.wholeText).body().childNodes().toList()) child.before(node)
                child.remove()
            } else if (child is Element && !child.nameIs("code") && !child.nameIs("pre")) {
                walk(child)
            }
        }
    }
    walk(body)
}

/** Puts the real address of a lazy image where Readability looks for it. */
private fun promoteLazyImages(document: Document) {
    for (img in document.all("img")) {
        fun first(vararg names: String) = names.firstNotNullOfOrNull { img.attr(it).strip().ifEmpty { null } }
        first("data-src", "data-lazy-src", "data-original")?.let { img.attr("src", it) }
        if (img.attr("srcset").isEmpty()) first("data-srcset", "data-lazy-srcset")?.let { img.attr("srcset", it) }
        val src = img.attr("src")
        if (src.isEmpty() || src.startsWith("data:")) {
            parseSrcset(img.attr("srcset")).firstOrNull()?.let { img.attr("src", it.first) }
        }
    }
}

/** `#anchor` links stay as they are, so Readability still knows a table of contents when it sees one. */
private fun absolutizeUrls(document: Document, base: String) {
    for (element in document.all()) {
        for (key in arrayOf("href", "src")) {
            val value = element.attr(key).strip()
            if (value.isEmpty() || value.startsWith("#")) continue
            resolveUrl(value, base)?.let { element.attr(key, it) }
        }
        val candidates = parseSrcset(element.attr("srcset"))
        if (candidates.isNotEmpty()) {
            element.attr("srcset", candidates.joinToString(", ") { (url, size) -> "${resolveUrl(url, base) ?: url} $size".trim() })
        }
    }
}

/** Address and descriptor of each candidate. A comma inside an address does not end it. */
private fun parseSrcset(srcset: String): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>()
    var i = 0
    while (true) {
        while (i < srcset.length && (srcset[i].isSpace() || srcset[i] == ',')) i++
        if (i >= srcset.length) return out
        val start = i
        while (i < srcset.length && !srcset[i].isSpace()) i++
        val url = srcset.substring(start, i)
        if (url.endsWith(",")) {
            out += url.trimEnd(',') to ""
        } else {
            val end = srcset.indexOf(',', i).let { if (it == -1) srcset.length else it }
            out += url to srcset.substring(i, end).strip()
            i = end
        }
    }
}

// ---- After the sanitizer ----

/** Named one by one, because `[ndr]` or `[the minister]` in square brackets is reporting. */
private val FEED_SHORTCODE = Regex(
    "\\[/?(?:gallery|caption|embed|playlist|video|audio|wpvideo)\\b[^\\]]{0,200}\\]",
    RegexOption.IGNORE_CASE,
)

/** Drops what a Feed adds to its own body and the Original never shows. */
private fun dropFeedFooter(root: Element) {
    fun strip(parent: Element) {
        for (child in parent.childNodes()) {
            if (child is TextNode) {
                val text = child.wholeText
                val cleaned = text.replace(FEED_SHORTCODE, "")
                if (cleaned != text) child.text(cleaned)
            } else if (child is Element) {
                strip(child)
            }
        }
    }
    strip(root)

    val blocks = root.children().toList()
    val rule = blocks.indexOfLast { it.nameIs("hr") }
    if (rule > -1) {
        val footer = blocks.drop(rule + 1)
        val words = countWords(footer.joinToString(" ") { textOf(it) })
        // Without a link it is a short note of the editor's, and stays.
        if (words < MAX_FEED_FOOTER_WORDS && footer.any { it.all("a").isNotEmpty() }) {
            footer.forEach { it.remove() }
            blocks[rule].remove()
        }
    }
    while (true) {
        val last = root.lastElementChild() ?: return
        val empty = textOf(last).isEmpty() && !last.nameIs("img") && last.all("img").isEmpty()
        if (!last.nameIs("hr") && !empty) return
        last.remove()
    }
}

/** With a [base], in-page links point at the Original: the ids they aimed at are gone. */
private fun hardenLinks(root: Element, base: String?) {
    for (link in root.all("a")) {
        if (!link.hasAttr("href")) continue
        val img = link.all("img").firstOrNull()
        // Around a picture nobody described, a link has no name to show or to read out.
        if (img != null && link.textContent().strip().isEmpty() && img.attr("alt").isEmpty() && link.attr("title").isEmpty()) {
            link.unwrap()
            continue
        }
        val href = link.attr("href").strip()
        if (base != null && href.startsWith("#")) {
            resolveUrl(href, base)?.let { link.attr("href", it) } ?: link.removeAttr("href")
        }
    }
}

/** Drupal serves one photo in many sizes, and only this part of the address changes. */
private val DRUPAL_STYLE = Regex("/styles/[^/]+/public/")

/** Keeps http(s) images once each and small inline ones, and returns the addresses in order. */
private fun filterImages(root: Element, base: String): List<String> {
    val urls = ArrayList<String>()
    val seen = HashSet<String>()
    for (img in root.all("img")) {
        if (!img.hasAttr("alt")) img.attr("alt", "")
        // Readability may have taken a relative address from an attribute of its own choice.
        val src = img.attr("src").strip().let { resolveUrl(it, base) ?: it }
        img.attr("src", src)
        if (src.startsWith("http://", ignoreCase = true) || src.startsWith("https://", ignoreCase = true)) {
            // The same picture twice is a placeholder or a row of thumbnails.
            if (seen.add(src.replaceFirst(DRUPAL_STYLE, "/"))) urls += src else img.remove()
        } else if (!src.startsWith("data:image/") || src.length > MAX_INLINE_IMAGE_CHARS) {
            img.remove()
        }
    }
    return urls
}

// ---- Words ----

private val TEXTLESS = setOf("script", "style", "noscript", "template")
private val BLOCK_TAGS = setOf(
    "address", "article", "aside", "blockquote", "br", "caption", "dd", "div", "dl", "dt", "figcaption", "figure",
    "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "li", "main", "nav", "ol", "p", "pre", "section",
    "table", "td", "th", "tr", "ul",
)
private val WORD = Regex("[\\p{L}\\p{N}]")
private val NOT_A_WORD = Regex("[^\\p{L}\\p{N}]+")
private val ACCENTS = Regex("\\p{M}+")

internal fun textOf(element: Element): String {
    val out = StringBuilder()
    fun walk(node: Node) {
        if (node is TextNode) {
            out.append(node.wholeText)
        } else if (node is Element && node.normalName() !in TEXTLESS) {
            val block = node.normalName() in BLOCK_TAGS
            if (block) out.append(' ')
            for (child in node.childNodes()) walk(child)
            if (block) out.append(' ')
        }
    }
    walk(element)
    return out.toString().squash()
}

private fun countWords(text: String): Int = text.split(' ').count(WORD::containsMatchIn)

private fun linkDensity(root: Element, text: String): Double =
    if (text.isEmpty()) 0.0 else root.all("a").sumOf { textOf(it).length }.toDouble() / text.length

private val TITLE_SEPARATOR = Regex("[$WS]+[|\u00b7\u2013\u2014][$WS]+|[$WS]+-[$WS]+")

/**
 * True when the text has not one telling word of the headline in it, as when Readability settled
 * on a cookie wall. The longest part of the title is the headline: the site's own name, which hangs
 * off the end, is in the site's boilerplate too.
 */
private fun sharesNothingWithHeadline(title: String, text: String): Boolean {
    val headline = tellingWords(title.split(TITLE_SEPARATOR).maxBy { it.length })
    return headline.size >= MIN_HEADLINE_WORDS && tellingWords(text).none { it in headline }
}

/** Small letters without accents, to compare words. */
fun plain(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(ACCENTS, "")

private fun tellingWords(text: String): Set<String> =
    plain(text)
        .split(NOT_A_WORD).filterTo(HashSet()) { it.length >= 4 }
