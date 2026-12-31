package dev.nocfer.edicola.domain

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** An Article as the Reader draws it, one under the other. */
sealed interface Block {
    data class Paragraph(val text: RichText) : Block

    data class Heading(val level: Int, val text: RichText) : Block

    data class Bullets(val ordered: Boolean, val items: List<List<Block>>) : Block

    data class Quote(val blocks: List<Block>) : Block

    /** [url] is http(s), or a small `data:` image. [alt] is empty when the publisher described nothing. */
    data class Image(
        val url: String,
        val alt: String,
        val width: Int?,
        val height: Int?,
        val href: String?,
        val caption: RichText? = null,
    ) : Block

    /** White space is part of it. */
    data class Code(val text: String) : Block

    data class Table(val caption: RichText?, val rows: List<List<Cell>>) : Block

    data object Rule : Block
}

data class Cell(val header: Boolean, val blocks: List<Block>, val columns: Int, val rows: Int)

data class RichText(val text: String, val spans: List<Span> = emptyList())

/** [style] from [start] up to, but not including, [end]. [href] is set for a link and nothing else. */
data class Span(val start: Int, val end: Int, val style: TextStyle, val href: String? = null)

enum class TextStyle { BOLD, ITALIC, UNDERLINE, STRIKE, SUBSCRIPT, SUPERSCRIPT, SMALL, CODE, HIGHLIGHT, LINK }

/** Turns stored Article HTML into blocks. Whatever has text or a picture ends up in one of them. */
fun articleBlocks(html: String): List<Block> = BlockBuilder().build(parseHtml(html).body())

private val STYLES = mapOf(
    "b" to TextStyle.BOLD, "strong" to TextStyle.BOLD, "em" to TextStyle.ITALIC, "i" to TextStyle.ITALIC,
    "cite" to TextStyle.ITALIC, "var" to TextStyle.ITALIC, "u" to TextStyle.UNDERLINE, "ins" to TextStyle.UNDERLINE,
    "s" to TextStyle.STRIKE, "del" to TextStyle.STRIKE, "sub" to TextStyle.SUBSCRIPT, "sup" to TextStyle.SUPERSCRIPT,
    "small" to TextStyle.SMALL, "code" to TextStyle.CODE, "kbd" to TextStyle.CODE, "samp" to TextStyle.CODE,
    "mark" to TextStyle.HIGHLIGHT,
)
private val CONTAINERS = setOf("p", "div", "section", "dl", "dd", "li", "figcaption", "caption", "tr", "td", "th")
private const val HTML_SPACES = " \t\n\u000C\r"

private class BlockBuilder(inherited: List<OpenStyle> = emptyList()) {
    class OpenStyle(val style: TextStyle, val href: String?, var start: Int)

    private val out = ArrayList<Block>()
    private val text = StringBuilder()
    private val spans = ArrayList<Span>()
    private val open = inherited.mapTo(ArrayList()) { OpenStyle(it.style, it.href, 0) }
    private var headingLevel = 0

    fun build(element: Element): List<Block> {
        element.childNodes().forEach(::add)
        flush()
        return out
    }

    private fun inside(element: Element): List<Block> = BlockBuilder(open).build(element)

    private fun add(node: Node) {
        if (node is TextNode) return addText(node.wholeText)
        if (node !is Element) return
        when (val name = node.normalName()) {
            "br" -> text.append('\n')
            "hr" -> block { out += Block.Rule }
            "img" -> addImage(node)
            "h1", "h2", "h3", "h4", "h5", "h6" -> block {
                headingLevel = name[1].digitToInt()
                node.childNodes().forEach(::add)
                flush()
                headingLevel = 0
            }
            "ul", "ol" -> block { addList(node, name == "ol") }
            "blockquote" -> block { inside(node).ifNotEmpty { out += Block.Quote(it) } }
            "pre" -> block { addCode(node) }
            "figure" -> block { addFigure(node) }
            "table" -> block { addTable(node) }
            "dt" -> block { styled(TextStyle.BOLD, null, node) }
            "a" -> {
                val href = node.attr("href").ifEmpty { null }
                if (href == null) node.childNodes().forEach(::add) else styled(TextStyle.LINK, href, node)
            }
            "q" -> {
                text.append('“')
                node.childNodes().forEach(::add)
                text.append('”')
            }
            in STYLES -> styled(STYLES.getValue(name), null, node)
            in CONTAINERS -> block { node.childNodes().forEach(::add) }
            else -> node.childNodes().forEach(::add)
        }
    }

    /** Browsers put one space where the source has many, but leave a no-break space alone. */
    private fun addText(raw: String) {
        for (char in raw) {
            if (char !in HTML_SPACES) text.append(char)
            else if (text.isNotEmpty() && text.last() != ' ' && text.last() != '\n') text.append(' ')
        }
    }

