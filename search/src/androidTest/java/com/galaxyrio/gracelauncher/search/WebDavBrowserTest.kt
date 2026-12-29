package com.galaxyrio.gracelauncher.search

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.galaxyrio.gracelauncher.search.network.CloudResult
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class WebDavBrowserTest {
    @get:Rule val rule = createComposeRule()

    private val root = "session//dav/Reports/"
    private val folder = CloudResult("${root}May/", "May", "/Reports", "vnd.android.document/directory", -1, 0, true)
    private val file = CloudResult("${folder.id}info.txt", "info.txt", "/Reports/May", "text/plain", 21, 0, false)

    @Test fun navigateCopyAndOpenAreIndependentAndBackStopsAtSearchResult() {
        var opened: CloudResult? = null
        var copied: String? = null
        var exited = false
        val loaded = mutableListOf<String>()
        rule.setContent {
            SearchTheme {
                WebDavBrowser(root, "Reports", onExit = { exited = true },
                    load = { id ->
                        loaded += id
                        when (id) {
                            root -> listOf(folder)
                            folder.id -> listOf(file)
                            else -> error("Unexpected path")
                        }
                    },
                    open = { opened = it }, copy = { copied = it; true },
                )
            }
        }
        rule.onNodeWithTag("dav_copy").performClick()
        rule.runOnIdle {
            assertEquals(folder.id, copied)
            assertEquals(listOf(root), loaded)
        }
        rule.onNodeWithText(folder.name).performClick()
        rule.onNodeWithTag("dav_copy").performClick()
        rule.runOnIdle {
            assertEquals(file.id, copied)
            assertNull(opened)
        }
        rule.onNodeWithText(file.name).performClick()
        rule.onNodeWithTag("back").performClick()
        rule.onNodeWithText(file.name).assertDoesNotExist()
        rule.runOnIdle {
            assertFalse(exited)
            assertEquals(file, opened)
            assertEquals(listOf(root, folder.id, root), loaded)
        }
        rule.onNodeWithTag("back").performClick()
        rule.runOnIdle { assertTrue(exited) }
    }

    @Test fun retryCanRecoverFromFailedListingToEmptyDirectory() {
        var attempts = 0
        rule.setContent {
            SearchTheme {
                WebDavBrowser(root, "Reports", onExit = {},
                    load = {
                        if (++attempts == 1) throw IOException()
                        emptyList()
                    },
                    open = {}, copy = { false },
                )
            }
        }
        rule.onNodeWithTag("dav_retry").performClick()
        rule.onNodeWithTag("dav_empty").assertIsDisplayed()
        rule.onNodeWithTag("dav_retry").assertDoesNotExist()
        rule.onNodeWithTag("dav_copy").assertDoesNotExist()
    }
}
