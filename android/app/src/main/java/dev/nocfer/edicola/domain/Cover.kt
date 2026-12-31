package dev.nocfer.edicola.domain

import dev.nocfer.edicola.data.Publication

/** How many Cover colours there are. Publications share them: the monogram is the identity. */
const val COVER_COLOURS = 8

/** A logo smaller than this is a smudge in a circle, and gives way to the next candidate. */
const val MIN_LOGO_PX = 32

private val PARTICLES = setOf(
    "a", "an", "and", "for", "of", "the",
    "da", "dal", "dalla", "dei", "del", "della", "delle", "dello", "degli", "di", "e", "gli", "i", "il", "in", "l",
    "la", "le", "lo", "per", "su", "un", "una", "uno",
)
private val NOT_LETTERS = Regex("[^\\p{L}]+")
private val NOT_LETTERS_OR_DIGITS = Regex("[^\\p{L}\\p{N}]+")
private val COMPOUND = Regex("(?<=\\p{Ll})(?=\\p{Lu})")

/**
 * The initials of the first two words that say something: no articles, no digits, and a capital
 * inside a word splits it. A single word gives its first two letters.
 */
fun monogramFor(name: String): String {
    val words = name.split(NOT_LETTERS).flatMap { it.split(COMPOUND) }.filter { it.isNotEmpty() }
    val chosen = words.filter { it.lowercase() !in PARTICLES }.ifEmpty { words }
    return when (chosen.size) {
        0 -> name.replace(NOT_LETTERS_OR_DIGITS, "").take(2).ifEmpty { "?" }
        1 -> chosen[0].take(2)
        else -> "${chosen[0][0]}${chosen[1][0]}"
    }.uppercase()
}

/** Where to look for the logo, best first. After the last one comes the monogram. */
fun logoCandidates(publication: Publication): List<String> = listOfNotNull(
    publication.logoUrl,
    resolveUrl("/apple-touch-icon.png", originOf(publication.siteUrl)),
    resolveUrl("/favicon.ico", originOf(publication.siteUrl)),
).filter { it.startsWith("https://") }.distinct()

/** Which Cover colour a Publication has, from 1 to [COVER_COLOURS]: the same one as in the PWA. */
fun coverIndexFor(publicationId: String): Int = (fnv1a(publicationId).toLong(16) % COVER_COLOURS).toInt() + 1

/** The photo of an Item, or null when it gets a Cover: its Publication's colour and monogram. */
fun pictureFor(thumbnailUrl: String?): String? = thumbnailUrl?.takeIf { it.startsWith("http") }?.let {
    // The BBC's Feed names a copy 240 pixels wide, a blur across a phone. The same address has larger ones.
    if (it.startsWith(BBC_SMALL)) it.replaceFirst("/240/", "/800/") else it
}

private const val BBC_SMALL = "https://ichef.bbci.co.uk/ace/standard/240/"

/**
 * Where to get [url] in a size for a phone, from a publisher whose server makes one. The Independent links
 * the photographer's original, 2 to 4 MB, and the BBC some of up to 3840 pixels.
 */
fun lighterPicture(url: String): String = when {
    url.startsWith("https://static.independent.co.uk/") && '?' !in url -> "$url?width=1200&auto=webp"
    else -> BBC_WIDTH.find(url)?.takeIf { it.groupValues[2].toInt() > 1024 }?.let { url.replaceRange(it.range, "${it.groupValues[1]}1024/") } ?: url
}

private val BBC_WIDTH = Regex("^(https://ichef\\.bbci\\.co\\.uk/ace/standard/)(\\d{1,5})/")
