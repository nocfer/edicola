package dev.nocfer.edicola

import dev.nocfer.edicola.data.FetchException
import dev.nocfer.edicola.data.Fetcher
import dev.nocfer.edicola.data.findFeeds
import dev.nocfer.edicola.data.normalizeFeedInput
import dev.nocfer.edicola.domain.Failure
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

class FetcherTest {
    private val server = MockWebServer()
    private val fetcher = Fetcher()

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    private val url get() = server.url("/feed").toString()

    private fun answer(body: String = "", code: Int = 200, vararg headers: Pair<String, String>) = server.enqueue(
        MockResponse.Builder().code(code).body(body).apply { headers.forEach { addHeader(it.first, it.second) } }.build(),
    )

    private fun answer(bytes: ByteArray, type: String) =
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).addHeader("Content-Type", type).build())

    private fun failure(block: suspend () -> Unit) =
        assertThrows(FetchException::class.java) { runBlocking { block() } }

    @Test fun sendsAnHonestNameAndAsksForCompression() = runBlocking {
        answer("text")
        assertEquals("text", fetcher.text(url).text)
        val headers = server.takeRequest().headers
        assertEquals("Edicola/1.0 (Android news reader)", headers["User-Agent"])
        assertEquals("gzip", headers["Accept-Encoding"])
        assertNull(headers["Cookie"])
    }

    @Test fun noCookieComesBack() = runBlocking {
        answer("one", 200, "Set-Cookie" to "id=1")
        answer("two")
        repeat(2) { fetcher.text(url) }
        server.takeRequest()
        assertNull(server.takeRequest().headers["Cookie"])
    }

    @Test fun followsRedirectsAndSaysWhereItEnded() = runBlocking {
        answer("", 301, "Location" to "/moved")
        answer("text")
        assertEquals(server.url("/moved").toString(), fetcher.text(url).url)
    }

    @Test fun anUnchangedPageHasNoTextAndKeepsItsVersion() = runBlocking {
        answer("text", 200, "ETag" to "\"1\"", "Last-Modified" to "yesterday")
        val first = fetcher.text(url)
        assertEquals("\"1\"" to "yesterday", first.etag to first.lastModified)
        assertNull(server.takeRequest().headers["If-None-Match"])
        answer("", 304)
        val second = fetcher.text(url, first.etag, first.lastModified)
        assertNull(second.text)
        assertEquals("\"1\"" to "yesterday", second.etag to second.lastModified)
        val headers = server.takeRequest().headers
        assertEquals("\"1\"" to "yesterday", headers["If-None-Match"] to headers["If-Modified-Since"])
    }

    @Test fun statusesAndRetries() {
        fun requestsFor(status: Int, expected: Failure): Int {
            val before = server.requestCount
            repeat(2) { answer("", status) }
            val thrown = failure { fetcher.textTwice(url) }
            assertEquals(expected to status, thrown.failure to thrown.status)
            val made = server.requestCount - before
            if (made == 1) runBlocking { runCatching { fetcher.text(url) } }
            return made
        }
        assertEquals(1, requestsFor(404, Failure.NOT_FOUND))
        assertEquals(1, requestsFor(410, Failure.NOT_FOUND))
        assertEquals(1, requestsFor(429, Failure.BLOCKED))
        assertEquals(2, requestsFor(403, Failure.BLOCKED))
        assertEquals(2, requestsFor(500, Failure.BLOCKED))
    }

    @Test fun aSecondTryCanSucceed() = runBlocking {
        answer("", 503)
        answer("text")
        assertEquals("text", fetcher.textTwice(url).text)
    }

    @Test fun offlineIsNotTheSameAsUnreachable() {
        val dead = "http://127.0.0.1:1/"
        assertEquals(Failure.UNREACHABLE, failure { fetcher.text(dead) }.failure)
        assertEquals(Failure.OFFLINE, failure { Fetcher(isOnline = { false }).text(dead) }.failure)
        assertEquals(Failure.INVALID_ADDRESS, failure { fetcher.text("ftp://a.test/") }.failure)
    }

    @Test fun aDeadAddressGivesWayToTheNext() = runBlocking {
        // 127.0.0.1 answers, and nothing listens on the first one.
        val dns = Dns { listOf(InetAddress.getByName("::1"), InetAddress.getByName("127.0.0.1")) }
        val ipv4 = MockWebServer()
        ipv4.start(InetAddress.getByName("127.0.0.1"), 0)
        ipv4.enqueue(MockResponse(body = "text"))
        val client = OkHttpClient.Builder().dns(dns).build()
        assertEquals("text", Fetcher(client).text("http://two-addresses.test:${ipv4.port}/").text)
        ipv4.close()
    }

    @Test fun aBodyThatStopsIsATimeout() {
        server.enqueue(MockResponse.Builder().body("x".repeat(1000)).throttleBody(10, 1, TimeUnit.SECONDS).build())
        val hasty = OkHttpClient.Builder().readTimeout(200, TimeUnit.MILLISECONDS).build()
        assertEquals(Failure.TIMEOUT, failure { Fetcher(hasty).text(url) }.failure)
    }

    @Test fun cancellingStopsTheCall() = runBlocking {
        server.enqueue(MockResponse.Builder().body("x").headersDelay(30, TimeUnit.SECONDS).build())
        val started = System.nanoTime()
        val fetch = async(start = CoroutineStart.UNDISPATCHED) { fetcher.text(url) }
        delay(100)
        fetch.cancelAndJoin()
        assertTrue(System.nanoTime() - started < 5_000_000_000)
    }

    @Test fun imagesHaveALimit() = runBlocking {
        val jpeg = byteArrayOf(-1, -40, -1, -32) + ByteArray(96)
        answer(jpeg, "image/jpeg")
        assertArrayEquals(jpeg, fetcher.image(url, 100))
        answer(jpeg, "image/jpeg")
        assertEquals(Failure.TOO_LARGE, failure { fetcher.image(url, 99) }.failure)
        server.enqueue(MockResponse.Builder().chunkedBody("x".repeat(100_000), 1000).addHeader("Content-Type", "image/png").build())
        assertEquals(Failure.TOO_LARGE, failure { fetcher.image(url, 5000) }.failure)
    }

    @Test fun theBytesSayWhatIsAnImage() = runBlocking {
        val webp = "RIFF\u0000\u0000\u0000\u0000WEBPxx".toByteArray(Charsets.ISO_8859_1)
        answer(webp, "text/plain")
        assertArrayEquals(webp, fetcher.image(url, 100))
        answer("<html>".toByteArray(), "text/html")
        assertEquals(Failure.BLOCKED, failure { fetcher.image(url, 100) }.failure)
    }

    @Test fun charsets() = runBlocking {
        val latin = Charset.forName("windows-1252")
        suspend fun read(bytes: ByteArray, type: String): String? {
            answer(bytes, type)
            return fetcher.text(url).text
        }
        assertEquals("perché", read("perché".toByteArray(), "text/html"))
        assertEquals("perché", read("perché".toByteArray(latin), "text/html; charset=windows-1252"))
        val xml = "<?xml version=\"1.0\" encoding=\"iso-8859-1\"?><a>perché</a>"
        assertEquals(xml, read(xml.toByteArray(latin), "application/rss+xml"))
        val html = "<html><head><meta charset=windows-1252></head>perché"
        assertEquals(html, read(html.toByteArray(latin), "text/html"))
        assertEquals("<meta charset=nonsense>è", read("<meta charset=nonsense>è".toByteArray(), "text/html"))
        assertEquals("è", read(byteArrayOf(-1, -2) + "è".toByteArray(Charsets.UTF_16LE), "text/html; charset=utf-8")!!.trimStart('\uFEFF'))
    }

    // ---- Adding by address ----

    private fun feed(name: String) = Answer(fixture("feeds/$name"))

    @Test fun anAddressThatIsAFeedNeedsOneRequest() = runBlocking {
        val bbc = "https://feeds.bbci.co.uk/news/rss.xml"
        val web = FakeWeb(mapOf(bbc to feed("rss2-media-thumbnail-bbc-news.xml")))
        val found = findFeeds(bbc, web.fetcher).single()
        assertEquals(bbc, found.feedUrl)
        assertEquals("BBC News", found.title)
        assertTrue(found.truncated && found.itemCount == 4)
        assertEquals(listOf(bbc), web.asked)
        val json = "https://www.jsonfeed.org/feed.json"
        assertTrue(!findFeeds(json, FakeWeb(mapOf(json to feed("jsonfeed-v1-jsonfeed-org.json"))).fetcher).single().truncated)
    }

    @Test fun aSiteLeadsToTheFeedsItNames() = runBlocking {
        val site = "https://wordpress.org/news/"
        val web = FakeWeb(
            mapOf(
                site to feed("html-alternate-links-wordpress-news.html"),
                "${site}feed/" to feed("rss2-content-encoded-wordpress-news.xml"),
            ),
        )
        assertEquals(listOf("${site}feed/"), findFeeds("wordpress.org/news/", web.fetcher).map { it.feedUrl })
        assertEquals(site, web.asked.first())
        assertTrue(web.asked.none { "oembed" in it })
    }

    @Test fun guessingStopsAtTheFirstFeed() = runBlocking {
        val site = "https://example.com/"
        val web = FakeWeb(
            mapOf(
                site to feed("html-no-alternate-links-example-com.html"),
                "${site}feed" to feed("atom-github-releases-nodejs.xml"),
                "${site}rss" to feed("rdf-rss10-slashdot.xml"),
            ),
        )
        assertEquals(listOf("${site}feed"), findFeeds(site, web.fetcher).map { it.feedUrl })
        assertEquals(listOf(site, "${site}feed"), web.asked)
    }

    @Test fun whyNoFeedWasFound() {
        val site = "https://example.com/"
        assertFails(Failure.NOT_A_FEED) {
            findFeeds(site, FakeWeb(mapOf(site to feed("html-no-alternate-links-example-com.html"))).fetcher)
        }
        assertFails(Failure.NOT_FOUND) { findFeeds("${site}missing", FakeWeb(emptyMap()).fetcher) }
        assertFails(Failure.BLOCKED) { findFeeds(site, FakeWeb(emptyMap(), Answer(status = 403)).fetcher) }
        val web = FakeWeb(emptyMap())
        for (bad in listOf("", "   ", "javascript:alert(1)", "mailto:a@b.test")) {
            assertFails(Failure.INVALID_ADDRESS) { findFeeds(bad, web.fetcher) }
        }
        assertTrue(web.asked.isEmpty())
        assertEquals("https://example.com/", normalizeFeedInput("example.com"))
        assertEquals("https://example.com:8080/x", normalizeFeedInput("example.com:8080/x"))
        assertEquals("https://a.test/feed.xml", normalizeFeedInput("  https://a.test/feed.xml "))
    }
}
