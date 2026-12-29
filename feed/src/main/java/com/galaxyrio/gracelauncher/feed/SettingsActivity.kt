@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.galaxyrio.gracelauncher.feed

import android.app.LocaleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.util.Locale

class SettingsActivity : ComponentActivity() {
    private val model by viewModels<FeedSettingsModel>()

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.feedLocaleContext())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FeedTheme {
                var language by remember { mutableStateOf(currentLanguage(this)) }
                LifecycleResumeEffect(Unit) {
                    language = currentLanguage(this@SettingsActivity)
                    model.refresh()
                    onPauseOrDispose { }
                }
                FeedSettings(model, language, onLanguage = { tag ->
                    if (tag != language) {
                        language = tag
                        if (Build.VERSION.SDK_INT >= 33) {
                            getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
                        } else {
                            getSharedPreferences("ui", MODE_PRIVATE).edit { putString("language", tag) }
                            recreate()
                        }
                    }
                }, exit = ::finish)
            }
        }
    }
}

internal fun Context.feedLocaleContext(): Context {
    if (Build.VERSION.SDK_INT >= 33) return this
    val tag = currentLanguage(this)
    if (tag.isEmpty()) return this
    val config = Configuration(resources.configuration)
    config.setLocale(Locale.forLanguageTag(tag))
    return createConfigurationContext(config)
}

private fun currentLanguage(context: Context): String = if (Build.VERSION.SDK_INT >= 33) {
    context.getSystemService(LocaleManager::class.java).applicationLocales[0]?.toLanguageTag().orEmpty()
} else context.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("language", "").orEmpty()

@Composable
internal fun FeedTheme(content: @Composable () -> Unit) {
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
    MaterialExpressiveTheme(colorScheme = colors, typography = feedTypography, content = content)
}

@Composable
private fun FeedSettings(model: FeedSettingsModel, language: String, onLanguage: (String) -> Unit, exit: () -> Unit) {
    val context = LocalContext.current
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) {
        model.onFileChosen(it, importing = false)
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        model.onFileChosen(it, importing = true)
    }
    fun chooseFile(importing: Boolean) {
        val id = model.account?.id ?: return
        model.prepareFile(id)
        try {
            if (importing) import.launch(arrayOf("*/*")) else export.launch("grace-feed.opml")
        } catch (_: ActivityNotFoundException) {
            model.onFileChosen(null, importing)
            model.feedback(R.string.err_picker)
        }
    }

    val resources = LocalResources.current
    LaunchedEffect(model.message) {
        model.message?.let {
            val text = if (it.importedFeeds == null) resources.getString(it.id) else {
                val count = resources.getQuantityString(R.plurals.feed_count, it.importedFeeds, it.importedFeeds)
                resources.getString(it.id, count)
            }
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
            model.dismissMessage()
        }
    }
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val wide = windowWidth >= 600.dp
    val page = if (wide && model.page == Page.Home) Page.Accounts else model.page
    val parent = page.parent?.takeUnless { wide && it == Page.Home }
    val back = { if (parent == null) exit() else model.navigate(parent) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
            if (wide) {
                val section = if (page == Page.Account || page == Page.Subscriptions) Page.Accounts else page
                SettingsScaffold(
                    stringResource(R.string.app_name), true, null,
                    Modifier.width((windowWidth * .38f).coerceAtMost(360.dp)),
                ) { directory(section, model.accounts?.size, language, model::navigate) }
            }
            key(wide) {
                SettingsPages(page, parent, back, Modifier.weight(1f)) { shown ->
                    // Deletion can refresh the account list while the old page is fading out.
                    val current = if (shown == Page.Account) model.account else null
                    var lastAccount by remember { mutableStateOf(current) }
                    if (current != null && current != lastAccount) SideEffect { lastAccount = current }
                    val displayedAccount = current ?: lastAccount
                    val title = when (shown) {
                        Page.Home -> stringResource(R.string.app_name)
                        Page.Account -> displayedAccount?.name ?: stringResource(R.string.account_settings)
                        Page.Subscriptions -> stringResource(R.string.subscriptions)
                        Page.Appearance -> stringResource(R.string.appearance)
                        Page.Language -> stringResource(R.string.language)
                        Page.About -> stringResource(R.string.about)
                        Page.Accounts -> stringResource(R.string.accounts)
                    }
                    SettingsScaffold(title, wide, back) {
                        when (shown) {
                            Page.Home -> directory(null, model.accounts?.size, language, model::navigate)
                            Page.Appearance -> appearance(context)
                            Page.Language -> languages(language, onLanguage)
                            Page.About -> about()
                            else -> {
                                if (model.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                when {
                                    model.failed -> item {
                                        TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
                                    }
                                    model.accounts == null -> item { Note(stringResource(R.string.loading)) }
                                    shown == Page.Accounts -> accounts(model)
                                    shown == Page.Account -> displayedAccount?.let { account(model, it) { chooseFile(false) } }
                                    shown == Page.Subscriptions -> subscriptions(model) { chooseFile(true) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (model.accounts != null) model.prompt?.let { prompt -> key(prompt) { AccountPrompt(model, prompt) } }
}

private fun LazyListScope.directory(selected: Page?, count: Int?, language: String, open: (Page) -> Unit) {
    item { Spacer(Modifier.height(16.dp)) }
    item { LauncherWarning() }
    item {
        Setting(stringResource(R.string.accounts), R.drawable.ms_person, 0, 4, "accounts",
            selected = selected == Page.Accounts,
            trailing = count?.takeIf { it > 0 }?.let { { Text(it.toString()) } }) { open(Page.Accounts) }
    }
    item {
        Setting(stringResource(R.string.appearance), R.drawable.ic_appearance, 1, 4, "appearance",
            selected = selected == Page.Appearance) { open(Page.Appearance) }
    }
    item {
        Setting(stringResource(R.string.language), R.drawable.ms_language, 2, 4, "language",
            languageLabel(language), selected = selected == Page.Language) { open(Page.Language) }
    }
    item {
        Setting(stringResource(R.string.about), R.drawable.ms_info, 3, 4, "about",
            selected = selected == Page.About) { open(Page.About) }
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
            Setting(languageLabel(tag), null, index, choices.size, "language:${tag.ifEmpty { "system" }}",
                trailing = { RadioButton(selected, null) }) { onLanguage(tag) }
        }
    }
}

private fun LazyListScope.about() {
    item {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 28.dp).testTag("about_description"),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(Modifier.size(92.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                // Match the central 72dp visible in a 108dp adaptive icon layer.
                Icon(painterResource(R.drawable.ic_feed_mono), null, Modifier.scale(1.5f),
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
