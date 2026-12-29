package com.galaxyrio.gracelauncher.feed.data

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.URL
import java.time.Instant

class FeedCodecTest {
    private val base = "https://example.org/news/feed.xml"

    @Test fun picturesOnlyDiscloseThePublisherOriginToItsOwnHosts() {
        val article = "https://example.org/private/story?token=secret#title"
        assertEquals("https://example.org/", pictureReferrer(article, URL("https://cdn.example.org/cover")))
        assertEquals("https://example.org/", pictureReferrer(article, URL("https://example.org/cover")))
        assertNull(pictureReferrer(article, URL("https://otherexample.org/cover")))
        assertNull(pictureReferrer(article, URL("https://example.org.other.com/cover")))
        assertNull(pictureReferrer(article, URL("http://cdn.example.org/cover")))
    }

    @Test fun sspaiStyleRssAndNamespacedAuthorUseTheItemByline() {
        val rss = """
            <rss version="2.0" xmlns:dc="http://purl.org/dc/elements/1.1/">
              <channel><title>少数派</title><link>https://sspai.com</link>
                <item><link>https://sspai.com/post/121442</link>
                  <description><![CDATA[摘要 📰<a href="https://sspai.com/post/121442">查看全文</a>]]></description>
                  <author><![CDATA[玉树芝兰]]></author>
                </item>
                <item><link>https://sspai.com/post/2</link><dc:creator>作者二</dc:creator></item>
              </channel>
            </rss>"""
        val snapshot = FeedCodec.parse(rss.toByteArray(), "https://sspai.com/feed")
        assertNull(snapshot.source.iconUrl)
        assertEquals("https://sspai.com", snapshot.source.siteUrl)
        assertEquals(listOf("玉树芝兰", "作者二"), snapshot.articles.map { it.author })
        val first = snapshot.articles.first()
        val link = JSONArray(first.links).getJSONObject(0)
        assertEquals(first.link, link.getString("url"))
        assertEquals("查看全文", first.body.substring(link.getInt("start"), link.getInt("end")))
    }

    @Test fun linkOffsetsAccountForNormalizationNestedTagsAndInlineImages() {
        val content = FeedCodec.content(
            """<p> 😀 &amp; <a href="/one"> 细<b>节</b> </a>。</p><img src="/figure">
               <p><a href="./two">细节</a> <a href="javascript:alert(1)">unsafe</a></p>
               <p><a href="http://example.org/other">Word  <em>two</em></a></p>""",
            base, "https://example.org/cover",
        )
        // The anchor's trailing space separates the rendered words but is outside the link range.
        assertEquals("😀 & 细节 。\n\n细节 unsafe\n\nWord two", content.text)
        assertEquals(1, content.images.single().position)
        val links = JSONArray(content.links)
        assertEquals(3, links.length())
        assertEquals("https://example.org/one", links.getJSONObject(0).getString("url"))
        assertEquals("https://example.org/news/two", links.getJSONObject(1).getString("url"))
        listOf("细节", "细节", "Word two").forEachIndexed { i, label ->
            val entry = links.getJSONObject(i)
            assertEquals(label, content.text.substring(entry.getInt("start"), entry.getInt("end")))
        }
    }

    @Test fun siteIconsPreferDeclaredHttpsAndHaveLocalFallbacks() {
        val page = """<link rel="shortcut icon" href="https://cdn-static.sspai.com/favicon/sspai.ico">
            <link rel="icon" href="https://cdn-static.sspai.com/favicon/sspai.ico">
            <link rel="apple-touch-icon" href="/touch.png">
            <link rel="icon" href="javascript:x"><link rel="icon" href="http://example.org/test">"""
        assertEquals(listOf(
            "https://sspai.com/touch.png", "https://cdn-static.sspai.com/favicon/sspai.ico",
            "https://sspai.com/apple-touch-icon.png", "https://sspai.com/favicon.ico",
        ), FeedCodec.siteIcons(page, "https://sspai.com"))
        assertEquals("https://example.org/", siteHome("https://example.org/private/rss?token=secret", ""))
        assertEquals(10, ByteArrayInputStream(ByteArray(1000)).readLimited(10, prefixOnly = true).size)
    }

