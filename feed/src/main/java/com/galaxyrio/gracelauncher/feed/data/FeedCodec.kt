package com.galaxyrio.gracelauncher.feed.data

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.NodeVisitor
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** The host can open web links. Fetching and account authentication always require TLS. */
internal fun webUrl(value: String, base: String = "", httpsOnly: Boolean = true): String? {
    if (value.isBlank() || value.length > 4096) return null
    val uri = try {
        URI(base).resolve(value.trim()).normalize()
    } catch (_: IllegalArgumentException) {
        return null
    } catch (_: java.net.URISyntaxException) {
        return null
    }
    if (uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.port > 65535) return null
    if (!uri.scheme.equals("https", true) && (httpsOnly || !uri.scheme.equals("http", true))) return null
    return uri.toASCIIString()
}

internal fun feedUrl(input: String): String =
    webUrl(input)?.substringBefore('#') ?: throw FeedException("invalid_url")

internal fun apiUrl(input: String, freshRss: Boolean): String {
    val root = feedUrl(input).trimEnd('/')
    if ('?' in root) throw FeedException("invalid_url")
    return when {
        !freshRss || root.endsWith("/greader.php") -> root
        root.endsWith("/api") -> "$root/greader.php"
        else -> "$root/api/greader.php"
    }
}

/** Prefer the publication's web page, not a potentially private subscription URL. */
internal fun siteHome(feed: String, home: String): String? =
    webUrl(home, feed)?.substringBefore('?')?.substringBefore('#') ?: webUrl("/", feed)

internal object FeedCodec {
    private const val MAX_SUBSCRIPTIONS = 500
    private val trackingImage = Regex("""(?i)(^|/)(?:pixel|tracking|tracker|beacon|spacer|1x1)(?:[./?#]|$)""")
    private val hiddenStyle = Regex(
        """(?i)(?:display:\s*none|visibility:\s*hidden|(?:width|height):\s*(?:\d|1[0-6])(?:px)?(?:;|$))"""
    )

    fun plainText(html: String) = content(html, null, null).text

    private class TextLink(val start: Int, var end: Int, val url: String)

    /** Build text and ranges in one pass. Never search for a label after whitespace normalization:
     * multiple anchors may use the same label while pointing at different URLs. */
    private class BodyText {
        val text = StringBuilder()
        private val links = mutableListOf<TextLink>()
        private var linkBudget = 64_000
        private var anchor: String? = null
        private var range: TextLink? = null
        private var space = false
        private var paragraph = true
        var paragraphs = 0
            private set
        var full = false
            private set

        fun beginLink(url: String?) {
            anchor = url
            range = null
        }

        fun lineBreak() {
            paragraph = true
            range = null
        }

        fun append(raw: String) {
            for (char in raw) {
                if (char.isWhitespace()) {
                    if (char == '\n' || char == '\r') lineBreak() else space = true
                    continue
                }
                val separator = when {
                    text.isEmpty() -> ""
                    paragraph -> "\n\n"
                    space -> " "
                    else -> ""
                }
                val unitCount = if (char.isHighSurrogate()) 2 else 1
                if (text.length + separator.length + unitCount > 32_000) {
                    full = true
                    return
                }
                text.append(separator)
                if (paragraph) paragraphs++
                paragraph = false
                space = false
                val url = anchor
                if (url != null && range == null && links.size < 128 && url.length <= linkBudget) {
                    range = TextLink(text.length, text.length, url).also { links.add(it) }
                    linkBudget -= url.length
                }
                text.append(char)
                range?.end = text.length
            }
        }

        fun encodedLinks(): String = JSONArray().apply {
            links.forEach { link ->
                put(JSONObject().put("start", link.start).put("end", link.end).put("url", link.url))
            }
        }.toString()
    }

