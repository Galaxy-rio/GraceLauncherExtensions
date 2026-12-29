package com.galaxyrio.gracelauncher.search

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.CancellationSignal
import android.widget.Toast
import com.galaxyrio.gracelauncher.search.network.CloudAccount
import com.galaxyrio.gracelauncher.search.network.CloudAccounts
import com.galaxyrio.gracelauncher.search.network.CloudResult
import com.galaxyrio.gracelauncher.search.network.CloudType
import com.galaxyrio.gracelauncher.search.network.SearchNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal fun CloudResult.openTarget() = OpenTarget.Cloud(id, name, mime, directory, size)

internal fun openDavFile(context: Context, file: CloudResult) {
    context.startActivity(Intent(context, OpenFileActivity::class.java)
        .putExtra("source", "cloud").putExtra("id", ResultTokens.put(file.openTarget())))
}

internal fun Context.cloudAccount(id: String): CloudAccount {
    check(hasNetworkAccess())
    val session = id.substringBefore('/')
    return CloudAccounts.readAll(this).first { it.session == session }
}

// Run the whole operation off the main thread, including the Android Keystore access.
// Navigating back or cancelling the transfer also cancels the current HTTP call.
internal suspend fun <T : Any> Context.withDav(
    id: String, block: (CloudAccount, CancellationSignal) -> T,
): T = withContext(Dispatchers.IO) {
    suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        continuation.resumeWith(runCatching {
            checkNotNull(SearchRequests.network(this@withDav, signal, cloud = true, session = id.substringBefore('/')) {
                val account = cloudAccount(id)
                require(account.type == CloudType.WebDav)
                block(account, signal)
            })
        })
    }
}

internal suspend fun loadDavFolder(context: Context, id: String): List<CloudResult> =
    context.withDav(id) { account, signal ->
        val url = requireNotNull(account.davUrl(id))
        require(url.encodedPath.endsWith('/'))
        val xml = SearchNetwork.request(account.listRequest(url), signal, 15, 8L * 1024 * 1024)
        account.results(xml, url)
    }

internal suspend fun copyDavAddress(context: Context, id: String): Boolean {
    val address = withContext(Dispatchers.IO) {
        runCatching { context.cloudAccount(id).openUrl(id) }.getOrNull()
    } ?: return false
    if (!context.hasNetworkAccess()) return false
    return runCatching {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(
            ClipData.newPlainText(context.getString(R.string.webdav_copy_address), address))
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(context, R.string.webdav_address_copied, Toast.LENGTH_SHORT).show()
        }
        true
    }.getOrDefault(false)
}
