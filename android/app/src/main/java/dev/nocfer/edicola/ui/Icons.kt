package dev.nocfer.edicola.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The PWA's own drawings: strokes on a 24 by 24 grid. */
object Icons {
    val Today = icon("M4 22h16a2 2 0 0 0 2-2V4a2 2 0 0 0-2-2H8a2 2 0 0 0-2 2v16a2 2 0 0 1-4 0v-9a2 2 0 0 1 2-2h2M18 14h-8M15 18h-5M10 6h8v4h-8V6Z")
    private const val BOOKMARK = "m19 21-7-4-7 4V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2v16z"
    val Bookmark = icon(BOOKMARK)
    val BookmarkOn = icon(BOOKMARK, filled = true)
    val Publications = icon("m16 6 4 14M12 6v14M8 8v12M4 4v16")
    val Settings = icon("M21 4h-7M10 4H3M21 12h-9M8 12H3M21 20h-5M12 20H3M14 2v4M8 10v4M16 18v4")
    val Share = icon("M12 16V3m-5 5 5-5 5 5M5 13v7a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-7")
    val Original = icon("M15 3h6v6M10 14 21 3M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6")
    val List = icon("M3 6h.01M3 12h.01M3 18h.01M8 6h13M8 12h13M8 18h13")
    val Feed = icon("M5 3h14a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zM5 13h14a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4a2 2 0 0 1 2-2z")
    val Back = icon("m12 19-7-7 7-7M19 12H5", mirrored = true)
    val Close = icon("M18 6 6 18M6 6l12 12")
    val Up = icon("m18 15-6-6-6 6")
    val Down = icon("m6 9 6 6 6-6")
    val Search = icon("M11 3a8 8 0 1 0 0 16 8 8 0 1 0 0-16M21 21l-4.3-4.3")
    val Check = icon("M20 6 9 17l-5-5")
    val Summary = icon("M4 7h16M4 12h16M4 17h7")
    val Add = icon("M12 5v14M5 12h14")
    val More = icon("M5 12h.01M12 12h.01M19 12h.01", width = 2.6f)

    private fun icon(path: String, filled: Boolean = false, mirrored: Boolean = false, width: Float = 1.9f) =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f, autoMirror = mirrored)
            .addPath(
                addPathNodes(path), fill = if (filled) SolidColor(Color.Black) else null, stroke = SolidColor(Color.Black),
                strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ).build()
}
