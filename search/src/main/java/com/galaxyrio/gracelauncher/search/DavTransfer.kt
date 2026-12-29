package com.galaxyrio.gracelauncher.search

import android.content.Context
import android.os.CancellationSignal
import android.webkit.MimeTypeMap
import com.galaxyrio.gracelauncher.search.network.CloudAccount
import com.galaxyrio.gracelauncher.search.network.SearchNetwork
import okhttp3.Response
import java.io.File
import java.io.IOException

private const val BLOCK = 512 * 1024
private const val FREE_SPACE_RESERVE = 64L * 1024 * 1024
private val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
private val mimePattern = Regex("[a-z0-9.+_-]+/[a-z0-9.+_-]+")

private fun mimeFor(name: String, vararg types: String?): String {
    for (value in types) {
        val type = value?.substringBefore(';')?.trim()?.lowercase() ?: continue
        if (type != "application/octet-stream" && mimePattern.matches(type)) return type
    }
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: "application/octet-stream"
}

internal data class DavTransfer(
    val name: String, val mime: String, val size: Long,
    val file: File? = null, val ranges: DavRanges? = null,
)

// The server may ignore Range. Only a validated 206 can be used for a seekable, remote descriptor.
private fun Response.checkedRange(start: Long, end: Long, expectedSize: Long? = null): Pair<Long, ByteArray> {
    if (code != 206) throw IOException("Range request failed")
    val parts = contentRange.matchEntire(header("Content-Range").orEmpty())?.groupValues
        ?: throw IOException("Missing byte range")
    val total = parts[3].toLong()
    val last = parts[2].toLong()
    require(total > start && (expectedSize == null || total == expectedSize))
    require(parts[1].toLong() == start && last in start..minOf(end, total - 1))
    val length = last - start + 1
    val source = checkNotNull(body).source()
    require(length in 1..BLOCK.toLong() && !source.request(length + 1))
    return total to source.readByteArray(length)
}

// One block shared by the open descriptors of a file. Avoid a round trip for every small read.
internal class DavRanges(
    private val account: CloudAccount, private val id: String, private val total: Long,
    private val etag: String?, initial: ByteArray,
) {
    private var start = 0L
    private var block = initial

    @Synchronized
    fun read(offset: Long, length: Int, out: ByteArray, signal: CancellationSignal): Int {
        signal.throwIfCanceled()
        require(offset >= 0 && length in 0..out.size)
        var copied = 0
        while (copied < length && offset < total - copied) {
            val position = offset + copied
            if (position < start || position - start >= block.size) {
                val end = position + minOf(total - position, BLOCK.toLong()) - 1
                val request = account.fileRequest(id, position..end, etag)
                block = SearchNetwork.execute(request, signal, 20) { response ->
                    response.checkedRange(position, end, total).second
                }
                start = position
            }
            val index = (position - start).toInt()
            val count = minOf(block.size - index, length - copied)
            block.copyInto(out, copied, index, index + count)
            copied += count
        }
        return copied
    }
}

// A normal read-only descriptor gives apps random access even on servers without byte ranges.
// This directory is private to Grace Search. No user-controlled filename is ever used on disk.
private fun cacheResponse(context: Context, response: Response, signal: CancellationSignal): File {
    val body = checkNotNull(response.body)
    val dir = DavShares.directory(context)
    val budget = dir.usableSpace - FREE_SPACE_RESERVE
    if (body.contentLength() > budget) throw IOException("Not enough cache space")
    val file = File.createTempFile("dav-", ".tmp", dir)
    try {
        file.outputStream().use { output ->
            val input = body.byteStream()
            val buffer = ByteArray(64 * 1024)
            var remaining = budget
            while (true) {
                signal.throwIfCanceled()
                val count = input.read(buffer)
                if (count == -1) break
                remaining -= count
                if (remaining < 0) throw IOException("Not enough cache space")
                output.write(buffer, 0, count)
            }
        }
        return file
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

internal fun prepareDavTransfer(
    context: Context, account: CloudAccount, target: OpenTarget.Cloud, signal: CancellationSignal,
): DavTransfer {
    require(!target.directory)
    val name = target.name.replace('/', '_').replace('\\', '_').takeUnless { it.isBlank() || it == "." || it == ".." }
        ?: "file"
    val range = if (target.size == 0L) null else 0L until BLOCK.toLong()
    var staged: File? = null
    fun fetch(requested: LongRange?): DavTransfer? {
        val request = account.fileRequest(target.id, requested)
        // Idle sockets still time out. A continuous transfer of a large file can take minutes.
        return SearchNetwork.execute(request, signal, 0) { response ->
            val mime = mimeFor(name, response.header("Content-Type"), target.mime)
            when (response.code) {
                200 -> {
                    val file = cacheResponse(context, response, signal)
                    staged = file
                    DavTransfer(name, mime, file.length(), file = file)
                }
                206 -> {
                    val (total, initial) = response.checkedRange(0, checkNotNull(requested).last)
                    val etag = response.header("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') }
                    DavTransfer(name, mime, total, ranges = DavRanges(account, target.id, total, etag, initial))
                }
                416 -> null // An empty file, stale length, or a server rejecting Range.
                else -> throw IOException("HTTP " + response.code)
            }
        }
    }
    try {
        fetch(range)?.let { return it }
        if (range != null) fetch(null)?.let { return it }
        throw IOException("Unreadable file")
    } catch (e: Exception) {
        // Cancellation can arrive as the response closes, after the cache file was finished.
        staged?.delete()
        throw e
    }
}
