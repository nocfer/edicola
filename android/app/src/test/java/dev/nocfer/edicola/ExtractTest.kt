package dev.nocfer.edicola

import dev.nocfer.edicola.domain.Block
import dev.nocfer.edicola.domain.Extraction
import dev.nocfer.edicola.domain.Failure
import dev.nocfer.edicola.domain.FeedParseException
import dev.nocfer.edicola.domain.MIN_FEED_BODY_WORDS
import dev.nocfer.edicola.domain.MIN_ORIGINAL_WORDS
import dev.nocfer.edicola.domain.RichText
import dev.nocfer.edicola.domain.Span
import dev.nocfer.edicola.domain.TextStyle
import dev.nocfer.edicola.domain.articleBlocks
import dev.nocfer.edicola.domain.articleFromFeed
import dev.nocfer.edicola.domain.extractArticle
import dev.nocfer.edicola.domain.parseHtml
import dev.nocfer.edicola.domain.parseFeed
import dev.nocfer.edicola.domain.sanitizeSummary
import dev.nocfer.edicola.domain.textOf
import dev.nocfer.edicola.domain.toPlainText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every letter and digit the reader would see in [blocks]. */
fun readableText(blocks: List<Block>): String = blocks.joinToString("") {
    when (it) {
        is Block.Paragraph -> it.text.text
        is Block.Heading -> it.text.text
        is Block.Bullets -> it.items.joinToString("") { item -> readableText(item) }
        is Block.Quote -> readableText(it.blocks)
        is Block.Image -> it.caption?.text.orEmpty()
        is Block.Code -> it.text
        is Block.Table -> it.caption?.text.orEmpty() + it.rows.flatten().joinToString("") { cell -> readableText(cell.blocks) }
        Block.Rule -> ""
    }
}.filter { it.isLetterOrDigit() }

fun picturesIn(blocks: List<Block>): Int = blocks.sumOf {
    when (it) {
        is Block.Image -> 1
        is Block.Quote -> picturesIn(it.blocks)
        is Block.Bullets -> it.items.sumOf(::picturesIn)
        is Block.Table -> it.rows.flatten().sumOf { cell -> picturesIn(cell.blocks) }
        else -> 0
    }
}

/** Compared as sorted letters, because a caption moves to after its picture. */
fun assertNothingLost(html: String) {
    val body = parseHtml(html).body()
    val blocks = articleBlocks(html)
    assertEquals(
        textOf(body).filter { it.isLetterOrDigit() }.toList().sorted(),
        readableText(blocks).toList().sorted(),
    )
    assertEquals(body.select("img[src]").size, picturesIn(blocks))
}

class ExtractTest {
    private val dangerous = Regex(
        "<script|<iframe|<form|<input|<button|<style|<svg|<video|<audio|<object|<embed|javascript:|\\son[a-z]+=|" +
            "\\sclass=|\\sid=|\\sstyle=|\\ssrcset=|\\sdata-[a-z-]+=",
        RegexOption.IGNORE_CASE,
    )

    private fun extract(name: String, url: String) = extractArticle(fixture("articles/$name"), url).also {
        assertFalse(dangerous.containsMatchIn(it.html))
        assertTrue(it.imageUrls.all { image -> image.startsWith("https://") })
        assertNothingLost(it.html)
    }

    private fun prose(extra: String = "", paragraphs: Int = 40) =
        "<!doctype html><html><head><title>Synthetic</title></head><body><article><h1>Synthetic</h1>$extra" +
            (0 until paragraphs).joinToString("") {
                "<p>Paragraph $it carries several ordinary words so that the synthetic article passes the word threshold.</p>"
            } + "</article></body></html>"

    private fun extractProse(extra: String, url: String = "https://example.test/article"): Extraction =
        extractArticle(prose(extra), url).also { assertNull(it.failure) }

