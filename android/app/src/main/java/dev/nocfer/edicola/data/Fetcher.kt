package dev.nocfer.edicola.data

import dev.nocfer.edicola.domain.EdicolaException
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.FeedCandidate
import dev.nocfer.edicola.domain.FeedParseException
import dev.nocfer.edicola.domain.discoverFeeds
import dev.nocfer.edicola.domain.lighterPicture
import dev.nocfer.edicola.domain.parseFeed
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

private const val MAX_TEXT_BYTES = 10L * 1024 * 1024
private const val TOO_MANY_REQUESTS = 429

/** [status] is the site's answer, or null when there was none. */
class FetchException(failure: Failure, val url: String, val status: Int? = null, cause: Throwable? = null) :
    EdicolaException(failure, "$failure ${status ?: cause ?: ""} $url", cause)

/** [text] is null when the site says that nothing changed since the version that was asked about. */
class Page(val text: String?, val url: String, val etag: String?, val lastModified: String?)

/**
 * The one way to a Feed, an Original or an image (ADR-0001). It asks the site itself, with no Proxy
 * between, because no CORS rule holds here. The names are looked up by the system, so a Private DNS
 * the reader chose stays in charge, and OkHttp goes on to the next address when one is dead.
 */
class Fetcher(client: OkHttpClient = OkHttpClient(), private val isOnline: () -> Boolean = { true }) {
    // For the whole of a call, so a body that stops halfway is a timeout too.
    private val client = client.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()

    /** With [etag] or [lastModified] it asks only for what is new since then. */
    suspend fun text(url: String, etag: String? = null, lastModified: String? = null): Page =
        fetch(url, { etag?.let { header("If-None-Match", it) }; lastModified?.let { header("If-Modified-Since", it) } }) {
            val unchanged = it.code == 304
            Page(
                text = if (unchanged) null else decode(it.readAtMost(MAX_TEXT_BYTES), it.body.contentType()?.charset()),
                url = it.request.url.toString(),
                etag = it.header("ETag") ?: etag.takeIf { _ -> unchanged },
                lastModified = it.header("Last-Modified") ?: lastModified.takeIf { _ -> unchanged },
            )
        }

    /** Tries again once, unless the answer would be the same. */
    suspend fun textTwice(url: String, etag: String? = null, lastModified: String? = null): Page = try {
        text(url, etag, lastModified)
    } catch (e: FetchException) {
        val final = e.failure == Failure.NOT_FOUND || e.failure == Failure.TOO_LARGE || e.status == TOO_MANY_REQUESTS
        if (final) throw e
        text(url, etag, lastModified)
    }

    /** An image of at most [maxBytes]. What it is comes from its bytes, because servers get the type wrong. */
    suspend fun image(url: String, maxBytes: Long): ByteArray = fetch(lighterPicture(url)) {
        val bytes = it.readAtMost(maxBytes)
        val declared = it.body.contentType()?.type == "image"
        if (!declared && !looksLikeImage(bytes)) throw FetchException(Failure.BLOCKED, url, it.code)
        bytes
    }

    private suspend fun <T> fetch(url: String, headers: Request.Builder.() -> Unit = {}, read: (Response) -> T): T {
        val address = url.toHttpUrlOrNull() ?: throw FetchException(Failure.INVALID_ADDRESS, url)
        val call = client.newCall(Request.Builder().url(address).header("User-Agent", USER_AGENT).apply(headers).build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(failure(url, e))

                override fun onResponse(call: Call, response: Response) = continuation.resumeWith(
                    runCatching {
                        response.use {
                            when {
                                it.isSuccessful || it.code == 304 -> read(it)
                                it.code == 404 || it.code == 410 -> throw FetchException(Failure.NOT_FOUND, url, it.code)
                                else -> throw FetchException(Failure.BLOCKED, url, it.code)
                            }
                        }
                    }.recoverCatching { throw if (it is IOException) failure(url, it) else it },
                )
            })
        }
    }

    private fun failure(url: String, cause: IOException) = FetchException(
        when {
            !isOnline() -> Failure.OFFLINE
            cause is InterruptedIOException -> Failure.TIMEOUT
            else -> Failure.UNREACHABLE
        },
        url,
        cause = cause,
    )

    private fun Response.readAtMost(maxBytes: Long): ByteArray {
        val tooLarge = { FetchException(Failure.TOO_LARGE, request.url.toString(), code) }
        if (body.contentLength() > maxBytes) throw tooLarge()
        val buffer = Buffer()
        val source = body.source()
        while (source.read(buffer, 8192) != -1L) if (buffer.size > maxBytes) throw tooLarge()
        return buffer.readByteArray()
    }

    private companion object {
        /** Says what it is, and nothing about who reads (ADR-0004, ADR-0009). */
        const val USER_AGENT = "Edicola/1.0 (Android news reader)"
    }
}

