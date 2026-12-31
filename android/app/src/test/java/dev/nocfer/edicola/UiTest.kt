package dev.nocfer.edicola

import dev.nocfer.edicola.domain.Block
import dev.nocfer.edicola.domain.Cell
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.MIB
import dev.nocfer.edicola.domain.Retention
import dev.nocfer.edicola.domain.articleBlocks
import dev.nocfer.edicola.ui.explain
import dev.nocfer.edicola.ui.placeCells
import dev.nocfer.edicola.ui.relativeTime
import dev.nocfer.edicola.ui.retentionFrom
import dev.nocfer.edicola.ui.textsOf
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UiTest {
    @Test fun timesAsThePwaSaysThem() {
        val now = 1_800_000_000_000
        fun said(ago: Long) = relativeTime(now - ago, now, Locale.UK) to relativeTime(now - ago, now, Locale.ITALY)
        val minute = 60_000L
        val hour = 60 * minute
        assertEquals("now" to "ora", said(20_000))
        assertEquals("1 minute ago" to "1 minuto fa", said(minute))
        assertEquals("2 hours ago" to "2 ore fa", said(100 * minute))
        assertEquals("yesterday" to "ieri", said(26 * hour))
        assertEquals("3 days ago" to "3 giorni fa", said(72 * hour))
        assertEquals("last week" to "settimana scorsa", said(8 * 24 * hour))
    }

    @Test fun thePublisherIsBlamedOnlyWhenItIsKnown() {
        val item = item("a", 0)
        fun said(item: dev.nocfer.edicola.data.Item, asked: Failure? = null) = explain(item, asked).run { Triple(head, body, reason) }
        assertEquals(Triple(R.string.reader_not_fetched, null, null), said(item))
        val short = item.copy(failure = Failure.TOO_SHORT, attempts = 1)
        assertEquals("a Sync may still get it", R.string.reader_fetch_failed, said(short).second)
        assertEquals(R.string.reader_summary_only_body, said(short.copy(attempts = 3)).second)
        assertEquals("the reader asked, and that settles it", R.string.reader_summary_only_body, said(item, Failure.TOO_SHORT).second)
        assertEquals("what just happened wins", R.string.reader_reason_offline, said(short.copy(attempts = 3), Failure.OFFLINE).third)
        assertEquals(R.string.reader_fetch_failed, said(item.copy(failure = Failure.BLOCKED, attempts = 3)).second)
    }

    @Test fun retentionAsTyped() {
        val stored = Retention(maxAgeDays = 12)
        assertEquals(stored, retentionFrom(textsOf(stored), stored))
        assertEquals("an empty field changes nothing", stored, retentionFrom(listOf("", "", "", "", ""), stored))
        assertEquals(
            Retention(365, 50 * MIB, 0, 10, 50),
            retentionFrom(listOf("9999", "1", "0", "1", "9999"), stored),
        )
    }

    @Test fun cellsThatSpanLeaveNoHolesAndNoOverlaps() {
        fun places(html: String) = placeCells((articleBlocks(html).single() as Block.Table).rows).map { it.row to it.column }
        assertEquals(
            listOf(0 to 0, 0 to 1, 1 to 1, 2 to 0, 2 to 1),
            places("<table><tr><td rowspan=2>a</td><td>b</td></tr><tr><td>c</td></tr><tr><td>d</td><td>e</td></tr></table>"),
        )
        val wide = Cell(header = true, blocks = emptyList(), columns = 2, rows = 1)
        val one = wide.copy(columns = 1)
        assertEquals(listOf(0 to 0, 0 to 2, 1 to 0), placeCells(listOf(listOf(wide, one), listOf(one))).map { it.row to it.column })
    }
}
