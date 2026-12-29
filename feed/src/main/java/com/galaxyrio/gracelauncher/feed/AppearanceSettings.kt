package com.galaxyrio.gracelauncher.feed

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleResumeEffect

private const val LAUNCHER = "com.galaxyrio.gracelauncher"
private const val IGNORE_SIGNATURE = "ignore_launcher_signature"
private const val NATIVE_READER = "native_reader"

private val Context.uiPreferences get() = getSharedPreferences("ui", Context.MODE_PRIVATE)

internal var Context.nativeReader: Boolean
    get() = uiPreferences.getBoolean(NATIVE_READER, false)
    set(value) = uiPreferences.edit { putBoolean(NATIVE_READER, value) }

@Composable
internal fun LauncherWarning() {
    val context = LocalContext.current
    var visible by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        // Unknown package means Grace Launcher is absent. A mismatch is advisory only.
        visible = !context.uiPreferences.getBoolean(IGNORE_SIGNATURE, false) &&
            context.packageManager.checkSignatures(context.packageName, LAUNCHER) == PackageManager.SIGNATURE_NO_MATCH
        onPauseOrDispose { }
    }
    if (!visible) return
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("launcher_warning"),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 8.dp)) {
            Text(stringResource(R.string.unofficial_launcher), Modifier.padding(end = 8.dp),
                style = MaterialTheme.typography.titleMedium)
            TextButton(
                onClick = {
                    context.uiPreferences.edit { putBoolean(IGNORE_SIGNATURE, true) }
                    visible = false
                },
                modifier = Modifier.align(Alignment.End).testTag("ignore_launcher"),
            ) {
                Text(stringResource(R.string.ignore), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

internal fun LazyListScope.appearance(context: Context) {
    section(R.string.original_mode)
    item {
        var native by remember { mutableStateOf(context.nativeReader) }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            Setting(stringResource(R.string.mode_web), null, 0, 2, "mode_web",
                stringResource(R.string.mode_web_hint), trailing = { RadioButton(!native, null) }) {
                context.nativeReader = false
                native = false
            }
            Setting(stringResource(R.string.mode_native), null, 1, 2, "mode_native",
                stringResource(R.string.mode_native_hint), trailing = { RadioButton(native, null) }) {
                context.nativeReader = true
                native = true
            }
        }
    }
}