    /** The numbers of the PWA's `extractArticle` on the same files. */
    @Test fun sameResultsAsThePwaOnTheFixtures() {
        val expected = listOf(
            "ansa-photogallery-consent-wall.html NO_CONTENT 211 1",
            "bbc-news-long-article.html null 881 4",
            "ilpost-article-with-injected-markup.html null 1827 3",
            "ilsole24ore-category-index.html NO_CONTENT 238 2",
            "thetimes-paywall-teaser.html TOO_SHORT 23 0",
            "wpbeginner-lazy-relative-images.html null 2471 8",
        )
        val addresses = listOf(
            "https://www.ansa.it/sito/photogallery/x.html", "https://www.bbc.com/news/articles/c0e3p1j7n3ro",
            "https://www.ilpost.it/2024/01/23/effetti-psicologia-analcolici/", "https://www.ilsole24ore.com/sez/italia",
            "https://www.thetimes.com/a",
            "https://www.wpbeginner.com/beginners-guide/how-much-does-it-cost-to-build-a-wordpress-website/",
        )
        val actual = expected.zip(addresses) { line, url ->
            val name = line.substringBefore(' ')
            extract(name, url).let { "$name ${it.failure} ${it.wordCount} ${it.imageUrls.size}" }
        }
        assertEquals(expected.joinToString("\n"), actual.joinToString("\n"))
    }

    @Test fun theMenuAndTheLoginNotesAreNotTheArticle() {
        val furniture = "<a href=\"#main-content\">Skip to content</a><ol data-button-nav=\"x\"><li><a href=\"/news\">Sections</a></li></ol>" +
            "<div id=\"success-hint\"><h3>Thank you for registering</h3></div>"
        val html = extractProse(furniture).html
        for (text in listOf("Skip to content", "Sections", "registering")) assertFalse(text, text in html)
    }

    @Test fun titlesAndBylines() {
        val bbc = extract("bbc-news-long-article.html", "https://www.bbc.com/news/articles/c0e3p1j7n3ro")
        assertTrue("Amazon cargo plane" in bbc.title)
        assertEquals("Max Matza", bbc.byline)
        assertTrue(bbc.excerpt.length > 40)
        val times = extract("thetimes-paywall-teaser.html", "https://www.thetimes.com/a")
        assertTrue("Jaguar Land Rover" in times.title)
        assertEquals("Emily Gosden", times.byline)
        assertTrue(times.html.isNotEmpty())
    }

    @Test fun lazyAndRelativeImagesAndLinks() {
        val url = "https://www.wpbeginner.com/beginners-guide/how-much-does-it-cost-to-build-a-wordpress-website/"
        val article = extract("wpbeginner-lazy-relative-images.html", url)
        assertTrue(article.imageUrls.all { it.startsWith("https://www.wpbeginner.com/wp-content/uploads/") })
        assertTrue(article.imageUrls.any { it.endsWith("/how-much-does-it-cost-to-build-a-wordpress-website-og.png") })
        assertFalse("data:image/svg" in article.html || "src=\"/" in article.html || "href=\"#" in article.html)
        assertTrue("href=\"$url#" in article.html)
    }

    @Test fun hostileMarkupIsGoneAndTheProseIsNot() {
        val article = extract(
            "ilpost-article-with-injected-markup.html",
            "https://www.ilpost.it/2024/01/23/effetti-psicologia-analcolici/",
        )
        assertFalse(Regex("__edicolaPwned|pwned|alert\\(|example\\.com").containsMatchIn(article.html))
        assertTrue("gestori di eventi inline che devono sparire" in article.html)
        assertTrue("<a href=\"https://www.ilpost.it/\">Il Post</a>" in article.html)
        assertTrue(article.imageUrls.any { it.endsWith("1706006516-cocktail-analcolico.jpg") })
    }

