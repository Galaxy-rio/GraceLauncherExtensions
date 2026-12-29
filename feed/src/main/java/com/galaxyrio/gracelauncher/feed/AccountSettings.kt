package com.galaxyrio.gracelauncher.feed

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.galaxyrio.gracelauncher.feed.data.FeedAccount

@Composable
private fun FeedAccount.counts(): String {
    val feeds = pluralStringResource(R.plurals.feed_count, subscriptionCount, subscriptionCount)
    val articles = pluralStringResource(R.plurals.article_count, articleCount, articleCount)
    return "$feeds · $articles"
}

internal fun LazyListScope.accounts(model: FeedSettingsModel) {
    val list = model.accounts.orEmpty()
    val enabled = !model.busy
    section(R.string.account_list)
    if (list.isEmpty()) item { Note(stringResource(R.string.no_accounts)) }
    itemsIndexed(list, key = { _, account -> account.id }) { index, account ->
        val type = when {
            account.isLocal -> R.string.local
            account.isFreshRss -> R.string.freshrss
            else -> R.string.reader
        }
        Setting(account.name, if (account.isLocal) R.drawable.ms_folder else R.drawable.ms_cloud,
            index, list.size, "account:${account.id}",
            "${stringResource(type)} · ${account.counts()}",
            enabled = enabled) { model.openAccount(account.id) }
    }

    section(R.string.add_account)
    item {
        Setting(stringResource(R.string.local), R.drawable.ms_folder, 0, 3, "add_local",
            stringResource(R.string.local_description), enabled = enabled) { model.show(Prompt.Local) }
    }
    item {
        Setting(stringResource(R.string.freshrss), R.drawable.ms_cloud, 1, 3, "add_fresh",
            stringResource(R.string.fresh_description), enabled = enabled) { model.show(Prompt.Fresh) }
    }
    item {
        Setting(stringResource(R.string.reader), R.drawable.ms_link, 2, 3, "add_reader",
            stringResource(R.string.reader_description), enabled = enabled) { model.show(Prompt.Reader) }
    }
}

internal fun LazyListScope.account(model: FeedSettingsModel, account: FeedAccount, export: () -> Unit) {
    val enabled = !model.busy
    val id = account.id
    item { Spacer(Modifier.height(16.dp)) }
    item {
        Setting(stringResource(R.string.account_name), R.drawable.ms_edit, 0, if (account.isLocal) 2 else 1,
            "account_name", account.name, enabled = enabled) { model.show(Prompt.Rename) }
    }
    if (account.isLocal) item {
        Setting(stringResource(R.string.subscriptions), R.drawable.ms_format_list_bulleted, 1, 2, "subscriptions",
            account.counts(),
            enabled = enabled, onClick = model::openSubscriptions)
    } else item {
        Note(listOfNotNull(account.username, account.url).joinToString(" · "))
    }
    section(R.string.synchronization)
    item {
        val lastSync = account.lastSynced?.let {
            DateUtils.formatDateTime(LocalContext.current, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)
        }
        Setting(stringResource(R.string.sync_now), R.drawable.ms_update, 0, 4, "sync_now",
            lastSync?.let { stringResource(R.string.last_synced, it) } ?: stringResource(R.string.never_synced),
            enabled = enabled && (!account.isLocal || account.subscriptionCount > 0)) { model.sync(id) }
    }
    item {
        Setting(stringResource(R.string.sync_frequency), R.drawable.ms_schedule, 1, 4, "frequency",
            intervalLabel(account.intervalMinutes), enabled = enabled) { model.show(Prompt.Interval) }
    }
    item {
        Toggle(R.string.wifi_only, R.drawable.ic_wifi, 2, 4, "wifi_only", account.wifiOnly, enabled) {
            model.update(account.copy(wifiOnly = it))
        }
    }
    item {
        Toggle(R.string.charging_only, R.drawable.ms_battery_charging_full, 3, 4, "charging_only",
            account.chargingOnly, enabled) { model.update(account.copy(chargingOnly = it)) }
    }
    account.lastError?.let { code -> item { Note(stringResource(errorString(code)), error = true) } }
    item { Note(stringResource(R.string.sync_hint)) }

    section(R.string.data)
    item {
        Setting(stringResource(R.string.archive), R.drawable.ms_hourglass_empty, 0, 3, "archive",
            retentionLabel(account.archiveDays), enabled = enabled) { model.show(Prompt.Retention) }
    }
    item {
        Setting(stringResource(R.string.export_opml), R.drawable.ms_outbound, 1, 3, "export_opml",
            enabled = enabled, onClick = export)
    }
    item {
        Setting(stringResource(R.string.clear_articles), R.drawable.ms_restart_alt, 2, 3, "clear",
            enabled = enabled, destructive = true) { model.show(Prompt.Clear) }
    }
    item { Spacer(Modifier.height(16.dp)) }
    item {
        Setting(stringResource(R.string.delete_account), R.drawable.ms_delete, 0, 1, "delete",
            enabled = enabled, destructive = true) { model.show(Prompt.Delete) }
    }
}

internal fun LazyListScope.subscriptions(model: FeedSettingsModel, import: () -> Unit) {
    val enabled = !model.busy
    item { Spacer(Modifier.height(16.dp)) }
    item {
        Setting(stringResource(R.string.add_feed), R.drawable.ms_add, 0, 2, "add_feed",
            enabled = enabled) { model.show(Prompt.AddFeed) }
    }
    item {
        Setting(stringResource(R.string.import_opml), R.drawable.ic_import, 1, 2, "import_opml",
            enabled = enabled, onClick = import)
    }
    val list = model.subscriptions
    if (list.isNotEmpty()) section(R.string.subscriptions)
    itemsIndexed(list, key = { _, source -> source.id }) { index, source ->
        Setting(source.title, null, index, list.size, "feed:${source.id}", source.url,
            enabled = enabled, trailing = {
                Icon(painterResource(R.drawable.ms_delete), stringResource(R.string.remove_source))
            }) { model.show(Prompt.RemoveFeed, source.id) }
    }
}

@Composable
internal fun intervalLabel(minutes: Int): String = when (minutes) {
    0 -> stringResource(R.string.manual)
    1440 -> stringResource(R.string.daily)
    else -> if (minutes % 60 == 0) pluralStringResource(R.plurals.hours, minutes / 60, minutes / 60)
        else pluralStringResource(R.plurals.minutes, minutes, minutes)
}

@Composable
internal fun retentionLabel(days: Int): String = when (days) {
    0 -> stringResource(R.string.forever)
    else -> pluralStringResource(R.plurals.days, days, days)
}
