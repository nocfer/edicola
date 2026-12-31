package dev.nocfer.edicola.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import coil3.compose.AsyncImage
import dev.nocfer.edicola.domain.Block
import dev.nocfer.edicola.domain.Cell
import dev.nocfer.edicola.domain.RichText
import dev.nocfer.edicola.domain.TextStyle as Mark

/** Width and height of the images whose bytes are here, by address. */
typealias ImageSizes = Map<String, Pair<Int, Int>>

/** An Article, one block under the other. */
@Composable
fun Blocks(blocks: List<Block>, sizes: ImageSizes, style: TextStyle = Type.article, open: (String) -> Unit) {
    Column(Modifier, Arrangement.spacedBy(if (style == Type.article) 20.dp else 8.dp)) {
        for (block in blocks) {
            when (block) {
                is Block.Paragraph -> Rich(block.text, style, open)
                is Block.Heading -> {
                    val size = if (block.level <= 2) 1.3f else 1.1f
                    Rich(
                        block.text,
                        style.copy(fontSize = style.fontSize * size, lineHeight = style.fontSize * size * 1.25f, fontWeight = FontWeight.Bold),
                        open, Modifier.padding(top = 4.dp).semantics { heading() },
                    )
                }
                is Block.Bullets -> Column(Modifier.padding(start = 8.dp), Arrangement.spacedBy(8.dp)) {
                    block.items.forEachIndexed { index, item ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(if (block.ordered) "${index + 1}." else "•", color = palette.muted, style = style)
                            Box(Modifier.weight(1f)) { Blocks(item, sizes, style, open) }
                        }
                    }
                }
                is Block.Quote -> {
                    val line = palette.hairline
                    Box(
                        Modifier.drawBehind { drawRect(line, size = Size(2.dp.toPx(), size.height)) }.padding(start = 16.dp),
                    ) { Blocks(block.blocks, sizes, style.copy(color = palette.muted), open) }
                }
                is Block.Image -> Picture(block, sizes[block.url], open)
                is Block.Code -> Text(
                    block.text,
                    Modifier.fillMaxWidth().clip(ControlShape).background(palette.chip).horizontalScroll(rememberScrollState()).padding(12.dp),
                    palette.text, style = Type.caption.copy(fontFamily = FontFamily.Monospace), softWrap = false,
                )
                is Block.Table -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    block.caption?.let { Rich(it, Type.caption.copy(color = palette.muted), open) }
                    Box(Modifier.horizontalScroll(rememberScrollState())) { Table(block.rows, sizes, open) }
                }
                Block.Rule -> HorizontalDivider(color = palette.hairline)
            }
        }
    }
}

@Composable
private fun Rich(text: RichText, style: TextStyle, open: (String) -> Unit, modifier: Modifier = Modifier) {
    val link = palette.link
    val chip = palette.chip
    val shown = remember(text, link) { annotated(text, SpanStyle(link, textDecoration = TextDecoration.Underline), chip, open) }
    // A style that has its own colour keeps it.
    Text(shown, modifier, if (style.color == Color.Unspecified) palette.text else style.color, style = style)
}

private fun annotated(
    text: RichText, link: SpanStyle, chip: Color, open: (String) -> Unit,
): AnnotatedString = buildAnnotatedString {
    append(text.text)
    for (span in text.spans) {
        val href = span.href
        if (span.style == Mark.LINK) {
            if (href != null) addLink(LinkAnnotation.Url(href, TextLinkStyles(link)) { open(href) }, span.start, span.end)
            continue
        }
        val style = when (span.style) {
            Mark.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
            Mark.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
            Mark.UNDERLINE -> SpanStyle(textDecoration = TextDecoration.Underline)
            Mark.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            Mark.SUBSCRIPT -> SpanStyle(fontSize = .75.em, baselineShift = BaselineShift.Subscript)
            Mark.SUPERSCRIPT -> SpanStyle(fontSize = .75.em, baselineShift = BaselineShift.Superscript)
            Mark.SMALL -> SpanStyle(fontSize = .85.em)
            Mark.CODE -> SpanStyle(fontFamily = FontFamily.Monospace, fontSize = .85.em, background = chip)
            Mark.HIGHLIGHT, Mark.LINK -> SpanStyle(background = chip)
        }
        addStyle(style, span.start, span.end)
    }
}