    @Test fun rssExtractsOnlySafeLinksAndPlainText() {
        val rss = """
            <rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/">
              <channel><title>News &amp; More</title><image><url>/logo.jpg</url></image>
                <item><guid>item-1</guid><title>First</title><link>story/1</link>
                  <pubDate>Mon, 14 Dec 2026 11:30:00 GMT</pubDate>
                  <description><![CDATA[<p>Hello &amp; welcome</p><p>Second line</p><script>bad()</script>]]></description>
                  <media:thumbnail url="https://cdn.example.org/story.jpg" />
                </item>
                <item><guid>item-1</guid><link>/duplicate</link></item>
                <item><guid>opaque-value</guid></item>
                <item><guid isPermaLink="false">https://example.org/opaque</guid></item>
                <item><title>Reject</title><link>javascript:alert(1)</link></item>
              </channel>
            </rss>
        """.trimIndent()
        val feed = FeedCodec.parse(rss.toByteArray(), base)
        assertEquals("News & More", feed.source.title)
        assertEquals("https://example.org/logo.jpg", feed.source.iconUrl)
        val article = feed.articles.single()
        assertEquals("https://example.org/news/story/1", article.link)
        assertEquals("https://cdn.example.org/story.jpg", article.imageUrl)
        assertEquals("Hello & welcome\n\nSecond line", article.body)
        assertEquals(Instant.parse("2026-12-14T11:30:00Z").toEpochMilli(), article.published)
    }

    @Test fun atomUsesAlternateLinkAndPublishedDate() {
        val xml = """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>订阅</title><author><name>频道作者</name></author>
              <entry><id>urn:123</id><title>新文章</title>
                <author><name>文章作者</name><email>example@example.org</email></author>
                <link rel="self" href="/xml"/>
                <link rel="alternate" href="/article"/>
                <published>2026-12-14T19:30:00+08:00</published>
                <content type="html">&lt;b&gt;内容&lt;/b&gt;</content>
              </entry>
            </feed>"""
        val item = FeedCodec.parse(xml.toByteArray(), base).articles.single()
        assertEquals("urn:123", item.externalId)
        assertEquals("文章作者", item.author)
        assertEquals("https://example.org/article", item.link)
        assertEquals("内容", item.body)
        assertEquals(Instant.parse("2026-12-14T11:30:00Z").toEpochMilli(), item.published)
    }

    @Test fun prefixedAtomInheritsAuthorAndIncludesBodyLinks() {
        val xml = """
            <atom:feed xmlns:atom="http://www.w3.org/2005/Atom">
              <atom:author><atom:name>频道作者</atom:name></atom:author>
              <atom:entry><atom:link href="/post/1"/>
                <atom:content type="html"><![CDATA[<p>见<a href="2">下篇</a></p>]]></atom:content>
              </atom:entry>
            </atom:feed>"""
        val entry = FeedCodec.parse(xml.toByteArray(), base).articles.single()
        assertEquals("频道作者", entry.author)
        assertEquals("见下篇", entry.body)
        assertEquals("https://example.org/post/2", JSONArray(entry.links).getJSONObject(0).getString("url"))
    }

    @Test fun bodyImagesSkipTrackersAndRepeatCovers() {
        val xml = """
            <rss><channel><title>Pictures</title><item>
            <link>https://example.org/blog/entry</link>
            <description><![CDATA[
            <img src="/pixel.gif"><img src="/tiny" width="1"><img src="/hidden" style="display: none">
            <img src="data:image/png,zzz"><img src="http://insecure.example/a.png">
            <img src="hero.jpg"><p>First paragraph</p>
            <img src="hero.jpg#again"><img data-src="//cdn.example.org/b.jpg">
            <p>Second paragraph</p><img src="/footer.png">
            ]]></description></item></channel></rss>"""
        val article = FeedCodec.parse(xml.toByteArray(), base).articles.single()
        assertEquals("https://example.org/blog/hero.jpg", article.imageUrl)
        assertEquals("First paragraph\n\nSecond paragraph", article.body)
        assertEquals(listOf(
            InlineImage(1, "https://cdn.example.org/b.jpg"),
            InlineImage(2, "https://example.org/footer.png"),
        ), article.images)
    }

