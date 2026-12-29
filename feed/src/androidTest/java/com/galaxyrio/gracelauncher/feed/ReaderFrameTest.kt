package com.galaxyrio.gracelauncher.feed

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.view.allViews
import com.galaxyrio.gracelauncher.feed.data.FeedArticle
import com.galaxyrio.gracelauncher.feed.reader.ArticleBlock
import com.galaxyrio.gracelauncher.feed.reader.ReaderFrame
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReaderFrameTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val article = FeedArticle(
        37, "A local reader test", "Source", "Author", "https://example.invalid/story", 1_700_000_000_000L, "", "[]",
    )
    private val blocks = List(80) {
        ArticleBlock.Paragraph("Paragraph $it. This article is supplied entirely by the test.", "p", emptyList())
    }

    @Test fun nativeRendererAndReadingControls() = checkReader(native = true)

    @Test fun webViewRendererAndReadingControls() = checkReader(native = false)

    private fun checkReader(native: Boolean) {
        // Capture the outgoing intents without opening a chooser, browser or network connection.
        val activity = rule.activity
        fun webView() = activity.window.decorView.allViews.filterIsInstance<WebView>().singleOrNull()
        val context = object : ContextWrapper(activity) {
            val launched = mutableListOf<Intent>()
            override fun startActivity(intent: Intent) { launched += intent }
        }
        val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
        val hadPreference = prefs.contains("native_reader")
        val previous = context.nativeReader
        var backedOut = false
        try {
            context.nativeReader = native
            rule.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    FeedTheme { ReaderFrame(article, blocks, 0, retry = {}, onBack = { backedOut = true }) }
                }
            }
            val renderer = if (native) "native_article" else "article_webview"
            if (native) {
                rule.onNodeWithText(article.title).assertIsDisplayed()
                rule.onNodeWithTag("article_webview").assertDoesNotExist()
            } else {
                // A tagged AndroidView alone could be a placeholder before a fallback to native.
                rule.waitUntil(15_000) {
                    rule.runOnUiThread { webView()?.let { it.isShown && it.canScrollVertically(1) } == true }
                }
                rule.runOnIdle { assertFalse(checkNotNull(webView()).settings.javaScriptEnabled) }
                rule.onNodeWithTag("native_article").assertDoesNotExist()
            }
            rule.onNodeWithTag(renderer).assertIsDisplayed()
            val controls = rule.onNodeWithTag("feed_reader_controls")
            val share = rule.onNodeWithTag("feed_reader_share")
            val browser = rule.onNodeWithTag("feed_reader_browser")
            val middle = controls.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center.x
            val shareBounds = share.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val browserBounds = browser.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(shareBounds.center.x > middle && browserBounds.left >= shareBounds.right)

            swipe(renderer, upward = true)
            rule.waitUntil(5_000) { rule.onAllNodesWithTag("feed_reader_controls").fetchSemanticsNodes().isEmpty() }
            share.assertDoesNotExist()
            browser.assertDoesNotExist()
            if (!native) rule.runOnIdle { assertTrue(checkNotNull(webView()).canScrollVertically(-1)) }
            swipe(renderer, upward = false)
            rule.waitUntil(5_000) { rule.onAllNodesWithTag("feed_reader_controls").fetchSemanticsNodes().isNotEmpty() }
            share.assertIsDisplayed().performClick()
            browser.assertIsDisplayed().performClick()
            rule.onNodeWithTag("reader_back").performClick()
            rule.runOnIdle {
                assertTrue(backedOut)
                assertEquals(2, context.launched.size)
                val (chooser, open) = context.launched
                assertEquals(Intent.ACTION_CHOOSER, chooser.action)
                val send = checkNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
                assertEquals(Intent.ACTION_SEND, send.action)
                assertEquals("text/plain", send.type)
                assertEquals(article.title, send.getStringExtra(Intent.EXTRA_SUBJECT))
                assertEquals(article.link, send.getStringExtra(Intent.EXTRA_TEXT))
                assertEquals(Intent.ACTION_VIEW, open.action)
                assertTrue(open.hasCategory(Intent.CATEGORY_BROWSABLE))
                assertEquals(article.link, open.dataString)
            }
            rule.onNodeWithTag(renderer).assertIsDisplayed()
        } finally {
            if (hadPreference) context.nativeReader = previous else prefs.edit { remove("native_reader") }
        }
    }

    private fun swipe(renderer: String, upward: Boolean) {
        rule.onNodeWithTag(renderer).performTouchInput {
            val from = Offset(center.x, height * if (upward) .82f else .35f)
            val to = Offset(center.x, height * if (upward) .25f else .62f)
            down(from)
            for (step in 1..15) moveTo(lerp(from, to, step / 15f), delayMillis = 16)
            // Hold briefly to avoid flinging. The shorter return gesture should reveal controls mid-article.
            moveTo(to, delayMillis = 160)
            up()
        }
    }
}
