package dev.nocfer.edicola.data

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Below this there is little to win. */
private const val HEAVY = 150_000

/** The width of a large phone, in pixels. */
private const val WIDEST = 1440

/** A picture for a phone's screen, or [bytes] as they are when they are small, move, or would not get smaller. */
fun shrink(bytes: ByteArray): ByteArray {
    if (bytes.size < HEAVY || isAnimated(bytes)) return bytes
    return try {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (width, height) = info.size.width to info.size.height
            if (width > WIDEST) decoder.setTargetSize(WIDEST, maxOf(1, (height.toLong() * WIDEST / width).toInt()))
        }
        val out = ByteArrayOutputStream()
        picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, out)
        picture.recycle()
        out.toByteArray().takeIf { it.isNotEmpty() && it.size < bytes.size } ?: bytes
    } catch (_: java.io.IOException) {
        // An SVG, or a format Android cannot read.
        bytes
    }
}

private fun isAnimated(bytes: ByteArray): Boolean {
    val start = String(bytes, 0, minOf(bytes.size, 64), Charsets.ISO_8859_1)
    return start.startsWith("GIF8") || (start.startsWith("RIFF") && "ANIM" in start)
}
