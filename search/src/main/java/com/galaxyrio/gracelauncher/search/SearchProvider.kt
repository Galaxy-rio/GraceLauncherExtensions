package com.galaxyrio.gracelauncher.search

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.galaxyrio.gracelauncher.search.network.SearchNetwork

internal object SearchRequests {
    private data class Request(val cloud: Boolean, val session: String?)
    private val active = mutableMapOf<CancellationSignal, Request>()

    fun cancelNetwork() {
        synchronized(active) { active.keys.toList() }.forEach { it.cancel() }
        SearchNetwork.clearListings()
        ResultTokens.invalidate("cloud")
        DavShares.revoke()
    }

    fun cloudChanged(context: Context, previousSession: String?) {
        if (previousSession != null) {
            synchronized(active) {
                active.filterValues { it.cloud && (it.session == null || it.session == previousSession) }.keys
            }.forEach { it.cancel() }
            SearchNetwork.clearListings()
            ResultTokens.invalidateAccount(previousSession)
            DavShares.revoke(previousSession)
        }
        context.contentResolver.notifyChange(CAPABILITIES, null)
    }

    fun <T> network(
        context: Context, signal: CancellationSignal, cloud: Boolean = false, session: String? = null, query: () -> T,
    ): T? {
        synchronized(active) { active[signal] = Request(cloud, session) }
        try {
            if (!context.hasNetworkAccess()) return null
            signal.throwIfCanceled()
            val result = query()
            signal.throwIfCanceled()
            return result.takeIf { context.hasNetworkAccess() }
        } finally {
            synchronized(active) { active.remove(signal) }
        }
    }
}

private fun Boolean.asFlag() = if (this) 1 else 0

/** Explicit route and column lists only. No caller-provided path, SQL, or URL is executed. */
class SearchProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = query(uri, projection, selection, selectionArgs, sortOrder, null)

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?, cancellationSignal: CancellationSignal?,
    ): Cursor? {
        // ContentProvider validates this package against the calling UID. Forks may use other keys.
        if (callingPackage != LAUNCHER) throw SecurityException("Access restricted to Grace Launcher")
        val app = checkNotNull(context)
        val token = Binder.clearCallingIdentity()
        try {
            val signal = cancellationSignal ?: CancellationSignal()
            signal.throwIfCanceled()
            if (uri.path == "/capabilities") {
                val access = app.capabilities()
                return MatrixCursor(arrayOf("network", "files", "cloud"), 1).apply {
                    addRow(arrayOf(access.network.asFlag(), access.files.asFlag(), access.cloud.asFlag()))
                    setNotificationUri(app.contentResolver, CAPABILITIES)
                }
            }
            // Resolve only when the user taps Copy. Do not include addresses in search results.
            if (uri.path == "/address") {
                val target = ResultTokens.resolve(selectionArgs?.getOrNull(1), selectionArgs?.getOrNull(0))
                val address = when (target) {
                    is OpenTarget.Cloud -> if (app.hasNetworkAccess()) SearchNetwork.cloudUrl(app, target.id) else null
                    is OpenTarget.Local -> if (app.hasFileAccess()) target.path else null
                    null -> null
                } ?: return null
                return MatrixCursor(arrayOf("address"), 1).apply { addRow(arrayOf(address)) }
            }
            val term = selectionArgs?.getOrNull(0)?.trim().orEmpty()
            if (uri.path != "/rates" && (term.isBlank() || term.length > 256 || term.any(Char::isISOControl))) return null
            return when (uri.path) {
                "/files" -> {
                    if (!app.hasFileAccess()) return null
                    val rows = localFiles(app, term, signal) ?: return null
                    if (!app.hasFileAccess()) return null
                    filesCursor().apply {
                        for (file in rows) {
                            val id = ResultTokens.put(file.target)
                            addRow(arrayOf<Any>(id, file.name, file.folder, file.target.mime, file.size,
                                file.modified, file.target.directory.asFlag(), 1))
                        }
                    }
                }
                "/cloud" -> SearchRequests.network(app, signal, cloud = true) {
                    if (!SearchNetwork.hasCloud(app)) return@network null
                    val rows = SearchNetwork.cloud(app, term, signal)
                    filesCursor().apply {
                        for (file in rows.take(10)) {
                            val id = ResultTokens.put(file.openTarget())
                            addRow(arrayOf<Any>(id, file.name, file.folder, file.mime, file.size,
                                file.modified, file.directory.asFlag(), 1))
                        }
                    }
                }
                "/suggestions" -> SearchRequests.network(app, signal) {
                    val engine = selectionArgs?.getOrNull(1).orEmpty()
                    MatrixCursor(arrayOf("text")).apply {
                        for (row in SearchNetwork.suggestions(term, engine, signal)) addRow(arrayOf(row))
                    }
                }
                "/rates" -> SearchRequests.network(app, signal) {
                    val rates = SearchNetwork.rates(app, signal)
                    if (rates.isEmpty()) return@network null
                    MatrixCursor(arrayOf("code", "rate", "date")).apply {
                        for (rate in rates) addRow(arrayOf<Any>(rate.code, rate.rate, rate.date))
                    }
                }
                else -> null
            }
        } catch (e: OperationCanceledException) {
            throw e
        } catch (_: Exception) {
            // Distinguish provider errors from a successful search with no matches.
            return null
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun filesCursor() =
        MatrixCursor(arrayOf("id", "name", "folder", "mime", "size", "modified", "directory", "can_copy"), 10)

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
