package com.galaxyrio.gracelauncher.feed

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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal val Page.parent: Page?
    get() = when (this) {
        Page.Home -> null
        Page.Subscriptions -> Page.Account
        Page.Account -> Page.Accounts
        else -> Page.Home
    }

private const val DurationMillis = 300

@Composable
internal fun SettingsPages(
    page: Page, parent: Page?, back: () -> Unit, modifier: Modifier,
    content: @Composable (Page) -> Unit,
) {
    val saved = rememberSaveableStateHolder()
    val state = remember { SeekableTransitionState(page) }
    val transition = rememberTransition(state, label = "Feed settings")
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
                // Keep ancestor scroll positions, discard pages popped off this path.
                val path = generateSequence(page) { it.parent }.toSet()
                Page.entries.filterNot { it in path }.forEach { saved.removeState(it.name) }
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
            val direction = if (targetState == initialState.parent) SlideDirection.End else SlideDirection.Start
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
