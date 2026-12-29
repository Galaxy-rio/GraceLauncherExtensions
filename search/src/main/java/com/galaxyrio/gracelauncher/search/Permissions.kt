package com.galaxyrio.gracelauncher.search

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.edit
import androidx.core.net.toUri
import com.galaxyrio.gracelauncher.search.network.SearchNetwork

internal const val LAUNCHER = "com.galaxyrio.gracelauncher"
internal val CAPABILITIES: Uri = "content://${BuildConfig.APPLICATION_ID}.provider/capabilities".toUri()

// INTERNET is an install-time permission. Keep explicit in-app consent separate from storage.
internal fun Context.hasNetworkAccess() =
    getSharedPreferences("permissions", Context.MODE_PRIVATE).getBoolean("network", false) &&
        checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED

internal fun Context.setNetworkAccess(allow: Boolean) {
    getSharedPreferences("permissions", Context.MODE_PRIVATE).edit { putBoolean("network", allow) }
    if (!allow) SearchRequests.cancelNetwork()
}

internal fun Context.hasFileAccess() = if (Build.VERSION.SDK_INT >= 30) {
    Environment.isExternalStorageManager()
} else {
    checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
}

internal fun Context.capabilities(): Access {
    val network = hasNetworkAccess()
    return Access(network, hasFileAccess(), network && SearchNetwork.hasCloud(this))
}

internal data class Access(val network: Boolean, val files: Boolean, val cloud: Boolean)
