package com.galaxyrio.gracelauncher.search

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.galaxyrio.gracelauncher.search.network.CloudType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

internal sealed class OpenTarget(val source: String) {
    data class Local(val uri: Uri, val mime: String, val directory: Boolean, val path: String) : OpenTarget("files")
    data class Cloud(
        val id: String, val name: String = "", val mime: String = "", val directory: Boolean = false,
        val size: Long = -1L,
    ) : OpenTarget("cloud")
}

// The exported activity can only open recent results obtained through the launcher-only provider.
// Never persist the query, paths, or links. Revoking access invalidates outstanding results.
internal object ResultTokens {
    private const val EXPIRY = 10 * 60_000L
    private data class Entry(val target: OpenTarget, val time: Long)
    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun put(target: OpenTarget, now: Long = SystemClock.elapsedRealtime()): String {
        entries.values.removeAll { now - it.time !in 0 until EXPIRY }
        if (entries.size >= 256) entries.remove(entries.keys.first())
        return UUID.randomUUID().toString().also { entries[it] = Entry(target, now) }
    }

    @Synchronized
    fun resolve(id: String?, source: String?, now: Long = SystemClock.elapsedRealtime()): OpenTarget? {
        val entry = entries[id] ?: return null
        return entry.target.takeIf { it.source == source && now - entry.time in 0 until EXPIRY }
    }

    @Synchronized
    fun invalidate(source: String) {
        entries.values.removeAll { it.target.source == source }
    }

    @Synchronized
    fun invalidateAccount(session: String) {
        entries.values.removeAll { (it.target as? OpenTarget.Cloud)?.id?.substringBefore('/') == session }
    }
}

class OpenFileActivity : ComponentActivity() {
    private var operation: Job? = null
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.searchLocaleContext())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        operation = lifecycleScope.launch {
            val progress = launch {
                delay(300)
                showTransferDialog(R.string.webdav_loading_file)
            }
            var fallback: String? = null
            try {
                val target = ResultTokens.resolve(intent.getStringExtra("id"), intent.getStringExtra("source"))
                when (target) {
                    is OpenTarget.Local -> {
                        check(hasFileAccess())
                        startActivity(Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(target.uri, target.mime)
                            if (!target.directory) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        })
                    }
                    is OpenTarget.Cloud -> {
                        val account = withContext(Dispatchers.IO) { cloudAccount(target.id) }
                        val url = checkNotNull(account.openUrl(target.id))
                        if (account.type != CloudType.WebDav) {
                            openCloudClient(this@OpenFileActivity, account.type, url)
                        } else if (target.directory) {
                            startActivity(Intent(this@OpenFileActivity, WebDavBrowserActivity::class.java)
                                .putExtra("id", target.id).putExtra("name", target.name))
                        } else {
                            fallback = url
                            viewFile(target)
                        }
                    }
                    null -> error("Expired result")
                }
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = if (e is ActivityNotFoundException) R.string.webdav_no_viewer else R.string.file_unavailable
                if (fallback != null && hasNetworkAccess() && ResultTokens.resolve(intent.getStringExtra("id"), "cloud") != null) {
                    showTransferDialog(message, fallback)
                } else {
                    unavailable()
                }
            } finally {
                progress.cancel()
            }
        }
    }

    private suspend fun viewFile(target: OpenTarget.Cloud) {
        val (uri, mime) = withDav(target.id) { account, signal ->
            val data = prepareDavTransfer(applicationContext, account, target, signal)
            try {
                signal.throwIfCanceled()
                check(hasNetworkAccess())
                DavShares.issue(applicationContext, account.session, data) to data.mime
            } catch (e: Exception) {
                data.file?.delete()
                throw e
            }
        }
        try {
            check(DavShares.find(uri) != null && hasNetworkAccess())
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) {
            DavShares.discard(uri)
            throw e
        }
    }

    private fun unavailable() {
        Toast.makeText(this, R.string.file_unavailable, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun showTransferDialog(message: Int, url: String? = null) {
        fun cancel() {
            operation?.cancel()
            finish()
        }
        setContent {
            SearchTheme {
                AlertDialog(
                    onDismissRequest = ::cancel,
                    text = {
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (url == null) CircularProgressIndicator(Modifier.size(24.dp))
                            Text(stringResource(message))
                        }
                    },
                    confirmButton = {
                        if (url != null) TextButton(onClick = {
                            try {
                                check(hasNetworkAccess() && ResultTokens.resolve(intent.getStringExtra("id"), "cloud") != null)
                                startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
                                finish()
                            } catch (_: Exception) {
                                unavailable()
                            }
                        }) { Text(stringResource(R.string.webdav_open_browser)) }
                    },
                    dismissButton = {
                        TextButton(onClick = ::cancel) { Text(stringResource(R.string.webdav_cancel)) }
                    },
                )
            }
        }
    }
}
