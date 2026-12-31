package dev.nocfer.edicola.domain

import kotlin.math.abs
import kotlin.math.pow

/*
 * The colour the reader chose. Any colour is allowed, because what is drawn is never that colour as it is:
 * it is made darker or lighter until text on it, and text in it, can be read.
 */

/** Ink blue, bordeaux, kiosk green, teal, violet, graphite. The first is the one the app starts with. */
val ACCENT_CHOICES = listOf(0x1D3F8F, 0x8A1C3B, 0x0B6B47, 0x0B5C6B, 0x5B3A8C, 0x3A414B)

const val WHITE = 0xFFFFFF

/** [hue] from 0 to 360, the others from 0 to 1. */
data class Hsl(val hue: Float, val saturation: Float, val lightness: Float) {
    fun rgb(): Int {
        val chroma = (1 - abs(2 * lightness - 1)) * saturation
        fun channel(offset: Int): Int {
            val at = (offset + hue / 30) % 12
            val value = lightness - chroma / 2 * maxOf(-1f, minOf(at - 3, 9 - at, 1f))
            return (value * 255 + .5f).toInt().coerceIn(0, 255)
        }
        return (channel(0) shl 16) or (channel(8) shl 8) or channel(4)
    }
}

fun hslOf(rgb: Int): Hsl {
    val (r, g, b) = listOf(16, 8, 0).map { (rgb shr it and 0xFF) / 255f }
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val range = max - min
    val lightness = (max + min) / 2
    if (range == 0f) return Hsl(0f, 0f, lightness)
    val sixth = when (max) {
        r -> (g - b) / range
        g -> (b - r) / range + 2
        else -> (r - g) / range + 4
    }
    return Hsl((sixth * 60 + 360) % 360, range / (1 - abs(2 * lightness - 1)), lightness)
}

/** WCAG's: 4.5 is the least for text. */
fun contrast(one: Int, other: Int): Double {
    fun luminance(rgb: Int): Double {
        val (r, g, b) = listOf(16, 8, 0).map {
            val c = (rgb shr it and 0xFF) / 255.0
            if (c <= .04045) c / 12.92 else ((c + .055) / 1.055).pow(2.4)
        }
        return .2126 * r + .7152 * g + .0722 * b
    }
    val (dark, light) = listOf(luminance(one), luminance(other)).sorted()
    return (light + .05) / (dark + .05)
}

/** Dark enough to carry white text and to be text on white, also where white is tinted with it. */
fun accentOnLight(chosen: Int): Int = if (contrast(chosen, WHITE) >= 5.6) chosen else darkerUntil(chosen, 5.6)

/** Light enough to stand out on a dark screen, under white text, and calmer: there a full colour glares. */
fun accentOnDark(chosen: Int): Int = darkerUntil(calmer(chosen), 5.5)

/** Light enough to be text on [card], a dark one. */
fun linkOnDark(chosen: Int, card: Int): Int = shades(calmer(chosen)).first { contrast(it, card) >= 7 }

private fun calmer(chosen: Int): Int = hslOf(chosen).let { it.copy(saturation = it.saturation * .7f) }.rgb()

private fun darkerUntil(chosen: Int, needed: Double) = shades(chosen).toList().last { contrast(it, WHITE) >= needed }

/** From black to white. */
private fun shades(chosen: Int): Sequence<Int> {
    val hsl = hslOf(chosen)
    return (0..100).asSequence().map { hsl.copy(lightness = it / 100f).rgb() }
}
