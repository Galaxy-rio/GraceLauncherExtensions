package com.galaxyrio.gracelauncher.feed.reader

import com.galaxyrio.gracelauncher.feed.data.FeedArticle
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class ArticleHtmlTest {
    private val style = ArticleStyle(0xff020709.toInt(), 0xffffff, 0xc1c1c1, 0x02cafe, 44f, 80f, 12f, 26f, 18f)
    private val article = FeedArticle(9, "Title", "Source", "Author", "https://publisher.example/post",
        0, "Feed excerpt", "[]")

    @Test fun generatesOnlyEscapedArticleContent() {
        val injection = """</style><script>alert(1)</script><img src="https://evil.invalid" onerror="run()">&'"""
        val source = article.copy(title = injection, author = injection, source = injection)
        val page = articleHtml(source, injection, listOf(
            ArticleBlock.Paragraph(injection, "script", emptyList()),
            ArticleBlock.Picture("https://cdn.example/photo", injection),
        ), style)
        val doc = Jsoup.parse(page.html)
        assertTrue(doc.select("script, iframe, form, object, embed, [onerror]").isEmpty())
        assertEquals(1, doc.select("img").size)
        assertEquals(injection, doc.selectFirst("img")!!.attr("alt"))
        for (selector in listOf("header h1", "header time", ".byline p", "article p")) {
            assertEquals(injection, doc.selectFirst(selector)!!.text())
        }
        assertTrue(doc.selectFirst("meta[http-equiv]")!!.attr("content").contains("default-src 'none'"))
        assertFalse(page.html.contains(article.link))
        assertFalse(page.html.contains(article.body))
    }

    @Test fun picturesAndLinksUseSeparateExactLocalIds() {
        val picture = "https://cdn.example/picture?token=secret"
        val link = "https://article.example/page?search=word&next=2"
        val page = articleHtml(article, "Dec 1", listOf(
            ArticleBlock.Picture(picture, "Picture"),
            ArticleBlock.Paragraph("🍊 text & more", "blockquote", listOf(ArticleBlock.Link(3, 7, link))),
        ), style)
        val doc = Jsoup.parse(page.html)
        val image = doc.selectFirst("img")!!
        val anchor = doc.selectFirst("a")!!
        val src = image.attr("src")
        val href = anchor.attr("href")
        assertEquals("lazy", image.attr("loading"))
        assertEquals("text", anchor.text())
        assertEquals("🍊 text & more", doc.selectFirst("blockquote")!!.text())
        assertTrue(src.startsWith(READER_ORIGIN))
        assertTrue(href.startsWith(READER_ORIGIN))
        assertEquals(picture, page.pictures[src])
        assertEquals(link, page.links[href])
        assertNull(page.pictures[href])
        assertNull(page.links[src])
        assertNull(page.pictures["$src?url=https://other.example/"])
        assertFalse(page.html.contains("cdn.example"))
        assertFalse(page.html.contains("article.example"))
    }

    @Test fun rejectsUnavailableImagesAndMalformedOrUnsafeSpansWithoutLosingText() {
        val paragraph = ArticleBlock.Paragraph("Body", "p", listOf(
            ArticleBlock.Link(-1, 3, article.link), ArticleBlock.Link(0, 99, article.link),
            ArticleBlock.Link(0, 4, "javascript:alert(1)"), ArticleBlock.Link(0, 4, "content://example.org/x"),
        ))
        val page = articleHtml(article.copy(author = "", source = ""), "", listOf(
            paragraph, ArticleBlock.Picture("file:///data/user", ""), ArticleBlock.Picture("http://cdn.example/img", ""),
        ), style)
        val doc = Jsoup.parse(page.html)
        assertTrue(doc.select("a, img, time, .byline").isEmpty())
        assertTrue(page.pictures.isEmpty())
        assertTrue(page.links.isEmpty())
        assertEquals("Body", doc.selectFirst("article p")!!.text())
        assertTrue(doc.selectFirst("style")!!.data().contains("background:#020709"))
    }
}
