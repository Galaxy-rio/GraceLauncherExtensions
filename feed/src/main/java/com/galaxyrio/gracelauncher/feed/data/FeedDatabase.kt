package com.galaxyrio.gracelauncher.feed.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.contentValuesOf
import androidx.core.database.sqlite.transaction
import java.util.concurrent.TimeUnit

internal class FeedDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context, "feeds.db", null, 3) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE accounts(
                id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, url TEXT, username TEXT,
                secret BLOB, fresh INTEGER NOT NULL DEFAULT 0, minutes INTEGER NOT NULL DEFAULT 0,
                wifi INTEGER NOT NULL DEFAULT 0, charging INTEGER NOT NULL DEFAULT 0,
                days INTEGER NOT NULL DEFAULT 30, synced INTEGER, error TEXT)"""
        )
        db.execSQL(
            """CREATE TABLE sources(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
                title TEXT NOT NULL, url TEXT NOT NULL, icon BLOB, icon_url TEXT,
                UNIQUE(account, url))"""
        )
        db.execSQL(
            """CREATE TABLE articles(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source INTEGER NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
                external TEXT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL,
                published INTEGER NOT NULL, link TEXT NOT NULL, archived INTEGER, image BLOB, image_url TEXT,
                UNIQUE(source, external))"""
        )
        db.execSQL("CREATE INDEX by_date ON articles(published DESC)")
        createArticleImages(db)
        addReaderMetadata(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createArticleImages(db)
        if (oldVersion < 3) addReaderMetadata(db)
    }

    private fun addReaderMetadata(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE articles ADD COLUMN author TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE articles ADD COLUMN links TEXT NOT NULL DEFAULT '[]'")
        db.execSQL("ALTER TABLE sources ADD COLUMN site_url TEXT")
        db.execSQL("ALTER TABLE sources ADD COLUMN icon_attempt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE articles ADD COLUMN image_attempt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE article_images ADD COLUMN image_attempt INTEGER NOT NULL DEFAULT 0")
    }

    private fun createArticleImages(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE article_images(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                article INTEGER NOT NULL REFERENCES articles(id) ON DELETE CASCADE,
                position INTEGER NOT NULL, slot INTEGER NOT NULL, image_url TEXT NOT NULL,
                image BLOB, UNIQUE(article, image_url))"""
        )
    }

    fun accounts() = readableDatabase.rawQuery(
        """SELECT id,name,url,username,fresh,minutes,wifi,charging,days,synced,error,
            (SELECT count(*) FROM sources WHERE account=a.id),
            (SELECT count(*) FROM articles JOIN sources ON articles.source=sources.id WHERE sources.account=a.id)
            FROM accounts a ORDER BY id""", null
    ).rows {
        FeedAccount(
            getLong(0), getString(1), getString(2), getString(3), getInt(4) != 0, getInt(5),
            getInt(6) != 0, getInt(7) != 0, getInt(8), getInt(11), getInt(12),
            if (isNull(9)) null else getLong(9), getString(10),
        )
    }

    fun account(id: Long) = accounts().firstOrNull { it.id == id } ?: throw FeedException("storage")

    fun subscriptions(id: Long) = readableDatabase.rawQuery(
        "SELECT id,title,url FROM sources WHERE account=? ORDER BY title COLLATE NOCASE",
        arrayOf(id.toString())
    ).rows { FeedSubscription(getLong(0), getString(1), getString(2)) }

    fun addSource(id: Long, source: Source) = writableDatabase.insertWithOnConflict(
        "sources", null, contentValuesOf("account" to id, "title" to source.title, "url" to source.url),
        SQLiteDatabase.CONFLICT_IGNORE,
    )

    fun saveRemote(id: Long, snapshots: List<FeedSnapshot>) {
        val active = snapshots.mapTo(mutableSetOf()) { it.source.url }
        subscriptions(id).filter { it.url !in active }.forEach {
            writableDatabase.delete("sources", "id=?", arrayOf(it.id.toString()))
        }
        snapshots.forEach { snapshot ->
            addSource(id, snapshot.source)
            val sourceId = readableDatabase.rawQuery(
                "SELECT id FROM sources WHERE account=? AND url=?",
                arrayOf(id.toString(), snapshot.source.url),
            ).use { it.moveToFirst(); it.getLong(0) }
            saveFeed(sourceId, snapshot)
        }
    }

    /** Only a successful refresh can move missing articles into the archive. */
    fun saveFeed(sourceId: Long, snapshot: FeedSnapshot) {
        val db = writableDatabase
        val sourceKey = arrayOf(sourceId.toString())
        val now = System.currentTimeMillis()
        val source = snapshot.source
        db.execSQL(
            """UPDATE sources SET title=?,icon=CASE WHEN icon_url IS ? AND site_url IS ? THEN icon END,
                icon_attempt=CASE WHEN icon_url IS ? AND site_url IS ? THEN icon_attempt ELSE 0 END,
                icon_url=?,site_url=? WHERE id=?""",
            arrayOf<Any?>(source.title, source.iconUrl, source.siteUrl, source.iconUrl, source.siteUrl,
                source.iconUrl, source.siteUrl, sourceId),
        )
        db.update("articles", contentValuesOf("archived" to now), "source=? AND archived IS NULL", sourceKey)
        snapshot.articles.forEachIndexed { position, item ->
            val existing = db.rawQuery(
                "SELECT id FROM articles WHERE source=? AND external=?",
                arrayOf(sourceId.toString(), item.externalId),
            ).use { if (it.moveToFirst()) it.getLong(0) else null }
            val article = if (existing == null) {
                db.insertOrThrow("articles", null, contentValuesOf(
                    "external" to item.externalId, "source" to sourceId, "title" to item.title,
                    "body" to item.body, "link" to item.link, "image_url" to item.imageUrl,
                    "author" to item.author, "links" to item.links,
                    "published" to (item.published ?: now - position),
                ))
            } else {
                db.execSQL(
                    """UPDATE articles SET title=?,body=?,link=?,author=?,links=?,archived=NULL,
                       published=coalesce(?,published),
                       image_attempt=CASE WHEN image_url IS ? THEN image_attempt ELSE 0 END,
                       image=CASE WHEN image_url IS ? THEN image END,image_url=? WHERE id=?""",
                    arrayOf<Any?>(item.title, item.body, item.link, item.author, item.links, item.published,
                        item.imageUrl, item.imageUrl, item.imageUrl, existing),
                )
                existing
            }
            if (existing != null || item.images.isNotEmpty()) saveImages(article, item.images)
        }
    }

    private fun saveImages(article: Long, images: List<InlineImage>) {
        val db = writableDatabase
        // Keep identities and cached bytes for images that only moved within an article.
        db.execSQL("UPDATE article_images SET slot=0 WHERE article=?", arrayOf(article))
        images.forEachIndexed { index, image ->
            val values = contentValuesOf("position" to image.position, "slot" to index + 1)
            if (db.update("article_images", values, "article=? AND image_url=?",
                    arrayOf(article.toString(), image.url)) == 0) {
                values.put("article", article)
                values.put("image_url", image.url)
                db.insertOrThrow("article_images", null, values)
            }
        }
        db.delete("article_images", "article=? AND slot=0", arrayOf(article.toString()))
    }

    fun expire(id: Long, days: Int) {
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong())
        writableDatabase.delete(
            "articles", "archived<? AND source IN (SELECT id FROM sources WHERE account=?)",
            arrayOf(cutoff.toString(), id.toString()),
        )
    }

    fun clearArticles(id: Long) {
        writableDatabase.transaction {
            delete("articles", "source IN (SELECT id FROM sources WHERE account=?)", arrayOf(id.toString()))
            update("accounts", contentValuesOf("synced" to null, "error" to null), "id=?", arrayOf(id.toString()))
        }
    }

    companion object {
        @Volatile private var instance: FeedDatabase? = null

        fun get(context: Context): FeedDatabase = instance ?: synchronized(this) {
            instance ?: FeedDatabase(context.applicationContext).also { instance = it }
        }
    }
}

private inline fun <T> Cursor.rows(read: Cursor.() -> T): List<T> =
    use { buildList { while (moveToNext()) add(read()) } }
