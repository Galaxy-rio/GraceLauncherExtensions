package com.galaxyrio.gracelauncher.search.network

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

internal data class CloudResult(
    val id: String,
    val name: String,
    val folder: String,
    val mime: String,
    val size: Long,
    val modified: Long,
    val directory: Boolean,
)

internal enum class CloudType(val label: String) {
    WebDav("WebDAV"), Nextcloud("Nextcloud"), OwnCloud("ownCloud")
}

// ownCloud Infinite Scale also returns composite storage, space and item IDs in oc:fileid.
private val ownCloudResourceId = Regex("[A-Za-z0-9_-]+[$!][A-Za-z0-9_-]+(?:![A-Za-z0-9_-]+)?")

internal fun CloudType.linkId(value: String): String? {
    if (this == CloudType.WebDav || value.length !in 1..512) return null
    if (this == CloudType.OwnCloud && ownCloudResourceId.matches(value)) return value
    return value.toLongOrNull()?.takeIf { it > 0 }?.toString()
}

internal fun serverUrl(input: String): HttpUrl? {
    val text = input.trim()
    if (!text.startsWith("https://", true) && !text.startsWith("http://", true)) return null
    val authority = text.substringAfter("://").substringBefore('/')
    if (authority.isBlank() || '@' in authority || authority.endsWith(':') ||
        text.any { it == '\\' || it.isISOControl() }) return null
    return text.toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }
}

