package app.openhikes

import androidx.compose.ui.test.junit4.ComposeTestRule
import org.robolectric.shadows.ShadowLooper

/**
 * Waits for [condition] while letting the main looper run, for state that is not on screen: the
 * fake map renderer, fake controllers, stores and other values that reach the test through
 * `Dispatchers.Main`.
 *
 * Robolectric runs the main looper in paused mode, so work posted to it from a background thread
 * runs only when the test idles it. A plain `waitUntil` advances the Compose clock but never idles
 * the looper, so a value that lands after the last synced action waits in the queue for the whole
 * timeout. Waits on semantics (`waitUntilExactlyOneExists`, `fetchSemanticsNodes`) already sync and
 * do not need this.
 */
internal fun ComposeTestRule.waitUntilMainLooperShows(
    timeoutMillis: Long = JOURNEY_WAIT_MILLIS,
    condition: () -> Boolean
) {
    waitUntil(timeoutMillis = timeoutMillis) {
        ShadowLooper.idleMainLooper()
        condition()
    }
}
