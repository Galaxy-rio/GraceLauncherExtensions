@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.galaxyrio.gracelauncher.search

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private enum class Page(val title: Int) {
    Home(R.string.app_name), Permissions(R.string.permissions), Cloud(R.string.cloud),
    Language(R.string.language), About(R.string.about)
}

@Composable
internal fun SearchSettings(
    language: String, onLanguage: (String) -> Unit, unofficial: Boolean, exit: () -> Unit,
    network: Boolean, grantNetwork: () -> Unit,
    permissions: LazyListScope.() -> Unit,
) {
    var current by rememberSaveable { mutableStateOf(Page.Home) }
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val wide = windowWidth >= 600.dp
    val page = if (wide && current == Page.Home) Page.Permissions else current
    val parent = Page.Home.takeIf { !wide && page != Page.Home }
    val back = { if (parent == null) exit() else current = parent }
    val navigate: (Page) -> Unit = { current = it }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
            if (wide) {
                SettingsScaffold(
                    stringResource(R.string.app_name), true, null,
                    Modifier.width((windowWidth * .38f).coerceAtMost(360.dp)),
                ) { directory(page, language, unofficial, navigate) }
            }
            key(wide) {
                SettingsPages(page, parent, back, Modifier.weight(1f)) { shown ->
                    val title = stringResource(shown.title)
                    when (shown) {
                        Page.Home -> SettingsScaffold(title, wide, back) {
                            directory(null, language, unofficial, navigate)
                        }
                        Page.Permissions -> SettingsScaffold(title, wide, back) {
                            item { Spacer(Modifier.height(24.dp)) }
                            permissions()
                        }
                        Page.Cloud -> CloudSettings(wide, back, network, grantNetwork)
                        Page.Language -> SettingsScaffold(title, wide, back) { languages(language, onLanguage) }
                        Page.About -> SettingsScaffold(title, wide, back) { about() }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.directory(selected: Page?, language: String, unofficial: Boolean, open: (Page) -> Unit) {
    item { Spacer(Modifier.height(16.dp)) }
    if (unofficial) item {
        Surface(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("launcher_warning"),
            shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
            Text(stringResource(R.string.launcher_warning), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
    val entries = listOf(Page.Permissions to R.drawable.ms_lock, Page.Cloud to R.drawable.ms_cloud,
        Page.Language to R.drawable.ms_language, Page.About to R.drawable.ms_info)
    entries.forEachIndexed { index, (page, icon) ->
        item {
            val scheme = MaterialTheme.colorScheme
            SegmentedListItem(
                selected = page == selected, onClick = { open(page) }, modifier = Modifier.testTag(page.name.lowercase()),
                shapes = ListItemDefaults.segmentedShapes(index, entries.size).copy(selectedShape = CircleShape),
                colors = ListItemDefaults.segmentedColors(containerColor = scheme.surfaceBright).copy(
                    selectedContainerColor = scheme.primary, selectedContentColor = scheme.onPrimary,
                    selectedLeadingContentColor = scheme.onPrimary, selectedSupportingContentColor = scheme.onPrimary,
                ),
                content = { Text(stringResource(page.title)) },
                supportingContent = if (page == Page.Language) ({ Text(languageLabel(language)) }) else null,
                leadingContent = { Icon(painterResource(icon), null, Modifier.size(24.dp)) },
            )
        }
    }
}

@Composable
private fun languageLabel(tag: String) = when {
    tag.isEmpty() -> stringResource(R.string.follow_system)
    tag.startsWith("zh") -> "简体中文"
    else -> "English"
}

private fun LazyListScope.languages(language: String, onLanguage: (String) -> Unit) {
    item { Spacer(Modifier.height(24.dp)) }
    val choices = listOf("", "en", "zh-CN")
    choices.forEachIndexed { index, tag ->
        item {
            val selected = tag.substringBefore('-') == language.substringBefore('-')
            val colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright)
            val shapes = ListItemDefaults.segmentedShapes(index, choices.size)
            SegmentedListItem(
                selected = selected, onClick = { onLanguage(tag) },
                modifier = Modifier.testTag("language:${tag.ifEmpty { "system" }}").semantics { role = Role.RadioButton },
                shapes = shapes.copy(selectedShape = shapes.shape),
                colors = colors.copy(selectedContainerColor = colors.containerColor, selectedContentColor = colors.contentColor),
                content = { Text(languageLabel(tag)) },
                trailingContent = { RadioButton(selected, null) },
            )
        }
    }
}

private fun LazyListScope.about() {
    item {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 28.dp).testTag("about_description"),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(Modifier.size(92.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                // Match the central 72dp visible in a 108dp adaptive icon layer.
                Icon(painterResource(R.drawable.ic_search_mono), null, Modifier.scale(1.5f),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.about_description), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(stringResource(R.string.version, BuildConfig.VERSION_NAME), Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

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

private const val DurationMillis = 300

@Composable
private fun SettingsPages(
    page: Page, parent: Page?, back: () -> Unit, modifier: Modifier,
    content: @Composable (Page) -> Unit,
) {
    val saved = rememberSaveableStateHolder()
    val state = remember { SeekableTransitionState(page) }
    val transition = rememberTransition(state, label = "Search settings")
    val distance = with(LocalDensity.current) { 30.dp.roundToPx() }
    var preview by remember { mutableStateOf<Float?>(null) }

    // Only commit navigation when the system completes the gesture. At the root
    // Android handles the normal exit to the calling app.
    PredictiveBackHandler(enabled = parent != null) { events ->
        try {
            events.collect { preview = it.progress }
            back()
        } finally {
            preview = null
        }
    }
    val progress = preview
    LaunchedEffect(page, progress) {
        when {
            progress != null && parent != null -> state.seekTo(progress, parent)
            state.currentState != page -> {
                state.animateTo(page)
                if (page == Page.Home) Page.entries.filterNot { it == page }.forEach { saved.removeState(it.name) }
            }
            state.targetState != page -> {
                // A cancelled swipe rewinds the same animation from the current frame.
                animate(state.fraction, 0f, animationSpec = tween((state.fraction * DurationMillis).toInt())) { value, _ ->
                    launch { if (value > 0f) state.seekTo(value) else state.snapTo(page) }
                }
            }
        }
    }

    Box(modifier.fillMaxSize().clipToBounds()) {
        transition.AnimatedContent(modifier = Modifier.fillMaxSize(), transitionSpec = {
            val direction = if (targetState == Page.Home) SlideDirection.End else SlideDirection.Start
            val enter = slideIntoContainer(direction, tween(DurationMillis, easing = FastOutSlowInEasing)) {
                it.coerceIn(-distance, distance)
            } + fadeIn(tween(210, delayMillis = 90, easing = LinearEasing))
            val exit = slideOutOfContainer(direction, tween(DurationMillis, easing = FastOutSlowInEasing)) {
                it.coerceIn(-distance, distance)
            } + fadeOut(tween(90, easing = LinearEasing))
            enter togetherWith exit
        }) { shown ->
            saved.SaveableStateProvider(shown.name) { content(shown) }
        }
        // During a crossfade the previous page is still composed and clickable.
        if (state.currentState != page || state.targetState != page) {
            Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { } })
        }
    }
}
