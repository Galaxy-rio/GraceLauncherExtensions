package com.galaxyrio.gracelauncher.search.network

import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.galaxyrio.gracelauncher.search.CloudProfile
import com.galaxyrio.gracelauncher.search.NetworkPermissionDialog
import com.galaxyrio.gracelauncher.search.SearchRequests
import com.galaxyrio.gracelauncher.search.R
import com.galaxyrio.gracelauncher.search.hasNetworkAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CloudAuthorizationDialog(
    type: CloudType, existing: CloudProfile?, network: Boolean, grantNetwork: () -> Unit,
    onDismiss: () -> Unit, onChanged: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(existing?.server.orEmpty()) }
    val endpoint = remember(server) { serverUrl(server) }
    var user by remember { mutableStateOf(existing?.user.orEmpty()) }
    // Never prefill or persist the password in the form, including when changing servers.
    var password by remember { mutableStateOf("") }
    var failure by remember(server, user, password) { mutableStateOf<Int?>(null) }
    var removing by remember { mutableStateOf(false) }
    var requestNetwork by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<CancellationSignal?>(null) }
    val busy = pending != null
    DisposableEffect(Unit) { onDispose { pending?.cancel() } }

    fun submit() {
        val signal = CancellationSignal()
        pending = signal
        failure = null
        val delete = removing
        val address = server
        val username = user.trim()
        val secret = password
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (delete) {
                        CloudAccounts.remove(context, checkNotNull(existing).session)
                    } else {
                        val account = CloudAccount(address, username, secret, type)
                        val valid = SearchRequests.network(context, signal, cloud = true) {
                            val root = parseXml(SearchNetwork.request(account.verifyRequest(), signal, 10, 64 * 1024L))
                            root.localName == "multistatus" && root.descendants("collection").any()
                        }
                        signal.throwIfCanceled()
                        check(valid == true && context.hasNetworkAccess())
                        CloudAccounts.save(context, account, replacing = existing?.session)
                    }
                    SearchRequests.cloudChanged(context, existing?.session)
                }
                onChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (_: OperationCanceledException) {
                onDismiss()
            } catch (_: DuplicateCloudAccountException) {
                failure = R.string.cloud_duplicate
            } catch (_: Exception) {
                failure = if (delete) R.string.cloud_remove_error else R.string.cloud_error
            } finally {
                pending = null
            }
        }
    }

    if (requestNetwork && !network) {
        NetworkPermissionDialog(false, { requestNetwork = false; grantNetwork() }) { requestNetwork = false }
        return
    }
    val cancel = {
        if (removing) {
            removing = false
            failure = null
        } else onDismiss()
    }
    AlertDialog(
        onDismissRequest = { if (!busy) cancel() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (removing) stringResource(R.string.cloud_remove) else type.label, Modifier.weight(1f))
                if (existing != null && !removing) {
                    IconButton(onClick = { failure = null; removing = true }, enabled = !busy,
                        modifier = Modifier.testTag("cloud_remove")) {
                        Icon(painterResource(R.drawable.ms_delete), stringResource(R.string.cloud_remove),
                            tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        text = {
            if (removing && existing != null) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.cloud_revoke, "${existing.user} · ${existing.server}"))
                    failure?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth().testTag("cloud_server"),
                        label = { Text(stringResource(R.string.cloud_server)) }, singleLine = true, enabled = !busy,
                        isError = server.isNotBlank() && endpoint == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    if (server.isNotBlank() && endpoint == null) {
                        Text(stringResource(R.string.cloud_invalid_url), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    } else if (endpoint?.isHttps == false) {
                        Text(stringResource(R.string.cloud_http_warning), Modifier.testTag("cloud_http_warning"),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth().testTag("cloud_user"),
                        label = { Text(stringResource(R.string.cloud_user)) }, singleLine = true, enabled = !busy)
                    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth().testTag("cloud_password"),
                        label = { Text(stringResource(if (type == CloudType.WebDav) R.string.dav_password else R.string.cloud_password)) },
                        singleLine = true, enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        visualTransformation = PasswordVisualTransformation())
                    failure?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag(if (removing) "cloud_remove_confirm" else "cloud_confirm"),
                enabled = !busy && (removing || !network ||
                    (endpoint != null && user.isNotBlank() && password.isNotBlank())),
                onClick = { if (!removing && !network) requestNetwork = true else submit() },
            ) {
                Text(stringResource(when {
                    removing -> R.string.cloud_remove
                    !network -> R.string.perm_network
                    busy -> R.string.cloud_checking
                    endpoint?.isHttps == false -> R.string.cloud_http_grant
                    existing != null -> R.string.cloud_save
                    else -> R.string.perm_grant
                }))
            }
        },
        dismissButton = {
            TextButton(onClick = { if (busy) pending?.cancel() else cancel() }, enabled = !busy || !removing,
                modifier = Modifier.testTag("cloud_cancel")) {
                Text(stringResource(R.string.perm_cancel))
            }
        },
    )
}