private val DECLARED_CHARSET = Regex("(?:charset|encoding)\\s*=\\s*[\"']?([A-Za-z0-9_:.-]+)", RegexOption.IGNORE_CASE)

/** A byte order mark, then the header, then what the document says about itself, then UTF-8. */
internal fun decode(bytes: ByteArray, declared: Charset?): String {
    fun startsWith(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
    val charset = when {
        startsWith(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8
        startsWith(0xFE, 0xFF) -> Charsets.UTF_16BE
        startsWith(0xFF, 0xFE) -> Charsets.UTF_16LE
        declared != null -> declared
        else -> {
            val head = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
            val name = DECLARED_CHARSET.find(head)?.groupValues?.get(1)
            // It was readable as ASCII so far, which UTF-16 is not.
            name?.let { runCatching { Charset.forName(it) }.getOrNull() }?.takeUnless { it.name().startsWith("UTF-16") }
                ?: Charsets.UTF_8
        }
    }
    return String(bytes, charset)
}

private val IMAGE_SIGNATURES = listOf("FFD8FF", "89504E470D0A1A0A", "47494638", "424D")

private fun looksLikeImage(bytes: ByteArray): Boolean {
    val head = bytes.take(12).joinToString("") { "%02X".format(it) }
    // WEBP is "RIFF", four bytes of size, "WEBP". AVIF has "ftypavif" from the fifth byte.
    return IMAGE_SIGNATURES.any(head::startsWith) || (head.startsWith("52494646") && head.endsWith("57454250")) ||
        head.endsWith("6674797061766966")
}

// ---- Adding a Publication by its address ----

data class FeedFinding(
    val feedUrl: String,
    val title: String,
    val siteUrl: String?,
    val description: String?,
    /** As the Feed says it: `guessOrigin` makes a Nation and a language of it. */
    val language: String?,
    val itemCount: Int,
    /** No Item has its full content. */
    val truncated: Boolean,
)

private const val MAX_FINDINGS = 4
private const val MAX_PROBES = 6
private val HAS_SCHEME = Regex("^[a-z][a-z0-9+.-]*:", RegexOption.IGNORE_CASE)

/** What a reader types or pastes, as an address: a bare domain gets https. */
fun normalizeFeedInput(input: String): String {
    val text = input.trim()
    // A port looks like a scheme: `example.com:8080`.
    val address = if (HAS_SCHEME.containsMatchIn(text) && !text.substringAfter(':').take(1).all(Char::isDigit)) text else "https://$text"
    return address.toHttpUrlOrNull()?.takeIf { text.isNotEmpty() }?.toString()
        ?: throw EdicolaException(Failure.INVALID_ADDRESS, "Not a web address: $text")
}

/**
 * The Feeds behind an address, which may be a Feed or a site's page. Throws an [EdicolaException]
 * with the fetcher's failure, or with [Failure.NOT_A_FEED] when all was read and nothing was a Feed.
 */
suspend fun findFeeds(input: String, fetcher: Fetcher): List<FeedFinding> {
    val target = normalizeFeedInput(input)
    val page = fetcher.text(target)
    readFeed(page)?.let { return listOf(it.copy(feedUrl = target)) }

    val findings = ArrayList<FeedFinding>()
    val candidates = discoverFeeds(page.text.orEmpty(), page.url).filter { it.url != page.url && it.url != target }
    for (candidate: FeedCandidate in candidates.take(MAX_PROBES)) {
        // Of the usual places, the first that answers is enough.
        if (findings.size >= if (candidate.guess) 1 else MAX_FINDINGS) break
        try {
            readFeed(fetcher.text(candidate.url))?.let { findings += it.copy(feedUrl = candidate.url) }
        } catch (_: FetchException) {
            continue
        }
    }
    if (findings.isEmpty()) throw EdicolaException(Failure.NOT_A_FEED, "No Feed at $target")
    return findings
}

private fun readFeed(page: Page): FeedFinding? = try {
    val feed = parseFeed(page.text.orEmpty(), page.url)
    FeedFinding(
        page.url, feed.title, feed.siteUrl, feed.description, feed.language, feed.items.size,
        truncated = feed.items.all { it.contentHtml == null },
    )
} catch (_: FeedParseException) {
    null
}
