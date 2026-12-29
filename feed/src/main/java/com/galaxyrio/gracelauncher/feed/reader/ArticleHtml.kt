package com.galaxyrio.gracelauncher.feed.reader

import com.galaxyrio.gracelauncher.feed.data.FeedArticle
import com.galaxyrio.gracelauncher.feed.data.webUrl

internal const val READER_ORIGIN = "https://appassets.androidplatform.net/"

internal data class ArticleStyle(
    val surface: Int,
    val text: Int,
    val secondary: Int,
    val primary: Int,
    val top: Float,
    val bottom: Float,
    val small: Float,
    val title: Float,
    val body: Float,
)

internal class ArticleHtml(
    val html: String,
    val pictures: Map<String, String>,
    val links: Map<String, String>,
)

private fun Int.cssColor() = "#" + (this and 0xffffff).toString(16).padStart(6, '0')

private fun ArticleStyle.css() = """
    * { box-sizing:border-box; margin:0; padding:0; }
    html { background:${surface.cssColor()}; color:${text.cssColor()}; -webkit-text-size-adjust:100%; }
    body { padding:${top}px 22px ${bottom}px; font:400 ${body}px/1.6 sans-serif; overflow-wrap:anywhere; }
    header { color:${secondary.cssColor()}; font-size:${small}px; line-height:1.5; margin-bottom:16px; }
    time { display:block; }
    h1 { color:${text.cssColor()}; font-size:${title}px; font-weight:700; line-height:1.25; }
    header > * + * { margin-top:10px; }
    .byline > * + * { margin-top:2px; }
    article > * + * { margin-top:16px; }
    h2, h3, h4, h5, h6 { font-weight:700; line-height:1.35; }
    h2 { font-size:1.3em; }
    h3, h4, h5, h6 { font-size:1.15em; }
    p, pre, blockquote { white-space:pre-wrap; }
    blockquote { padding-inline-start:14px; border-inline-start:3px solid ${primary.cssColor()}; color:${secondary.cssColor()}; }
    pre { font-size:.9em; font-family:monospace; }
    figcaption { color:${secondary.cssColor()}; font-size:${small}px; line-height:1.5; }
    a { color:${primary.cssColor()}; text-decoration:underline; }
    figure { content-visibility:auto; contain-intrinsic-size:auto 160px; }
    img { display:block; width:100%; height:auto; object-fit:contain; color:${secondary.cssColor()}; font-size:${small}px; }
""".trimIndent()

private fun StringBuilder.escape(text: String, start: Int = 0, end: Int = text.length) {
    for (index in start until end) {
        when (val char = text[index]) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(char)
        }
    }
}

/** Only local markup and opaque resource IDs enter the WebView. No source HTML or URLs are interpolated. */
internal fun articleHtml(
    article: FeedArticle, date: String, blocks: List<ArticleBlock>, style: ArticleStyle,
): ArticleHtml {
    val prefix = "${READER_ORIGIN}article/${article.id}/"
    val pictures = mutableMapOf<String, String>()
    val links = mutableMapOf<String, String>()
    val html = buildString {
        append("""<!doctype html><html><head><meta charset="utf-8">""")
        append("""<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src 'self'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">""")
        append("""<meta name="viewport" content="width=device-width, initial-scale=1">""")
        append("<style>").append(style.css()).append("</style></head><body><header>")
        if (date.isNotBlank()) {
            append("<time>")
            escape(date)
            append("</time>")
        }
        append("<h1>")
        escape(article.title)
        append("</h1>")
        if (article.author.isNotBlank() || article.source.isNotBlank()) {
            append("""<div class="byline">""")
            for (label in listOf(article.author, article.source)) {
                if (label.isBlank()) continue
                append("<p>")
                escape(label)
                append("</p>")
            }
            append("</div>")
        }
        append("</header><article>")
        for (block in blocks) {
            when (block) {
                is ArticleBlock.Picture -> {
                    val url = webUrl(block.url) ?: continue
                    val id = "${prefix}image/${pictures.size}"
                    pictures[id] = url
                    append("<figure><img loading=\"lazy\" decoding=\"async\" src=\"$id\" alt=\"")
                    escape(block.alt)
                    append("\"></figure>")
                }
                is ArticleBlock.Paragraph -> {
                    val tag = when (block.kind) {
                        "h1", "h2" -> "h2"
                        "h3", "h4", "h5", "h6", "pre", "blockquote", "figcaption" -> block.kind
                        else -> "p"
                    }
                    append("<$tag>")
                    if (block.kind == "li") append("•  ")
                    var offset = 0
                    for (link in block.links) {
                        if (link.start < offset || link.end <= link.start || link.end > block.text.length) continue
                        val url = webUrl(link.url, httpsOnly = false) ?: continue
                        val id = "${prefix}link/${links.size}"
                        links[id] = url
                        escape(block.text, offset, link.start)
                        append("""<a href="$id">""")
                        escape(block.text, link.start, link.end)
                        append("</a>")
                        offset = link.end
                    }
                    escape(block.text, offset)
                    append("</$tag>")
                }
            }
        }
        append("</article></body></html>")
    }
    return ArticleHtml(html, pictures, links)
}
