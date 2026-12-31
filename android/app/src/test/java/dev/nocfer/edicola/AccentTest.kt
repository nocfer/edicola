package dev.nocfer.edicola

import dev.nocfer.edicola.domain.ACCENT_CHOICES
import dev.nocfer.edicola.domain.Hsl
import dev.nocfer.edicola.domain.WHITE
import dev.nocfer.edicola.domain.accentOnDark
import dev.nocfer.edicola.domain.accentOnLight
import dev.nocfer.edicola.domain.contrast
import dev.nocfer.edicola.domain.hslOf
import dev.nocfer.edicola.domain.linkOnDark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentTest {
    @Test fun anyColourTheReaderPicksCanBeRead() {
        val card = 0x191C21
        val picked = (0 until 360 step 15).flatMap { hue -> listOf(0f, .3f, .6f, 1f).map { Hsl(hue.toFloat(), it, .42f).rgb() } }
        for (colour in picked + ACCENT_CHOICES + listOf(0x000000, 0xFFFFFF, 0xFFFF00)) {
            val name = "%06X".format(colour)
            assertTrue(name, contrast(accentOnLight(colour), WHITE) >= 5.6)
            assertTrue(name, contrast(accentOnDark(colour), WHITE) >= 4.5)
            assertTrue(name, contrast(linkOnDark(colour, card), card) >= 7)
        }
    }

    @Test fun theOnesOfferedAreDrawnAsTheyAre() = assertEquals(ACCENT_CHOICES, ACCENT_CHOICES.map(::accentOnLight))

    @Test fun aColourSurvivesTheTripThroughHueAndSaturation() {
        for (colour in ACCENT_CHOICES + listOf(0xFF0000, 0x00FF00, 0x0000FF, 0x808080)) {
            val back = hslOf(colour).rgb()
            for (shift in listOf(16, 8, 0)) assertEquals((colour shr shift and 0xFF).toDouble(), (back shr shift and 0xFF).toDouble(), 1.0)
        }
    }
}
