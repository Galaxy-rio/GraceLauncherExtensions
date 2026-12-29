package com.galaxyrio.gracelauncher.feed.reader

import android.content.Context
import android.graphics.BitmapFactory
import android.view.View
import android.webkit.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.galaxyrio.gracelauncher.feed.data.FeedArticle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.Semaphore

private const val DOCUMENT = "${READER_ORIGIN}reader.html"

private class ArticleClient(
    private val context: Context,
    private val article: String,
    private val page: ArticleHtml,
    private val onLink: (String) -> Unit,
    private val onFailure: () -> Unit,
) : WebViewClient() {
    // Some WebView versions fetch all images eagerly when scripting is disabled.
    private val downloads = Semaphore(3, true)
    @Volatile var released = false

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (request.isForMainFrame) page.links[request.url.toString()]?.let(onLink)
        return true
    }

    // WebView calls this off the UI thread. Never fall through to its own network stack.
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        if (request.isForMainFrame && request.url.toString() == DOCUMENT && !released) {
            return WebResourceResponse("text/html", "utf-8", 200, "OK",
                mapOf("Cache-Control" to "no-store"), page.html.byteInputStream())
        }
        val url = page.pictures[request.url.toString()]
        if (request.isForMainFrame || request.method != "GET" || url == null) return blocked()
        if (released) return blocked()
        val bytes = try {
            downloads.acquire()
            try {
                if (released) return blocked()
                context.originalPicture(url, article)
            } finally {
                downloads.release()
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (_: Exception) {
            null
        } ?: return blocked()
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
        val mime = info.outMimeType ?: return blocked()
        if (!mime.startsWith("image/") || info.outWidth !in 1..32768 || info.outHeight !in 1..32768) return blocked()
        return WebResourceResponse(mime, null, 200, "OK",
            mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"), bytes.inputStream())
    }

    private fun blocked() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), null)

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) onFailure()
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onFailure()
        return true
    }
}

@Composable
internal fun WebArticle(
    article: FeedArticle,
    date: String,
    blocks: List<ArticleBlock>,
    topPadding: Dp,
    bottomPadding: Dp,
    onScroll: (Int) -> Unit,
    onLink: (String) -> Unit,
    onFailure: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val style = with(LocalDensity.current) {
        ArticleStyle(colors.surface.toArgb(), colors.onSurface.toArgb(), colors.onSurfaceVariant.toArgb(),
            colors.primary.toArgb(), topPadding.value, bottomPadding.value, 12.sp.toDp().value,
            26.sp.toDp().value, 18.sp.toDp().value)
    }
    val document by produceState<ArticleHtml?>(null, article, date, blocks, style) {
        value = withContext(Dispatchers.Default) { articleHtml(article, date, blocks, style) }
    }
    val scroll by rememberUpdatedState(onScroll)
    val openLink by rememberUpdatedState(onLink)
    val failed by rememberUpdatedState(onFailure)
    val page = document ?: return
    key(page) {
        val app = LocalContext.current.applicationContext
        val client = remember { ArticleClient(app, article.link, page, { openLink(it) }, { failed() }) }
        AndroidView<View>(
            modifier = Modifier.fillMaxSize().testTag("article_webview"),
            factory = { context ->
                val webView = try {
                    WebView(context)
                } catch (_: RuntimeException) {
                    // The system WebView package can be missing, disabled or updating.
                    return@AndroidView View(context).apply { post { failed() } }
                }
                webView.apply {
                    setBackgroundColor(style.surface)
                    isVerticalScrollBarEnabled = false
                    settings.apply {
                        javaScriptEnabled = false
                        domStorageEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        setSupportMultipleWindows(false)
                        // CSS already incorporates Android's size-specific sp scaling.
                        textZoom = 100
                    }
                    webViewClient = client
                    setOnScrollChangeListener { _, _, y, _, _ -> scroll(y.coerceAtLeast(0)) }
                    // Serve the main frame through the same local interceptor as its pictures.
                    loadUrl(DOCUMENT)
                }
            },
            onRelease = {
                client.released = true
                (it as? WebView)?.destroy()
            },
        )
    }
}
