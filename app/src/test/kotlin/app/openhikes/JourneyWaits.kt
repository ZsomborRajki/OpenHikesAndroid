package app.openhikes

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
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
 *
 * It also tells Compose of state written outside a composition, such as the request `MainActivity`
 * takes from an intent. On a phone Compose's own collector on the main looper does that. In a test
 * the collector can be dead: state written in the background just as an earlier test in the same
 * process ended leaves its message in a looper that is then reset, and it never posts another. A
 * screen at rest would then not recompose, however long the looper runs.
 *
 * A test without a Compose rule waits with `idleMainLooperUntil`.
 */
internal fun ComposeTestRule.waitUntilMainLooperShows(
    timeoutMillis: Long = JOURNEY_WAIT_MILLIS,
    condition: () -> Boolean
) {
    waitUntil(timeoutMillis = timeoutMillis) {
        ShadowLooper.idleMainLooper()
        Snapshot.sendApplyNotifications()
        condition()
    }
}

/**
 * Scrolls Trail Maker's list to the row of a found place or photo, [rowTag]. A row is listed once
 * its place has been measured along the line, a moment after its pin is on the map, and is there to
 * find only while it is on screen, so this looks down the list until it is.
 */
internal fun ComposeTestRule.scrollTrailMakerToFoundRow(rowTag: String) {
    waitUntilMainLooperShows {
        runCatching {
            onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN).performScrollToNode(hasTestTag(rowTag))
        }.isSuccess
    }
    onNodeWithTag(rowTag).assertIsDisplayed()
}

/**
 * Emits [fix] from [feed] and waits until everything listening for fixes has handled it, as a
 * phone's fixes, seconds apart, are each handled before the next comes. A journey that moves the
 * shared clock on for its next fix while this one still waits in the queue makes the walk judge it
 * older than it is when it gets to it, and set it aside as stale.
 */
internal fun ComposeTestRule.emitFixAndWaitUntilHandled(feed: FakeLocationFeed, fix: LocationFix) {
    runBlocking { feed.emitFix(fix) }
    waitUntilMainLooperShows { feed.hasHandledEveryFix() }
}

/**
 * Follows [hikeId] as its page does, after the launch has looked for a walk left open: a trail can be
 * on screen before that, and the look would then find this walk. A start that is refused fails here,
 * not at a later wait for a walk that never comes.
 */
internal fun TrailWalkController.followOnceLaunched(hikeId: HikeId) = runBlocking {
    restoreAtLaunch()
    assertThat(startByHand(hikeId)).isTrue()
}
