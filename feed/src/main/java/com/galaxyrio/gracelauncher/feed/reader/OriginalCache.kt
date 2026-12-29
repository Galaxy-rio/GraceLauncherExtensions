package com.galaxyrio.gracelauncher.feed.reader

import android.content.Context
import android.graphics.BitmapFactory
import com.galaxyrio.gracelauncher.feed.data.FeedArticle
import com.galaxyrio.gracelauncher.feed.data.FeedException
import com.galaxyrio.gracelauncher.feed.data.FeedReader
import com.galaxyrio.gracelauncher.feed.data.webUrl
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

private fun Context.originalCache(article: String? = null) =
    OriginalCache(File(cacheDir, "original-v1"), fetch = { address, image ->
        FeedReader.original(address, image, article)
    })

internal fun Context.originalBlocks(article: FeedArticle, url: String): List<ArticleBlock> =
    originalCache().blocks(article, url)

internal fun Context.originalPicture(url: String, article: String): ByteArray? = try {
    originalCache(article).picture(url)
} catch (_: FeedException) {
    null
}

internal fun Context.clearOriginalCache() = originalCache().clear()

private fun validPicture(data: ByteArray): Boolean {
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, info)
    return info.outMimeType?.startsWith("image/") == true &&
        info.outWidth in 1..32768 && info.outHeight in 1..32768 &&
        info.outWidth.toLong() * info.outHeight <= 40_000_000
}

/** Shared by both renderers. Keep only extracted blocks and validated pictures, never raw HTML. */
internal class OriginalCache(
    private val directory: File,
    private val capacity: Long = 32L * 1024 * 1024,
    private val fetch: (String, Boolean) -> Pair<ByteArray, String> = { url, image -> FeedReader.original(url, image) },
    private val checkPicture: (ByteArray) -> Boolean = ::validPicture,
) {
    private companion object {
        val lifetime = TimeUnit.DAYS.toMillis(1)
        val writes = Any()
        val locks = Array(64) { Any() }
        @Volatile var generation = 0L
    }

    fun blocks(article: FeedArticle, url: String): List<ArticleBlock> {
        val key = key("text", url, article.id, article.title, article.published, article.body, article.links)
        return cached(key, ::decode, ::encode) {
            val (bytes, finalUrl) = fetch(url, false)
            ArticleExtractor.extract(bytes, finalUrl, article.title).takeIf { it.isNotEmpty() }
        }.orEmpty()
    }

    fun picture(url: String): ByteArray? {
        val address = webUrl(url) ?: return null
        return cached(key("image", address), { it.takeIf(checkPicture) }, { it }) {
            fetch(address, true).first.takeIf(checkPicture)
        }
    }

    fun clear() {
        synchronized(writes) {
            generation++
            directory.listFiles()?.forEach { it.delete() }
        }
    }

    private fun key(type: String, vararg parts: Any): String {
        val bytes = JSONArray(parts.toList()).toString().toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        return type + Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
    }

    private fun <T : Any> cached(
        key: String, read: (ByteArray) -> T?, serialize: (T) -> ByteArray, load: () -> T?,
    ): T? {
        val current = generation
        // Coalesce concurrent requests for one URL without holding the disk lock over a download.
        synchronized(locks[key.hashCode() and locks.lastIndex]) {
            val file = File(directory, key)
            if (file.length() in 1..capacity && System.currentTimeMillis() - file.lastModified() in 0 until lifetime) {
                try {
                    read(file.readBytes())?.let { return it }
                } catch (_: Exception) {
                    // Android can evict an entry mid-read. Corrupt entries are misses as well.
                }
            }
            val result = load() ?: return null
            try {
                val bytes = serialize(result)
                synchronized(writes) {
                    if (current == generation && bytes.size <= capacity) store(file, bytes)
                }
            } catch (_: Exception) {
                // Storage pressure must not prevent reading a freshly fetched article.
            }
            return result
        }
    }

    private fun store(file: File, bytes: ByteArray) {
        directory.mkdirs()
        val now = System.currentTimeMillis()
        val entries = directory.listFiles()?.mapNotNull { entry ->
            val modified = entry.lastModified()
            val obsolete = entry == file || entry.name.endsWith(".tmp") || now - modified !in 0 until lifetime
            if (obsolete && entry.delete()) null else entry to modified
        } ?: return
        var used = entries.sumOf { it.first.length() } + bytes.size
        if (used > capacity) {
            // A page with many photos should not evict its own extracted text first.
            val order = compareBy<Pair<File, Long>> { it.first.name.startsWith("text") }.thenBy { it.second }
            for ((entry, _) in entries.sortedWith(order)) {
                val size = entry.length()
                if (entry.delete()) used -= size
                if (used <= capacity) break
            }
        }
        if (used > capacity) return
        val temp = File(directory, file.name + ".tmp")
        try {
            temp.writeBytes(bytes)
            temp.renameTo(file)
        } finally {
            temp.delete()
        }
    }
}

private fun encode(blocks: List<ArticleBlock>): ByteArray {
    val rows = JSONArray()
    for (block in blocks) {
        when (block) {
            is ArticleBlock.Picture -> rows.put(JSONArray().put("image").put(block.url).put(block.alt))
            is ArticleBlock.Paragraph -> {
                val links = JSONArray()
                block.links.forEach { links.put(JSONArray().put(it.start).put(it.end).put(it.url)) }
                rows.put(JSONArray().put("text").put(block.kind).put(block.text).put(links))
            }
        }
    }
    return rows.toString().toByteArray()
}

private fun decode(bytes: ByteArray): List<ArticleBlock> {
    val rows = JSONArray(bytes.decodeToString())
    require(rows.length() > 0)
    return List(rows.length()) { index ->
        val row = rows.getJSONArray(index)
        when (row.getString(0)) {
            "image" -> ArticleBlock.Picture(requireNotNull(webUrl(row.getString(1))), row.getString(2))
            "text" -> {
                val text = row.getString(2)
                val spans = row.getJSONArray(3)
                val links = List(spans.length()) {
                    val link = spans.getJSONArray(it)
                    val start = link.getInt(0)
                    val end = link.getInt(1)
                    require(start >= 0 && start < end && end <= text.length)
                    ArticleBlock.Link(start, end, requireNotNull(webUrl(link.getString(2))))
                }
                ArticleBlock.Paragraph(text, row.getString(1), links)
            }
            else -> error("Invalid cached article")
        }
    }
}
