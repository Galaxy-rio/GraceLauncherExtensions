package com.galaxyrio.gracelauncher.search.network

import android.content.Context
import android.os.CancellationSignal
import androidx.core.content.edit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.xml.parsers.DocumentBuilderFactory

internal data class Rate(val code: String, val rate: Double, val date: String)

/** Synchronous calls run off the UI thread. No cookies, automatic retries or redirects. */
internal object SearchNetwork {
    private const val RATES_URL = "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml"
    private const val HOUR = 3_600_000L
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
    }
    private val fileClient by lazy { client.newBuilder().readTimeout(20, TimeUnit.SECONDS).build() }

    internal fun request(request: Request, cancellation: CancellationSignal?, seconds: Long, maxBytes: Long): String =
        execute(request, cancellation, seconds) { response ->
            if (!response.isSuccessful) throw IOException("HTTP " + response.code)
            val source = response.body?.source() ?: throw IOException("Missing body")
            if (source.request(maxBytes + 1)) throw IOException("Response too large")
            source.readUtf8().removePrefix("\uFEFF")
        }

    internal fun <T> execute(
        request: Request, cancellation: CancellationSignal?, seconds: Long, consume: (Response) -> T,
    ): T {
        cancellation?.throwIfCanceled()
        if (!request.url.isHttps) {
            // Android's opt-in is process-wide. Only explicit WebDAV accounts may use HTTP.
            val origin = requireNotNull(request.tag(HttpUrl::class.java))
            require(!origin.isHttps && request.url.host == origin.host && request.url.port == origin.port &&
                request.method in setOf("PROPFIND", "REPORT", "SEARCH", "GET"))
        }
        val http = if (request.method == "GET" && request.tag(HttpUrl::class.java) != null) fileClient else client
        val call = http.newCall(request.newBuilder().header("User-Agent", "GraceSearch/1.0").build())
        call.timeout().timeout(seconds, TimeUnit.SECONDS)
        cancellation?.setOnCancelListener { call.cancel() }
        try {
            return call.execute().use(consume)
        } finally {
            cancellation?.setOnCancelListener(null)
            cancellation?.throwIfCanceled()
        }
    }

    fun suggestions(query: String, engine: String, cancellation: CancellationSignal?): List<String> {
        val endpoint = suggestionRequest(query, engine) ?: return emptyList()
        return parseSuggestions(query, request(endpoint, cancellation, 5, 64 * 1024L))
    }

    internal fun suggestionRequest(query: String, engine: String): Request? {
        if (query.isBlank() || query.length > 256 || query.any(Char::isISOControl)) return null
        val url = when (engine) {
            "google" -> "https://suggestqueries.google.com/complete/search?client=firefox&ie=utf-8&oe=utf-8"
            "bing" -> "https://www.bing.com/osjson.aspx"
            "duckduckgo" -> "https://duckduckgo.com/ac/?type=list"
            else -> return null
        }.toHttpUrl().newBuilder()
            .addQueryParameter(if (engine == "bing") "query" else "q", query)
            .build()
        return Request.Builder().url(url).header("Accept-Language", Locale.getDefault().toLanguageTag()).build()
    }

    internal fun parseSuggestions(query: String, body: String): List<String> {
        val suggestions = JSONArray(body).optJSONArray(1) ?: return emptyList()
        return (0 until suggestions.length()).asSequence()
            .mapNotNull { (suggestions.opt(it) as? String)?.trim() }
            .filter { it.length in 1..256 && !it.equals(query, true) && !it.any(Char::isISOControl) }
            .distinctBy { it.lowercase(Locale.ROOT) }.take(5).toList()
    }

    // Rates use a fixed endpoint. No amount, currency pair or search text leaves the launcher.
    private val rateLock = Any()
    private var lastFailure = 0L

    fun rates(context: Context, cancellation: CancellationSignal?): List<Rate> = synchronized(rateLock) {
        cancellation?.throwIfCanceled()
        val prefs = context.getSharedPreferences("ecb_rates", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val age = now - prefs.getLong("updated", 0L)
        val cached = prefs.getString("rates", null)?.let { xml ->
            if (age !in 0 until 7 * 24 * HOUR) null else runCatching { parseRates(xml) }.getOrNull()
        }.orEmpty()
        if ((cached.isNotEmpty() && age < 6 * HOUR) || now - lastFailure in 0 until 60_000L) {
            return@synchronized cached
        }
        try {
            val xml = request(Request.Builder().url(RATES_URL).build(), cancellation, 6, 32 * 1024L)
            val rates = parseRates(xml)
            prefs.edit { putLong("updated", now).putString("rates", xml) }
            rates
        } catch (_: Exception) {
            cancellation?.throwIfCanceled()
            lastFailure = now
            cached
        }
    }

    internal fun parseRates(xml: String): List<Rate> {
        val day = parseXml(xml).descendants("Cube").first { it.hasAttribute("time") }
        val date = LocalDate.parse(day.getAttribute("time")).toString()
        val codePattern = Regex("[A-Z]{3}")
        return buildList {
            add(Rate("EUR", 1.0, date))
            for (node in day.descendants("Cube")) {
                val code = node.getAttribute("currency")
                val rate = node.getAttribute("rate").toDoubleOrNull() ?: continue
                if (code.matches(codePattern) && rate.isFinite() && rate > 0.0) add(Rate(code, rate, date))
            }
        }.distinctBy { it.code }.also { require(it.any { item -> item.code == "USD" }) }
    }

    fun hasCloud(context: Context) = CloudAccounts.exists(context)

    private val cloudWorkers = Executors.newFixedThreadPool(4)

    fun cloud(context: Context, query: String, cancellation: CancellationSignal?): List<CloudResult> {
        if (query.isBlank() || query.length > 256 || query.any(Char::isISOControl)) return emptyList()
        cancellation?.throwIfCanceled()
        return searchAccounts(CloudAccounts.readAll(context), cancellation) { account, signal ->
            if (account.type == CloudType.WebDav) webDav(account, query, signal)
            else account.results(request(account.searchRequest(query), signal, 6, 512 * 1024L))
        }
    }

    internal fun searchAccounts(
        accounts: List<CloudAccount>, cancellation: CancellationSignal?,
        lookup: (CloudAccount, CancellationSignal) -> List<CloudResult>,
    ): List<CloudResult> {
        cancellation?.throwIfCanceled()
        if (accounts.isEmpty()) return emptyList()
        // Each OkHttp call needs its own cancel listener. The provider only has one
        // CancellationSignal, so fan it out to all the lookups for this query.
        val signals = accounts.map { CancellationSignal() }
        val tasks = accounts.mapIndexed { index, account ->
            CompletableFuture.supplyAsync({
                try {
                    cancellation?.throwIfCanceled()
                    signals[index].throwIfCanceled()
                    lookup(account, signals[index]).take(10)
                } catch (_: Exception) {
                    null // An unreachable server is distinct from a successful empty search.
                }
            }, cloudWorkers)
        }
        val done = CompletableFuture.allOf(*tasks.toTypedArray())
        cancellation?.setOnCancelListener {
            signals.forEach { it.cancel() }
            done.complete(null)
        }
        try {
            try {
                done.get(7, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                // Keep completed results. Queued servers share the same overall deadline.
            }
            cancellation?.throwIfCanceled()
            val rows = tasks.map { it.getNow(null) }
            if (rows.all { it == null }) throw IOException("All cloud services unavailable")
            // Use list positions to distinguish accounts on one host without forwarding logins or server paths.
            val counts = accounts.groupingBy { it.label }.eachCount()
            val sources = accounts.mapIndexed { index, account ->
                if (counts[account.label] == 1) account.label else "${account.label} #${index + 1}"
            }
            // Take one hit per account per round, independent of network response order.
            return buildList {
                for (rank in 0 until 10) {
                    for ((index, results) in rows.withIndex()) {
                        val file = results?.getOrNull(rank) ?: continue
                        add(if (accounts.size == 1) file else file.copy(
                            folder = "${sources[index]} · ${file.folder}".take(512),
                        ))
                        if (size == 10) return@buildList
                    }
                }
            }
        } finally {
            cancellation?.setOnCancelListener(null)
            tasks.forEachIndexed { index, task ->
                if (!task.isDone) {
                    signals[index].cancel()
                    task.cancel(false)
                }
            }
        }
    }

    private data class Listing(val time: Long, val entries: List<CloudResult>)
    private val listings = LinkedHashMap<Pair<String, HttpUrl>, Listing>()

    fun clearListings() = synchronized(listings) { listings.clear() }

    // Generic WebDAV has no required server-side search. List one level at a time
    // and reuse recent directory metadata while the user edits the same query.
    fun webDav(account: CloudAccount, query: String, cancellation: CancellationSignal?): List<CloudResult> {
        val queue = ArrayDeque<HttpUrl>()
        queue.add(account.home)
        val matches = mutableListOf<CloudResult>()
        val start = System.nanoTime()
        var visited = 0
        while (queue.isNotEmpty() && visited < 32 && matches.size < 10) {
            cancellation?.throwIfCanceled()
            val remaining = 6 - TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start)
            if (remaining <= 0) break
            val folder = queue.removeFirst()
            visited++
            val key = account.session to folder
            val cached = synchronized(listings) {
                listings[key]?.takeIf { System.nanoTime() - it.time < TimeUnit.MINUTES.toNanos(1) }
            }
            val rows = cached?.entries ?: try {
                val body = request(account.listRequest(folder), cancellation, remaining, 2 * 1024 * 1024L)
                val entries = account.results(body, folder)
                synchronized(listings) {
                    cancellation?.throwIfCanceled()
                    if (listings.size >= 32) listings.remove(listings.keys.first())
                    listings[key] = Listing(System.nanoTime(), entries)
                }
                entries
            } catch (e: IOException) {
                cancellation?.throwIfCanceled()
                if (folder == account.home) throw e
                continue // A child collection can have different access permissions.
            }
            for (entry in rows) {
                if (entry.name.contains(query, ignoreCase = true)) matches.add(entry)
                if (matches.size == 10) break
                if (entry.directory && visited + queue.size < 32) {
                    account.openUrl(entry.id)?.let { queue.add(it.toHttpUrl()) }
                }
            }
        }
        return matches
    }

    fun cloudUrl(context: Context, id: String): String? = cloudUrl(CloudAccounts.readAll(context), id)

    internal fun cloudUrl(accounts: List<CloudAccount>, id: String): String? {
        val session = id.substringBefore('/')
        return accounts.firstOrNull { it.session == session }?.openUrl(id)
    }
}

// Android's XML parser does not implement every JAXP feature. Parse character data only and
// reject declarations before the parser can read an external entity or expand a custom entity.
internal fun parseXml(xml: String): Element {
    require("<!DOCTYPE" !in xml && "<!ENTITY" !in xml)
    val builder = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
    }.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> throw IOException("External entities not allowed") }
    return builder.parse(InputSource(StringReader(xml))).documentElement
}

internal fun Element.descendants(name: String): Sequence<Element> {
    val nodes = getElementsByTagNameNS("*", name)
    return (0 until nodes.length).asSequence().map { nodes.item(it) as Element }
}
