package dev.nocfer.edicola

import dev.nocfer.edicola.data.Fetcher
import dev.nocfer.edicola.data.Item
import dev.nocfer.edicola.data.Publication
import dev.nocfer.edicola.domain.EdicolaException
import dev.nocfer.edicola.domain.Failure
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** The fixtures of the PWA, which are the only ones there are. Gradle runs the tests in `android/app`. */
fun fixture(path: String): String = File("../../test/fixtures/$path").readText()

const val DAY = 24 * 60 * 60 * 1000L
const val HOUR = 60 * 60 * 1000L

fun item(id: String, publishedAt: Long, publicationId: String = "p") = Item(
    id = id, publicationId = publicationId, feedItemId = id, title = "Title $id", link = "https://example.test/$id",
    publishedAt = publishedAt, summaryHtml = "", summaryText = "Summary of $id", thumbnailUrl = null,
    fetchedAt = publishedAt,
)

fun publication(id: String, name: String = id, feedUrl: String = "https://$id.test/rss", siteUrl: String = "https://$id.test") =
    Publication(
        id = id, name = name, country = "IT", language = "it", category = "news", feedUrl = feedUrl, siteUrl = siteUrl,
        enabled = true, custom = true,
    )

fun assertFails(failure: Failure, block: suspend () -> Unit) {
    val thrown = assertThrows(EdicolaException::class.java) { runBlocking { block() } }
    assertEquals(failure, thrown.failure)
}

/** What one address answers. */
class Answer(
    val body: ByteArray = ByteArray(0),
    val status: Int = 200,
    val type: String? = "text/html; charset=utf-8",
    val headers: Map<String, String> = emptyMap(),
) {
    constructor(text: String, headers: Map<String, String> = emptyMap()) : this(text.toByteArray(), headers = headers)
}

fun picture(bytes: Int) = Answer(ByteArray(bytes), type = "image/jpeg")

/** The web, as far as a test needs it: the real [Fetcher] over scripted answers. */
class FakeWeb(var answer: (Request) -> Answer?) {
    constructor(pages: Map<String, Answer>, rest: Answer? = null) : this({ pages[it.url.toString()] ?: rest })

    val requests = CopyOnWriteArrayList<Request>()
    val asked: List<String> get() = requests.map { it.url.toString() }

    val fetcher = Fetcher(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val answer = answer(request) ?: Answer(status = 404)
            if (answer.status == 0) throw IOException("no route")
            Response.Builder().request(request).protocol(Protocol.HTTP_2).code(answer.status).message("")
                .apply { answer.headers.forEach { (name, value) -> header(name, value) } }
                .body(answer.body.toResponseBody(answer.type?.toMediaTypeOrNull())).build()
        }.build(),
        isOnline = { online },
    )
    var online = true
}
