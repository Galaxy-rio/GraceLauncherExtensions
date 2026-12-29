package com.galaxyrio.gracelauncher.search

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

internal class DavShare(val session: String, val data: DavTransfer) {
    val issued = SystemClock.elapsedRealtime()
    @Volatile var revoked = false
    var readers = 0
}

// Grants are separate from search tokens. Typing another query must not invalidate an open video.
internal object DavShares {
    private const val EXPIRY = 10 * 60_000L
    private val entries = LinkedHashMap<Uri, DavShare>()
    // A player can keep reading after the time limit for opening new descriptors.
    private val streaming = mutableSetOf<DavShare>()
    private val cleaner by lazy { Handler(HandlerThread("Grace DAV cleanup").apply { start() }.looper) }
    private var cache: File? = null

    fun cleanOnStartup(context: Context) {
        cleaner.post { directory(context) }
    }

    @Synchronized
    fun directory(context: Context): File {
        val dir = cache ?: File(context.cacheDir, "dav").also {
            // The process may have died before a previous grant expired.
            it.listFiles()?.forEach { file -> file.delete() }
            cache = it
        }
        if (!dir.isDirectory) dir.mkdirs()
        return dir
    }

    @Synchronized
    fun issue(context: Context, session: String, data: DavTransfer): Uri {
        val uri = Uri.Builder().scheme("content").authority("${context.packageName}.dav")
            .appendPath(UUID.randomUUID().toString()).appendPath(data.name).build()
        if (entries.size >= 24) discard(entries.keys.first())
        entries[uri] = DavShare(session, data)
        cleaner.postDelayed({ discard(uri) }, EXPIRY)
        return uri
    }

    @Synchronized
    fun find(uri: Uri): DavShare? = entries[uri]?.takeIf {
        !it.revoked && SystemClock.elapsedRealtime() - it.issued < EXPIRY
    }

    @Synchronized
    fun discard(uri: Uri) {
        val entry = entries.remove(uri) ?: return
        entry.data.file?.let { file -> cleaner.post { file.delete() } }
    }

    @Synchronized
    fun acquire(entry: DavShare) {
        if (entry.revoked) throw FileNotFoundException("Access revoked")
        entry.readers++
        streaming.add(entry)
    }

    @Synchronized
    fun release(entry: DavShare) {
        if (--entry.readers == 0) streaming.remove(entry)
    }

    @Synchronized
    fun revoke(session: String? = null) {
        for (entry in streaming) {
            if (session == null || entry.session == session) entry.revoked = true
        }
        for ((uri, entry) in entries.toMap()) {
            if (session == null || entry.session == session) {
                entry.revoked = true
                discard(uri)
            }
        }
    }
}

/** Not exported. Only a per-URI read grant gives another app access to this one file. */
class WebDavContentProvider : ContentProvider() {
    private val io by lazy { Handler(HandlerThread("Grace DAV reads").apply { start() }.looper) }

    override fun onCreate(): Boolean {
        DavShares.cleanOnStartup(checkNotNull(context))
        return true
    }

    override fun getType(uri: Uri): String? = DavShares.find(uri)?.data?.mime

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? {
        val data = DavShares.find(uri)?.data ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            val row = newRow()
            for (column in columns) row.add(when (column) {
                OpenableColumns.DISPLAY_NAME -> data.name
                OpenableColumns.SIZE -> data.size
                "mime_type" -> data.mime
                else -> null
            })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only")
        val app = checkNotNull(context)
        val entry = DavShares.find(uri) ?: throw FileNotFoundException("Expired file")
        if (!app.hasNetworkAccess()) throw FileNotFoundException("Access revoked")
        val readOnly = ParcelFileDescriptor.MODE_READ_ONLY
        entry.data.file?.let { return ParcelFileDescriptor.open(it, readOnly) }
        val callback = object : ProxyFileDescriptorCallback() {
            override fun onGetSize() = entry.data.size
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                val signal = CancellationSignal()
                try {
                    return checkNotNull(SearchRequests.network(app, signal, cloud = true, session = entry.session) {
                        check(!entry.revoked)
                        checkNotNull(entry.data.ranges).read(offset, size, data, signal)
                    })
                } catch (_: Exception) {
                    throw ErrnoException("read", OsConstants.EIO)
                }
            }
            override fun onRelease() = DavShares.release(entry)
        }
        DavShares.acquire(entry)
        return try {
            app.getSystemService(StorageManager::class.java).openProxyFileDescriptor(readOnly, callback, io)
        } catch (e: Exception) {
            DavShares.release(entry)
            throw FileNotFoundException("Could not open stream").apply { initCause(e) }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
