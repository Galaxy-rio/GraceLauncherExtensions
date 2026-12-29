package com.galaxyrio.gracelauncher.feed.reader

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.text.format.DateFormat
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.galaxyrio.gracelauncher.feed.R
import com.galaxyrio.gracelauncher.feed.data.FeedArticle
import com.galaxyrio.gracelauncher.feed.data.webUrl
import com.galaxyrio.gracelauncher.feed.nativeReader
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun ReaderFrame(
    article: FeedArticle?, blocks: List<ArticleBlock>, error: Int, retry: () -> Unit, onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    var native by rememberSaveable { mutableStateOf(context.nativeReader) }
    val scroll = rememberLazyListState()
    var webControls by remember { mutableStateOf(true) }
    var lastScroll by remember { mutableIntStateOf(0) }
    val threshold = with(LocalDensity.current) { 6.dp.roundToPx() }
    val nativeControls by remember { derivedStateOf { !scroll.canScrollBackward || !scroll.lastScrolledForward } }
    val top = WindowInsets.captionBar.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding() + 36.dp
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 740.dp).fillMaxSize(), contentAlignment = Alignment.Center) {
                when {
                    error != 0 -> Column(
                        Modifier.padding(24.dp).testTag("article_error"),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(stringResource(error), textAlign = TextAlign.Center)
                        if (error != R.string.article_unavailable) Button(onClick = retry) { Text(stringResource(R.string.retry)) }
                    }
                    article == null || blocks.isEmpty() -> CircularProgressIndicator()
                    native -> NativeArticle(article, articleDate(article.published), blocks, scroll, top + 80.dp, bottom, context::openBrowser)
                    else -> WebArticle(article, articleDate(article.published), blocks, top + 80.dp, bottom,
                        onScroll = { y ->
                            if (y == 0 || kotlin.math.abs(y - lastScroll) >= threshold) {
                                webControls = y == 0 || y < lastScroll
                                lastScroll = y
                            }
                        },
                        onLink = context::openBrowser, onFailure = { native = true })
                }
            }
            ReaderControls(if (native) nativeControls else webControls, top, article, onBack)
        }
    }
}

@Composable
private fun articleDate(published: Long): String {
    if (published <= 0L) return ""
    val locale = LocalConfiguration.current.locales[0]
    val use24 = DateFormat.is24HourFormat(LocalContext.current)
    val zone = ZoneId.systemDefault()
    return remember(published, locale, use24, zone) {
        val value = Instant.ofEpochMilli(published).atZone(zone)
        val time = value.format(DateTimeFormatter.ofPattern(if (use24) "HH:mm" else "h:mm a", locale))
        value.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)) + " " + time
    }
}

@Suppress("DEPRECATION")
private fun Context.openBrowser(url: String) {
    runCatching {
        val uri = requireNotNull(webUrl(url, httpsOnly = false)).toUri()
        val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        // Resolve an ordinary HTTPS URL to prefer the user's browser over publisher app links.
        val probe = Intent(Intent.ACTION_VIEW, "https://example.com".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        val browser = packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        if (browser != null && browser.exported && browser.packageName != "android" && !browser.name.contains("ResolverActivity")) {
            intent.setPackage(browser.packageName)
        }
        startActivity(intent)
    }.onFailure { Toast.makeText(this, R.string.feed_link_error, Toast.LENGTH_SHORT).show() }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ReaderControls(visible: Boolean, top: Dp, article: FeedArticle?, onBack: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val colors = ButtonDefaults.filledTonalButtonColors(
        containerColor = scheme.surfaceContainerHigh, contentColor = scheme.onSurface,
    )
    AnimatedVisibility(visible, enter = fadeIn() + slideInVertically { -it },
        exit = fadeOut() + slideOutVertically { -it }) {
        Row(Modifier.fillMaxWidth().padding(top = top + 12.dp, start = 16.dp, end = 16.dp)
            .testTag("feed_reader_controls"), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = onBack, colors = colors, shape = CircleShape, contentPadding = PaddingValues(0.dp),
                modifier = Modifier.size(48.dp).testTag("reader_back")) {
                Icon(painterResource(R.drawable.ms_arrow_back), stringResource(R.string.back))
            }
            Spacer(Modifier.weight(1f))
            if (article != null && article.link.isNotBlank()) {
                Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    FilledTonalButton(onClick = { context.shareArticle(article) }, colors = colors,
                        shape = ButtonGroupDefaults.connectedLeadingButtonShapes().shape, contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(52.dp, 48.dp).testTag("feed_reader_share")) {
                        Icon(painterResource(R.drawable.feed_share), stringResource(R.string.feed_share))
                    }
                    FilledTonalButton(onClick = { context.openBrowser(article.link) }, colors = colors,
                        shape = ButtonGroupDefaults.connectedTrailingButtonShapes().shape, contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(52.dp, 48.dp).testTag("feed_reader_browser")) {
                        Icon(painterResource(R.drawable.ms_open_in_new), stringResource(R.string.feed_browser))
                    }
                }
            }
        }
    }
}

private fun Context.shareArticle(article: FeedArticle) {
    val share = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, article.title)
        .putExtra(Intent.EXTRA_TEXT, article.link)
    runCatching { startActivity(Intent.createChooser(share, null)) }
        .onFailure { Toast.makeText(this, R.string.feed_link_error, Toast.LENGTH_SHORT).show() }
}