    /** Inline positions use the same nonempty paragraphs we publish as plain text. */
    fun content(html: String, base: String?, explicitCover: String?): ArticleContent {
        var cover = explicitCover?.substringBefore('#')?.takeUnless { trackingImage.containsMatchIn(it) }
        if (html.isBlank()) return ArticleContent("", cover, emptyList())
        val doc = Jsoup.parseBodyFragment(html.take(128_000))
        doc.select("script,style,noscript,iframe,template,[hidden]").remove()
        val images = mutableListOf<InlineImage>()
        val body = BodyText()
        doc.body().traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                if (body.full) return
                when {
                    node is TextNode -> body.append(node.wholeText)
                    node !is Element -> Unit
                    node.isBlock || node.normalName() == "br" -> body.lineBreak()
                    node.normalName() == "a" && base != null ->
                        body.beginLink(webUrl(node.attr("href"), base, httpsOnly = false))
                    node.normalName() == "img" && base != null && images.size < 4 -> {
                        val url = inlineUrl(node, base) ?: return
                        if (url == cover || images.any { it.url == url }) return
                        body.lineBreak()
                        if (cover == null) cover = url else images.add(InlineImage(body.paragraphs, url))
                    }
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node is Element && node.isBlock) body.lineBreak()
                if (node.normalName() == "a") body.beginLink(null)
            }
        })
        return ArticleContent(body.text.toString(), cover, images, body.encodedLinks())
    }

    private fun inlineUrl(node: Element, base: String): String? {
        if (hiddenStyle.containsMatchIn(node.attr("style"))) return null
        for (dimension in listOf("width", "height")) {
            val pixels = node.attr(dimension).trim().removeSuffix("px").toIntOrNull()
            if (pixels != null && pixels <= 16) return null
        }
        val src = node.attr("data-src").ifBlank { node.attr("src") }
        val url = webUrl(src, base)?.substringBefore('#') ?: return null
        return url.takeUnless { trackingImage.containsMatchIn(it) }
    }

    fun siteIcons(html: String, site: String): List<String> {
        val links = Jsoup.parse(html).head().select("link[rel][href]")
        val icons = links.mapNotNull { link ->
            val rel = link.attr("rel").lowercase().split(Regex("\\s+"))
            val url = webUrl(link.attr("href"), site) ?: return@mapNotNull null
            val rank = when {
                "apple-touch-icon" in rel || "apple-touch-icon-precomposed" in rel -> 0
                "icon" !in rel -> return@mapNotNull null
                url.substringBefore('?').endsWith(".svg", true) -> return@mapNotNull null
                url.substringBefore('?').endsWith(".ico", true) -> 2
                else -> 1
            }
            rank to url
        }.sortedBy { it.first }.map { it.second }.distinct().take(2)
        return (icons + listOfNotNull(webUrl("/apple-touch-icon.png", site), webUrl("/favicon.ico", site)))
            .distinct()
    }

    fun importSubscriptions(bytes: ByteArray): List<Source> {
        val doc = xml(bytes)
        val elements = doc.select("opml > body outline[xmlUrl]")
        val sources = elements.mapNotNull { node ->
            val url = webUrl(node.attr("xmlUrl"))?.substringBefore('#') ?: return@mapNotNull null
            val title = node.attr("text").ifBlank { node.attr("title") }.ifBlank { URI(url).host }
            Source(title.take(250), url)
        }.distinctBy { it.url }
        if (sources.isEmpty() || sources.size > MAX_SUBSCRIPTIONS) throw FeedException("format")
        return sources
    }

    fun exportSubscriptions(sources: List<FeedSubscription>): String {
        val doc = Jsoup.parse("<opml version=\"2.0\"><body/></opml>", "", Parser.xmlParser())
        val body = doc.getElementsByTag("body").first()!!
        sources.forEach { feed ->
            body.appendElement("outline")
                .attr("type", "rss")
                .attr("text", feed.title)
                .attr("xmlUrl", feed.url)
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + doc.outerHtml()
    }

    fun parse(bytes: ByteArray, url: String): FeedSnapshot {
        val doc = xml(bytes)
        val root = doc.children().first() ?: throw FeedException("format")
        val channel = when (root.feedName()) {
            "rss", "rdf:rdf" -> root.childNamed("channel")
            "feed" -> root
            else -> null
        } ?: throw FeedException("format")
        val title = channel.textOf("title").ifBlank { URI(url).host }.take(250)
        val icon = channel.childNamed("image")?.textOf("url").orEmpty()
            .ifBlank { channel.textOf("icon", "logo") }
            .ifBlank { channel.childNamed("itunes:image")?.attr("href").orEmpty() }
        val site = siteHome(url, channel.alternateLink())
        val defaultAuthor = channel.authorName()
        val parent = if (root.normalName() == "rdf:rdf") root else channel
        val articles = parent.children().asSequence()
            .filter { it.feedName() == "entry" || it.feedName() == "item" }
            .take(100)
            .mapNotNull { parseItem(it, url, defaultAuthor) }
            .distinctBy { it.externalId }
            .toList()
        return FeedSnapshot(Source(title, url, webUrl(icon, url), site), articles)
    }

    // Atom documents can use the default namespace or an explicit atom: prefix.
    private fun Element.feedName() = normalName().removePrefix("atom:")

    private fun Element.authorName(): String {
        val person = childNamed("author")
        val name = person?.textOf("name").orEmpty()
            .ifBlank { textOf("dc:creator", "dcterms:creator", "creator") }
            .ifBlank { person?.ownText().orEmpty() }
            .ifBlank { textOf("itunes:author") }
        return name.trim().take(250)
    }

    private fun Element.alternateLink(): String {
        val linkElement = children().firstOrNull {
            it.feedName() == "link" && it.attr("rel").let { rel -> rel.isEmpty() || rel == "alternate" }
        }
        return linkElement?.attr("href").orEmpty().ifBlank { linkElement?.text().orEmpty() }
    }

    private fun parseItem(item: Element, base: String, defaultAuthor: String): Article? {
        val href = item.alternateLink()
        val link = if (href.isNotBlank()) {
            webUrl(href, base, httpsOnly = false)
        } else {
            // A GUID can be an opaque identifier, not necessarily a relative URL.
            item.childNamed("guid")?.takeUnless { it.attr("isPermaLink").equals("false", true) }
                ?.let { webUrl(it.text(), httpsOnly = false) }
        } ?: return null
        val title = plainText(item.textOf("title")).ifBlank { link }.take(500)
        val body = item.childNamed("content:encoded", "content", "description", "summary")
        val html = body?.let { if (it.childrenSize() == 0) it.wholeText() else it.html() }.orEmpty()
        val image = item.children().firstOrNull {
            it.normalName() == "media:thumbnail" ||
                (it.feedName() in listOf("enclosure", "media:content", "link") &&
                    (it.attr("type").startsWith("image/") || it.attr("medium") == "image"))
        }
        val imageUrl = image?.attr("url").orEmpty().ifBlank { image?.attr("href").orEmpty() }
        val content = content(html, link, webUrl(imageUrl, base))
        return Article(
            item.textOf("guid", "id").ifBlank { link }.take(4096),
            title, content.text,
            timestamp(item.textOf("pubdate", "published", "updated", "dc:date")),
            link, content.cover, content.images,
            item.authorName().ifBlank { item.childNamed("source")?.authorName().orEmpty() }
                .ifBlank { defaultAuthor },
            content.links,
        )
    }

    private fun Element.childNamed(vararg names: String): Element? {
        val children = children()
        for (name in names) children.firstOrNull { it.feedName() == name }?.let { return it }
        return null
    }

    private fun Element.textOf(vararg names: String) = childNamed(*names)?.text().orEmpty()

    private fun timestamp(value: String): Long? =
        runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
            ?: runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
                .getOrNull()

    private fun xml(bytes: ByteArray) =
        Jsoup.parse(bytes.inputStream(), null, "", Parser.xmlParser())
}
