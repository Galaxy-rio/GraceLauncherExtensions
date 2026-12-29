package com.galaxyrio.gracelauncher.feed.data

import android.app.Instrumentation
import android.app.job.JobScheduler
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.NetworkCapabilities
import android.os.Bundle
import android.util.Log
import androidx.core.content.contentValuesOf
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class FeedDataTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = FeedDatabase.get(context)
    private val repository = FeedRepository(context)
    private val source = Source("Feed Test", "https://example.invalid/rss")
    private val entry = Article(
        "test-1", "Grace Feed · 本地阅读测试",
        "这是一条仅用于验证阅读页面的测试文章。\n\n断开网络后，也能从扩展的本地缓存读取正文和图片。",
        System.currentTimeMillis(), "https://example.invalid/story", null,
    )

    @Test fun accountLifecycle() = runBlocking {
        val id = repository.addLocal("Data test")
        val scheduler = checkNotNull(context.getSystemService(JobScheduler::class.java))
        try {
            val account = repository.accounts().single { it.id == id }
            assertTrue(account.isLocal)
            assertEquals(0, account.intervalMinutes)
            assertNull(scheduler.getPendingJob(id.toInt()))
            repository.saveSettings(account.copy(
                name = "Updated", intervalMinutes = 60, chargingOnly = true, wifiOnly = true, archiveDays = 7
            ))
            val job = checkNotNull(scheduler.getPendingJob(id.toInt()))
            assertTrue(job.isRequireCharging)
            assertTrue(checkNotNull(job.requiredNetwork).hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
            assertEquals("Updated", store.account(id).name)
            repository.saveSettings(store.account(id).copy(intervalMinutes = 0))
            assertNull(scheduler.getPendingJob(id.toInt()))

            val key = store.addSource(id, source)
            assertEquals(-1L, store.addSource(id, source))
            store.saveFeed(key, FeedSnapshot(source, listOf(entry)))
            val original = articleId(key)
            assertEquals("", repository.article(original)?.author)
            val revised = entry.copy(title = "Revised", author = "Reporter", links = testLinks)
            store.saveFeed(key, FeedSnapshot(source, listOf(revised)))
            assertEquals(original, articleId(key))
            val saved = checkNotNull(repository.article(original))
            assertEquals("Reporter", saved.author)
            assertEquals(testLinks, saved.links)
            assertEquals(source.title, saved.source)
            assertEquals(entry.link, saved.link)
            store.saveFeed(key, FeedSnapshot(source, emptyList()))
            val archived = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(10)
            store.writableDatabase.update("articles", contentValuesOf("archived" to archived),
                "source=?", arrayOf(key.toString()))
            store.expire(id, 0)
            assertEquals(1, store.account(id).articleCount)
            store.expire(id, 7)
            assertEquals(0, store.account(id).articleCount)

            store.saveFeed(key, FeedSnapshot(source, listOf(entry)))
            repository.clear(id)
            assertEquals(0, store.account(id).articleCount)
            assertEquals(1, store.account(id).subscriptionCount)
            repository.removeSubscription(id, key)
            assertTrue(repository.subscriptions(id).isEmpty())
        } finally {
            repository.delete(id)
        }
        assertTrue(repository.accounts().none { it.id == id })
    }

    @Test fun upgradePreservesCachedArticles() {
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
            db.execSQL("CREATE TABLE articles(id INTEGER PRIMARY KEY,body TEXT)")
            db.execSQL("CREATE TABLE article_images(id INTEGER PRIMARY KEY)")
            db.execSQL("CREATE TABLE sources(id INTEGER PRIMARY KEY)")
            db.execSQL("INSERT INTO articles(body) VALUES('saved')")
            store.onUpgrade(db, 2, 3)
            db.rawQuery("SELECT body,author,links FROM articles", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("saved", it.getString(0))
                assertEquals("", it.getString(1))
                assertEquals("[]", it.getString(2))
            }
        }
    }

    @Test fun passwordIsBoundToServer() {
        val encrypted = AccountSecrets.encrypt("https://a.invalid", "user", "test-password")
        assertEquals("test-password", AccountSecrets.decrypt("https://a.invalid", "user", encrypted))
        assertTrue(runCatching { AccountSecrets.decrypt("https://b.invalid", "user", encrypted) }.isFailure)
    }

    /** Live integration test. Only an explicit -e seedSspai true may fetch or retain this feed. */
    @Test fun seedSspai() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("seedSspai") == "true")
        runBlocking {
            val account = repository.addLocal("Grace Feed · 少数派联调")
            repository.addSubscription(account, "https://sspai.com/feed")
            val sourceId = repository.subscriptions(account).single().id
            val articleId = store.readableDatabase.rawQuery(
                """SELECT id FROM articles WHERE source=? AND trim(author)<>'' AND links<>'[]'
                   ORDER BY published DESC,id DESC LIMIT 1""",
                arrayOf(sourceId.toString()),
            ).use {
                assertTrue("No live item has both a byline and links", it.moveToFirst())
                it.getLong(0)
            }
            val message = "seedSspai account=$account source=$sourceId article=$articleId"
            Log.i("FeedDataTest", message)
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n$message\n")
            })
            val article = checkNotNull(repository.article(articleId))
            assertTrue(article.author.isNotBlank())
            val links = JSONArray(article.links)
            assertTrue(links.length() > 0)
            for (index in 0 until links.length()) {
                val link = links.getJSONObject(index)
                assertTrue(article.body.substring(link.getInt("start"), link.getInt("end")).isNotBlank())
                assertNotNull(webUrl(link.getString("url"), httpsOnly = false))
            }
            store.readableDatabase.rawQuery("SELECT length(icon) FROM sources WHERE id=?",
                arrayOf(sourceId.toString())).use {
                assertTrue("No cached site icon for $message", it.moveToFirst() && it.getInt(0) > 0)
            }
        }
    }

    /** Opt-in only. Leaves a distinctly labelled account for offline launcher integration tests. */
    @Test fun seedForLauncher() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("seedFeed") == "true")
        runBlocking {
            val id = repository.addLocal("Grace Feed · 测试数据")
            val key = store.addSource(id, source)
            val sample = entry.copy(
                published = System.currentTimeMillis(),
                images = listOf(InlineImage(1, "https://example.invalid/inline.jpg")),
                author = "测试作者",
                links = testLinks,
            )
            store.saveFeed(key, FeedSnapshot(source, listOf(sample)))
            store.writableDatabase.update("articles", contentValuesOf("image" to image(900, 500)),
                "source=?", arrayOf(key.toString()))
            store.writableDatabase.update("article_images", contentValuesOf("image" to image(800, 450, true)),
                "article=?", arrayOf(articleId(key).toString()))
            store.writableDatabase.update("sources", contentValuesOf("icon" to image(96, 96)),
                "id=?", arrayOf(key.toString()))
            context.contentResolver.notifyChange(FeedProvider.ARTICLES, null)
        }
    }

    private val testLinks = """[{"start":0,"end":4,"url":"https://example.invalid/story"}]"""

    private fun articleId(key: Long) = store.readableDatabase.rawQuery(
        "SELECT id FROM articles WHERE source=?", arrayOf(key.toString())
    ).use { assertTrue(it.moveToFirst()); it.getLong(0) }

    private fun image(w: Int, h: Int, inline: Boolean = false): ByteArray {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            if (inline) 0xff167483.toInt() else 0xff465181.toInt(),
            if (inline) 0xffbbe4cd.toInt() else 0xfffab794.toInt(), Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        paint.shader = null
        paint.color = 0xfffee1ab.toInt()
        canvas.drawCircle(w * (if (inline) .3f else .6f), h * .45f, h * .21f, paint)
        paint.color = 0xff354166.toInt()
        canvas.drawCircle(w * .95f, h * 1.6f, h.toFloat(), paint)
        paint.color = 0xff172744.toInt()
        canvas.drawCircle(w * .1f, h * 1.7f, h * 1.1f, paint)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