    private fun styled(style: TextStyle, href: String?, element: Element) {
        val opened = OpenStyle(style, href, text.length)
        open += opened
        element.childNodes().forEach(::add)
        open -= opened
        close(opened)
    }

    private fun close(style: OpenStyle) {
        if (style.start < text.length) spans += Span(style.start, text.length, style.style, style.href)
    }

    private fun block(content: () -> Unit) {
        flush()
        content()
        flush()
    }

    /** Ends the paragraph. A style still open goes on in the next one. */
    private fun flush() {
        open.forEach {
            close(it)
            it.start = 0
        }
        val end = text.trimEnd(' ', '\n').length
        val start = text.indexOfFirst { it != ' ' && it != '\n' }.coerceAtLeast(0)
        if (start < end && !text.substring(start, end).all { it.isSpace() }) {
            val kept = spans.mapNotNull {
                val from = (it.start - start).coerceAtLeast(0)
                val to = it.end.coerceAtMost(end) - start
                if (from < to) it.copy(start = from, end = to) else null
            }
            val rich = RichText(text.substring(start, end), kept)
            out += if (headingLevel > 0) Block.Heading(headingLevel, rich) else Block.Paragraph(rich)
        }
        text.clear()
        spans.clear()
    }

    private fun addImage(img: Element) {
        flush()
        val url = img.attr("src").strip()
        if (url.isEmpty()) return
        out += Block.Image(
            url = url,
            alt = img.attr("alt").squash(),
            width = img.attr("width").toIntOrNull()?.takeIf { it > 0 },
            height = img.attr("height").toIntOrNull()?.takeIf { it > 0 },
            href = open.lastOrNull { it.style == TextStyle.LINK }?.href,
        )
    }

    private fun addCode(pre: Element) {
        // A picture cannot be part of a line of code.
        if (pre.all("img").isNotEmpty()) return pre.childNodes().forEach(::add)
        val copy = pre.clone()
        copy.all("br").forEach { it.replaceWith(TextNode("\n")) }
        val code = copy.textContent().trim('\n').trimEnd()
        if (code.isNotEmpty()) out += Block.Code(code)
    }

    private fun addList(list: Element, ordered: Boolean) {
        val items = list.childNodes().mapNotNull { child ->
            val blocks = when {
                child is Element && child.nameIs("li") -> inside(child)
                // Not allowed here, but there it is.
                else -> BlockBuilder(open).apply { add(child) }.finish()
            }
            blocks.ifEmpty { null }
        }
        if (items.isNotEmpty()) out += Block.Bullets(ordered, items)
    }

    private fun finish(): List<Block> {
        flush()
        return out
    }

    private fun addFigure(figure: Element) {
        val before = out.size
        for (child in figure.childNodes()) if (!child.nameIs("figcaption")) add(child)
        flush()
        for (caption in figure.children().filter { it.nameIs("figcaption") }) addCaption(inside(caption), before)
    }

    /** Puts the caption on the figure's last picture, or under whatever else the figure holds. */
    private fun addCaption(caption: List<Block>, from: Int) {
        val rich = caption.joined()
        val at = (out.size - 1 downTo from).firstOrNull { (out[it] as? Block.Image)?.caption == null && out[it] is Block.Image }
        if (at == null || rich == null) {
            out += caption
        } else {
            out[at] = (out[at] as Block.Image).copy(caption = rich)
        }
    }

    /** One text out of a list of paragraphs, or null when there is anything else in it. */
    private fun List<Block>.joined(): RichText? {
        val parts = map { (it as? Block.Paragraph)?.text ?: return null }
        if (parts.isEmpty()) return null
        val joined = StringBuilder()
        val spans = ArrayList<Span>()
        for (part in parts) {
            if (joined.isNotEmpty()) joined.append('\n')
            part.spans.mapTo(spans) { it.copy(start = it.start + joined.length, end = it.end + joined.length) }
            joined.append(part.text)
        }
        return RichText(joined.toString(), spans)
    }

    private fun addTable(table: Element) {
        val rows = ArrayList<List<Cell>>()
        var caption: RichText? = null
        fun walk(parent: Element) {
            for (child in parent.children()) {
                when (child.normalName()) {
                    "caption" -> inside(child).let { blocks -> blocks.joined()?.let { caption = it } ?: run { out += blocks } }
                    "tr" -> child.children().map { cell ->
                        fun span(name: String) = cell.attr(name).toIntOrNull()?.coerceIn(1, 100) ?: 1
                        Cell(cell.nameIs("th"), inside(cell), span("colspan"), span("rowspan"))
                    }.takeIf { row -> row.any { it.blocks.isNotEmpty() } }?.let { rows += it }
                    else -> walk(child)
                }
            }
        }
        walk(table)
        if (rows.isNotEmpty()) out += Block.Table(caption, rows) else caption?.let { out += Block.Paragraph(it) }
    }

    private inline fun List<Block>.ifNotEmpty(use: (List<Block>) -> Unit) {
        if (isNotEmpty()) use(this)
    }
}
