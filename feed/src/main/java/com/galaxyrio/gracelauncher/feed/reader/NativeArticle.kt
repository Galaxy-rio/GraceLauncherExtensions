package com.galaxyrio.gracelauncher.feed.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galaxyrio.gracelauncher.feed.data.FeedArticle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun NativeArticle(
    article: FeedArticle, date: String, blocks: List<ArticleBlock>, scroll: LazyListState,
    topPadding: Dp, bottomPadding: Dp, onLink: (String) -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize().testTag("native_article"),
        state = scroll,
        contentPadding = PaddingValues(start = 22.dp, top = topPadding, end = 22.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            val metadata = MaterialTheme.colorScheme.onSurfaceVariant
            val caption = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, lineHeight = 18.sp)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (date.isNotBlank()) Text(date, color = metadata, style = caption)
                Text(article.title, fontSize = 26.sp, lineHeight = 32.5.sp, fontWeight = FontWeight.Bold)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (article.author.isNotBlank()) Text(article.author, color = metadata, style = caption)
                    if (article.source.isNotBlank()) Text(article.source, color = metadata, style = caption)
                }
            }
        }
        items(blocks) { block ->
            when (block) {
                is ArticleBlock.Paragraph -> Paragraph(block, onLink)
                is ArticleBlock.Picture -> ArticleImage(block, article.link)
            }
        }
    }
}

@Composable
private fun Paragraph(block: ArticleBlock.Paragraph, onLink: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val body = typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 28.8.sp)
    val style = when (block.kind) {
        "h1", "h2" -> typography.headlineSmall
        "h3", "h4", "h5", "h6" -> typography.titleLarge
        "figcaption" -> typography.bodySmall.copy(color = colors.onSurfaceVariant)
        "blockquote" -> body.copy(color = colors.onSurfaceVariant)
        "pre" -> body.copy(fontFamily = FontFamily.Monospace, fontSize = 15.sp)
        else -> body
    }
    val text = buildAnnotatedString {
        if (block.kind == "li") append("•  ")
        val offset = length
        append(block.text)
        val styles = TextLinkStyles(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline))
        block.links.forEach { link ->
            addLink(LinkAnnotation.Clickable(link.url, styles) { onLink(link.url) },
                offset + link.start, offset + link.end)
        }
    }
    SelectionContainer {
        Text(text, style = style, modifier = if (block.kind == "blockquote") Modifier.padding(start = 16.dp) else Modifier)
    }
}

// Only load visible pictures. Limit concurrent transfers and sample before allocating each bitmap.
private val imageDispatcher = Dispatchers.IO.limitedParallelism(3)

@Composable
private fun ArticleImage(picture: ArticleBlock.Picture, article: String) {
    val context = LocalContext.current.applicationContext
    var failed by remember(picture.url) { mutableStateOf(false) }
    val image by produceState<Bitmap?>(initialValue = null, key1 = picture.url) {
        value = null
        val bitmap = withContext(imageDispatcher) {
            try {
                val bytes = context.originalPicture(picture.url, article) ?: return@withContext null
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                if (options.outWidth !in 1..32768 || options.outHeight !in 1..32768) return@withContext null
                options.inJustDecodeBounds = false
                options.inSampleSize = 1
                while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1600) {
                    options.inSampleSize *= 2
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (_: Exception) {
                null
            }
        }
        failed = bitmap == null
        value = bitmap
    }
    val current = image
    when {
        current != null -> Image(
            current.asImageBitmap(), picture.alt.ifBlank { null },
            Modifier.fillMaxWidth().aspectRatio((current.width.toFloat() / current.height).coerceIn(.15f, 8f)),
            contentScale = ContentScale.Fit,
        )
        !failed -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp))
        }
        picture.alt.isNotBlank() -> Text(picture.alt, style = MaterialTheme.typography.bodySmall)
    }
}
