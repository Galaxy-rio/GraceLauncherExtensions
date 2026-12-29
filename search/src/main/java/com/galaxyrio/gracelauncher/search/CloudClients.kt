package com.galaxyrio.gracelauncher.search

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import com.galaxyrio.gracelauncher.search.network.CloudType
import com.galaxyrio.gracelauncher.search.network.linkId
import com.galaxyrio.gracelauncher.search.network.serverUrl

/** Clients use their own signed-in accounts. Never include credentials or send a custom URI implicitly. */
internal fun openCloudClient(context: Context, type: CloudType, url: String) {
    val link = requireNotNull(serverUrl(url))
    val path = link.pathSegments
    require(path.size >= 2 && path[path.lastIndex - 1] == "f" && type.linkId(path.last()) == path.last())
    val web = link.toString().toUri()
    val packages = when (type) {
        CloudType.Nextcloud -> listOf("com.nextcloud.client", "com.nextcloud.android.beta", "com.nextcloud.android.qa")
        CloudType.OwnCloud -> listOf("com.owncloud.android")
        CloudType.WebDav -> error("WebDAV uses the file viewer")
    }
    val client = if (type == CloudType.OwnCloud) web.buildUpon().scheme("owncloud").build() else web
    // Attempt directly so Android package visibility does not hide a usable client.
    for (target in packages) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, client).setPackage(target).addCategory(Intent.CATEGORY_BROWSABLE))
            return
        } catch (_: ActivityNotFoundException) {
            // Not installed, or this client version does not handle file links.
        } catch (_: SecurityException) {
            // A restricted profile may prevent launching this client.
        }
    }
    context.startActivity(Intent(Intent.ACTION_VIEW, web).addCategory(Intent.CATEGORY_BROWSABLE))
}
