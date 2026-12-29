package app.openhikes.wear.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.common.watch.WatchWalkVersion
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.R
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchStopOutcome
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A hike that stops counting by itself is told to TalkBack once, wherever its list is scrolled to: on
 * a small round watch at the largest font the notes that say why are below the edge of the screen,
 * and a list has no node for what is scrolled away. So is what became of a stopped one.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class WatchRecordingReadOutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val service = shadowOf(
        ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
    )
    private val listState = ScalingLazyListState(initialCenterItemIndex = 0)
    private var state by mutableStateOf<WatchRecordingState>(recording)
    private var waiting by mutableStateOf(WaitingWalks(isLoaded = true))
    private var needsPermission by mutableStateOf(false)
    private var isLocationOff by mutableStateOf(false)
    private var eventsRead = 0

    @Before
    fun showARecording() {
        service.setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        service.setEnabled(true)
        RuntimeEnvironment.setFontScale(LARGEST_FONT_SCALE)
        composeRule.setContent {
            OpenHikesWatchTheme(useDynamicColor = false) {
                AppScaffold {
                    WatchRecordingScreen(
                        state = state,
                        distanceUnit = DistanceUnit.METRIC,
                        waiting = waiting,
                        needsPermission = needsPermission,
                        actions = WatchRecordingActions(onResume = {
                            val active = state as WatchRecordingState.Active
                            state = active.copy(resumeAttempt = active.resumeAttempt + 1)
                        }),
                        isLocationOff = isLocationOff,
                        nowEpochMillis = { WatchRecordingFixtures.START_MILLIS },
                        listState = listState
                    )
                }
            }
        }
    }

    @Test
    fun aLostServiceIsReadOutOnceWhereverTheListIs() =
        assertReadOutOnceWhereverTheListIs(paused.copy(serviceRefused = true), R.string.record_paused_service)

    /** In English the first line of a note still shows below the buttons; in Czech none of it does. */
    @Test
    @Config(qualifiers = "cs-w192dp-h192dp-round-watch-xhdpi")
    fun aNoteWhollyBelowTheScreenIsReadOutOnce() {
        state = paused.copy(serviceRefused = true)
        composeRule.onNodeWithTag(WatchTestTags.RECORD_SERVICE_NOTE).assertIsNotDisplayed()

        assertReadOutOnceWhereverTheListIs(paused.copy(serviceRefused = true), R.string.record_paused_service)
    }

    @Test
    @Config(qualifiers = "cs-w192dp-h192dp-round-watch-xhdpi")
    fun bothProblemsArrivingBelowTheScreenAreReadOnce() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        state = paused.copy(serviceRefused = true, storageFull = true)
        composeRule.onNodeWithTag(WatchTestTags.RECORD_SERVICE_NOTE).assertIsNotDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STORAGE_NOTE).assertIsNotDisplayed()

        assertThat(readOut()).containsExactly(
            app.getString(R.string.record_paused_storage_title),
            app.getString(R.string.record_paused_service),
            app.getString(R.string.record_refusal_storage)
        )
        assertThat(readOut()).isEmpty()
    }

    @Test
    fun eachResumeWithLocationStillGoneRepeatsTheReasonOnce() {
        state = paused.copy(locationUnavailable = true)
        assertThat(readOut()).containsExactly(LOCATION_NOTE)
        repeat(2) {
            composeRule.onNodeWithTag(WatchTestTags.RECORD_PRIMARY).performClick()
            assertThat(readOut()).containsExactly(LOCATION_NOTE)
        }
    }

    @Test
    @Config(qualifiers = "cs-w192dp-h192dp-round-watch-xhdpi")
    fun aRepeatedServiceFailureBelowTheScreenIsReadAgain() {
        val note = ApplicationProvider.getApplicationContext<Application>().getString(R.string.record_paused_service)
        state = paused.copy(serviceRefused = true)
        composeRule.onNodeWithTag(WatchTestTags.RECORD_SERVICE_NOTE).assertIsNotDisplayed()
        assertThat(readOut()).containsExactly(note)

        composeRule.onNodeWithTag(WatchTestTags.RECORD_PRIMARY).performClick()
        assertThat(readOut()).containsExactly(note)
    }

    @Test
    fun anEndedLocationIsReadOutOnceWhereverTheListIs() =
        assertReadOutOnceWhereverTheListIs(paused.copy(locationUnavailable = true), R.string.record_paused_location)

    @Test
    fun aLocationSwitchedOffIsReadOutOnceWhereverTheListIs() {
        isLocationOff = true
        assertReadOutOnceWhereverTheListIs(paused.copy(locationUnavailable = true), R.string.location_off_note)
    }

    @Test
    fun aFullStorageIsReadOutOnceWhereverTheListIs() =
        assertReadOutOnceWhereverTheListIs(recording.copy(storageFull = true), R.string.record_storage_full)

    /** The title says it while it is in view, and the note once it is not: with half a title, both may. */
    @Test
    fun aHikeThatPausedItselfIsReadOutWhereverTheListIs() {
        val said = readOutsWhereverTheListIs(paused.copy(isAutoPaused = true))

        assertThat(said.first()).containsExactly("Auto-paused")
        assertThat(said.last()).containsExactly("Auto-paused. Recording resumes when you walk on.")
        said.forEachIndexed { step, words ->
            assertWithMessage("scrolled by ${step * SCROLL_STEP} px").that(words).isNotEmpty()
            assertThat(words).containsNoDuplicates()
        }
    }

    /** Resume was tapped, and the hiker still says no to precise location. */
    @Test
    fun aLocationNotAllowedIsReadOutAsItIsRefused() {
        state = paused.copy(locationUnavailable = true)
        assertThat(readOut()).containsExactly(LOCATION_NOTE)

        needsPermission = true

        assertThat(readOut()).containsExactly("OpenHikes needs your location before it can record a hike.")
    }

    @Test
    fun aNoteIsReadOutAgainOnlyWhenItComesAgain() {
        scrollBy(PAST_THE_TITLE)
        state = paused.copy(locationUnavailable = true)
        assertThat(readOut()).containsExactly(LOCATION_NOTE)
        // The pause waits for space on the disk, above the note on the location, and is written.
        state = paused.copy(locationUnavailable = true, storageFull = true)
        assertThat(readOut()).containsExactly("This watch is out of storage. Free up some space, then try again.")
        state = paused.copy(locationUnavailable = true)
        assertThat(readOut()).isEmpty()

        state = recording
        assertThat(readOut()).isEmpty()
        state = paused.copy(locationUnavailable = true)
        assertThat(readOut()).containsExactly(LOCATION_NOTE)
    }

    @Test
    fun whatWasReadOutInViewIsNotRepeatedAsItIsScrolledAway() {
        state = paused.copy(isAutoPaused = true)
        assertThat(readOut()).containsExactly("Auto-paused")

        scrollBy(PAST_THE_TITLE)

        composeRule.onNodeWithText("Auto-paused").assertIsNotDisplayed()
        assertThat(readOut()).isEmpty()
    }

    @Test
    fun aNoteBelowTheScreenLeavesTheButtonsWhereTheyAre() {
        state = paused
        composeRule.waitForIdle()
        val stop = composeRule.onNodeWithTag(WatchTestTags.RECORD_STOP).getUnclippedBoundsInRoot()

        state = paused.copy(serviceRefused = true)

        assertThat(readOut()).hasSize(1)
        assertThat(composeRule.onNodeWithTag(WatchTestTags.RECORD_STOP).getUnclippedBoundsInRoot()).isEqualTo(stop)
    }

    @Test
    fun aHikeTooShortToKeepIsReadOutWhereverTheListWas() {
        for (scrolled in listOf(0, PAST_THE_TITLE)) {
            state = recording
            scrollBy(scrolled)
            readOut()

            state = WatchRecordingState.Stopped(WatchStopOutcome.TooShort)

            assertThat(readOut()).containsExactly("That hike was too short to keep.")
        }
    }

    /** The list of waiting hikes is still the one read before the Stop when the screen shows it. */
    @Test
    fun aKeptHikeIsReadOutAsWaitingAndThenOnceAsSentWhereverTheListWas() {
        for (scrolled in listOf(0, PAST_THE_TITLE, A_WHOLE_LIST)) {
            state = recording
            waiting = WaitingWalks(isLoaded = true)
            composeRule.waitForIdle()
            scrollBy(scrolled)
            readOut()

            state = WatchRecordingState.Stopped(WatchStopOutcome.Kept("walk-1", 2_414.0))
            assertThat(readOut()).containsExactly("Waiting for your phone. It’ll go across on its own.")
            waiting = WaitingWalks(isLoaded = true, waitingIds = listOf("walk-1"))
            assertThat(readOut()).isEmpty()

            scrollBy(scrolled)
            readOut()
            waiting = waiting.copy(storedIds = setOf("walk-1"))
            assertThat(readOut()).containsExactly("Sent to your phone.")
            waiting = waiting.copy(waitingIds = emptyList())
            assertThat(readOut()).isEmpty()
        }
    }

    @Test
    fun aHikeThePhoneCannotTakeIsReadOutOnceWhereverTheListWas() {
        val rejectedNote = ApplicationProvider.getApplicationContext<Application>().getString(R.string.record_rejected)
        for (scrolled in listOf(0, PAST_THE_TITLE, A_WHOLE_LIST)) {
            state = WatchRecordingState.Stopped(WatchStopOutcome.Kept("walk-1", 2_414.0))
            waiting = WaitingWalks(isLoaded = true, waitingIds = listOf("walk-1"))
            composeRule.waitForIdle()
            scrollBy(scrolled)
            readOut()

            waiting = waiting.copy(rejectedVersions = mapOf("walk-1" to WatchWalkVersion("walk-1", "walk-1")))
            assertThat(readOut()).containsExactly(rejectedNote)
            // Another hike is refused too: nothing new about this one.
            waiting = waiting.copy(
                waitingIds = listOf("walk-0", "walk-1"),
                rejectedVersions = mapOf(
                    "walk-0" to WatchWalkVersion("walk-0", "walk-0"),
                    "walk-1" to WatchWalkVersion("walk-1", "walk-1")
                )
            )
            assertThat(readOut()).isEmpty()

            scrollBy(scrolled)
            readOut()
            waiting = waiting.copy(rejectedVersions = emptyMap())
            assertThat(readOut()).containsExactly("Waiting for your phone. It’ll go across on its own.")
        }
    }

    private fun assertReadOutOnceWhereverTheListIs(stopped: WatchRecordingState.Active, @StringRes noteRes: Int) {
        val note = ApplicationProvider.getApplicationContext<Application>().getString(noteRes)
        readOutsWhereverTheListIs(stopped).forEachIndexed { step, said ->
            assertWithMessage("scrolled by ${step * SCROLL_STEP} px").that(said.filter { it == note }).hasSize(1)
        }
    }

    /**
     * What is read out as a recording becomes [stopped], for each place its list can be scrolled to.
     * The figures that change afterwards add nothing to it.
     */
    private fun readOutsWhereverTheListIs(stopped: WatchRecordingState.Active): List<List<String>> {
        val said = mutableListOf<List<String>>()
        var isAtTheEnd = false
        while (!isAtTheEnd) {
            state = recording
            composeRule.waitForIdle()
            scrollBy(-A_WHOLE_LIST)
            val wanted = said.size * SCROLL_STEP
            isAtTheEnd = scrollBy(wanted) < wanted
            readOut()

            state = stopped
            said += readOut()

            state = stopped.copy(distanceMeters = 3_000.0, climbMeters = 120.0, averageSpeedMps = 1.1)
            assertThat(readOut()).isEmpty()
        }
        return said
    }

    /** Scrolls the list down by [pixels], and says how far it went. */
    private fun scrollBy(pixels: Int): Int {
        val went = composeRule.runOnIdle { listState.dispatchRawDelta(pixels.toFloat()) }
        composeRule.waitForIdle()
        return went.toInt()
    }

    /**
     * What a screen reader is given to read out since the last call: Compose reports each change, and
     * one whose node is a live region is spoken, if there still is such a node on the screen.
     */
    private fun readOut(): List<String> {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(EVENT_BATCH_MILLIS)
        composeRule.waitForIdle()
        val events = service.sentAccessibilityEvents.drop(eventsRead)
        eventsRead += events.size
        val nodes = (composeRule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view.accessibilityNodeProvider
        return composeRule.runOnIdle {
            events.filter { it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED }
                .mapNotNull { nodes.createAccessibilityNodeInfo(shadowOf(it).virtualDescendantId) }
                .filter { it.liveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE }
                .mapNotNull { (it.contentDescription ?: it.text)?.toString() }
        }
    }

    private companion object {
        /** The largest of Wear OS's font sizes. */
        const val LARGEST_FONT_SCALE = 1.24f

        /** Longer than the pause Compose leaves between two batches of events. */
        const val EVENT_BATCH_MILLIS = 300L

        const val SCROLL_STEP = 9
        const val PAST_THE_TITLE = 150
        const val A_WHOLE_LIST = 10_000

        const val LOCATION_NOTE = "Paused because this watch couldn’t get your location. Resume to try again."

        val recording = WatchRecordingFixtures.active(distanceMeters = 2_414.0, trailName = "Thumsee Loop")
        val paused = WatchRecordingFixtures.active(
            distanceMeters = 2_414.0,
            trailName = "Thumsee Loop",
            isPaused = true
        )
    }
}
