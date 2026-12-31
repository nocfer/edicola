package dev.nocfer.edicola

import dev.nocfer.edicola.domain.Feed.Format
import dev.nocfer.edicola.domain.FeedCandidate
import dev.nocfer.edicola.domain.FeedParseException
import dev.nocfer.edicola.domain.FeedParseException.Reason
import dev.nocfer.edicola.domain.discoverFeeds
import dev.nocfer.edicola.domain.parseFeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class FeedTest {
    private fun read(name: String, url: String) = parseFeed(fixture("feeds/$name"), url)

    private fun parse(text: String, url: String = "https://example.test/feed.xml") = parseFeed(text, url)

    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun hasControlChars(text: String) = text.any { it < ' ' && it !in "\t\n\r" }

    @Test fun wordPressHasSummaryAndFullContent() {
        val feed = read("rss2-content-encoded-wordpress-news.xml", "https://wordpress.org/news/feed/")
        assertEquals(Format.RSS2, feed.format)
        assertEquals("WordPress News", feed.title)
        assertEquals("https://wordpress.org/news", feed.siteUrl)
        assertEquals("en-US", feed.language)
        assertEquals(3, feed.items.size)
        val first = feed.items[0]
        assertEquals("WordPress Signs the Open Weights and American AI Leadership Letter", first.title)
        assertEquals("https://wordpress.org/news/2026/08/open-weight/", first.link)
        assertEquals("https://wordpress.org/news/?p=21341", first.id)
        assertEquals(at("2026-08-27T17:00:32Z"), first.publishedAt)
        assertEquals("Mary Hubbard", first.author)
        assertTrue(first.summaryHtml!!.startsWith("We’re proud to announce"))
        assertTrue(first.contentHtml!!.contains("<p class=\"wp-block-paragraph\">"))
        assertTrue(first.contentHtml.length > first.summaryHtml.length)
        assertNull(first.thumbnailUrl)
    }

    @Test fun guardianIsTruncatedWithTheWidestThumbnail() {
        val feed = read("rss2-truncated-media-content-guardian.xml", "https://www.theguardian.com/uk/rss")
        assertEquals("The Guardian", feed.title)
        assertEquals("https://www.theguardian.com/uk", feed.siteUrl)
        assertEquals("en-gb", feed.language)
        assertEquals(4, feed.items.size)
        val first = feed.items[0]
        assertTrue(first.title.startsWith("‘Work hard – nobody cares how good you used to be’"))
        assertEquals(
            "https://www.theguardian.com/fashion/2026/sep/07/work-hard-nobody-cares-how-good-you-used-to-be-paul-smith-" +
                "at-80-on-love-fun-and-his-fabulous-life-in-fashion",
            first.link,
        )
        assertEquals(at("2026-09-07T04:00:23Z"), first.publishedAt)
        assertEquals("Emine Saner", first.author)
        assertTrue(first.summaryHtml!!.startsWith("<p>With the release of his new biography"))
        assertTrue(first.thumbnailUrl!!.startsWith("https://i.guim.co.uk/img/media/") && "width=700" in first.thumbnailUrl)
        assertTrue(feed.items.all { it.contentHtml == null })
    }

    @Test fun bbcHasThumbnailsAndGuidsThatAreNoLinks() {
        val feed = read("rss2-media-thumbnail-bbc-news.xml", "https://feeds.bbci.co.uk/news/rss.xml")
        assertEquals("BBC News", feed.title)
        assertEquals("https://www.bbc.co.uk/news", feed.siteUrl)
        assertEquals(4, feed.items.size)
        val first = feed.items[0]
        assertEquals("Watch: Anti-migrant boat protesters block roads in Portsmouth", first.title)
        assertEquals("https://www.bbc.co.uk/news/videos/cje8lwzjz5lo?at_medium=RSS&at_campaign=rss", first.link)
        assertEquals("https://www.bbc.co.uk/news/videos/cje8lwzjz5lo#0", first.id)
        assertEquals(at("2026-09-07T05:57:30Z"), first.publishedAt)
        assertEquals(
            "https://ichef.bbci.co.uk/ace/standard/240/cpsprodpb/c05a/live/266e03c0-aa91-11f1-b109-879e35c24276.jpg",
            first.thumbnailUrl,
        )
        assertNull(first.contentHtml)
        assertNull(first.author)
        assertTrue(feed.items.all { it.thumbnailUrl != null })
    }

    @Test fun repubblicaHasNoPrologAndAnEmailAuthor() {
        val feed = read("rss2-no-prolog-truncated-repubblica.xml", "https://www.repubblica.it/rss/homepage/rss2.0.xml")
        assertEquals("Repubblica.it", feed.title)
        assertEquals("https://repubblica.it/", feed.siteUrl)
        assertEquals("it-it", feed.language)
        assertEquals(4, feed.items.size)
        val first = feed.items[0]
        assertEquals("Pensione anticipata a 64 anni, con il ricalcolo l’assegno perde il 10%. Le simulazioni", first.title)
        assertEquals("rep-locali:repubblica:425569591", first.id)
        assertEquals("Redazione Repubblica.it", first.author)
        assertEquals(at("2026-09-07T07:49:58Z"), first.publishedAt)
        assertTrue(first.summaryHtml!!.startsWith("La Cgil simula"))
        assertNull(first.contentHtml)
    }

    @Test fun ansaHasAnEmptyChannelLink() {
        val feed = read("rss2-empty-channel-link-ansa.xml", "https://www.ansa.it/sito/ansait_rss.xml")
        assertEquals("Primo piano ANSA - ANSA.it", feed.title)
        assertEquals("https://www.ansa.it", feed.siteUrl)
        assertEquals(3, feed.items.size)
        val first = feed.items[0]
        assertTrue(first.title.startsWith("Venezia, il programma di oggi"))
        assertEquals(at("2026-09-07T07:07:09Z"), first.publishedAt)
        assertEquals(first.link, first.id)
    }

    @Test fun corriereHasItsPictureInTheDescription() {
        val feed = read("rss2-inline-img-description-corriere.xml", "https://xml2.corriereobjects.it/rss/homepage.xml")
        assertEquals("Corriere.it - Homepage", feed.title)
        assertEquals("https://www.corriere.it/", feed.siteUrl)
        assertEquals(3, feed.items.size)
        val first = feed.items[0]
        assertEquals("Codice della strada, ecco cosa cambia e perché non ridurrà il numero delle vittime", first.title)
        assertTrue(Regex("^https://images2\\.corriereobjects\\.it/.*\\.jpg$").matches(first.thumbnailUrl!!))
        assertNull(first.author)
        assertEquals(at("2024-05-13T04:05:06Z"), first.publishedAt)
    }

    @Test fun atomOfGitHub() {
        val feed = read("atom-github-releases-nodejs.xml", "https://github.com/nodejs/node/releases.atom")
        assertEquals(Format.ATOM, feed.format)
        assertEquals("Release notes from node", feed.title)
        assertEquals("https://github.com/nodejs/node/releases", feed.siteUrl)
        assertEquals("en-US", feed.language)
        assertEquals(3, feed.items.size)
        val first = feed.items[0]
        assertEquals("tag:github.com,2008:Repository/27193779/v26.8.1", first.id)
        assertEquals("2026-08-26, Version 26.8.1 (Current), @aduh95", first.title)
        assertEquals("https://github.com/nodejs/node/releases/tag/v26.8.1", first.link)
        assertEquals(at("2026-08-26T22:10:37Z"), first.publishedAt)
        assertEquals("aduh95", first.author)
        assertTrue(first.contentHtml!!.startsWith("<h3>Notable Changes</h3>"))
        assertNull(first.summaryHtml)
        assertEquals("https://avatars.githubusercontent.com/u/14309773?s=60&v=4", first.thumbnailUrl)
        assertEquals("2026-07-29, Version 22.23.2 'Jod' (LTS), @marco-ippolito", feed.items[2].title)
    }

    @Test fun rdfOfSlashdotHasItsItemsOutsideTheChannel() {
        val feed = read("rdf-rss10-slashdot.xml", "https://rss.slashdot.org/Slashdot/slashdotMain")
        assertEquals(Format.RDF, feed.format)
        assertEquals("Slashdot", feed.title)
        assertEquals("https://slashdot.org/", feed.siteUrl)
        assertEquals("en-us", feed.language)
        assertEquals(3, feed.items.size)
        val first = feed.items[0]
        assertEquals("Bitcoin-based Liquid Network Says $320 Million Withdrawn in Hack", first.title)
        assertTrue(first.link!!.startsWith("https://yro.slashdot.org/story/26/09/07/0727220/"))
        assertEquals(at("2026-09-07T07:30:00Z"), first.publishedAt)
        assertEquals("EditorDavid", first.author)
        assertTrue(first.summaryHtml!!.startsWith("Reuters reports:"))
        assertNull(first.contentHtml)
        assertEquals(3, feed.items.distinctBy { it.id }.size)
    }

    @Test fun jsonFeeds() {
        val one = read("jsonfeed-v1-jsonfeed-org.json", "https://www.jsonfeed.org/feed.json")
        assertEquals(Format.JSON, one.format)
        assertEquals("JSON Feed", one.title)
        assertEquals("https://www.jsonfeed.org/", one.siteUrl)
        assertEquals(2, one.items.size)
        assertEquals("http://jsonfeed.micro.blog/2020/08/07/json-feed-version.html", one.items[0].id)
        assertEquals("JSON Feed version 1.1", one.items[0].title)
        assertEquals("https://www.jsonfeed.org/2020/08/07/json-feed-version.html", one.items[0].link)
        assertEquals(at("2020-08-07T16:44:36Z"), one.items[0].publishedAt)
        assertTrue(one.items[0].contentHtml!!.startsWith("<p>We&rsquo;ve updated the"))
        assertNull(one.items[0].summaryHtml)

        val two = read("jsonfeed-v1.1-daring-fireball.json", "https://daringfireball.net/feeds/json")
        assertEquals("Daring Fireball", two.title)
        assertEquals(3, two.items.size)
        assertTrue(two.items[0].link!!.startsWith("https://daringfireball.net/"))
        assertEquals("John Gruber", two.items[0].author)
        assertEquals(at("2026-09-06T20:44:27Z"), two.items[0].publishedAt)
        assertTrue(two.items.all { it.id.isNotEmpty() && it.title.isNotEmpty() && it.link != null })
    }

    @Test fun jsonTextBecomesEscapedParagraphs() {
        val item = parse(
            """{"version":"https://jsonfeed.org/version/1.1","title":"J","home_page_url":"https://j.test/","items":[
            {"id":7,"url":"/one","content_text":"First <para>\n\nSecond","image":"/img.png","summary":"A & B",
            "date_published":"2026-05-04T03:02:01Z"}]}""",
            "https://j.test/feed.json",
        ).items.single()
        assertEquals("7", item.id)
        assertEquals("https://j.test/one", item.link)
        assertEquals("<p>First &lt;para&gt;</p>\n<p>Second</p>", item.contentHtml)
        assertEquals("A &amp; B", item.summaryHtml)
        assertEquals("https://j.test/img.png", item.thumbnailUrl)
    }

    @Test fun aByteOrderMarkAndSpaceBeforeTheRoot() {
        val feed = parse(
            "\uFEFF  \n<rss version=\"2.0\"><channel><title>T</title><link>https://a.test/</link><item><title>x</title>" +
                "<link>https://a.test/x</link></item></channel></rss>",
        )
        assertEquals("T", feed.title)
        assertEquals(1, feed.items.size)
    }

    @Test fun titlesAreDecodedAndLoseTheirTags() {
        val feed = parse(
            "<rss version=\"2.0\"><channel><title>Tom &amp;amp; Jerry &amp;rsquo;s &amp;#8220;show&amp;#8221;</title><item>" +
                "<title>&lt;b&gt;Bold&lt;/b&gt; &amp;eacute;t&amp;eacute;</title><link>https://a.test/x</link></item></channel></rss>",
        )
        assertEquals("Tom & Jerry ’s “show”", feed.title)
        assertEquals("Bold été", feed.items[0].title)
    }

    @Test fun relativeLinks() {
        val feed = parse(
            "<rss version=\"2.0\"><channel><title>T</title><link>/</link><item><title>x</title><link>/posts/1</link>" +
                "<enclosure url=\"img/1.jpg\" type=\"image/jpeg\"/></item></channel></rss>",
            "https://blog.test/feeds/all.xml",
        )
        assertEquals("https://blog.test/", feed.siteUrl)
        assertEquals("https://blog.test/posts/1", feed.items[0].link)
        assertEquals("https://blog.test/posts/img/1.jpg", feed.items[0].thumbnailUrl)
    }

    @Test fun datesInEveryForm() {
        val dates = listOf(
            "<pubDate>Mon, 7 Sep 2026 09:07:09 +0200</pubDate>" to "2026-09-07T07:07:09Z",
            "<pubDate>2026-09-07T07:07:09+02:00</pubDate>" to "2026-09-07T05:07:09Z",
            "<dc:date>2026-09-07T07:07:09Z</dc:date>" to "2026-09-07T07:07:09Z",
            "<pubDate>Mon, 07 Sep 2026 07:07:09 UT</pubDate>" to "2026-09-07T07:07:09Z",
            "<pubDate>Mon, 07 Sep 2026 07:07:09 EDT</pubDate>" to "2026-09-07T11:07:09Z",
            "<pubDate>not a date</pubDate>" to null,
            "<pubDate>Mon, 45 Sep 2026 07:07:09 GMT</pubDate>" to null,
            "" to null,
        )
        val items = dates.withIndex().joinToString("") { (i, date) -> "<item><title>$i</title>${date.first}</item>" }
        val feed = parse(
            "<rss version=\"2.0\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><channel><title>T</title>$items</channel></rss>",
        )
        assertEquals(dates.map { it.second?.let(::at) }, feed.items.map { it.publishedAt })

        val atom = parse(
            "<feed xmlns=\"http://www.w3.org/2005/Atom\"><title>T</title><entry><id>1</id><title>a</title>" +
                "<updated>2026-01-02T03:04:05Z</updated></entry></feed>",
        )
        assertEquals(at("2026-01-02T03:04:05Z"), atom.items[0].publishedAt)
    }

    @Test fun anIdIsTheGuidOrAStableHash() {
        fun idOf(item: String) =
            parse("<rss version=\"2.0\"><channel><title>T</title><item>$item</item></channel></rss>").items[0].id
        val same = idOf("<title>Same</title><link>https://a.test/x</link>")
        assertEquals(same, idOf("<title>Same</title><link>https://a.test/x</link>"))
        assertNotEquals(same, idOf("<title>Other</title><link>https://a.test/x</link>"))
        assertTrue(Regex("h:[0-9a-f]{8}").matches(same))
        assertEquals("abc-123", idOf("<guid isPermaLink=\"false\">abc-123</guid><title>x</title>"))
    }

    @Test fun atomContentOfEveryType() {
        val item = parse(
            "<feed xmlns=\"http://www.w3.org/2005/Atom\"><title>T</title><link href=\"https://a.test/\"/>" +
                "<entry><id>1</id><title>x</title><link rel=\"alternate\" href=\"/p/1\"/>" +
                "<link rel=\"enclosure\" type=\"image/png\" href=\"/i.png\"/><content type=\"xhtml\">" +
                "<div xmlns=\"http://www.w3.org/1999/xhtml\"><p>Hi <em>there</em></p></div></content>" +
                "<summary type=\"text\">a &lt; b</summary></entry></feed>",
            "https://a.test/atom.xml",
        ).items.single()
        assertEquals("https://a.test/p/1", item.link)
        assertEquals("https://a.test/i.png", item.thumbnailUrl)
        assertTrue(Regex("<p[^>]*>Hi <em>there</em></p>").matches(item.contentHtml!!))
        assertEquals("a &lt; b", item.summaryHtml)
    }

    @Test fun bareAmpersandsLoseNoItem() {
        val text = fixture("feeds/rss2-malformed-unescaped-ampersand-bbc-news.xml")
        assertTrue(Regex("<link>[^<]*[^&;]&at_campaign").containsMatchIn(text))
        val feed = parse(text, "https://feeds.bbci.co.uk/news/rss.xml")
        assertEquals(4, feed.items.size)
        assertEquals("https://www.bbc.co.uk/news/videos/cje8lwzjz5lo?at_medium=RSS&at_campaign=rss", feed.items[0].link)
        assertNotNull(feed.items[0].thumbnailUrl)
    }

    @Test fun controlCharactersLoseNoItem() {
        val text = fixture("feeds/rss2-malformed-control-characters-repubblica.xml")
        assertTrue(hasControlChars(text))
        val feed = parse(text, "https://www.repubblica.it/rss/homepage/rss2.0.xml")
        assertEquals(4, feed.items.size)
        assertTrue(feed.items[0].summaryHtml!!.startsWith("La Cgil simula la proposta"))
        assertFalse(hasControlChars(feed.items[0].summaryHtml!!))
    }

    @Test fun namespacesNobodyDeclared() {
        val item = parse(
            "<rss version=\"2.0\"><channel><title>T</title><item><title>x</title><content:encoded>&lt;p&gt;full&lt;/p&gt;" +
                "</content:encoded><media:thumbnail url=\"https://a.test/t.jpg\"/></item></channel></rss>",
        ).items.single()
        assertEquals("<p>full</p>", item.contentHtml)
        assertEquals("https://a.test/t.jpg", item.thumbnailUrl)
    }

    @Test fun whatIsNoFeedSaysWhy() {
        val cases = listOf(
            "" to Reason.EMPTY,
            "   \n" to Reason.EMPTY,
            "hello world" to Reason.UNKNOWN_FORMAT,
            "<!doctype html><html><head><title>x</title></head><body></body></html>" to Reason.UNKNOWN_ROOT,
            "<opml version=\"2.0\"><body/></opml>" to Reason.UNKNOWN_ROOT,
            "<rss version=\"2.0\"><channel><title>T</title><item><title>broken</channel></rss>" to Reason.MALFORMED_XML,
            "{ not json" to Reason.MALFORMED_JSON,
            "{\"hello\": \"world\"}" to Reason.NOT_A_FEED,
        )
        for ((text, reason) in cases) {
            assertEquals(text, reason, assertThrows(FeedParseException::class.java) { parse(text) }.reason)
        }
    }

    // ---- Discovery ----

    private fun discover(name: String, url: String) = discoverFeeds(fixture("feeds/$name"), url)

    @Test fun discoversTheFeedsAPageNames() {
        assertEquals(
            listOf(
                FeedCandidate("https://wordpress.org/news/feed/", "WordPress News » Feed", false),
                FeedCandidate("https://wordpress.org/news/comments/feed/", "WordPress News » Comments Feed", false),
                FeedCandidate("https://wordpress.org/news/feed/podcast", "Podcast RSS feed", false),
            ),
            discover("html-alternate-links-wordpress-news.html", "https://wordpress.org/news/"),
        )
        assertEquals(
            listOf("https://www.smashingmagazine.com/feed/"),
            discover("html-alternate-links-unquoted-smashing-magazine.html", "https://www.smashingmagazine.com/").map { it.url },
        )
    }

    @Test fun guessesWhenAPageNamesNone() {
        val found = discover("html-no-alternate-links-example-com.html", "https://example.com/some/deep/page.html?x=1")
        assertEquals(
            listOf("feed", "rss", "feed.xml", "atom.xml", "index.xml", "rss.xml").map { "https://example.com/$it" },
            found.map { it.url },
        )
        assertTrue(found.all { it.guess && it.title == null })
    }

    @Test fun discoveryResolvesAndDropsRepeats() {
        val found = discoverFeeds(
            """<!doctype html><html><head>
            <link rel="ALTERNATE" type="application/atom+xml" href="/atom.xml" title="Atom">
            <link rel="alternate" type="application/rss+xml" href="feed/">
            <link rel="alternate" type="application/rss+xml" href="https://site.test/some/feed/">
            <link rel="alternate" type="application/feed+json" href="/feed.json">
            <link rel="alternate" type="application/json" href="/api/pages/1">
            <link rel="alternate stylesheet" type="text/css" href="/alt.css">
            <link rel="alternate" hreflang="it" href="/it/">
            <link rel="stylesheet" href="/main.css"></head><body></body></html>""",
            "https://site.test/some/page",
        )
        assertEquals(
            listOf("https://site.test/atom.xml", "https://site.test/some/feed/", "https://site.test/feed.json"),
            found.map { it.url },
        )
        val based = discoverFeeds(
            "<html><head><base href=\"https://cdn.test/root/\"><link rel=\"alternate\" type=\"application/rss+xml\" href=\"rss\">",
            "https://site.test/",
        )
        assertEquals("https://cdn.test/root/rss", based[0].url)
    }
}
