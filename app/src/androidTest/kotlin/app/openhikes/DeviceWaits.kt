package app.openhikes

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag

/**
 * The longest a device journey waits for one step. Every wait returns as soon as its condition
 * holds, so a passing run never pays for the limit. A step that is really broken costs its test the
 * limit once, because the first wait that runs out ends the test.
 *
 * The room is for a slow runner, not for a slow app. A managed emulator has two processors, and in
 * its first minutes Android and Google's services keep both busy. In four traces of a saved hike
 * opening on one, on a loaded development machine, the app's main thread ran for 12 to 21 percent
 * of the wait and stood in line for a processor for 53 to 67 percent. What it ran was mostly
 * Compose, interpreted in this debug build and starting from nothing in each test's process.
 *
 * The worst CI run known held the main thread up for 9.8 seconds in one go at that step, and the
 * wait as a whole takes longer than its longest stall: up to 1.8 times as long in the traces, so
 * about 18 seconds there. Much more than 30 would add little, since Espresso gives Compose 26
 * seconds to settle before each look at the screen and fails the test itself after that.
 */
const val DEVICE_WAIT_MILLIS = 30_000L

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
