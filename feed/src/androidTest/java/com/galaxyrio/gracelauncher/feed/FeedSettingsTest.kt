package com.galaxyrio.gracelauncher.feed

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.BackEventCompat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.feed.data.FeedRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class FeedSettingsTest {
    @get:Rule val rule = createAndroidComposeRule<SettingsActivity>()
    private val repository = FeedRepository(InstrumentationRegistry.getInstrumentation().targetContext)

    private fun showSetting(tag: String) {
        rule.onAllNodesWithTag("settings_list").onLast().performScrollToNode(hasTestTag(tag))
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun clickSetting(tag: String) {
        showSetting(tag)
        rule.onNodeWithTag(tag).performClick()
    }

    private fun openRoot(tag: String) {
        rule.onAllNodesWithTag("settings_list").onFirst().performScrollToNode(hasTestTag(tag))
        rule.onNodeWithTag(tag).performClick()
    }

    @Test fun pageMotionMovesOnlyTheActivePaneAndReversesOnBack() {
        val wide = rule.activity.resources.configuration.screenWidthDp >= 600
        val rtl = rule.activity.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val direction = if (rtl) -1 else 1
        fun x(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x
        rule.onAllNodesWithTag("settings_list").onFirst().performScrollToNode(hasTestTag("language"))
        val directoryX = x("language")
        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithTag("language").performClick()
            rule.mainClock.advanceTimeBy(112)
            val entering = x("language:system")
            if (wide) assertEquals(directoryX, x("language"), 0f)
            else assertTrue((x("language") - directoryX) * direction < 0f)
            rule.mainClock.advanceTimeBy(400)
            val resting = x("language:system")
            assertTrue((entering - resting) * direction > 0f)
            if (!wide) {
                rule.onNodeWithTag("back").performClick()
                rule.mainClock.advanceTimeBy(112)
                assertTrue((x("language:system") - resting) * direction > 0f)
                assertTrue((x("language") - directoryX) * direction < 0f)
                rule.mainClock.advanceTimeBy(400)
                assertEquals(directoryX, x("language"), 0f)
                rule.onNodeWithTag("language:system").assertDoesNotExist()
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
    }

    @Test fun predictiveBackCanBeCancelledAndCompletedInsideSettings() {
        if (rule.activity.resources.configuration.screenWidthDp < 600) {
            openRoot("language")
            checkPredictiveBack(child = "language:system", parent = "language")
        }
        // On a two-pane screen a top-level back exits the activity, so use a nested page.
        val id = runBlocking { repository.addLocal("Motion-${UUID.randomUUID()}") }
        try {
            rule.activityRule.scenario.recreate()
            openRoot("accounts")
            clickSetting("account:$id")
            clickSetting("subscriptions")
            checkPredictiveBack(child = "add_feed", parent = "subscriptions")
        } finally {
            runBlocking { repository.delete(id) }
        }
    }

    private fun checkPredictiveBack(child: String, parent: String) {
        val dispatcher = rule.activity.onBackPressedDispatcher
        fun event(progress: Float) = BackEventCompat(0f, 300f, progress, BackEventCompat.EDGE_LEFT)
        rule.waitForIdle()
        for (cancel in listOf(true, false)) {
            rule.mainClock.autoAdvance = false
            try {
                rule.runOnUiThread { dispatcher.dispatchOnBackStarted(event(0f)) }
                rule.mainClock.advanceTimeByFrame()
                rule.runOnUiThread { dispatcher.dispatchOnBackProgressed(event(.55f)) }
                rule.mainClock.advanceTimeBy(64)
                rule.onNodeWithTag(parent).assertExists()
                rule.onNodeWithTag(child).assertExists()
                rule.runOnUiThread {
                    if (cancel) dispatcher.dispatchOnBackCancelled() else dispatcher.onBackPressed()
                }
            } finally {
                rule.mainClock.autoAdvance = true
            }
            rule.waitForIdle()
            rule.onNodeWithTag(if (cancel) child else parent).assertIsDisplayed()
            rule.onNodeWithTag(if (cancel) parent else child).assertDoesNotExist()
        }
    }

    @Test fun signatureWarningMatchesInstallationAndRemembersDismissal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
        val mismatched = context.packageManager.checkSignatures(
            context.packageName, "com.galaxyrio.gracelauncher"
        ) == PackageManager.SIGNATURE_NO_MATCH
        val key = "ignore_launcher_signature"
        if (!mismatched || preferences.getBoolean(key, false)) {
            rule.onNodeWithTag("launcher_warning").assertDoesNotExist()
            return
        }
        try {
            rule.onNodeWithTag("launcher_warning").assertIsDisplayed()
            rule.onNodeWithTag("ignore_launcher").performClick()
            rule.onNodeWithTag("launcher_warning").assertDoesNotExist()
            rule.activityRule.scenario.recreate()
            rule.waitForIdle()
            rule.onNodeWithTag("launcher_warning").assertDoesNotExist()
        } finally {
            preferences.edit { remove(key) }
        }
    }

    @Test fun readingModePersistsWhenSettingsReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val oldMode = context.nativeReader
        try {
            openRoot("appearance")
            rule.onNodeWithTag("mode_native").performClick()
            rule.runOnIdle { org.junit.Assert.assertTrue(context.nativeReader) }
            rule.activityRule.scenario.recreate()
            rule.waitForIdle()
            rule.runOnIdle { org.junit.Assert.assertTrue(context.nativeReader) }
            rule.onNodeWithTag("mode_web").performClick()
            rule.runOnIdle { org.junit.Assert.assertFalse(context.nativeReader) }
        } finally {
            context.nativeReader = oldMode
        }
    }

    @Test fun languageAndAbout() {
        openRoot("language")
        rule.onNodeWithTag("language:system").assertExists()
        rule.onNodeWithTag("language:en").assertExists()
        rule.onNodeWithTag("language:zh-CN").assertExists()
        if (rule.activity.resources.configuration.screenWidthDp < 600) rule.onNodeWithTag("back").performClick()
        openRoot("about")
        rule.onNodeWithTag("about_description").assertExists()
    }

    @Test fun bothServerFormsRequireCredentials() {
        rule.onNodeWithTag("accounts").performClick()
        listOf("add_fresh", "add_reader").forEach {
            clickSetting(it)
            rule.onNodeWithTag("server").performTextReplacement("https://example.invalid")
            rule.onNodeWithTag("confirm").assertIsNotEnabled()
            rule.onNodeWithTag("username").performTextReplacement("user")
            rule.onNodeWithTag("password").performTextReplacement("pass")
            rule.onNodeWithTag("confirm").assertIsEnabled()
            rule.onNodeWithTag("cancel").performClick()
        }
    }

    @Test fun localAccountSettingsAndConfirmation() {
        val name = "UI-" + UUID.randomUUID()
        fun account() = runBlocking { repository.accounts().firstOrNull { it.name == name } }
        try {
            rule.onNodeWithTag("accounts").performClick()
            clickSetting("add_local")
            rule.onNodeWithTag("name").performTextReplacement(name)
            rule.onNodeWithTag("confirm").performClick()
            rule.waitUntil(5_000) { account() != null }
            clickSetting("subscriptions")
            showSetting("add_feed")
            showSetting("import_opml")
            rule.onNodeWithTag("back").performClick()
            clickSetting("frequency")
            rule.onNodeWithTag("choice:60").performScrollTo().performClick()
            rule.waitUntil(5_000) { account()?.intervalMinutes == 60 }
            clickSetting("wifi_only")
            rule.waitUntil(5_000) { account()?.wifiOnly == true }
            clickSetting("charging_only")
            rule.waitUntil(5_000) { account()?.chargingOnly == true }
            clickSetting("archive")
            rule.onNodeWithTag("choice:7").performScrollTo().performClick()
            rule.waitUntil(5_000) { account()?.archiveDays == 7 }
            showSetting("export_opml")
            clickSetting("clear")
            rule.onNodeWithTag("cancel").performClick()
            clickSetting("delete")
            rule.onNodeWithTag("confirm").performClick()
            rule.waitUntil(5_000) { account() == null }
        } finally {
            account()?.let { runBlocking { repository.delete(it.id) } }
        }
    }
}
