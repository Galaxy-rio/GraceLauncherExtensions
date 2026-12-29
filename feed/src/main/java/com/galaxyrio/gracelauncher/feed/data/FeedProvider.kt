package com.galaxyrio.gracelauncher.feed.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import java.io.FileNotFoundException
import java.io.IOException

/** Narrow, read-only launcher contract. Never accept caller-supplied SQL or expose account tables. */
class FeedProvider : ContentProvider() {
    override fun onCreate() = true

    private fun verifyCaller() {
        // ContentProvider verifies the package belongs to the Binder caller's UID.
        // Different signing keys are allowed for independently built launchers.
        if (callingPackage != LAUNCHER) throw SecurityException("Access restricted to Grace Launcher")
    }

    private fun Uri.articleId(): Long {
        val path = pathSegments
        return path.getOrNull(1)?.toLongOrNull()?.takeIf { path.first() == "articles" && it > 0 }
            ?: throw IllegalArgumentException("Invalid article ID")
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        verifyCaller()
        val ctx = checkNotNull(context)
        val database = FeedDatabase.get(ctx).readableDatabase
        val cursor = when {
            uri.path == "/articles" -> {
                // One bounded cursor for a launcher refresh, with no account data or image blobs.
                // Older clients only request the compact index.
                val details = if (projection?.contains("body") == true) """
                    ,a.body,a.author,a.links,max(a.image_attempt,s.icon_attempt) AS media_version,
                    coalesce((SELECT group_concat(i.id || ':' || i.position) FROM article_images i
                        WHERE i.article=a.id AND i.image IS NOT NULL),'') AS inline_images
                """ else ""
                database.rawQuery(
                    """SELECT a.id AS _id,s.title AS source,a.title,
                        substr(replace(a.body,char(10),' '),1,260) AS summary,a.published,a.link,
                        s.icon IS NOT NULL AS icon,a.image IS NOT NULL AS image $details
                        FROM articles a JOIN sources s ON s.id=a.source
                        ORDER BY a.published DESC,a.id DESC LIMIT 100""", null,
                )
            }
            uri.pathSegments.size == 2 -> database.rawQuery(
                "SELECT body,author,links FROM articles WHERE id=?", arrayOf(uri.articleId().toString()),
            )
            uri.pathSegments.size == 3 && uri.lastPathSegment == "images" -> database.rawQuery(
                """SELECT position,id AS _id FROM article_images
                   WHERE article=? AND image IS NOT NULL ORDER BY position,slot LIMIT 4""",
                arrayOf(uri.articleId().toString()),
            )
            else -> throw IllegalArgumentException("Unknown path")
        }
        cursor.setNotificationUri(ctx.contentResolver, ARTICLES)
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        verifyCaller()
        if (mode != "r") throw FileNotFoundException()
        val path = uri.pathSegments
        val id = uri.articleId().toString()
        val (sql, args) = when {
            path.size == 3 && path[2] == "image" -> "SELECT image FROM articles WHERE id=?" to arrayOf(id)
            path.size == 3 && path[2] == "icon" ->
                "SELECT icon FROM articles a JOIN sources s ON a.source=s.id WHERE a.id=?" to arrayOf(id)
            path.size == 4 && path[2] == "images" ->
                "SELECT image FROM article_images WHERE article=? AND id=?" to arrayOf(id, path[3])
            else -> throw FileNotFoundException()
        }
        val image = FeedDatabase.get(checkNotNull(context)).readableDatabase
            .rawQuery(sql, args).use {
                if (!it.moveToFirst() || it.isNull(0)) throw FileNotFoundException()
                it.getBlob(0)
            }
        val type = if (image.firstOrNull() == 0x89.toByte()) "image/png" else "image/jpeg"
        return openPipeHelper(uri, type, null, image) { pipe, _, _, _, data ->
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe).use { it.write(data) }
            } catch (_: IOException) {
                // The launcher closed its image stream while a refresh was in flight.
            }
        }
    }

    override fun getType(uri: Uri): String? = when {
        uri.path == "/articles" -> "vnd.android.cursor.dir/vnd.grace.article"
        uri.pathSegments.size == 2 -> "vnd.android.cursor.item/vnd.grace.article"
        uri.pathSegments.size == 3 && uri.lastPathSegment == "images" -> "vnd.android.cursor.dir/vnd.grace.image"
        uri.pathSegments.size == 4 && uri.pathSegments[2] == "images" -> "image/jpeg"
        uri.lastPathSegment == "image" -> "image/jpeg"
        uri.lastPathSegment == "icon" -> "image/*" // Earlier cached icons can be JPEGs.
        else -> null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    companion object {
        private const val LAUNCHER = "com.galaxyrio.gracelauncher"
        internal val ARTICLES: Uri = "content://com.galaxyrio.gracelauncher.feed.articles/articles".toUri()
    }
}
