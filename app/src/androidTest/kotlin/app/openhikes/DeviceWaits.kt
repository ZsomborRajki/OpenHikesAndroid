package app.openhikes

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag

/**
 * The longest a device journey waits for one step. A cold managed emulator on a hosted CI runner,
 * rendering MapLibre through software Vulkan, can take several seconds to navigate, animate a
 * sheet, or commit a Room write; Compose's one-second default failed different steps on each run.
 * Every wait still returns as soon as its condition holds.
 */
const val DEVICE_WAIT_MILLIS = 10_000L

@OptIn(ExperimentalTestApi::class)
fun ComposeTestRule.awaitExactlyOne(matcher: SemanticsMatcher) {
    waitUntilExactlyOneExists(matcher, timeoutMillis = DEVICE_WAIT_MILLIS)
}

@OptIn(ExperimentalTestApi::class)
fun ComposeTestRule.awaitAtLeastOne(matcher: SemanticsMatcher) {
    waitUntilAtLeastOneExists(matcher, timeoutMillis = DEVICE_WAIT_MILLIS)
}

@OptIn(ExperimentalTestApi::class)
fun ComposeTestRule.awaitNone(matcher: SemanticsMatcher) {
    waitUntilDoesNotExist(matcher, timeoutMillis = DEVICE_WAIT_MILLIS)
}

/** Waits until the node tagged [tag] is on screen, past any sheet or screen transition. */
fun ComposeTestRule.awaitDisplayed(tag: String) {
    waitUntil(DEVICE_WAIT_MILLIS) {
        runCatching { onNodeWithTag(tag).assertIsDisplayed() }.isSuccess
    }
}
