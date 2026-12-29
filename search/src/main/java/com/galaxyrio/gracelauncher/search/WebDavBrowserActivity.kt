package com.galaxyrio.gracelauncher.search

import android.content.Context
import android.os.Bundle
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.galaxyrio.gracelauncher.search.network.CloudResult
import com.galaxyrio.gracelauncher.search.network.CloudType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class WebDavBrowserActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.searchLocaleContext())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("id") ?: return finish()
        val name = intent.getStringExtra("name") ?: return finish()
        enableEdgeToEdge()
        setContent {
            SearchTheme {
                WebDavBrowser(
                    id, name, onExit = ::finish,
                    load = { loadDavFolder(this, it) },
                    open = { openDavFile(this, it) },
                    copy = { copyDavAddress(this, it) },
                )
            }
        }
    }
}

private data class Folder(val id: String, val name: String)

private val folderStackSaver = listSaver<List<Folder>, String>(
    save = { stack -> stack.flatMap { listOf(it.id, it.name) } },
    restore = { entries -> entries.chunked(2).map { (id, name) -> Folder(id, name) } },
)

@Composable
internal fun WebDavBrowser(
    id: String, name: String, onExit: () -> Unit,
    load: suspend (String) -> List<CloudResult>,
    open: (CloudResult) -> Unit,
    copy: suspend (String) -> Boolean,
) {
    // Only descend through entries returned by this account. Back stops at the original search result.
    var stack by rememberSaveable(id, stateSaver = folderStackSaver) { mutableStateOf(listOf(Folder(id, name))) }
    val back = { if (stack.size == 1) onExit() else stack = stack.dropLast(1) }
    BackHandler(enabled = stack.size > 1, onBack = back)
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val wide = width >= 600.dp
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
            if (wide) {
                SettingsScaffold(CloudType.WebDav.label, true, null, Modifier.width((width * .38f).coerceAtMost(360.dp))) {
                    item { Spacer(Modifier.height(16.dp)) }
                    itemsIndexed(stack, key = { _, folder -> folder.id }) { index, folder ->
                        val colors = MaterialTheme.colorScheme
                        SegmentedListItem(
                            selected = index == stack.lastIndex, onClick = { stack = stack.take(index + 1) },
                            shapes = ListItemDefaults.segmentedShapes(index, stack.size).copy(selectedShape = CircleShape),
                            colors = ListItemDefaults.segmentedColors(containerColor = colors.surfaceBright).copy(
                                selectedContainerColor = colors.primary, selectedContentColor = colors.onPrimary,
                                selectedLeadingContentColor = colors.onPrimary,
                            ),
                            leadingContent = { Icon(painterResource(R.drawable.ms_folder), null) },
                            content = { Text(folder.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
            val folder = stack.last()
            key(folder.id) {
                FolderContents(folder, wide, back, load, copy) { entry ->
                    if (entry.directory) stack = stack + Folder(entry.id, entry.name) else open(entry)
                }
            }
        }
    }
}

@Composable
private fun FolderContents(
    folder: Folder, wide: Boolean, back: () -> Unit,
    load: suspend (String) -> List<CloudResult>,
    copy: suspend (String) -> Boolean, onOpen: (CloudResult) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<CloudResult>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        revision++
        onPauseOrDispose { }
    }
    val request = revision
    LaunchedEffect(request) {
        if (request == 0) return@LaunchedEffect
        failed = false
        try {
            rows = load(folder.id).sortedWith(compareByDescending<CloudResult> { it.directory }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            rows = null
            failed = true
        }
    }
    SettingsScaffold(folder.name, wide, back) {
        item { Spacer(Modifier.height(16.dp)) }
        val entries = rows
        when {
            failed -> item {
                TextButton(onClick = { revision++ }, modifier = Modifier.testTag("dav_retry")) {
                    Text(stringResource(R.string.webdav_retry))
                }
            }
            entries == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            entries.isEmpty() -> item {
                Text(stringResource(R.string.webdav_empty), Modifier.padding(12.dp).testTag("dav_empty"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> itemsIndexed(entries, key = { _, file -> file.id }) { index, file ->
                SegmentedListItem(
                    selected = false, onClick = { onOpen(file) },
                    shapes = ListItemDefaults.segmentedShapes(index, entries.size),
                    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
                    content = { Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = if (file.directory || file.size < 0) null else ({
                        Text(Formatter.formatShortFileSize(context, file.size))
                    }),
                    leadingContent = {
                        Icon(painterResource(if (file.directory) R.drawable.ms_folder else R.drawable.dav_document), null)
                    },
                    trailingContent = {
                        IconButton(modifier = Modifier.testTag("dav_copy"), onClick = {
                            scope.launch {
                                if (!copy(file.id)) Toast.makeText(context, R.string.file_unavailable, Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Icon(painterResource(R.drawable.search_copy), stringResource(R.string.webdav_copy_address))
                        }
                    },
                )
            }
        }
    }
}
