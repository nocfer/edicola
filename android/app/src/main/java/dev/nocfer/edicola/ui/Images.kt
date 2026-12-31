package dev.nocfer.edicola.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import coil3.ImageLoader
import coil3.Uri
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import dev.nocfer.edicola.App
import dev.nocfer.edicola.domain.Identity
import dev.nocfer.edicola.domain.MIB
import dev.nocfer.edicola.domain.MIN_LOGO_PX
import okio.Buffer
import okio.Path.Companion.toOkioPath

private const val MAX_PICTURE_BYTES = 10 * MIB

/** Pictures and logos seen on Today, so that they are still there offline. Android may empty it. */
private const val PICTURE_CACHE_BYTES = 60 * MIB

fun pictureLoader(app: App): ImageLoader = ImageLoader.Builder(app)
    .components {
        add(StoredOrFetched.Factory(app))
        add(SvgDecoder.Factory())
    }
    .diskCache { DiskCache.Builder().directory(app.cacheDir.resolve("pictures").toOkioPath()).maxSizeBytes(PICTURE_CACHE_BYTES).build() }
    .crossfade(MEDIUM)
    .build()

/** A stored image of an Article first, then the cache, then the app's one way to the network (ADR-0001). */
private class StoredOrFetched(
    private val app: App,
    private val url: String,
    private val options: Options,
    private val loader: ImageLoader,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val files = options.fileSystem
        app.store.imageFile(url)?.let {
            return SourceFetchResult(ImageSource(it.toOkioPath(), files), null, DataSource.DISK)
        }
        val cache = loader.diskCache
        cache?.openSnapshot(url)?.let {
            return SourceFetchResult(ImageSource(it.data, files, url, it), null, DataSource.DISK)
        }
        val bytes = app.fetcher.image(url, MAX_PICTURE_BYTES)
        cache?.openEditor(url)?.let { editor ->
            try {
                files.write(editor.data) { write(bytes) }
                editor.commit()
            } catch (_: okio.IOException) {
                // A full disk: the picture still shows.
                editor.abort()
            }
        }
        return SourceFetchResult(ImageSource(Buffer().write(bytes), files), null, DataSource.NETWORK)
    }

    class Factory(private val app: App) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme == "http" || data.scheme == "https") StoredOrFetched(app, data.toString(), options, imageLoader) else null
    }
}

/**
 * The addresses that gave no picture, or a logo too small to use. What they were for shows a Cover
 * or a monogram instead, and they get another chance when the connection comes back.
 */
val brokenPictures = mutableStateSetOf<String>()

/** This address, unless it is known to give nothing. */
@Composable
fun usable(url: String?): String? = url?.takeIf { it !in brokenPictures }

/** A photo that fills [modifier]. If it does not load, [usable] says null from then on. */
@Composable
fun Photo(url: String, modifier: Modifier) = AsyncImage(
    url, contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop,
    onError = { brokenPictures += url },
)

/** A Publication in a circle: the first of its logos that works, or its monogram on its Cover colour. */
@Composable
fun Disc(publication: Identity, size: Dp, modifier: Modifier = Modifier, monogramOn: Color? = null, ink: Color = AccentInk) {
    val logo = publication.logoUrls.firstOrNull { it !in brokenPictures }
    var shown by remember(logo) { mutableStateOf(false) }
    Box(
        modifier.size(size).clip(CircleShape).background(monogramOn ?: palette.covers[publication.coverIndex - 1])
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        if (!shown) Monogram(publication.monogram, size, ink)
        if (logo != null) {
            AsyncImage(
                logo, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().alpha(if (shown) 1f else 0f).background(Color.White),
                onError = { brokenPictures += logo },
                onSuccess = {
                    val image = it.result.image
                    if (minOf(image.width, image.height) < MIN_LOGO_PX) brokenPictures += logo else shown = true
                },
            )
        }
    }
}

/** Part of a drawing, so it does not grow with the reader's text size. */
@Composable
private fun Monogram(text: String, disc: Dp, ink: Color) {
    val size = with(LocalDensity.current) { (disc * .35f).toSp() }
    Text(text, color = ink, maxLines = 1, style = TextStyle(fontSize = size, lineHeight = size, fontWeight = FontWeight.Bold))
}
