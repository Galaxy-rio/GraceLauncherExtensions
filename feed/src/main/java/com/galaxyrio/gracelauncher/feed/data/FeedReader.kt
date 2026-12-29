package com.galaxyrio.gracelauncher.feed.data

import android.net.Network
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val MAX_RESPONSE_BYTES = 6 * 1024 * 1024

// A publisher's image CDN may require the page's origin. Never forward the article path,
// query, or a referrer to an unrelated host, including after redirects.
internal fun pictureReferrer(article: String, target: URL): String? {
    val page = URL(webUrl(article) ?: return null)
    if (target.protocol != "https" || !(target.host.equals(page.host, true) ||
            target.host.endsWith(".${page.host}", ignoreCase = true))) return null
    return "https://${page.authority}/"
}

internal fun InputStream.readLimited(maxBytes: Int = MAX_RESPONSE_BYTES, prefixOnly: Boolean = false): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        if (count > maxBytes - bytes.size()) {
            if (!prefixOnly) throw FeedException("format")
            bytes.write(buffer, 0, maxBytes - bytes.size())
            break
        }
        bytes.write(buffer, 0, count)
    }
    return bytes.toByteArray()
}

internal object FeedReader {
    fun local(url: String, network: Network? = null) =
        FeedCodec.parse(request(url, network = network).first, url)

    fun remote(base: String, user: String, password: String, network: Network? = null): List<FeedSnapshot> {
        val login = "Email=" + URLEncoder.encode(user, "UTF-8") +
            "&Passwd=" + URLEncoder.encode(password, "UTF-8")
        val auth = request("$base/accounts/ClientLogin", form = login, limit = 16_384, network = network)
            .first.decodeToString().lineSequence().firstOrNull { it.startsWith("Auth=") }
            ?.substringAfter('=')?.trim()?.takeIf { it.isNotEmpty() && it.all { c -> c in '!'..'~' } }
            ?: throw FeedException("auth")
        val api = "$base/reader/api/0"
        val feeds = request("$api/subscription/list?output=json", auth, network = network).first.decodeToString()
        val items = request(
            "$api/stream/contents/user/-/state/com.google/reading-list?output=json&n=100",
            auth,
            network = network,
        ).first.decodeToString()
        return parseReader(feeds, items)
    }

    /** Resolve opaque stream IDs on FreshRSS as well as URL-based IDs on other servers. */
    internal fun parseReader(subscriptions: String, stream: String): List<FeedSnapshot> {
        try {
            val listed = JSONObject(subscriptions).getJSONArray("subscriptions")
            val sources = listed.objects().mapNotNull { item ->
                val key = item.optString("id")
                val url = webUrl(
                    item.optString("url").ifBlank { key.removePrefix("feed/") }, httpsOnly = false,
                ) ?: return@mapNotNull null
                key to Source(
                    item.optString("title").ifBlank { url }.take(250), url,
                    webUrl(item.optString("iconUrl")), siteHome(url, item.optString("htmlUrl")),
                )
            }.toMap()
            if (listed.length() > 0 && sources.isEmpty()) throw FeedException("format")
            val articles = JSONObject(stream).getJSONArray("items").objects().mapNotNull { item ->
                val origin = item.optJSONObject("origin")?.optString("streamId") ?: return@mapNotNull null
                if (origin !in sources) return@mapNotNull null
                val link = webUrl(
                    item.optJSONArray("alternate")?.optJSONObject(0)?.optString("href")
                        ?: item.optJSONArray("canonical")?.optJSONObject(0)?.optString("href").orEmpty(),
                    httpsOnly = false,
                ) ?: return@mapNotNull null
                val text = item.optJSONObject("content")?.optString("content")
                    ?: item.optJSONObject("summary")?.optString("content").orEmpty()
                val thumbnail = item.optJSONArray("enclosure")?.objects()?.firstOrNull {
                    it.optString("type").startsWith("image/")
                }?.optString("href")
                val content = FeedCodec.content(text, link, webUrl(thumbnail.orEmpty()))
                origin to Article(
                    item.optString("id").ifBlank { link }.take(4096),
                    FeedCodec.plainText(item.optString("title")).ifBlank { link }.take(500),
                    content.text,
                    item.optLong("published").takeIf { it in 1..Long.MAX_VALUE / 1000 }?.times(1000),
                    link,
                    content.cover, content.images,
                    author(item), content.links,
                )
            }.groupBy({ it.first }, { it.second })
            return sources.map { (id, source) -> FeedSnapshot(source, articles[id].orEmpty()) }
        } catch (_: JSONException) {
            throw FeedException("format")
        }
    }

    private fun JSONArray.objects() = (0 until length()).asSequence().map { getJSONObject(it) }

    private fun author(item: JSONObject): String {
        fun name(value: Any?): String = when (value) {
            is JSONObject -> value.optString("name")
            is String -> value
            else -> ""
        }
        return name(item.opt("author")).ifBlank { name(item.optJSONArray("authors")?.opt(0)) }
            .trim().take(250)
    }

    fun original(url: String, image: Boolean = false, article: String? = null): Pair<ByteArray, String> =
        request(url, limit = (if (image) 4 else 3) * 1024 * 1024, image = image, article = article)

    fun image(url: String, network: Network?, icon: Boolean = false) =
        request(url, limit = if (icon) 512 * 1024 else 1024 * 1024, image = true, network = network).first

    fun siteIcons(url: String, network: Network?): List<String> {
        val (bytes, base) = request(url, limit = 128 * 1024, image = true, network = network, prefixOnly = true)
        return FeedCodec.siteIcons(bytes.decodeToString(), base)
    }

    private fun request(
        url: String,
        auth: String? = null,
        form: String? = null,
        limit: Int = MAX_RESPONSE_BYTES,
        image: Boolean = false,
        network: Network? = null,
        prefixOnly: Boolean = false,
        article: String? = null,
    ): Pair<ByteArray, String> {
        try {
            var endpoint = feedUrl(url)
            repeat(5) {
                val address = URL(endpoint)
                val connection = (network?.openConnection(address) ?: address.openConnection()) as HttpURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = if (image) 2_000 else 8_000
                    connection.readTimeout = if (image) 3_000 else 12_000
                    connection.setRequestProperty("User-Agent", "GraceFeed/1.0")
                    if (image && article != null) pictureReferrer(article, address)?.let {
                        connection.setRequestProperty("Referer", it)
                    }
                    if (auth != null) connection.setRequestProperty("Authorization", "GoogleLogin auth=$auth")
                    if (form != null) {
                        connection.requestMethod = "POST"
                        connection.doOutput = true
                        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                        connection.outputStream.use { it.write(form.toByteArray()) }
                    }
                    when (connection.responseCode) {
                        in 200..299 -> return connection.inputStream.use { it.readLimited(limit, prefixOnly) } to endpoint
                        301, 302, 303, 307, 308 -> {
                            // Never forward a login body or token, even on same-host redirects.
                            if (auth != null || form != null) throw FeedException("invalid_url")
                            endpoint = webUrl(connection.getHeaderField("Location").orEmpty(), endpoint)
                                ?: throw FeedException("invalid_url")
                        }
                        401, 403 -> throw FeedException("auth")
                        else -> throw FeedException("network")
                    }
                } finally {
                    connection.disconnect()
                }
            }
            throw FeedException("network")
        } catch (_: IOException) {
            throw FeedException("network")
        }
    }
}
