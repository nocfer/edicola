package dev.nocfer.edicola.domain

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * The web's idea of white space, spelled out: Java's `\s` leaves out the no-break space, and the
 * regex engine on a device does not agree with the one the unit tests run on.
 */
const val WS = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"

private val spaces = Regex("[$WS]+")

fun Char.isSpace(): Boolean = this in '\t'..'\r' || this == ' ' || this == '\u00A0' || this == '\u1680' ||
    this in '\u2000'..'\u200A' || this == '\u2028' || this == '\u2029' || this == '\u202F' ||
    this == '\u205F' || this == '\u3000' || this == '\uFEFF'

fun String.strip(): String = trim { it.isSpace() }

/** Every run of white space becomes one space, and none is left at the ends. */
fun String.squash(): String = replace(spaces, " ").strip()

/** Parses without ever pretty-printing, which would add white space to the text. */
fun parseHtml(html: String): Document = Jsoup.parse(html).also { it.outputSettings().prettyPrint(false) }

/** `textContent`: jsoup's own `wholeText()` turns each `<br>` into a line break. */
fun Node.textContent(): String {
    val out = StringBuilder()
    fun walk(node: Node) {
        when (node) {
            is TextNode -> out.append(node.wholeText)
            is DataNode -> out.append(node.wholeData)
            else -> for (i in 0 until node.childNodeSize()) walk(node.childNode(i))
        }
    }
    walk(this)
    return out.toString()
}

/** The descendants with one of these tags, in document order: never the element itself, and safe to remove from. */
fun Element.all(vararg tags: String): List<Element> {
    val out = ArrayList<Element>()
    fun walk(parent: Element) {
        for (child in parent.childNodes()) {
            if (child !is Element) continue
            if (tags.isEmpty() || child.normalName() in tags) out.add(child)
            walk(child)
        }
    }
    walk(this)
    return out
}

/** [href] as an absolute http(s) address, or null: nothing else is a place this app goes to. */
fun resolveUrl(href: String?, base: String?): String? {
    val trimmed = href?.strip().orEmpty()
    if (trimmed.isEmpty()) return null
    val from = base?.toHttpUrlOrNull()
    return (if (from != null) from.resolve(trimmed) else trimmed.toHttpUrlOrNull())?.toString()
}

/** `https://host`, with the port only when it is not the usual one. */
val HttpUrl.origin: String
    get() = "$scheme://" + (if (':' in host) "[$host]" else host) + if (port == HttpUrl.defaultPort(scheme)) "" else ":$port"

fun originOf(url: String?): String? = url?.toHttpUrlOrNull()?.origin

/** 32-bit FNV-1a over UTF-16 code units, as 8 hex digits: the ids it makes match the PWA's. */
fun fnv1a(text: String): String {
    var hash = 0x811c9dc5.toInt()
    for (char in text) hash = (hash xor char.code) * 0x01000193
    return hash.toUInt().toString(16).padStart(8, '0')
}

fun escapeHtml(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
