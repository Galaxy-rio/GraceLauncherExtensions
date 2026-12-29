package com.galaxyrio.gracelauncher.feed.reader

import com.galaxyrio.gracelauncher.feed.data.webUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeFilter.FilterResult

/** Keep transport consistent with the rest of the plugin, including legacy HTTP feeds. */
internal fun originalUrl(value: String, base: String = ""): String? =
    webUrl(value, base, httpsOnly = false)?.let { "https:" + it.substringAfter(':') }

internal sealed interface ArticleBlock {
    data class Picture(val url: String, val alt: String) : ArticleBlock
    data class Paragraph(val text: String, val kind: String, val links: List<Link>) : ArticleBlock
    data class Link(val start: Int, val end: Int, val url: String)
}

/** Extract the publisher's page, independently of any excerpt supplied in the feed. */
internal object ArticleExtractor {
    private val headings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val styled = headings + setOf("li", "blockquote", "pre", "figcaption")
    private val ignored = setOf(
        "script", "style", "noscript", "iframe", "template", "svg", "video", "audio", "form",
        "button", "input", "select", "textarea", "header", "footer", "nav", "aside", "dialog",
    )
    private val ignoredRoles = setOf(
        "navigation", "banner", "complementary", "contentinfo", "dialog", "toolbar", "comment", "search",
    )
    // Match complete id/class components (including BEM), not words in the author's prose.
    private val noise = Regex(
        """(?:^|[\s_-])(?:comments?(?!-open|-closed)|commentlist|disqus|repl(?:y|ies)|discussions?|reactions?|""" +
            """votes?|voting|polls?|share|sharing|social|recommended|recommendations?|related|sidebar|""" +
            """nav|navigation|breadcrumbs?|byline|author-(?:box|bio|info)|footer|newsletter|""" +
            """ads?|adslot|adsbygoogle|advert(?:isement)?s?|sponsored|promo|popup|modal|toolbar)(?:$|[\s_-])""",
        RegexOption.IGNORE_CASE,
    )
    private val hidden = Regex("""(?:display\s*:\s*none|visibility\s*:\s*hidden)""", RegexOption.IGNORE_CASE)
    private val extraHeadings = setOf("少数派的近期动态", "你可能错过的好文章", "你可能还喜欢", "相关文章推荐")

    private fun Element.isNoise(): Boolean {
        if (normalName() in ignored || hasAttr("hidden") || attr("aria-hidden") == "true" ||
            attr("role") in ignoredRoles || attr("itemprop") == "comment" ||
            attr("itemtype").endsWith("/Comment")) return true
        if (hasAttr("style") && hidden.containsMatchIn(attr("style"))) return true
        return (hasAttr("id") && noise.containsMatchIn(id())) ||
            (hasAttr("class") && noise.containsMatchIn(className()))
    }

    /** Skip entire discussion and navigation subtrees before looking for a body inside them. */
    private fun findBody(body: Element): Element? {
        var best: Element? = null
        var priority = 0
        val prose = mutableMapOf<Element, Int>()
        body.filter { node, depth ->
            if (node !is Element || depth == 0) return@filter FilterResult.CONTINUE
            if (node.isNoise()) return@filter FilterResult.SKIP_ENTIRELY
            val rank = when {
                // A digest may contain many separate sections and only a promotional postscript
                // marked article__main__content. Select the enclosing wrapper before its children.
                node.hasClass("article__main__wrapper") || node.hasClass("article__main__content") ||
                    node.attr("itemprop") == "articleBody" -> 4
                node.hasClass("entry-content") || node.hasClass("post-content") ||
                    node.hasClass("article-content") || node.hasClass("article-body") -> 3
                node.normalName() == "article" -> 2
                node.normalName() == "main" || node.attr("role") == "main" -> 1
                else -> 0
            }
            if (rank > priority) {
                best = node
                priority = rank
            }
            if (rank == 4) return@filter FilterResult.STOP
            if (priority == 0 && node.normalName() == "p") node.parent()?.let {
                prose[it] = (prose[it] ?: 0) + node.text().length
            }
            FilterResult.CONTINUE
        }
        return best ?: prose.maxByOrNull { it.value }?.key
    }

    private fun Element.isPublisherNote(label: String): Boolean {
        return label == "Matrix 首页推荐" || label.startsWith("Matrix 是少数派的写作社区") ||
            label.startsWith("文章代表作者个人观点，少数派仅对标题") ||
            label.startsWith("点击这个链接加入少数派会员") ||
            (label.startsWith(">") && label.length < 140 && selectFirst("a[href]") != null &&
                ("少数派" in label || "更多影视推荐" in label))
    }