    @Test fun schemesHiddenInALink() {
        val html = sanitizeSummary(
            "<a href=\"java\tscript:x()\">a</a><a href=\" javascript:x()\">b</a><a href=\"JaVaScRiPt&colon;x()\">c</a>" +
                "<a href=\"data:text/html,x\">d</a><a href=\"intent://x\">e</a>",
        )
        assertEquals("<a>a</a><a>b</a><a>c</a><a>d</a><a>e</a>", html)
    }

    @Test fun veryDeepMarkupDoesNotOverflowTheStack() {
        val deep = "<div>".repeat(50_000) + "x"
        extractArticle("<html><body>$deep", "https://example.test/")
        articleBlocks(deep)
        sanitizeSummary(deep)
        val item = "<item><title>t</title><description>&lt;div&gt;x</description>"
        runCatching { parseFeed("<rss><channel>$item${"<a>".repeat(50_000)}${"</a>".repeat(50_000)}</item></channel></rss>", "https://a.test/") }
            .onFailure { if (it !is FeedParseException) throw it }
    }

    @Test fun aHeadlineSharingAWordIsKept() {
        val html = prose("<p>The inquiry into the harbour reopened on Tuesday.</p>")
            .replace("<title>Synthetic</title>", "<title>Inquiry into the harbour reopens - Section - Site</title>")
        assertNull(extractArticle(html, "https://example.test/harbour").failure)
    }

    @Test fun anEmptyPageHasNoContent() {
        assertEquals(
            Extraction("Empty", null, "", "", 0, emptyList(), Failure.NO_CONTENT),
            extractArticle("<!doctype html><html><head><title>Empty</title></head><body></body></html>", "https://a.test/"),
        )
    }

    @Test fun lengthDecides() {
        val short = extractArticle(prose(paragraphs = 4), "https://example.test/short")
        assertEquals(Failure.TOO_SHORT, short.failure)
        assertTrue(short.wordCount in 1 until MIN_ORIGINAL_WORDS && "Paragraph 0" in short.html)
        val brief = extractArticle(prose(paragraphs = 6), "https://example.test/brief")
        assertTrue(brief.wordCount in MIN_ORIGINAL_WORDS until MIN_FEED_BODY_WORDS)
        assertNull(brief.failure)
    }

    // ---- Images ----

    @Test fun srcsetAlone() {
        val article = extractProse(
            "<figure><img srcset=\"/img/a-480.jpg 480w, /img/a-960.jpg 960w\" alt=\"A\"><figcaption>Cap</figcaption></figure>",
            "https://news.example.test/section/story.html",
        )
        assertEquals(listOf("https://news.example.test/img/a-480.jpg"), article.imageUrls)
        assertTrue("<figcaption>Cap</figcaption>" in article.html)
        val image = articleBlocks(article.html).filterIsInstance<Block.Image>().single()
        assertEquals("A", image.alt)
        assertEquals("Cap", image.caption?.text)
    }

    @Test fun lazySourcesWinAndRepeatsGo() {
        val article = extractProse(
            "<p><img src=\"https://cdn.example.test/blank.gif\" data-lazy-src=\"/photos/one.jpg\" alt=\"one\"></p>" +
                "<p><img src=\"two.jpg\" alt=\"two\"></p>" +
                "<p><img data-original=\"https://cdn.example.test/photos/one.jpg\" alt=\"one again\"></p>",
            "https://cdn.example.test/blog/post/",
        )
        assertEquals(
            listOf("https://cdn.example.test/photos/one.jpg", "https://cdn.example.test/blog/post/two.jpg"),
            article.imageUrls,
        )
        assertFalse("blank.gif" in article.html)
    }

    @Test fun smallInlineImagesStay() {
        val small = "data:image/png;base64," + "A".repeat(200)
        val large = "data:image/png;base64," + "B".repeat(40 * 1024)
        val article = extractProse(
            "<p><img src=\"$small\" alt=\"small\"></p><p><img src=\"$large\" alt=\"large\"></p>" +
                "<p><img src=\"https://cdn.example.test/real.jpg\" alt=\"real\"></p>",
        )
        assertEquals(listOf("https://cdn.example.test/real.jpg"), article.imageUrls)
        assertTrue("src=\"$small\"" in article.html)
        assertFalse("alt=\"large\"" in article.html)
    }

