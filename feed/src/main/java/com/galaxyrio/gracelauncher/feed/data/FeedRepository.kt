package com.galaxyrio.gracelauncher.feed.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.core.content.contentValuesOf
import androidx.core.database.sqlite.transaction
import com.galaxyrio.gracelauncher.feed.reader.clearOriginalCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class FeedRepository(context: Context, private val network: Network? = null) {
    private val app = context.applicationContext
    private val store = FeedDatabase.get(app)
    private val db get() = store.writableDatabase

    suspend fun accounts(): List<FeedAccount> = withContext(Dispatchers.IO) { store.accounts() }

    suspend fun article(id: Long): FeedArticle? = withContext(Dispatchers.IO) {
        store.readableDatabase.rawQuery(
            """SELECT a.id,a.title,s.title,a.author,a.link,a.published,a.body,a.links
               FROM articles a JOIN sources s ON s.id=a.source WHERE a.id=?""",
            arrayOf(id.toString()),
        ).use {
            if (!it.moveToFirst()) return@use null
            FeedArticle(it.getLong(0), it.getString(1), it.getString(2), it.getString(3),
                it.getString(4), it.getLong(5), it.getString(6), it.getString(7))
        }
    }

    suspend fun subscriptions(id: Long): List<FeedSubscription> =
        withContext(Dispatchers.IO) { store.subscriptions(id) }

    suspend fun addLocal(name: String): Long = withContext(Dispatchers.IO) {
        db.insertOrThrow("accounts", null, contentValuesOf("name" to accountName(name)))
    }

    suspend fun addRemote(
        name: String, url: String, username: String, password: String, isFreshRss: Boolean,
    ): Long = withContext(Dispatchers.IO) {
        val server = apiUrl(url, isFreshRss)
        val user = username.trim()
        val label = accountName(name)
        if (user.isBlank() || password.isEmpty()) throw FeedException("auth")
        val feeds = FeedReader.remote(server, user, password)
        currentCoroutineContext().ensureActive()
        val secret = AccountSecrets.encrypt(server, user, password)
        val id = db.transaction {
            val id = insertOrThrow(
                "accounts", null,
                contentValuesOf(
                    "name" to label, "url" to server, "username" to user,
                    "secret" to secret, "fresh" to isFreshRss, "synced" to System.currentTimeMillis(),
                )
            )
            store.saveRemote(id, feeds)
            id
        }
        publish(id)
        id
    }

    suspend fun saveSettings(account: FeedAccount): Unit = write(account.id) {
        require(account.intervalMinutes == 0 || account.intervalMinutes >= 15)
        require(account.archiveDays >= 0)
        val old = store.account(account.id)
        db.transaction {
            update(
                "accounts",
                contentValuesOf(
                    "name" to accountName(account.name), "minutes" to account.intervalMinutes,
                    "wifi" to account.wifiOnly, "charging" to account.chargingOnly, "days" to account.archiveDays,
                ),
                "id=?", arrayOf(account.id.toString()),
            )
            store.expire(account.id, account.archiveDays)
            if (account.intervalMinutes != old.intervalMinutes || account.wifiOnly != old.wifiOnly ||
                account.chargingOnly != old.chargingOnly
            ) FeedSyncService.schedule(app, account)
        }
        if (old.archiveDays != account.archiveDays) notifyChanges()
    }

    suspend fun delete(id: Long): Unit = write(id) {
        db.delete("accounts", "id=?", arrayOf(id.toString()))
        FeedSyncService.cancel(app, id)
        app.clearOriginalCache()
        notifyChanges()
    }

    suspend fun clear(id: Long): Unit = write(id) {
        store.clearArticles(id)
        app.clearOriginalCache()
        notifyChanges()
    }

    suspend fun exportOpml(id: Long, uri: Uri): Unit = withContext(Dispatchers.IO) {
        val xml = FeedCodec.exportSubscriptions(store.subscriptions(id))
        val stream = app.contentResolver.openOutputStream(uri, "wt") ?: throw FeedException("storage")
        stream.bufferedWriter().use { it.write(xml) }
    }

    suspend fun importOpml(id: Long, uri: Uri): Int = write(id) {
        require(store.account(id).isLocal)
        val stream = app.contentResolver.openInputStream(uri) ?: throw FeedException("storage")
        val sources = FeedCodec.importSubscriptions(stream.use { it.readLimited() })
        db.transaction { sources.count { store.addSource(id, it) != -1L } }
    }

    suspend fun addSubscription(id: Long, url: String): Unit = write(id) {
        require(store.account(id).isLocal)
        val address = feedUrl(url)
        if (store.subscriptions(id).any { it.url == address }) throw FeedException("duplicate")
        val snapshot = FeedReader.local(address)
        currentCoroutineContext().ensureActive()
        db.transaction {
            val key = store.addSource(id, snapshot.source)
            if (key == -1L) throw FeedException("duplicate")
            store.saveFeed(key, snapshot)
        }
        publish(id)
    }

    suspend fun removeSubscription(id: Long, subscriptionId: Long): Unit = write(id) {
        require(store.account(id).isLocal)
        db.delete("sources", "id=? AND account=?", arrayOf(subscriptionId.toString(), id.toString()))
        app.clearOriginalCache()
        notifyChanges()
    }

    suspend fun sync(id: Long): Int = write(id) {
        val account = store.account(id)
        if (network != null) {
            if (account.intervalMinutes == 0) return@write 0
            if (account.wifiOnly && app.getSystemService(ConnectivityManager::class.java)
                    ?.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true
            ) return@write 0
        }
        val args = arrayOf(id.toString())
        var partial = false
        var count = 0
        try {
            if (account.isLocal) {
                val failures = mutableListOf<FeedException>()
                val subscriptions = store.subscriptions(id)
                for (subscription in subscriptions) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val snapshot = FeedReader.local(subscription.url, network)
                        currentCoroutineContext().ensureActive()
                        db.transaction { store.saveFeed(subscription.id, snapshot) }
                        count += snapshot.articles.size
                        notifyChanges()
                    } catch (failure: FeedException) {
                        failures.add(failure)
                    }
                }
                if (failures.isNotEmpty() && failures.size == subscriptions.size) throw failures.first()
                partial = failures.isNotEmpty()
            } else {
                val secret = db.rawQuery("SELECT secret FROM accounts WHERE id=?", args).use {
                    if (!it.moveToFirst()) throw FeedException("storage")
                    it.getBlob(0)
                }
                val url = checkNotNull(account.url)
                val username = checkNotNull(account.username)
                val feeds = FeedReader.remote(url, username, AccountSecrets.decrypt(url, username, secret), network)
                currentCoroutineContext().ensureActive()
                db.transaction { store.saveRemote(id, feeds) }
                count = feeds.sumOf { it.articles.size }
            }
            store.expire(id, account.archiveDays)
            db.update(
                "accounts",
                contentValuesOf("synced" to System.currentTimeMillis(), "error" to if (partial) "partial" else null),
                "id=?", args,
            )
            publish(id)
            count
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val code = (failure as? FeedException)?.code ?: "storage"
            db.update("accounts", contentValuesOf("error" to code), "id=?", args)
            throw FeedException(code)
        }
    }

    private fun accountName(name: String) =
        name.trim().takeIf { it.isNotEmpty() } ?: throw FeedException("format")

    private fun notifyChanges() = app.contentResolver.notifyChange(FeedProvider.ARTICLES, null)

    private suspend fun publish(id: Long) {
        notifyChanges()
        if (FeedImages.refresh(db, id, network)) notifyChanges()
    }

    private suspend fun <T> write(id: Long, block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            locks[(id % locks.size).toInt()].withLock { block() }
        }

    companion object {
        // Share locks between the UI and JobService so a late sync cannot undo a clear/delete.
        private val locks = Array(32) { Mutex() }
    }
}