    private fun Element.pictureUrl(base: String): String? {
        val src = attr("src")
        val original = attr("data-original")
        // Some CDNs put a display-sized copy in src and an unbounded original in data-original.
        if (original.isNotEmpty() && src.startsWith("$original?imageView")) {
            originalUrl(src, base)?.let { return it }
        }
        return sequenceOf(original, attr("data-src"), attr("data-lazy-src"), src)
            .firstNotNullOfOrNull { originalUrl(it, base) }
    }

    fun extract(bytes: ByteArray, base: String, title: String): List<ArticleBlock> {
        val document = Jsoup.parse(bytes.inputStream(), null, base)
        val root = findBody(document.body()) ?: return emptyList()
        val publisherBody = root.hasClass("article__main__wrapper") || root.hasClass("article__main__content")

        val blocks = mutableListOf<ArticleBlock>()
        val buffer = StringBuilder()
        val links = mutableListOf<ArticleBlock.Link>()
        var href: String? = null
        var start = 0
        var style = ""
        var characters = 0
        var pictures = 0
        fun endLink() {
            if (start < buffer.length) href?.let { links += ArticleBlock.Link(start, buffer.length, it) }
            start = 0
        }
        fun flush() {
            endLink()
            val raw = buffer.toString()
            val text = raw.trim()
            if (text.isNotEmpty() && !(style in headings && text == title.trim())) {
                val offset = raw.indexOf(text)
                val spans = links.mapNotNull {
                    val from = (it.start - offset).coerceAtLeast(0)
                    val to = (it.end - offset).coerceAtMost(text.length)
                    if (to > from) it.copy(start = from, end = to) else null
                }
                blocks += ArticleBlock.Paragraph(text, style, spans)
                characters += text.length
            }
            buffer.clear()
            links.clear()
        }

        root.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): FilterResult {
                if (characters >= 500_000 || blocks.size >= 5000) return FilterResult.STOP
                if (node is TextNode) {
                    val text = if (style == "pre") node.wholeText else node.text()
                    // Bound the size of a single Compose text layout on untrusted pages.
                    var offset = 0
                    while (offset < text.length && characters < 500_000 && blocks.size < 5000) {
                        var end = minOf(offset + 12_000 - buffer.length, text.length)
                        if (end < text.length && text[end - 1].isHighSurrogate()) end--
                        buffer.append(text, offset, end)
                        offset = end
                        if (buffer.length >= 12_000 || end < text.length) flush()
                    }
                    return FilterResult.CONTINUE
                }
                if (node !is Element) return FilterResult.CONTINUE
                val tag = node.normalName()
                if (depth > 0 && node.isNoise()) return FilterResult.SKIP_ENTIRELY
                if (publisherBody) {
                    if (node.parent()?.hasClass("post__body__extend__item") == true &&
                        !node.hasClass("post__body__extend__item__content") &&
                        !node.hasClass("post__body__extend__item__title")) return FilterResult.SKIP_ENTIRELY
                    if (tag in headings || tag == "p") {
                        val label = node.text()
                        if (tag in headings && label in extraHeadings) return FilterResult.STOP
                        if (node.isPublisherNote(label)) return FilterResult.SKIP_ENTIRELY
                    }
                }
                if (node.isBlock || tag == "br") flush()
                if (tag in styled) style = tag
                when (tag) {
                    "a" -> {
                        href = originalUrl(node.attr("href"), base)
                        start = buffer.length
                    }
                    "img" -> {
                        if (pictures >= 80 || node.attr("width") == "1" || node.attr("height") == "1")
                            return FilterResult.SKIP_ENTIRELY
                        val url = node.pictureUrl(base) ?: return FilterResult.SKIP_ENTIRELY
                        flush()
                        pictures++
                        blocks += ArticleBlock.Picture(url, node.attr("alt"))
                    }
                }
                return FilterResult.CONTINUE
            }

            override fun tail(node: Node, depth: Int): FilterResult {
                if (node !is Element) return FilterResult.CONTINUE
                val tag = node.normalName()
                if (tag == "a") {
                    endLink()
                    href = null
                }
                if (node.isBlock) flush()
                if (tag in styled) style = ""
                return FilterResult.CONTINUE
            }
        })
        flush()
        return blocks.takeIf { result -> result.any { it is ArticleBlock.Paragraph } }.orEmpty()
    }
}
