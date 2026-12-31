package dev.nocfer.edicola

import androidx.room.Room
import dev.nocfer.edicola.data.EdicolaDatabase
import dev.nocfer.edicola.data.Fetcher
import dev.nocfer.edicola.data.Store
import dev.nocfer.edicola.data.runSync
import dev.nocfer.edicola.domain.Retention
import dev.nocfer.edicola.domain.parseCatalog
import dev.nocfer.edicola.domain.parseHtml
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * One real Sync of the whole Catalog, against the Article rates in `test/qa-baseline.json`. Skipped
 * unless EDICOLA_LIVE names a folder, which gets the report and every Original that was fetched:
 *
 *     EDICOLA_LIVE=/some/folder ./gradlew :app:testDebugUnitTest --tests '*LiveCatalogTest' --rerun
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class LiveCatalogTest {
    @Test fun syncTheCatalog() = runBlocking {
        val folder = System.getenv("EDICOLA_LIVE")
        assumeTrue(folder != null)
        val pages = File(folder!!, "pages").apply { mkdirs() }
        val report = File(folder, "report.txt").printWriter()

        /** What happened to each address, the last try last. */
        val log = ConcurrentHashMap<String, String>()
        val recorder = Interceptor { chain ->
            val url = chain.request().url.toString()
            fun note(what: String) = log.merge(url, what) { before, now -> "$before, $now" }
            try {
                chain.proceed(chain.request()).also { response ->
                    note("${response.code} ${response.protocol}")
                    if ("html" in response.header("Content-Type").orEmpty() && response.isSuccessful) {
                        val name = "%08x".format(url.hashCode())
                        File(pages, "$name.url").writeText(response.request.url.toString())
                        File(pages, "$name.html").writeText(response.peekBody(10_000_000).string())
                    }
                }
            } catch (e: IOException) {
                note("${e.javaClass.simpleName}: ${e.message}")
                throw e
            }
        }
        val fetcher = Fetcher(OkHttpClient.Builder().addInterceptor(recorder).build())

        val catalog = parseCatalog(File("../../data/catalog.json").readText())
        val context = RuntimeEnvironment.getApplication()
        val database = Room.inMemoryDatabaseBuilder(context, EdicolaDatabase::class.java).build()
        val store = Store(database, File(context.filesDir, "images"), catalog)
        store.publications.first().forEach { store.setEnabled(it, true) }
        val started = System.nanoTime()
        report.println(runSync(store, fetcher, Retention()))
        report.println("${(System.nanoTime() - started) / 1_000_000_000} seconds")

        val baseline = Json.parseToJsonElement(File("../../test/qa-baseline.json").readText()).jsonObject
        for (publication in store.enabledPublications()) {
            val tried = store.itemsOf(publication.id).filter { it.hasArticle || it.summaryOnly }
            val ok = tried.filter { it.hasArticle }
            val fromFeed = ok.count { !log.containsKey(it.link) }
            val expected = baseline[publication.id]?.jsonObject?.get("articleRate")
            val unchanged = runCatching { fetcher.text(publication.feedUrl, publication.etag, publication.lastModified).text == null }
            report.println(
                "\n${publication.id}: ${ok.size}/${tried.size} (baseline $expected), $fromFeed from the Feed, " +
                    "feed ${publication.lastError ?: "ok"} [${log[publication.feedUrl]}], 304 now: ${unchanged.getOrNull()}",
            )
            for (item in tried - ok.toSet()) report.println("  ${item.failure} [${log[item.link]}] ${item.link}")
            for (item in ok) {
                val html = store.article(item.id).first()!!.html
                runCatching { assertNothingLost(html) }.onFailure { report.println("  BLOCKS ${item.link}: ${it.message?.take(300)}") }
                val body = parseHtml(html).body()
                val plain = body.select("img[src^=http:]").size to body.select("a[href^=http:]").size
                if (plain != 0 to 0) report.println("  http images and links: $plain ${item.link}")
            }
        }
        report.println("\nEvery address that failed")
        for ((url, what) in log) if (!Regex("[23]\\d\\d \\S+$").containsMatchIn(what)) report.println("  $what $url")
        report.close()
        database.close()
    }
}