    @Test fun aNamelessLinkAroundAnImageGoes() {
        val nameless = extractProse("<a href=\"https://cdn.test/photo.jpg\"><img src=\"https://cdn.test/photo.jpg\"></a>")
        assertFalse("<a " in nameless.html)
        assertEquals(listOf("https://cdn.test/photo.jpg"), nameless.imageUrls)
        assertTrue(Regex("<img[^>]*alt=\"\"").containsMatchIn(nameless.html))
        val described =
            extractProse("<a href=\"https://example.test/more\"><img src=\"https://cdn.test/p.jpg\" alt=\"A parked car\"></a>")
        assertTrue("href=\"https://example.test/more\"" in described.html && "alt=\"A parked car\"" in described.html)
        val titled = extractProse(
            "<a href=\"https://example.test/more\" title=\"Read more\"><img src=\"https://cdn.test/p.jpg\"></a>",
        )
        assertTrue("href=\"https://example.test/more\"" in titled.html)
    }

    @Test fun oneCopyOfARepeatedImage() {
        val words = List(220) { "word" }.joinToString(" ")
        val grey = "<img src=\"https://cdn.test/grey.png\" aria-label=\"image unavailable\">"
        val repeated = extractArticle(
            "<!doctype html><html><body><article>$grey<p>$words</p>$grey<img src=\"https://cdn.test/real.jpg\">$grey</article>",
            "https://cdn.test/a",
        )
        assertNull(repeated.failure)
        assertEquals(listOf("https://cdn.test/grey.png", "https://cdn.test/real.jpg"), repeated.imageUrls)
        assertEquals(2, picturesIn(articleBlocks(repeated.html)))

        val files = "https://cdn.test/sites/default/files/styles"
        val drupal = extractArticle(
            "<!doctype html><html><body><article><img src=\"$files/1240w_fallback/public/2026/09/photo.jpg\"><p>$words</p>" +
                "<h3>Foto e immagini</h3><img src=\"$files/310w_fallback/public/2026/09/photo.jpg\">" +
                "<img src=\"$files/310w_fallback/public/2026/09/other.jpg\"></article>",
            "https://cdn.test/a",
        )
        assertEquals(
            listOf("$files/1240w_fallback/public/2026/09/photo.jpg", "$files/310w_fallback/public/2026/09/other.jpg"),
            drupal.imageUrls,
        )
    }

    // ---- The Feed's own body ----

    private val body = "<p>${List(260) { "parola" }.joinToString(" ")}</p>"

    private fun fromFeed(html: String) = articleFromFeed(html, "https://feed.test/0", "Item 0").also {
        assertNull(it.failure)
        assertNothingLost(it.html)
    }

    @Test fun aFeedBodyLeftEscapedBecomesTags() {
        val html = fromFeed("&lt;p&gt;${"parola ".repeat(260)}&lt;/p&gt;&lt;p&gt;Chiuso da &lt;strong&gt;LoveFrom&lt;/strong&gt;.&lt;/p&gt;").html
        assertTrue("<strong>LoveFrom</strong>" in html)
        assertFalse(Regex("&lt;/?[a-z]").containsMatchIn(html))
    }