internal class CloudAccount(
    server: String,
    val username: String,
    val password: String,
    val type: CloudType,
    val session: String = UUID.randomUUID().toString(),
) {
    val server: HttpUrl = requireNotNull(serverUrl(server)).also {
        require(username.length in 1..256 && username !in setOf(".", "..") &&
            username.none { char -> char in "\\/:" || char.isISOControl() })
        require(password.length in 1..1024 && password.none(Char::isISOControl))
    }
    val label: String get() = "${type.label} · ${server.host}"
    private val dav = this.server.newBuilder().addPathSegments("remote.php/dav/").build()
    val home = if (type == CloudType.WebDav) this.server.newBuilder().addPathSegment("").build()
        else dav.newBuilder().addPathSegment("files").addPathSegment(username).addPathSegment("").build()

    private fun request(url: HttpUrl, method: String, xml: String? = null): Request {
        require(url.scheme == server.scheme && url.host == server.host && url.port == server.port)
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
        return Request.Builder().url(url)
            .tag(HttpUrl::class.java, server)
            .header("Authorization", Credentials.basic(username, password, Charsets.UTF_8))
            .method(method, xml?.toRequestBody("text/xml; charset=utf-8".toMediaType()))
            .build()
    }

    fun fileRequest(id: String, range: LongRange? = null, etag: String? = null): Request {
        require(type == CloudType.WebDav)
        val url = requireNotNull(davUrl(id))
        require(!url.encodedPath.endsWith('/'))
        return request(url, "GET").newBuilder().apply {
            header("Accept-Encoding", "identity")
            if (range != null) {
                require(!range.isEmpty() && range.first >= 0)
                header("Range", "bytes=${range.first}-${range.last}")
            }
            if (etag != null) header("If-Match", etag)
        }.build()
    }

    // Probe the authenticated user's directory only, without listing or downloading their files.
    fun verifyRequest(): Request = request(home, "PROPFIND",
        """<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>""")
        .newBuilder().header("Depth", "0").build()

    fun searchRequest(query: String): Request {
        require(type != CloudType.WebDav)
        val properties = """
            <d:prop>
              <oc:fileid/><d:displayname/><d:getcontenttype/><d:resourcetype/>
              <oc:size/><d:getlastmodified/>
            </d:prop>
        """.trimIndent()
        val term = query.xmlText()
        if (type == CloudType.OwnCloud) {
            return request(home, "REPORT", """
                <oc:search-files xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
                  $properties
                  <oc:search><oc:pattern>$term</oc:pattern><oc:limit>10</oc:limit></oc:search>
                </oc:search-files>
            """.trimIndent())
        }
        return request(dav, "SEARCH", """
            <d:searchrequest xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
              <d:basicsearch>
                <d:select>$properties</d:select>
                <d:from><d:scope>
                  <d:href>/files/${username.xmlText()}</d:href>
                  <d:depth>infinity</d:depth>
                </d:scope></d:from>
                <d:where><d:like>
                  <d:prop><d:displayname/></d:prop>
                  <d:literal>%$term%</d:literal>
                </d:like></d:where>
                <d:orderby/>
                <d:limit><d:nresults>10</d:nresults></d:limit>
              </d:basicsearch>
            </d:searchrequest>
        """.trimIndent())
    }

    fun listRequest(folder: HttpUrl): Request {
        require(type == CloudType.WebDav && folder.encodedPath.startsWith(home.encodedPath))
        return request(folder, "PROPFIND", """
            <d:propfind xmlns:d="DAV:"><d:prop>
                <d:displayname/><d:resourcetype/><d:getcontentlength/><d:getcontenttype/><d:getlastmodified/>
            </d:prop></d:propfind>
        """.trimIndent()).newBuilder().header("Depth", "1").build()
    }

    // Only accept direct children beneath the authorized directory. Do not follow
    // server-provided authorities, including absolute links to another DAV server.
    private fun child(folder: HttpUrl, href: String): HttpUrl? {
        val url = folder.resolve(href) ?: return null
        if (url.host != server.host || url.port != server.port || url.scheme != server.scheme ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
        val segments = url.pathSegments.dropLastWhile { it.isEmpty() }
        if (segments.dropLast(1) != folder.pathSegments.dropLast(1)) return null
        val last = segments.lastOrNull() ?: return null
        if (last.any { it == '/' || it == '\\' || it.isISOControl() }) return null
        return folder.newBuilder().addPathSegment(last).build()
    }

    fun results(xml: String, folder: HttpUrl = home): List<CloudResult> {
        val root = parseXml(xml)
        require(root.localName == "multistatus")
        return root.descendants("response").mapNotNull { item ->
            fun text(name: String) = item.descendants(name).firstOrNull()?.textContent?.trim().orEmpty()
            val directory = item.descendants("collection").any()
            val fileId: String
            val relative: List<String>
            if (type == CloudType.WebDav) {
                val url = child(folder, text("href")) ?: return@mapNotNull null
                relative = url.pathSegments.drop(home.pathSegments.size - 1)
                fileId = url.encodedPath + if (directory) "/" else ""
            } else {
                fileId = type.linkId(text("fileid")) ?: return@mapNotNull null
                val path = home.resolve(text("href"))?.pathSegments.orEmpty().filter { it.isNotEmpty() }
                val files = path.indices.firstOrNull { index ->
                    path[index] == "files" && path.getOrNull(index + 1) == username
                } ?: path.indexOf("files")
                relative = if (files >= 0) path.drop(files + 2) else emptyList()
            }
            val name = text("displayname").ifBlank { relative.lastOrNull().orEmpty() }
            if (name.isBlank() || name.length > 512 || name.any(Char::isISOControl)) return@mapNotNull null
            val date = runCatching {
                ZonedDateTime.parse(text("getlastmodified"), DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli()
            }.getOrDefault(0L)
            CloudResult(
                id = "$session/$fileId",
                name = name,
                folder = relative.dropLast(1).joinToString("/", prefix = "/").take(512),
                mime = if (directory) "vnd.android.document/directory" else
                    text("getcontenttype").take(128).ifBlank { "application/octet-stream" },
                size = text("getcontentlength").toLongOrNull() ?: text("size").toLongOrNull() ?: -1,
                modified = date,
                directory = directory,
            )
        }.distinctBy { it.id }.toList()
    }

    // Resolve using the account's origin only. Never accept a URL passed in by another app.
    fun davUrl(id: String): HttpUrl? {
        if (type != CloudType.WebDav || id.substringBefore('/') != session) return null
        val path = id.substringAfter('/')
        if (!path.startsWith(home.encodedPath)) return null
        return server.newBuilder().encodedPath(path).build().takeIf { url ->
            url.encodedPath == path && url.pathSegments.drop(home.pathSegments.size - 1).none { segment ->
                segment.any { it == '/' || it == '\\' || it.isISOControl() }
            }
        }
    }

    /** These URLs work in the cloud app or a signed-in browser. Old results expire on account change. */
    fun openUrl(id: String): String? {
        if (id.substringBefore('/') != session) return null
        if (type == CloudType.WebDav) return davUrl(id)?.toUri()?.toASCIIString()
        val fileId = type.linkId(id.substringAfter('/')) ?: return null
        return server.newBuilder().addPathSegment("f").addPathSegment(fileId).build().toString()
    }
}

private fun String.xmlText() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
