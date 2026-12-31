package dev.nocfer.edicola

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.nocfer.edicola.data.shrink
import dev.nocfer.edicola.domain.lighterPicture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShrinkTest {
    private fun png(width: Int, height: Int): ByteArray {
        val random = Random(1)
        val pixels = IntArray(width * height) { 0xFF000000.toInt() or random.nextInt(0xFFFFFF) }
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    @Test fun aHeavyPictureIsMadeForAPhone() {
        val heavy = png(2000, 500)
        val light = shrink(heavy)
        assertTrue("${heavy.size} to ${light.size}", light.size < heavy.size / 2)
        val picture = BitmapFactory.decodeByteArray(light, 0, light.size)
        assertEquals(1440 to 360, picture.width to picture.height)
    }

    @Test fun whatIsSmallOrMovesOrCannotBeReadStaysAsItIs() {
        for (bytes in listOf(png(50, 50), "GIF89a".toByteArray() + ByteArray(200_000), ByteArray(200_000))) assertSame(bytes, shrink(bytes))
    }

    @Test fun aSmallerCopyIsAskedForWhereThereIsOne() {
        val photo = "https://static.independent.co.uk/2026/a.jpg"
        assertEquals("$photo?width=1200&auto=webp", lighterPicture(photo))
        val bbc = "https://ichef.bbci.co.uk/ace/standard"
        assertEquals("$bbc/1024/a.jpg", lighterPicture("$bbc/3840/a.jpg"))
        for (same in listOf("$photo?width=600", "$bbc/800/a.jpg", "https://pub.test/a.jpg")) assertEquals(same, lighterPicture(same))
    }
}
