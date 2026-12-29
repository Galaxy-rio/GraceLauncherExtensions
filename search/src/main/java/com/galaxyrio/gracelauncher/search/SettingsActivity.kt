@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.galaxyrio.gracelauncher.search

import android.Manifest
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.util.Locale

@Composable
internal fun SearchTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colors = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        dark -> darkColorScheme(
            primary = Color(0xFF8BE0CA), onPrimary = Color(0xFF071A19),
            surfaceContainer = Color(0xFF132421), surfaceBright = Color(0xFF283C37),
            secondaryContainer = Color(0xFF1D514A), onSecondaryContainer = Color(0xFFF2FAF7),
        )
        else -> lightColorScheme(
            primary = Color(0xFF0A6257), onPrimary = Color(0xFFF4FBF8),
            surfaceContainer = Color(0xFFE6F0ED), surfaceBright = Color(0xFFF9FDFB),
            secondaryContainer = Color(0xFFA8F2DE), onSecondaryContainer = Color(0xFF071A19),
        )
    }
    MaterialExpressiveTheme(colorScheme = colors, typography = searchTypography, content = content)
}

class SettingsActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.searchLocaleContext())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { SearchTheme { SettingsContent() } }
    }

    @Composable
    private fun SettingsContent() {
        var language by remember { mutableStateOf(currentLanguage()) }
        var access by remember { mutableStateOf(capabilities()) }
        var unofficial by remember { mutableStateOf(false) }
        var networkPrompt by rememberSaveable { mutableStateOf(false) }
        val prefs = remember { getSharedPreferences("permissions", MODE_PRIVATE) }
        fun refresh() {
            language = currentLanguage()
            access = capabilities()
            if (!access.files) ResultTokens.invalidate("files")
            unofficial = packageManager.checkSignatures(packageName, LAUNCHER) == PackageManager.SIGNATURE_NO_MATCH
            contentResolver.notifyChange(CAPABILITIES, null)
        }
        LifecycleResumeEffect(Unit) {
            refresh()
            onPauseOrDispose { }
        }
        val read = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
        fun toggleNetwork() {
            setNetworkAccess(!access.network)
            refresh()
            networkPrompt = false
        }
        SearchSettings(language, onLanguage = { tag ->
            if (language != tag) {
                language = tag
                if (Build.VERSION.SDK_INT >= 33) {
                    getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
                } else {
                    getSharedPreferences("ui", MODE_PRIVATE).edit { putString("language", tag) }
                    recreate()
                }
            }
        }, unofficial = unofficial, exit = ::finish, network = access.network, grantNetwork = ::toggleNetwork) {
            item {
                PermissionRow(R.string.perm_network, R.string.perm_network_summary, R.drawable.ms_language,
                    access.network, 0, 2, "perm_network") { networkPrompt = true }
            }
            item {
                PermissionRow(R.string.perm_files, R.string.perm_files_summary, R.drawable.ms_folder,
                    access.files, 1, 2, "perm_files") {
                    val permission = Manifest.permission.READ_EXTERNAL_STORAGE
                    if (Build.VERSION.SDK_INT < 30 && !access.files &&
                        (!prefs.getBoolean("asked", false) || shouldShowRequestPermissionRationale(permission))) {
                        prefs.edit { putBoolean("asked", true) }
                        read.launch(permission)
                    } else openFileSettings()
                }
            }
        }
        if (networkPrompt) NetworkPermissionDialog(access.network, ::toggleNetwork) { networkPrompt = false }
    }

    private fun openFileSettings() {
        val target = "package:$packageName".toUri()
        val options = buildList {
            if (Build.VERSION.SDK_INT >= 30) {
                add(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, target))
                add(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, target))
        }
        if (options.none { runCatching { startActivity(it) }.isSuccess }) {
            Toast.makeText(this, R.string.perm_missing, Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
internal fun NetworkPermissionDialog(granted: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.perm_network)) },
        text = { Text(stringResource(if (granted) R.string.perm_network_revoke else R.string.perm_network_message)) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("perm_confirm")) {
                Text(stringResource(if (granted) R.string.perm_revoke else R.string.perm_grant))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.perm_cancel)) } },
    )
}

@Composable
private fun PermissionRow(
    title: Int, description: Int, icon: Int, granted: Boolean, index: Int, count: Int, tag: String,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    SegmentedListItem(
        selected = false, onClick = onClick, modifier = Modifier.testTag(tag),
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = ListItemDefaults.segmentedColors(containerColor = scheme.surfaceBright),
        content = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(description)) },
        leadingContent = { Icon(painterResource(icon), null, Modifier.size(24.dp)) },
        trailingContent = {
            Text(stringResource(if (granted) R.string.perm_granted else R.string.perm_grant),
                style = MaterialTheme.typography.labelLarge, color = scheme.primary)
        },
    )
}

private fun Context.currentLanguage(): String = if (Build.VERSION.SDK_INT >= 33) {
    getSystemService(LocaleManager::class.java).applicationLocales[0]?.toLanguageTag().orEmpty()
} else getSharedPreferences("ui", Context.MODE_PRIVATE).getString("language", "").orEmpty()

// Before Android 13 apply the override only to this plugin's activities.
internal fun Context.searchLocaleContext(): Context {
    if (Build.VERSION.SDK_INT >= 33) return this
    val tag = currentLanguage()
    if (tag.isEmpty()) return this
    val config = Configuration(resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
    return createConfigurationContext(config)
}
