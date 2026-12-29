package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.common.watch.WatchWalkVersion
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchStopOutcome
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What the screen says of a hike kept at Stop: that it waits for the phone, was sent, or was refused. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class WatchKeptHikeScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var acknowledged = 0
    private var waiting by mutableStateOf(WaitingWalks(isLoaded = true))

    private fun showKept() = composeRule.setContent {
        OpenHikesWatchTheme(useDynamicColor = false) {
            AppScaffold {
                WatchRecordingScreen(
                    state = WatchRecordingState.Stopped(WatchStopOutcome.Kept("walk-1", 2_414.0)),
                    distanceUnit = DistanceUnit.METRIC,
                    waiting = waiting,
                    needsPermission = false,
                    actions = WatchRecordingActions(onAcknowledge = { acknowledged += 1 })
                )
            }
        }
    }

    @Test
    fun aKeptWalkSaysWhenItHasReachedThePhone() {
        waiting = WaitingWalks(isLoaded = true, waitingIds = listOf("walk-1"))
        showKept()
        composeRule.onNodeWithText("Hike kept").assertIsDisplayed()
        assertReadOut(WAITING_NOTE)

        waiting = WaitingWalks(isLoaded = true, storedIds = setOf("walk-1"))
        assertReadOut(SENT_NOTE)

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(WatchTestTags.RECORD_DONE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DONE).performClick()
        assertThat(acknowledged).isEqualTo(1)
    }

    @Test
    fun aListNotReadYetDoesNotSayTheWalkWasSent() {
        waiting = WaitingWalks()
        showKept()

        assertReadOut(WAITING_NOTE)
    }

    @Test
    fun aListReadBeforeTheWalkWasKeptDoesNotSayItWasSent() {
        showKept()

        assertReadOut(WAITING_NOTE)
    }

    @Test
    fun anEarlierWalkWaitingOrSentSaysNothingOfThisOne() {
        waiting = WaitingWalks(isLoaded = true, waitingIds = listOf("walk-0"))
        showKept()
        assertReadOut(WAITING_NOTE)

        waiting = WaitingWalks(isLoaded = true, storedIds = setOf("walk-0"))
        assertReadOut(WAITING_NOTE)
    }

    /** The phone answered before the Stop was drawn, and the watch could not delete its copy. */
    @Test
    fun aWalkThePhoneHasIsSentFromTheStartEvenWhileTheWatchStillHoldsIt() {
        waiting = WaitingWalks(isLoaded = true, waitingIds = listOf("walk-1"), storedIds = setOf("walk-1"))
        showKept()

        assertReadOut(SENT_NOTE)
    }

    @Test
    fun aWalkThePhoneCannotTakeSaysSoUntilItIsOfferedAgain() {
        waiting = WaitingWalks(isLoaded = true, waitingIds = listOf("walk-1"))
        showKept()
        assertReadOut(WAITING_NOTE)

        waiting = waiting.copy(rejectedVersions = mapOf("walk-1" to WatchWalkVersion("walk-1", "walk-1")))
        assertReadOut(REJECTED_NOTE)

        // The phone's app was updated, or the hiker tried again: the refusal no longer stands.
        waiting = waiting.copy(rejectedVersions = emptyMap())
        assertReadOut(WAITING_NOTE)
        waiting = WaitingWalks(isLoaded = true, storedIds = setOf("walk-1"))
        assertReadOut(SENT_NOTE)
    }

    @Test
    fun aWalkRefusedBeforeTheScreenOpensSaysSoFromTheStart() {
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("walk-1"),
            rejectedVersions = mapOf("walk-1" to WatchWalkVersion("walk-1", "walk-1"))
        )
        showKept()

        assertReadOut(REJECTED_NOTE)
    }

    @Test
    fun anotherWalkThePhoneCannotTakeSaysNothingOfThisOne() {
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("walk-0", "walk-1"),
            rejectedVersions = mapOf("walk-0" to WatchWalkVersion("walk-0", "walk-0"))
        )
        showKept()
        assertReadOut(WAITING_NOTE)

        waiting = waiting.copy(waitingIds = listOf("walk-0"), storedIds = setOf("walk-1"))
        assertReadOut(SENT_NOTE)
    }

    /** The phone stored an earlier version, and refused the one that is on the watch now. */
    @Test
    fun aRefusedVersionIsNotCalledSentForAnEarlierOneThePhoneHas() {
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("walk-1"),
            storedIds = setOf("walk-1"),
            rejectedVersions = mapOf("walk-1" to WatchWalkVersion("walk-1", "walk-1"))
        )
        showKept()

        assertReadOut(REJECTED_NOTE)
    }

    /** The note says [words], and TalkBack reads them out as they come. */
    private fun assertReadOut(words: String) {
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STATUS)
            .assertTextEquals(words)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private companion object {
        const val WAITING_NOTE = "Waiting for your phone. It’ll go across on its own."
        const val SENT_NOTE = "Sent to your phone."
        const val REJECTED_NOTE = "Your phone couldn’t take a hike from this watch, so it stays here. " +
            "Update OpenHikes on your phone, then try again."
    }
}
