@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.galaxyrio.gracelauncher.feed

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsScaffold(
    title: String,
    wide: Boolean,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val colors = MaterialTheme.colorScheme
    val bar = TopAppBarDefaults.topAppBarColors(
        containerColor = colors.surfaceContainer, scrolledContainerColor = colors.surfaceContainer,
    )
    val nav: @Composable () -> Unit = {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("back")
                .padding(start = 12.dp).size(48.dp).background(colors.surfaceContainerHighest, CircleShape)) {
                Icon(painterResource(R.drawable.ms_arrow_back), stringResource(R.string.back))
            }
        }
    }
    Scaffold(
        modifier.fillMaxSize().then(if (wide) Modifier else Modifier.nestedScroll(scroll.nestedScrollConnection)),
        containerColor = colors.surfaceContainer, contentColor = colors.onSurface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            if (wide) {
                TopAppBar(
                    title = { Text(title, Modifier.padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = nav, colors = bar,
                )
            } else {
                LargeFlexibleTopAppBar(
                    title = {
                        Text(title, Modifier.padding(start = 4.dp + 16.dp * scroll.state.collapsedFraction),
                            maxLines = if (scroll.state.collapsedFraction > .5f) 1 else 2,
                            overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = nav, colors = bar, scrollBehavior = scroll,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                .imePadding().padding(horizontal = 16.dp).testTag("settings_list"),
            contentPadding = PaddingValues(bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            content = content,
        )
    }
}

internal fun LazyListScope.section(text: Int) {
    item {
        Text(stringResource(text), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() }.padding(start = 4.dp, top = 24.dp, bottom = 8.dp))
    }
}

@Composable
internal fun Setting(
    title: String, @DrawableRes icon: Int?, index: Int, count: Int, tag: String,
    summary: String? = null, enabled: Boolean = true, selected: Boolean = false,
    destructive: Boolean = false, trailing: @Composable (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val defaults = ListItemDefaults.segmentedColors(containerColor = scheme.surfaceBright)
    SegmentedListItem(
        selected = selected, onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag),
        shapes = ListItemDefaults.segmentedShapes(index, count).copy(selectedShape = CircleShape),
        colors = defaults.copy(
            selectedContainerColor = scheme.primary, selectedContentColor = scheme.onPrimary,
            selectedLeadingContentColor = scheme.onPrimary, selectedSupportingContentColor = scheme.onPrimary,
            contentColor = if (destructive) scheme.error else defaults.contentColor,
            leadingContentColor = if (destructive) scheme.error else defaults.leadingContentColor,
        ),
        content = { Text(title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (summary == null) null else ({ Text(summary, maxLines = 3, overflow = TextOverflow.Ellipsis) }),
        leadingContent = if (icon == null) null else ({ Icon(painterResource(icon), null, Modifier.size(24.dp)) }),
        trailingContent = trailing,
    )
}

@Composable
internal fun Toggle(
    title: Int, icon: Int, index: Int, count: Int, tag: String, checked: Boolean, enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright)
    val shapes = ListItemDefaults.segmentedShapes(index, count)
    SegmentedListItem(
        checked = checked, onCheckedChange = onChange, enabled = enabled, modifier = Modifier.testTag(tag),
        shapes = shapes.copy(selectedShape = shapes.shape),
        colors = colors.copy(
            selectedContainerColor = colors.containerColor,
            selectedContentColor = colors.contentColor,
            selectedLeadingContentColor = colors.leadingContentColor,
        ),
        leadingContent = { Icon(painterResource(icon), null) },
        content = { Text(stringResource(title)) },
        trailingContent = { Switch(checked, null, enabled = enabled) },
    )
}

@Composable
internal fun Note(text: String, error: Boolean = false) {
    Text(text, Modifier.padding(start = 12.dp, top = 10.dp, end = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}