    @Test fun aFeedFooterGoesAndALongEndingStays() {
        val html = fromFeed(
            "$body<p>Chiude qui.[gallery ids=\"285039,285038\"]</p><hr><div>Piccolo prezzo? <a href=\"https://shop.test/x\">Honor " +
                "400</a>, compralo da <a href=\"https://shop.test/go\">Amazon a 130 euro</a>.</div><h2>" +
                "<a href=\"https://feed.test/0\">CLICCA QUI PER CONTINUARE A LEGGERE</a></h2>",
        ).html
        for (gone in listOf("CONTINUARE A LEGGERE", "Honor 400", "<hr>", "[gallery")) assertFalse(gone, gone in html)
        assertTrue("Chiude qui." in html)
        val long = fromFeed("$body<hr><p>${"coda ".repeat(80)}<a href=\"https://feed.test/x\">nota</a></p>").html
        assertTrue("coda" in long && "<hr>" in long)
    }

    // ---- Summaries ----

    @Test fun aSummaryKeepsTextTagsOnly() {
        assertEquals(
            "<p>Hello <em>there</em> <strong>you</strong><br></p><ul><li><a href=\"https://a.test/\">link</a></li>" +
                "<li><a>bad</a></li></ul>Headingcell",
            sanitizeSummary(
                "<div class=\"x\"><p onclick=\"a()\">Hello <em>there</em> <strong>you</strong><br><img src=\"https://a.test/t.jpg\">" +
                    "</p><ul><li><a href=\"https://a.test/\" style=\"color:red\">link</a></li><li>" +
                    "<a href=\"javascript:evil()\">bad</a></li></ul><script>evil()</script><h2>Heading</h2>" +
                    "<table><tr><td>cell</td></tr></table></div>",
            ),
        )
        assertEquals("", sanitizeSummary(""))
    }

    @Test fun plainText() {
        assertEquals(
            "One two three four five six seveneight",
            toPlainText(
                "<p>One&nbsp;two</p>\n<p>three<br>four</p><ul><li>five</li><li>six</li></ul><span>seven</span><b>eight</b>",
            ),
        )
        assertEquals("y", toPlainText("<script>x()</script><p>y</p>"))
    }

    // ---- Blocks ----

    @Test fun inlineStylesAndLinks() {
        val block = articleBlocks("<p> One <strong>two <em>three</em></strong> <a href=\"https://a.test/\">four</a> </p>").single()
        assertEquals(
            Block.Paragraph(
                RichText(
                    "One two three four",
                    listOf(
                        Span(8, 13, TextStyle.ITALIC),
                        Span(4, 13, TextStyle.BOLD),
                        Span(14, 18, TextStyle.LINK, "https://a.test/"),
                    ),
                ),
            ),
            block,
        )
    }

    @Test fun everyKindOfBlock() {
        val html = "loose<h2>Head</h2><ul><li>a<ol><li>b</li></ol></li></ul><blockquote><p>q</p></blockquote><hr>" +
            "<pre>x\n  y</pre><table><tr><th>h</th><td colspan=\"2\">d</td></tr></table>" +
            "<p>before <img src=\"https://a.test/i.jpg\" alt=\"\" width=\"4\" height=\"3\"> after</p>"
        val expected = listOf(
            Block.Paragraph(RichText("loose")),
            Block.Heading(2, RichText("Head")),
            Block.Bullets(
                false,
                listOf(
                    listOf(
                        Block.Paragraph(RichText("a")),
                        Block.Bullets(true, listOf(listOf(Block.Paragraph(RichText("b"))))),
                    ),
                ),
            ),
            Block.Quote(listOf(Block.Paragraph(RichText("q")))),
            Block.Rule,
            Block.Code("x\n  y"),
        )
        val blocks = articleBlocks(html)
        assertEquals(expected, blocks.take(expected.size))
        val row = (blocks[6] as Block.Table).rows.single()
        assertEquals(listOf(true to 1, false to 2), row.map { it.header to it.columns })
        assertEquals(
            listOf(
                Block.Paragraph(RichText("before")),
                Block.Image("https://a.test/i.jpg", "", 4, 3, null),
                Block.Paragraph(RichText("after")),
            ),
            blocks.drop(7),
        )
        assertNothingLost(html)
    }
}
