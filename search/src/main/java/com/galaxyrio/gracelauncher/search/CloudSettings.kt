package com.galaxyrio.gracelauncher.search

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.galaxyrio.gracelauncher.search.network.CloudAccounts
import com.galaxyrio.gracelauncher.search.network.CloudAuthorizationDialog
import com.galaxyrio.gracelauncher.search.network.CloudType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Keep credentials out of the UI model, test tags and saved instance state.
internal data class CloudProfile(val session: String, val type: CloudType, val server: String, val user: String)

@Composable
internal fun CloudSettings(wide: Boolean, back: () -> Unit, network: Boolean, grantNetwork: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var accounts by remember { mutableStateOf<List<CloudProfile>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var adding by rememberSaveable { mutableStateOf<CloudType?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }

    LifecycleResumeEffect(context) {
        revision++
        onPauseOrDispose { }
    }
    LaunchedEffect(revision) {
        failed = false
        try {
            accounts = withContext(Dispatchers.IO) {
                CloudAccounts.readAll(context).map {
                    CloudProfile(it.session, it.type, it.server.toString(), it.username)
                }
            }
            if (accounts.orEmpty().none { it.session == editing }) editing = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            accounts = null
            failed = true
        }
    }

    SettingsScaffold(stringResource(R.string.cloud), wide, back) {
        section(R.string.cloud_list)
        val rows = accounts
        when {
            failed -> item {
                TextButton(onClick = { revision++ }) { Text(stringResource(R.string.cloud_retry)) }
            }
            rows == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            rows.isEmpty() -> item {
                Text(stringResource(R.string.cloud_empty), Modifier.padding(start = 12.dp, top = 10.dp, end = 12.dp)
                    .testTag("cloud_empty"), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> itemsIndexed(rows, key = { _, account -> account.session }) { index, account ->
                CloudRow(account.type, index, rows.size, "cloud_account:${account.session}", account) {
                    editing = account.session
                }
            }
        }
        section(R.string.cloud_add)
        itemsIndexed(CloudType.entries) { index, type ->
            CloudRow(type, index, CloudType.entries.size, "cloud_add:${type.name}", enabled = rows != null) {
                adding = type
            }
        }
    }

    val existing = accounts?.find { it.session == editing }
    val type = existing?.type ?: adding ?: return
    fun dismiss() {
        adding = null
        editing = null
    }
    if (!network && existing == null) {
        NetworkPermissionDialog(false, grantNetwork, ::dismiss)
    } else {
        key(type, editing) {
            CloudAuthorizationDialog(type, existing, network, grantNetwork, onDismiss = ::dismiss) {
                dismiss()
                revision++
            }
        }
    }
}

private fun LazyListScope.section(title: Int) {
    item {
        Text(stringResource(title), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() }.padding(start = 4.dp, top = 24.dp, bottom = 8.dp))
    }
}

@Composable
private fun CloudRow(
    type: CloudType, index: Int, count: Int, tag: String,
    account: CloudProfile? = null, enabled: Boolean = true, onClick: () -> Unit,
) {
    SegmentedListItem(
        selected = false, onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag),
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
        content = {
            Text(if (account == null) type.label else "${type.label} · ${account.user}",
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = if (account == null) null else ({
            Text(account.server, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }),
        leadingContent = {
            val icon = when {
                account == null -> R.drawable.ms_add
                type == CloudType.WebDav -> R.drawable.ms_link
                else -> R.drawable.ms_cloud
            }
            Icon(painterResource(icon), null, Modifier.size(24.dp))
        },
    )
}