@Composable
private fun Picture(image: Block.Image, stored: Pair<Int, Int>?, open: (String) -> Unit) {
    val declared = if (image.width != null && image.height != null) image.width to image.height else null
    var size by remember(image) { mutableStateOf((stored ?: declared)?.takeIf { it.first > 0 && it.second > 0 }) }
    val works = image.url !in brokenPictures
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        if (works) {
            val known = size
            val room = if (known == null) {
                Modifier.fillMaxWidth().aspectRatio(1.5f)
            } else {
                // Never larger than it is, as on a page.
                Modifier.widthIn(max = known.first.dp).fillMaxWidth().aspectRatio(known.first.toFloat() / known.second)
            }
            val link = image.href
            AsyncImage(
                image.url, image.alt.ifEmpty { null },
                room.clip(ControlShape).background(palette.chip).then(if (link == null) Modifier else Modifier.clickable { open(link) }),
                contentScale = ContentScale.Fit,
                onError = { brokenPictures += image.url },
                onSuccess = {
                    val loaded = it.result.image
                    if (size == null && loaded.width > 0 && loaded.height > 0) size = loaded.width to loaded.height
                },
            )
        } else if (image.alt.isNotBlank()) {
            // Not stored, and no connection: its description is what is left of it.
            Text(
                image.alt, Modifier.fillMaxWidth().clip(ControlShape).background(palette.chip).padding(16.dp), palette.muted,
                style = Type.caption, textAlign = TextAlign.Center,
            )
        }
        image.caption?.let { Rich(it, Type.caption.copy(color = palette.muted, textAlign = TextAlign.Center), open) }
    }
}

// ---- Tables ----

/** Where a cell goes in the grid, once the cells that span rows above it have taken their places. */
class Placed(val cell: Cell, val row: Int, val column: Int)

fun placeCells(rows: List<List<Cell>>): List<Placed> {
    val taken = HashSet<Pair<Int, Int>>()
    return rows.flatMapIndexed { row, cells ->
        var column = 0
        cells.map { cell ->
            while (row to column in taken) column++
            for (r in row until minOf(row + cell.rows, rows.size)) for (c in column until column + cell.columns) taken += r to c
            Placed(cell, row, column).also { column += cell.columns }
        }
    }
}

@Composable
private fun Table(rows: List<List<Cell>>, sizes: ImageSizes, open: (String) -> Unit) {
    val placed = remember(rows) { placeCells(rows) }
    if (placed.isEmpty()) return
    val line = palette.hairline
    Layout({
        for (at in placed) {
            Box(
                Modifier.drawBehind { drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }.padding(8.dp, 10.dp),
            ) { Blocks(at.cell.blocks, sizes, if (at.cell.header) Type.captionStrong else Type.caption, open) }
        }
    }) { cells, _ ->
        val widest = 260.dp.roundToPx()
        val widths = IntArray(placed.maxOf { it.column + it.cell.columns })
        val heights = IntArray(rows.size)

        /** Makes room for [size] in [count] tracks from [from], by growing the last of them. */
        fun IntArray.fit(from: Int, count: Int, size: Int) {
            val end = minOf(from + count, this.size)
            val room = (from until end).sumOf { this[it] }
            if (size > room) this[end - 1] += size - room
        }
        // The narrow ones first, so that a wide one only adds what they leave missing.
        val order = placed.indices.sortedBy { placed[it].cell.columns }
        for (i in order) widths.fit(placed[i].column, placed[i].cell.columns, minOf(cells[i].maxIntrinsicWidth(Constraints.Infinity), widest))
        fun width(at: Placed) = (at.column until at.column + at.cell.columns).sumOf { widths[it] }
        for (i in placed.indices.sortedBy { placed[it].cell.rows }) {
            heights.fit(placed[i].row, placed[i].cell.rows, cells[i].maxIntrinsicHeight(width(placed[i])))
        }
        val measured = placed.mapIndexed { i, at ->
            val height = (at.row until minOf(at.row + at.cell.rows, rows.size)).sumOf { heights[it] }
            cells[i].measure(Constraints.fixed(width(at), height))
        }
        layout(widths.sum(), heights.sum()) {
            placed.forEachIndexed { i, at -> measured[i].place(widths.take(at.column).sum(), heights.take(at.row).sum()) }
        }
    }
}
