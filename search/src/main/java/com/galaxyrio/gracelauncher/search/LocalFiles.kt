package com.galaxyrio.gracelauncher.search

import android.content.Context
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.webkit.MimeTypeMap
import java.io.File

internal data class LocalFile(
    val name: String, val folder: String, val size: Long, val modified: Long,
    val target: OpenTarget.Local,
)

internal fun literalLike(term: String): String = buildString {
    for (char in term) {
        if (char == '%' || char == '_' || char == '\\') append('\\')
        append(char)
    }
}

private const val MAX_FILES = 10

/** Search the system's shared storage index, never walk directories on a keystroke. */
@Suppress("DEPRECATION")
internal fun localFiles(context: Context, term: String, signal: CancellationSignal): List<LocalFile>? {
    val files = linkedMapOf<String, LocalFile>()
    val volumes = mutableMapOf<String, String>()
    val collection = MediaStore.Files.getContentUri("external").buildUpon()
        .appendQueryParameter("limit", "40").build()
    val projection = mutableListOf(FileColumns._ID, FileColumns.DISPLAY_NAME, FileColumns.DATA,
        FileColumns.MIME_TYPE, FileColumns.SIZE, FileColumns.DATE_MODIFIED)
    if (Build.VERSION.SDK_INT >= 29) {
        projection += FileColumns.VOLUME_NAME
        projection += FileColumns.RELATIVE_PATH
    }
    val escaped = literalLike(term)
    // Prefer prefixes, then consider fragments too, including short CJK queries.
    for (pattern in listOf("$escaped%", "%$escaped%")) {
        signal.throwIfCanceled()
        val cursor = context.contentResolver.query(
            collection, projection.toTypedArray(), "${FileColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\'",
            arrayOf(pattern), "${FileColumns.DISPLAY_NAME} COLLATE NOCASE ASC", signal,
        ) ?: return null
        cursor.use {
            while (files.size < MAX_FILES && it.moveToNext()) {
                signal.throwIfCanceled()
                val path = it.getString(2) ?: continue
                if (path in files) continue
                val file = File(path)
                val name = it.getString(1) ?: continue
                if (!file.canRead() || !name.contains(term, ignoreCase = true)) continue
                val directory = file.isDirectory
                val parent = if (Build.VERSION.SDK_INT >= 29) {
                    it.getString(7)?.trim('/') ?: file.parentFile?.name.orEmpty()
                } else file.parentFile?.name.orEmpty()
                val volume = if (Build.VERSION.SDK_INT >= 29) it.getString(6) ?: "external" else "external"
                val folder = if (Build.VERSION.SDK_INT >= 29 && (volume != "external_primary" || parent.isEmpty())) {
                    // Root folders like Android and Download can exist on several volumes.
                    val drive = volumes.getOrPut(volume) {
                        context.getSystemService(StorageManager::class.java)?.getStorageVolume(file)
                            ?.getDescription(context) ?: volume
                    }
                    if (parent.isEmpty()) drive else "$drive/$parent"
                } else parent
                val mime = if (directory) DocumentsContract.Document.MIME_TYPE_DIR else {
                    it.getString(3)?.takeUnless { value -> value.isBlank() || value == "application/octet-stream" }
                        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
                        ?: "application/octet-stream"
                }
                val uri = if (directory) {
                    val primary = Environment.getExternalStorageDirectory().path
                    val doc = when {
                        path.startsWith("$primary/") -> "primary:" + path.removePrefix("$primary/")
                        path.startsWith("/storage/") -> path.removePrefix("/storage/").replaceFirst('/', ':')
                        else -> continue
                    }
                    DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", doc)
                } else MediaStore.Files.getContentUri(volume, it.getLong(0))
                files[path] = LocalFile(name, folder, it.getLong(4), it.getLong(5) * 1000L,
                    OpenTarget.Local(uri, mime, directory, path))
            }
        }
        if (files.size >= MAX_FILES) break
    }
    return files.values.toList()
}
