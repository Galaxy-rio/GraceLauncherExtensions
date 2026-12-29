package com.galaxyrio.gracelauncher.feed

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun AccountPrompt(model: FeedSettingsModel, prompt: Prompt) {
    val account = model.account
    when (prompt) {
        Prompt.Local, Prompt.Fresh, Prompt.Reader -> AddAccount(model, prompt)
        Prompt.Rename, Prompt.AddFeed -> {
            account ?: return
            val rename = prompt == Prompt.Rename
            var value by rememberSaveable { mutableStateOf(if (rename) account.name else "") }
            Editor(model, if (rename) R.string.account_name else R.string.add_feed,
                if (rename) R.string.save else R.string.add, canSubmit = value.isNotBlank(), submit = {
                    if (rename) model.update(account.copy(name = value.trim())) else model.addFeed(account.id, value)
                }) {
                Field(value, if (rename) R.string.account_name else R.string.feed_url, "value",
                    keyboard = if (rename) KeyboardType.Text else KeyboardType.Uri,
                    placeholder = if (rename) null else "https://example.org/feed.xml",
                    enabled = !model.busy) { value = if (rename) it.take(96) else it }
            }
        }
        Prompt.Interval, Prompt.Retention -> {
            account ?: return
            val interval = prompt == Prompt.Interval
            val selected = if (interval) account.intervalMinutes else account.archiveDays
            val values = if (interval) listOf(0, 15, 30, 60, 120, 240, 360, 720, 1440)
                else listOf(1, 3, 7, 14, 30, 90, 180, 365, 0)
            Editor(model, if (interval) R.string.sync_frequency else R.string.archive) {
                if (!interval) Text(stringResource(R.string.archive_description))
                Column(Modifier.selectableGroup()) {
                    values.forEach { value ->
                        Row(
                            Modifier.fillMaxWidth().testTag("choice:$value").selectable(
                                selected == value, enabled = !model.busy, role = Role.RadioButton,
                            ) {
                                if (selected == value) model.show(null)
                                else model.update(if (interval) account.copy(intervalMinutes = value)
                                    else account.copy(archiveDays = value))
                            }.heightIn(min = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected == value, onClick = null)
                            Text(if (interval) intervalLabel(value) else retentionLabel(value))
                        }
                    }
                }
            }
        }
        Prompt.Clear, Prompt.Delete, Prompt.RemoveFeed -> {
            account ?: return
            val source = model.removal
            val (title, message, confirm) = when (prompt) {
                Prompt.Clear -> Triple(R.string.clear_articles, R.string.clear_prompt, R.string.clear)
                Prompt.Delete -> Triple(R.string.delete_account, R.string.delete_prompt, R.string.delete)
                else -> Triple(R.string.remove_source, R.string.remove_prompt, R.string.remove)
            }
            Editor(model, title, confirm, destructive = true, submit = {
                when (prompt) {
                    Prompt.Clear -> model.clear(account.id)
                    Prompt.Delete -> model.delete(account.id)
                    else -> if (source != null) model.removeFeed(account.id, source.id)
                }
            }) {
                Text(stringResource(message, source?.title ?: account.name))
            }
        }
    }
}

@Composable
private fun AddAccount(model: FeedSettingsModel, type: Prompt) {
    val local = type == Prompt.Local
    val fresh = type == Prompt.Fresh
    val title = when {
        local -> R.string.local
        fresh -> R.string.freshrss
        else -> R.string.reader
    }
    val initialName = stringResource(title)
    var name by rememberSaveable { mutableStateOf(initialName) }
    var url by rememberSaveable { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    Editor(model, title, if (local) R.string.add else R.string.connect,
        canSubmit = name.isNotBlank() && (local || (url.isNotBlank() && user.isNotBlank() && password.isNotEmpty())),
        submit = { model.add(type, name, url, user, password) }) {
        Field(name, R.string.account_name, "name", enabled = !model.busy) { name = it.take(96) }
        if (!local) {
            Field(url, R.string.server, "server", enabled = !model.busy, keyboard = KeyboardType.Uri,
                placeholder = if (fresh) "https://example.org/api/greader.php" else "https://example.org") { url = it }
            Field(user, R.string.username, "username", enabled = !model.busy) { user = it }
            OutlinedTextField(
                password, onValueChange = { password = it }, singleLine = true, enabled = !model.busy,
                modifier = Modifier.fillMaxWidth().testTag("password"),
                label = { Text(stringResource(R.string.api_password)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { visible = !visible }) {
                        Icon(painterResource(if (visible) R.drawable.ms_visibility_off else R.drawable.ms_visibility),
                            stringResource(if (visible) R.string.hide_password else R.string.show_password))
                    }
                },
            )
            Text(stringResource(if (fresh) R.string.fresh_help else R.string.reader_help),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Field(
    value: String, label: Int, tag: String, enabled: Boolean, keyboard: KeyboardType = KeyboardType.Text,
    placeholder: String? = null, onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value, onValueChange = onChange, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag(tag),
        label = { Text(stringResource(label)) }, singleLine = true,
        placeholder = placeholder?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
    )
}

@Composable
private fun Editor(
    model: FeedSettingsModel, title: Int, confirm: Int? = null, canSubmit: Boolean = true,
    destructive: Boolean = false, submit: () -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!model.busy) model.show(null) },
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                content()
                if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                model.inputError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (confirm != null) TextButton(onClick = submit, enabled = canSubmit && !model.busy,
                modifier = Modifier.testTag("confirm"),
                colors = ButtonDefaults.textButtonColors(contentColor = if (destructive)
                    MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)) {
                Text(stringResource(confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = { model.show(null) }, enabled = !model.busy, modifier = Modifier.testTag("cancel")) {
                Text(stringResource(R.string.cancel))
            }
        },
        properties = DialogProperties(dismissOnBackPress = !model.busy, dismissOnClickOutside = !model.busy),
    )
}
