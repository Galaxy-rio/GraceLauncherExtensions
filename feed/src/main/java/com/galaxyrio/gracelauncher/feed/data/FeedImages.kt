package com.galaxyrio.gracelauncher.feed.data

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Network
import androidx.core.content.contentValuesOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream

/** Keep a small, bounded image cache in the extension. Never fetch from the launcher's UI process. */
internal object FeedImages {
    private data class Photo(val id: Long, val url: String, val inline: Boolean)
    private data class Icon(val id: Long, val direct: String?, val site: String?)

    suspend fun refresh(db: SQLiteDatabase, accountId: Long, network: Network?): Boolean {
        val args = arrayOf(accountId.toString())
        val latest = """SELECT a.id FROM articles a JOIN sources s ON s.id=a.source
                        WHERE s.account=? ORDER BY a.published DESC,a.id DESC LIMIT 100"""
        // Covers and inline photos share the original 100-image cache and nine downloads per sync.
        val photos = """WITH recent AS ($latest), photos AS (
            SELECT a.id AS id,0 AS slot,a.id AS article,a.published,a.image_url,a.image IS NULL AS pending,
                   a.image_attempt AS attempted
              FROM articles a WHERE a.id IN recent AND a.image_url IS NOT NULL
            UNION ALL
            SELECT i.id,i.slot,i.article,a.published,i.image_url,i.image IS NULL,i.image_attempt
              FROM article_images i JOIN articles a ON i.article=a.id WHERE i.article IN recent
            ORDER BY published DESC,article DESC,slot LIMIT 100
        )"""
        val owned = "SELECT a.id FROM articles a JOIN sources s ON s.id=a.source WHERE s.account=?"
        db.execSQL(
            """$photos UPDATE articles SET image=NULL WHERE image IS NOT NULL
               AND id IN ($owned) AND id NOT IN (SELECT id FROM photos WHERE slot=0)""",
            arrayOf(accountId, accountId),
        )
        db.execSQL(
            """$photos UPDATE article_images SET image=NULL WHERE image IS NOT NULL
               AND article IN ($owned) AND id NOT IN (SELECT id FROM photos WHERE slot>0)""",
            arrayOf(accountId, accountId),
        )
        db.execSQL(
            """UPDATE sources SET icon=NULL WHERE account=? AND icon IS NOT NULL
               AND id NOT IN (SELECT source FROM articles WHERE id IN ($latest))""",
            arrayOf(accountId, accountId),
        )
        // Give untried URLs priority. A permanently broken image must not starve later entries.
        val icons = mutableListOf<Icon>()
        db.rawQuery(
            """SELECT s.id,s.icon_url,s.site_url FROM sources s JOIN articles a ON a.source=s.id
               WHERE (s.icon_url IS NOT NULL OR s.site_url IS NOT NULL) AND s.icon IS NULL AND a.id IN ($latest)
               GROUP BY s.id ORDER BY s.icon_attempt,max(a.published) DESC LIMIT 3""", args
        ).use {
            while (it.moveToNext()) icons.add(Icon(it.getLong(0), it.getString(1), it.getString(2)))
        }
        val targets = mutableListOf<Photo>()
        db.rawQuery(
            """$photos SELECT id,image_url,slot FROM photos WHERE pending
                ORDER BY attempted,published DESC,article DESC,slot LIMIT 9""", args
        ).use {
            while (it.moveToNext()) targets.add(Photo(it.getLong(0), it.getString(1), it.getInt(2) > 0))
        }
        val now = System.currentTimeMillis()
        return coroutineScope {
            val jobs = mutableListOf<suspend () -> Boolean>()
            icons.forEach { icon ->
                jobs.add {
                    val bytes = loadIcon(icon, network)
                    currentCoroutineContext().ensureActive()
                    db.update("sources", contentValuesOf("icon" to bytes, "icon_attempt" to now),
                        "id=? AND icon IS NULL", arrayOf(icon.id.toString()))
                    bytes != null
                }
            }
            targets.groupBy { it.url }.forEach { (url, entries) ->
                jobs.add {
                    val bytes = loadThumbnail(url, network, false)
                    currentCoroutineContext().ensureActive()
                    entries.forEach {
                        db.update(
                            if (it.inline) "article_images" else "articles",
                            contentValuesOf("image" to bytes, "image_attempt" to now),
                            "id=? AND image_url=?", arrayOf(it.id.toString(), url),
                        )
                    }
                    bytes != null
                }
            }
            jobs.chunked(4).flatMap { batch ->
                batch.map { task -> async { task() } }.awaitAll()
            }.any { it }
        }
    }

    private suspend fun loadIcon(icon: Icon, network: Network?): ByteArray? {
        icon.direct?.let { url -> loadThumbnail(url, network, true)?.let { return it } }
        val site = icon.site ?: return null
        currentCoroutineContext().ensureActive()
        val candidates = try {
            FeedReader.siteIcons(site, network)
        } catch (_: FeedException) {
            FeedCodec.siteIcons("", site)
        }
        for (url in candidates) {
            if (url == icon.direct) continue
            currentCoroutineContext().ensureActive()
            loadThumbnail(url, network, true)?.let { return it }
        }
        return null
    }

    private fun loadThumbnail(url: String, network: Network?, icon: Boolean) = try {
        thumbnail(FeedReader.image(url, network, icon), if (icon) 96 else 640)
    } catch (_: FeedException) {
        null
    }

    private fun thumbnail(bytes: ByteArray, size: Int): ByteArray? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val longest = maxOf(options.outWidth, options.outHeight)
        val minimum = if (size == 96) 12 else 17
        if (longest !in minimum..16384 || minOf(options.outWidth, options.outHeight) < minimum) return null
        options.inJustDecodeBounds = false
        while (longest / options.inSampleSize.coerceAtLeast(1) > size) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        try {
            val out = ByteArrayOutputStream()
            // Transparent favicon padding turns black if encoded as a JPEG.
            val format = if (size == 96) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            if (!bitmap.compress(format, 82, out)) return null
            return out.toByteArray().takeIf { it.size <= 256 * 1024 }
        } finally {
            bitmap.recycle()
        }
    }
}
