package com.galaxyrio.gracelauncher.search

import android.content.ContentValues
import android.os.Build
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.search.network.CloudAccounts
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.URI
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SearchSettingsTest {
    @get:Rule val rule = createAndroidComposeRule<SettingsActivity>()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun setting(tag: String, directory: Boolean = false): SemanticsNodeInteraction {
        val lists = rule.onAllNodesWithTag("settings_list")
        val pane = if (directory) lists.onFirst() else lists.onLast()
        pane.performScrollToNode(hasTestTag(tag))
        return rule.onNodeWithTag(tag).assertIsDisplayed()
    }

    @Test fun directoryAndDetailsAdaptToWindowAndRestoreLanguagePage() {
        val wide = rule.activity.resources.configuration.screenWidthDp >= 600
        val panes = if (wide) 2 else 1
        rule.onAllNodesWithTag("settings_list").assertCountEquals(panes)
        if (wide) setting("perm_network") else rule.onNodeWithTag("perm_network").assertDoesNotExist()
        setting("permissions", directory = true).assertHasClickAction()
        setting("cloud", directory = true).assertHasClickAction()
        setting("about", directory = true).assertHasClickAction()
        setting("language", directory = true).performClick()
        rule.onNodeWithTag("perm_network").assertDoesNotExist()
        if (wide) setting("language", directory = true) else rule.onNodeWithTag("language").assertDoesNotExist()

        // Verify the saved selection without changing the device's per-app language.
        val selected = listOf("language:system", "language:en", "language:zh-CN").single { tag ->
            setting(tag).assertHasClickAction().fetchSemanticsNode().config[SemanticsProperties.Selected]
        }
        rule.activityRule.scenario.recreate()
        rule.waitForIdle()
        setting(selected).assertIsSelected()

        if (!wide) rule.onNodeWithTag("back").performClick()
        setting("about", directory = true).performClick()
        setting("about_description")
        rule.onNodeWithText(BuildConfig.VERSION_NAME, substring = true).assertExists()
        rule.onAllNodesWithTag("settings_list").assertCountEquals(panes)
        if (wide) setting("about", directory = true) else rule.onNodeWithTag("about").assertDoesNotExist()
    }

    @Test fun networkAndStorageAreIndependent() {
        val initial = app.capabilities()
        fun changePermission() {
            setting("perm_network").performClick()
            rule.onNodeWithTag("perm_confirm").performClick()
            rule.waitForIdle()
        }
        try {
            setting("permissions", directory = true).performClick()
            setting("perm_files")
            changePermission()
            assertEquals(!initial.network, app.hasNetworkAccess())
            assertEquals(initial.files, app.hasFileAccess())
            rule.activityRule.scenario.recreate()
            rule.waitForIdle()
            rule.onNodeWithTag("perm_cloud").assertDoesNotExist()
            rule.onNodeWithTag("cloud_add:WebDav").assertDoesNotExist()
            changePermission()
            assertEquals(initial, app.capabilities())
        } finally {
            app.setNetworkAccess(initial.network)
            app.contentResolver.notifyChange(CAPABILITIES, null)
        }
    }

    @Test fun unauthorizedCallerCannotQuerySearchResults() {
        // The plugin's own UID does not match the allowed launcher UID/package.
        assertThrows(SecurityException::class.java) {
            app.contentResolver.query(CAPABILITIES, null, null, null, null)?.close()
        }
    }

    @Test fun webDavRequiresAnExplicitSchemeAndWarnsForHttp() {
        val initial = app.hasNetworkAccess()
        try {
            setting("cloud", directory = true).performClick()
            setting("cloud_add:Nextcloud").assertHasClickAction()
            setting("cloud_add:OwnCloud").assertHasClickAction()
            setting("cloud_add:WebDav").assertIsEnabled().performClick()
            if (!initial) rule.onNodeWithTag("perm_confirm").performClick()
            val address = rule.onNodeWithTag("cloud_server")
            val confirm = rule.onNodeWithTag("cloud_confirm")
            rule.onNodeWithTag("cloud_user").performTextInput("example")
            rule.onNodeWithTag("cloud_password").performTextInput("test-only")
            address.performTextReplacement("192.0.2.1:8800")
            confirm.assertIsNotEnabled()
            address.performTextReplacement("http://192.0.2.1:8800")
            confirm.assertIsEnabled()
            rule.onNodeWithTag("cloud_http_warning").assertExists()
            address.performTextReplacement("https://192.0.2.1:8800")
            confirm.assertIsEnabled()
            rule.onNodeWithTag("cloud_http_warning").assertDoesNotExist()
        } finally {
            app.setNetworkAccess(initial)
            app.contentResolver.notifyChange(CAPABILITIES, null)
        }
    }

    @Test fun twoServicesSurviveRecreationAndCanBeEditedAndRemovedIndependently() {
        // Use only an empty installation and an isolated loopback DAV server.
        assumeTrue(!CloudAccounts.exists(app))
        val initial = app.hasNetworkAccess()
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 15_000
            val origin = "http://127.0.0.1:${server.localPort}"
            assumeTrue(ProxySelector.getDefault()?.select(URI(origin)).orEmpty().all { it.type() == Proxy.Type.DIRECT })

            fun waitFor(tag: String) {
                rule.waitUntil(15_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            }
            fun authorize(path: String) {
                rule.onNodeWithTag("cloud_server").performTextReplacement(origin + path)
                rule.onNodeWithTag("cloud_user").performTextReplacement("demo")
                rule.onNodeWithTag("cloud_password").performTextInput("test-only")
                val response = FutureTask { respondDav(server, path, 0, davResource(path)) }
                thread(isDaemon = true, name = "TestCloudLogin") { response.run() }
                rule.onNodeWithTag("cloud_confirm").performClick()
                response.get(15, TimeUnit.SECONDS)
                rule.waitUntil(15_000) { rule.onAllNodesWithTag("cloud_server").fetchSemanticsNodes().isEmpty() }
            }
            try {
                setting("cloud", directory = true).performClick()
                waitFor("cloud_empty")
                setting("cloud_add:WebDav").performClick()
                if (!initial) rule.onNodeWithTag("perm_confirm").performClick()
                authorize("/first/")
                val first = CloudAccounts.readAll(app).single()
                waitFor("cloud_account:${first.session}")
                setting("cloud_add:WebDav").performClick()
                authorize("/second/")
                val second = CloudAccounts.readAll(app).last()
                rule.activityRule.scenario.recreate()
                waitFor("cloud_account:${first.session}")
                setting("cloud_account:${second.session}").performClick()
                rule.onNodeWithTag("cloud_server").assertTextContains("$origin/second/")
                authorize("/edited/")
                val edited = CloudAccounts.readAll(app).last()
                assertNotEquals(second.session, edited.session)
                assertEquals("$origin/edited/", edited.server.toString())
                waitFor("cloud_account:${edited.session}")
                setting("cloud_account:${edited.session}").performClick()
                rule.onNodeWithTag("cloud_remove").performClick()
                rule.onNodeWithTag("cloud_remove_confirm").performClick()
                rule.waitUntil(15_000) {
                    rule.onAllNodesWithTag("cloud_account:${edited.session}").fetchSemanticsNodes().isEmpty()
                }
                assertEquals(first.session, CloudAccounts.readAll(app).single().session)
                assertTrue(app.capabilities().cloud)
                setting("cloud_account:${first.session}").performClick()
                rule.onNodeWithTag("cloud_remove").performClick()
                rule.onNodeWithTag("cloud_remove_confirm").performClick()
                waitFor("cloud_empty")
                assertFalse(app.capabilities().cloud)
            } finally {
                CloudAccounts.readAll(app).filter { it.server.toString().startsWith("$origin/") }
                    .forEach { CloudAccounts.remove(app, it.session) }
                app.setNetworkAccess(initial)
                app.contentResolver.notifyChange(CAPABILITIES, null)
            }
        }
    }

    @Test fun localResultMatchesShortCjkAndEscapedNames() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        if (Build.VERSION.SDK_INT < 29) return
        val resolver = app.contentResolver
        val name = "Grace_合同_" + UUID.randomUUID().toString().take(10) + ".txt"
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        }))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(byteArrayOf(1, 2, 3)) }
            val result = checkNotNull(localFiles(app, "合同_" + name.substringAfter("合同_"), CancellationSignal()))
                .single { it.name == name }
            assertEquals("text/plain", result.target.mime)
            assertEquals("content", result.target.uri.scheme)
            assertFalse(result.target.directory)
            checkNotNull(resolver.openInputStream(result.target.uri)).use {
                assertArrayEquals(byteArrayOf(1, 2, 3), it.readBytes())
            }
            assertThrows(OperationCanceledException::class.java) {
                localFiles(app, name, CancellationSignal().apply { cancel() })
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
