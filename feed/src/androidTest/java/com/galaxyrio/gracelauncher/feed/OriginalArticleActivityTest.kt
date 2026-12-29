package com.galaxyrio.gracelauncher.feed

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Rule
import org.junit.Test

class OriginalArticleActivityTest {
    @get:Rule val rule = createAndroidComposeRule<OriginalArticleActivity>()

    @Test fun missingArticleCannotOpenWebView() {
        rule.onNodeWithTag("article_error").assertIsDisplayed()
        rule.onNodeWithTag("article_webview").assertDoesNotExist()
        rule.onNodeWithTag("native_article").assertDoesNotExist()
    }
}
