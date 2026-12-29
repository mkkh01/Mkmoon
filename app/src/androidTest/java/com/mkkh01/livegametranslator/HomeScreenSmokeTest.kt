package com.mkkh01.livegametranslator

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import org.junit.Rule
import org.junit.Test

/**
 * Smoke test that must run on a real device or emulator:
 *  - the app launches,
 *  - the Arabic home screen is rendered,
 *  - the start button exists (disabled until the overlay permission is granted).
 */
class HomeScreenSmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun homeScreenShowsTitleAndStartButton() {
        composeRule.onNodeWithText("مترجم الألعاب الحي").assertIsDisplayed()
        composeRule.onNodeWithText("بدء الترجمة التلقائية").assertIsDisplayed()
    }
}
