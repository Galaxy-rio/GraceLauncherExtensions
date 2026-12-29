package com.galaxyrio.gracelauncher.feed

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.galaxyrio.gracelauncher.feed.data.FeedArticle
import com.galaxyrio.gracelauncher.feed.data.FeedRepository
import com.galaxyrio.gracelauncher.feed.reader.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class OriginalArticleActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.feedLocaleContext())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // External callers supply an ID only. Resolve the address from our own database.
        val articleId = intent.getLongExtra("article_id", -1)
        setContent {
            FeedTheme {
                val light = MaterialTheme.colorScheme.surface.luminance() > .5f
                LaunchedEffect(light) { window.immersiveReader(light) }
                var article by remember { mutableStateOf<FeedArticle?>(null) }
                var blocks by remember { mutableStateOf(emptyList<ArticleBlock>()) }
                var error by remember { mutableIntStateOf(0) }
                var attempt by remember { mutableIntStateOf(0) }
                LaunchedEffect(articleId, attempt) {
                    error = 0
                    try {
                        val current = if (articleId > 0) FeedRepository(applicationContext).article(articleId) else null
                        val url = current?.let { originalUrl(it.link) }
                        if (current == null || url == null) {
                            error = R.string.article_unavailable
                            return@LaunchedEffect
                        }
                        article = current
                        blocks = withContext(Dispatchers.IO) { applicationContext.originalBlocks(current, url) }
                        if (blocks.isEmpty()) error = R.string.no_article_text
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = R.string.original_unavailable
                    }
                }
                ReaderFrame(article, blocks, error, retry = { attempt++ }, onBack = ::finish)
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun Window.immersiveReader(light: Boolean) {
    WindowCompat.setDecorFitsSystemWindows(this, false)
    statusBarColor = android.graphics.Color.TRANSPARENT
    navigationBarColor = android.graphics.Color.TRANSPARENT
    navigationBarDividerColor = android.graphics.Color.TRANSPARENT
    if (Build.VERSION.SDK_INT >= 29) {
        isNavigationBarContrastEnforced = false
        isStatusBarContrastEnforced = false
    }
    WindowCompat.getInsetsController(this, decorView).apply {
        isAppearanceLightStatusBars = light
        isAppearanceLightNavigationBars = light
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.statusBars())
    }
}
