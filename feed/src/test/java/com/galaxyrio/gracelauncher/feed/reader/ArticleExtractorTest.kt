package com.galaxyrio.gracelauncher.feed.reader

import org.junit.Assert.*
import org.junit.Test

class ArticleExtractorTest {
    private val base = "https://example.org/post/12"
    private fun parse(html: String) = ArticleExtractor.extract(html.toByteArray(), base, "Title")

    @Test fun choosesPublisherBodyAndPreservesInlineLinksAndPictures() {
        val blocks = parse("""
            <article><h1>Title</h1><div class="article-body">
                <p>Bio</p>
                <div class="article__main__content">
                    <h2>Part one</h2>
                    <p>  Intro 🥞 <a href="../item">看<b>这里</b></a>…</p>
                    <figure><img data-original="//img.example.org/cover" src="data:text/plain,1" alt="Cover"></figure>
                    <script>bad()</script><div class="comments"><p>Comments</p></div>
                    <p>Final paragraph</p>
                </div>
            </div><footer>Footer</footer></article>
        """)
        assertEquals(4, blocks.size)
        assertEquals("h2", (blocks[0] as ArticleBlock.Paragraph).kind)
        val intro = blocks[1] as ArticleBlock.Paragraph
        val link = intro.links.single()
        assertEquals("看这里", intro.text.substring(link.start, link.end))
        assertEquals("https://example.org/item", link.url)
        assertEquals(ArticleBlock.Picture("https://img.example.org/cover", "Cover"), blocks[2])
        assertEquals("Final paragraph", (blocks.last() as ArticleBlock.Paragraph).text)
    }

    @Test fun rejectsUnsafeSchemesAndUserInfo() {
        listOf("javascript:alert(1)", "data:text/html,example", "content://example.org/page",
            "file:///data/app", "intent://reader", "https://user@example.org/").forEach {
            assertNull(originalUrl(it, base))
        }
        assertEquals("https://example.org/", originalUrl("http://example.org/"))
        val text = parse("""<main><a href="javascript:alert(1)">Unsafe</a><img src="file:///data/a"></main>""")
        assertTrue((text.single() as ArticleBlock.Paragraph).links.isEmpty())
    }

    @Test fun excludesNavigationAndDoesNotTreatPageScriptsAsContent() {
        assertTrue(parse("<body><nav>Menu</nav><script>page()</script></body>").isEmpty())
        val body = parse("<nav>More</nav><div><p>Short</p></div><div><p>Longest text</p></div>")
        assertEquals("Longest text", (body.single() as ArticleBlock.Paragraph).text)
    }

    @Test fun digestIncludesEveryStoryButOmitsInlineDiscussionAndTrailingRecommendations() {
        val sections = """
            <div class="post__body__extend__item">
                <h2 class="post__body__extend__item__title">第一条新闻</h2>
                <div class="post__body__extend__item__content wangEditor-txt">
                    <p>查看<a href="/details">消息来源</a></p>
                    <img data-original="/photo.jpg" src="/photo.jpg?imageView2/2/w/1120">
                </div>
                <div class="comment__list"><img src="/avatar.jpg">网友评论<span>全部讨论 12</span></div>
                <div class="comment__footer__wrapper">发表评论</div>
                <div class="extra">投票</div>
            </div>
            <div class="post__body__extend__item">
                <h2 class="post__body__extend__item__title">第二条新闻</h2>
                <div class="post__body__extend__item__content"><p>投票结果公布。</p></div>
            </div>"""
        // Both layouts are used. Some digests only mark the postscript as article__main__content.
        for (footer in listOf(
            """<div class="post__body__extend__item">
                <h2 class="post__body__extend__item__title">你可能错过的好文章</h2>
                <div class="post__body__extend__item__content"><p>推荐链接</p></div></div>""",
            """<div class="article__main__content"><h2>少数派的近期动态</h2><p>推广链接</p></div>""",
        )) {
            val blocks = parse("""
                <article><div class="article-body"><div class="article__main__wrapper">
                    $sections$footer
                </div></div><div class="post__comments">讨论</div></article>
            """)
            val paragraphs = blocks.filterIsInstance<ArticleBlock.Paragraph>()
            assertEquals(listOf("第一条新闻", "查看消息来源", "第二条新闻", "投票结果公布。"), paragraphs.map { it.text })
            assertEquals("https://example.org/details", paragraphs[1].links.single().url)
            assertEquals("https://example.org/photo.jpg?imageView2/2/w/1120",
                blocks.filterIsInstance<ArticleBlock.Picture>().single().url)
        }
    }

    @Test fun skipsPublisherPromotionsButPreservesEditorialLinks() {
        val blocks = parse("""
            <div class="article__main__content">
                <h4><strong>Matrix 首页推荐</strong></h4><p>Matrix&nbsp;是少数派的写作社区。</p>
                <p>作者谈如何设计评论和投票。</p>
                <h2>延伸阅读</h2><p><a href="/reference">参考资料</a></p>
                <p>&gt; 关注 <a href="/follow">少数派公众号</a></p>
            </div>""")
        assertEquals(listOf("作者谈如何设计评论和投票。", "延伸阅读", "参考资料"),
            blocks.filterIsInstance<ArticleBlock.Paragraph>().map { it.text })
    }

    @Test fun skipsClutterBeforeChoosingBodyAndWithinIt() {
        val blocks = parse("""
            <section id="comments-area"><div itemprop="articleBody">User reply</div></section>
            <main><article class="post comments-open"><p>Intro</p>
                <div class="entry__comments"><p>Bad</p></div>
                <div class="post-vote-box">Vote</div><aside>Sidebar</aside>
                <div role="navigation">Next post</div><div itemprop="comment">Discussion</div>
                <section itemtype="https://schema.org/Comment">Reply</section>
                <div class="related-posts">More</div><div class="ad-slot"><img src="/ad.jpg"></div>
                <p style="display: none">Hidden</p><div aria-hidden="true">Hidden</div>
                <p>Author's commentary on discussion and advertising.</p>
            </article></main>""")
        assertEquals(2, blocks.size)
        assertEquals("Intro", (blocks.first() as ArticleBlock.Paragraph).text)
        assertEquals("Author's commentary on discussion and advertising.",
            (blocks.last() as ArticleBlock.Paragraph).text)
    }

    @Test fun linksSurviveBlockBoundariesAndLongEmojiText() {
        val text = "a".repeat(11_999)
        val blocks = parse("""<article><a href="/ref"><span>$text</span>🟢<br>End</a> plain</article>""")
            .filterIsInstance<ArticleBlock.Paragraph>()
        assertEquals(listOf(text, "🟢", "End plain"), blocks.map { it.text })
        assertEquals(listOf(text, "🟢", "End"), blocks.map {
            val link = it.links.single()
            it.text.substring(link.start, link.end)
        })
    }
}
