package com.galaxyrio.gracelauncher.feed.reader

import com.galaxyrio.gracelauncher.feed.data.FeedArticle
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OriginalCacheTest {
    @get:Rule val files = TemporaryFolder()
    private val url = "https://example.org/story"
    private val article = FeedArticle(12, "Story", "Source", "Author", url, 60L, "Excerpt", "[]")
    private val page = """<article><p>Hello 📰 <a href="/link">more</a></p>
        <img src="/photo" alt="Picture"><script>unrelated()</script></article>""".toByteArray()

    @Test fun cachesExtractedBlocksAcrossInstancesAndInvalidatesChangedArticles() {
        val dir = files.newFolder()
        var calls = 0
        fun cache() = OriginalCache(dir, fetch = { _, image ->
            assertFalse(image)
            calls++
            page to url
        })
        val original = cache().blocks(article, url)
        assertEquals(2, original.size)
        assertEquals(original, cache().blocks(article, url))
        assertEquals(1, calls)
        assertFalse(dir.listFiles()!!.single().readText().contains("unrelated"))
        listOf(article.copy(id = 13), article.copy(title = "Changed"),
            article.copy(published = 80L), article.copy(body = "New version")).forEach {
            cache().blocks(it, url)
        }
        assertEquals(5, calls)
    }

    @Test fun expiredOrCorruptFilesAreReplacedAndFailedExtractionIsNeverSaved() {
        val dir = files.newFolder()
        var calls = 0
        val cache = OriginalCache(dir, fetch = { _, _ ->
            calls++
            (if (calls == 1) "<body>No article</body>".toByteArray() else page) to url
        })
        assertTrue(cache.blocks(article, url).isEmpty())
        assertTrue(dir.listFiles()!!.isEmpty())
        val blocks = cache.blocks(article, url)
        val file = dir.listFiles()!!.single()
        file.writeText("broken")
        assertEquals(blocks, cache.blocks(article, url))
        assertTrue(file.setLastModified(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(25)))
        assertEquals(blocks, cache.blocks(article, url))
        assertEquals(4, calls)
    }

    @Test fun imageValidationAndSharedByteBudget() {
        val dir = files.newFolder()
        val image = ByteArray(512) { 1 }
        var calls = 0
        val cache = OriginalCache(dir, capacity = 512, checkPicture = { it.contentEquals(image) },
            fetch = { address, picture ->
                calls++
                when {
                    !picture -> page
                    address.endsWith("invalid") -> byteArrayOf(1)
                    else -> image
                } to address
            })
        assertNull(cache.picture("file:///data/secret"))
        assertEquals(0, calls)
        assertNull(cache.picture("$url/invalid"))
        assertTrue(dir.listFiles()!!.isEmpty())
        cache.blocks(article, url)
        assertEquals(1, dir.listFiles()!!.size)
        repeat(2) { assertArrayEquals(image, cache.picture("$url/photo")) }
        assertEquals(3, calls)
        assertEquals(512L, dir.listFiles()!!.sumOf { it.length() })
        cache.clear()
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun largeGalleriesEvictPicturesBeforeTheirArticle() {
        val dir = files.newFolder()
        var articles = 0
        val cache = OriginalCache(dir, capacity = 768, checkPicture = { true }, fetch = { address, picture ->
            if (picture) ByteArray(512) to address else {
                articles++
                page to url
            }
        })
        cache.blocks(article, url)
        repeat(4) { cache.picture("$url/photo/$it") }
        cache.blocks(article, url)
        assertEquals(1, articles)
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 768)
    }

    @Test fun clearPreventsInFlightFetchFromRestoringDeletedData() {
        val dir = files.newFolder()
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val cache = OriginalCache(dir, fetch = { _, _ ->
            started.countDown()
            assertTrue(resume.await(5, TimeUnit.SECONDS))
            page to url
        })
        try {
            val pending = worker.submit<List<ArticleBlock>> { cache.blocks(article, url) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            OriginalCache(dir).clear()
            resume.countDown()
            assertTrue(pending.get(5, TimeUnit.SECONDS).isNotEmpty())
            assertTrue(dir.listFiles()!!.isEmpty())
        } finally {
            resume.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun simultaneousReadersReuseOneDownload() {
        val dir = files.newFolder()
        val calls = AtomicInteger()
        val worker = Executors.newFixedThreadPool(4)
        try {
            val requests = List(4) {
                worker.submit<List<ArticleBlock>> {
                    OriginalCache(dir, fetch = { _, _ ->
                        calls.incrementAndGet()
                        page to url
                    }).blocks(article, url)
                }
            }
            requests.forEach { assertTrue(it.get(5, TimeUnit.SECONDS).isNotEmpty()) }
            assertEquals(1, calls.get())
        } finally {
            worker.shutdownNow()
        }
    }
}