    @Test fun explicitCoverWinsAndInlineCacheIsBounded() {
        val html = "<img src='/cover.jpg'>" + (1..8).joinToString("") { "<img src='/image-$it.jpg'>" }
        val content = FeedCodec.content(html, base, "https://example.org/cover.jpg")
        assertEquals("https://example.org/cover.jpg", content.cover)
        assertEquals(4, content.images.size)
        assertEquals(InlineImage(0, "https://example.org/image-4.jpg"), content.images.last())
    }

    @Test fun opmlNestedFoldersRoundTripWithoutDuplicates() {
        val opml = FeedCodec.exportSubscriptions(listOf(
            FeedSubscription(1, "A&B \"频道\"", "$base?a=1&b=2"),
            FeedSubscription(2, "Duplicate", "$base?a=1&b=2"),
        ))
        val grouped = opml.replace("<body>", "<body><outline text=\"Folder\">")
            .replace("</body>", "</outline></body>")
        assertTrue(opml.contains("xmlUrl="))
        val source = FeedCodec.importSubscriptions(grouped.toByteArray()).single()
        assertEquals("A&B \"频道\"", source.title)
        assertEquals("$base?a=1&b=2", source.url)
    }

    @Test fun rejectUnsafeOrMalformedInputs() {
        listOf("file:///etc/test", "content://other/file", "http://example.org", "https://a:b@example.org/")
            .forEach { assertNull(webUrl(it)) }
        assertNull(webUrl("intent://example.org", base, httpsOnly = false))
        assertEquals("https://example.org/api/greader.php", apiUrl("https://example.org/", true))
        assertEquals(base, apiUrl(base, false))
        assertThrows(FeedException::class.java) { apiUrl("$base?k=test", false) }
        assertThrows(FeedException::class.java) { FeedCodec.parse("<html/>".toByteArray(), base) }
        assertThrows(FeedException::class.java) { FeedCodec.importSubscriptions("<opml/>".toByteArray()) }
        assertThrows(FeedException::class.java) { ByteArrayInputStream(ByteArray(42)).readLimited(41) }
    }

    @Test fun readerMapsIdsWithoutUsingServerCredentialsInArticleUrls() {
        val subscriptions = """
          {"subscriptions":[
             {"id":"feed/17","url":"https://example.org/rss","title":"FreshRSS"},
             {"id":"feed/https://example.net/atom","title":"Reader"}
          ]}"""
        val stream = """
          {"items":[
              {"origin":{"streamId":"feed/17"},"id":"one","title":"Item 1",
               "alternate":[{"href":"https://example.org/1"}],
               "author":"Reporter",
               "summary":{"content":"<img src='/cover'><a href='/2'><b>Plain</b></a><img src='/figure'>"},
               "published":1234567890},
              {"origin":{"streamId":"feed/https://example.net/atom"},"id":"two","title":"Item 2",
               "canonical":[{"href":"https://example.net/2"}]},
              {"origin":{"streamId":"feed/17"},"alternate":[{"href":"https://user:password@example.org/"}]}
          ]}"""
        val snapshots = FeedReader.parseReader(subscriptions, stream)
        assertEquals(2, snapshots.size)
        assertEquals("Plain", snapshots.first().articles.single().body)
        assertEquals("Reporter", snapshots.first().articles.single().author)
        assertEquals("https://example.org/2", JSONArray(snapshots.first().articles.single().links)
            .getJSONObject(0).getString("url"))
        assertEquals("https://example.org/cover", snapshots.first().articles.single().imageUrl)
        assertEquals(InlineImage(1, "https://example.org/figure"), snapshots.first().articles.single().images.single())
        assertEquals(1234567890000L, snapshots.first().articles.single().published)
        assertEquals("https://example.net/2", snapshots.last().articles.single().link)
    }
}
