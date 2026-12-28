package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.common.watch.WatchWalkVersion
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class WatchWaitingWalksScreenTest : WatchRecordingScreenHarness() {
    @Test
    fun aDamagedHikeShowsWhyItCannotBeSentBeforeDiscard() {
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("a", "b"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("b", "b"), "a" to WatchWalkVersion("a", "a")),
            unsendableIds = setOf("a")
        )
        show(WatchRecordingState.Idle())

        val note = "This hike may be damaged. It stays on this watch because it can’t be sent."
        scrollTo(hasText(note))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_REJECTED).assert(hasTextEqualTo(note))
    }

    @Test
    fun walksWaitingForThePhoneAreCounted() {
        waiting =
            WaitingWalks(
                isLoaded = true,
                waitingIds = listOf("a", "b"),
                rejectedVersions = mapOf(
                    "b" to WatchWalkVersion("b", "b")
                )
            )
        show(WatchRecordingState.Idle())

        scrollTo(hasTestTag(WatchTestTags.RECORD_WAITING))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_WAITING).assert(hasTextEqualTo("2 hikes waiting for your phone"))
        val rejected = "Your phone couldn’t take a hike from this watch, so it stays here. " +
            "Update OpenHikes on your phone, then try again."
        scrollTo(hasText(rejected))
        composeRule.onNodeWithText(rejected).assertExists()
    }

    @Test
    fun aWalkThePhoneRejectedCanBeTriedAgainOrDiscardedWhichAsksFirst() {
        val bStart = WatchRecordingFixtures.START_MILLIS + 3_600_000L
        val cStart = WatchRecordingFixtures.START_MILLIS + 7_200_000L
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("a", "b", "c"),
            rejectedVersions = mapOf("c" to WatchWalkVersion("c", "c"), "b" to WatchWalkVersion("b", "b")),
            startedAtById = mapOf("a" to WatchRecordingFixtures.START_MILLIS, "b" to bStart, "c" to cStart)
        )
        show(WatchRecordingState.Idle())

        scrollTo(hasTestTag(WatchTestTags.RECORD_RETRY_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_RETRY_REJECTED).performClick()
        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithText("Discard this hike?").assertIsDisplayed()
        composeRule.onNodeWithText("Started at 1:00", substring = true).assertIsDisplayed()
        assertThat(calls).containsExactly("retryRejected")

        // The oldest of the rejected walks goes, and only once the hiker confirms.
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).performClick()
        assertThat(calls).containsExactly("retryRejected", "discardRejected:b:b").inOrder()

        // The next rejected hike requires a fresh tap and confirmation.
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("a", "c"),
            rejectedVersions = mapOf("c" to WatchWalkVersion("c", "c")),
            startedAtById = mapOf("a" to WatchRecordingFixtures.START_MILLIS, "c" to cStart)
        )
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertDoesNotExist()
        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithText("Started at 2:00", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).performClick()
        assertThat(calls).containsExactly("retryRejected", "discardRejected:b:b", "discardRejected:c:c").inOrder()
    }

    @Test
    fun identicalBytesUnderAnotherFilenameNeedAFreshConfirmation() {
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("b"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("01_b.walk", "same")),
            unsendableIds = setOf("b"),
            startedAtById = mapOf("b" to 1L)
        )
        show(WatchRecordingState.Idle())
        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertIsDisplayed()

        waiting = waiting.copy(rejectedVersions = mapOf("b" to WatchWalkVersion("1_b.walk", "same")))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertDoesNotExist()
        assertThat(calls).isEmpty()
    }

    @Test
    fun aRepairedWalkRejectedByThePhoneNeedsItsOwnConfirmation() {
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("b"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("b", "damaged")),
            unsendableIds = setOf("b"),
            startedAtById = mapOf("b" to WatchRecordingFixtures.START_MILLIS)
        )
        show(WatchRecordingState.Idle())
        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertIsDisplayed()

        waiting =
            waiting.copy(rejectedVersions = mapOf("b" to WatchWalkVersion("b", "repaired")), unsendableIds = emptySet())
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertDoesNotExist()
        assertThat(calls).isEmpty()

        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).performClick()
        assertThat(calls).containsExactly("discardRejected:b:repaired")
    }

    @Test
    fun discardingARejectedWalkClosesStaleQuestionWhenThatWalkDisappears() {
        val bStart = WatchRecordingFixtures.START_MILLIS + 3_600_000L
        val cStart = WatchRecordingFixtures.START_MILLIS + 7_200_000L
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("a", "b", "c"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("b", "b"), "c" to WatchWalkVersion("c", "c")),
            startedAtById = mapOf("a" to WatchRecordingFixtures.START_MILLIS, "b" to bStart, "c" to cStart)
        )
        show(WatchRecordingState.Idle())

        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertIsDisplayed()

        // b disappears while the question is open; c must not be retargeted.
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("a", "c"),
            rejectedVersions = mapOf("c" to WatchWalkVersion("c", "c")),
            startedAtById = mapOf("a" to WatchRecordingFixtures.START_MILLIS, "c" to cStart)
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertDoesNotExist()
        assertThat(calls).isEmpty()

        // Even if b later reappears, the stale question must not reopen on its own.
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("a", "b", "c"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("b", "b"), "c" to WatchWalkVersion("c", "c")),
            startedAtById = mapOf("a" to WatchRecordingFixtures.START_MILLIS, "b" to bStart, "c" to cStart)
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertDoesNotExist()
    }

    @Test
    fun discardingARejectedWalkStaysTiedToOriginalWalkWhenAnOlderRejectionAppearsAhead() {
        val xStart = WatchRecordingFixtures.START_MILLIS - 3_600_000L
        val bStart = WatchRecordingFixtures.START_MILLIS + 3_600_000L
        val cStart = WatchRecordingFixtures.START_MILLIS + 7_200_000L
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("a", "b", "c"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("b", "b"), "c" to WatchWalkVersion("c", "c")),
            startedAtById = mapOf("a" to WatchRecordingFixtures.START_MILLIS, "b" to bStart, "c" to cStart)
        )
        show(WatchRecordingState.Idle())

        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithText("Started at 1:00", substring = true).assertIsDisplayed()

        // A new older rejected walk appears ahead of b while the question is up.
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("x", "a", "b", "c"),
            rejectedVersions = mapOf(
                "x" to WatchWalkVersion("x", "x"),
                "b" to WatchWalkVersion("b", "b"),
                "c" to WatchWalkVersion("c", "c")
            ),
            startedAtById = mapOf(
                "x" to xStart,
                "a" to WatchRecordingFixtures.START_MILLIS,
                "b" to bStart,
                "c" to cStart
            )
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Started at 1:00", substring = true).assertIsDisplayed()

        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).performClick()
        assertThat(calls).containsExactly("discardRejected:b:b")
    }

    @Test
    fun discardingARejectedWalkRetainsItsTargetAcrossRecreation() {
        val xStart = WatchRecordingFixtures.START_MILLIS - 3_600_000L
        val bStart = WatchRecordingFixtures.START_MILLIS + 3_600_000L
        val cStart = WatchRecordingFixtures.START_MILLIS + 7_200_000L
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("a", "b", "c"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("b", "b"), "c" to WatchWalkVersion("c", "c")),
            startedAtById = mapOf("a" to WatchRecordingFixtures.START_MILLIS, "b" to bStart, "c" to cStart)
        )
        val restorationTester = StateRestorationTester(composeRule)
        show(screenState, restorationTester)

        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithText("Started at 1:00", substring = true).assertIsDisplayed()

        // Queue reorders and activity recreates: confirmation must stay tied to b.
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("x", "a", "b", "c"),
            rejectedVersions = mapOf(
                "x" to WatchWalkVersion("x", "x"),
                "b" to WatchWalkVersion("b", "b"),
                "c" to WatchWalkVersion("c", "c")
            ),
            startedAtById = mapOf(
                "x" to xStart,
                "a" to WatchRecordingFixtures.START_MILLIS,
                "b" to bStart,
                "c" to cStart
            )
        )
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithText("Started at 1:00", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).performClick()
        assertThat(calls).containsExactly("discardRejected:b:b")
    }

    @Test
    fun aRestoredQuestionWaitsForLoadingThenStaysOnItsWalk() {
        val xStart = WatchRecordingFixtures.START_MILLIS - 3_600_000L
        val bStart = WatchRecordingFixtures.START_MILLIS + 3_600_000L
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("a", "b"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("b", "b")),
            startedAtById = mapOf("a" to WatchRecordingFixtures.START_MILLIS, "b" to bStart)
        )
        val restorationTester = StateRestorationTester(composeRule)
        show(screenState, restorationTester)
        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()

        // A cold recreation starts with the recorder and the queue still loading.
        screenState = WatchRecordingState.Loading
        waiting = WaitingWalks()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertDoesNotExist()

        screenState = WatchRecordingState.Idle()
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("x", "a", "b"),
            rejectedVersions = mapOf("x" to WatchWalkVersion("x", "x"), "b" to WatchWalkVersion("b", "b")),
            startedAtById = mapOf("x" to xStart, "a" to WatchRecordingFixtures.START_MILLIS, "b" to bStart)
        )
        composeRule.onNodeWithText("Started at 1:00", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).performClick()
        assertThat(calls).containsExactly("discardRejected:b:b")
    }

    @Test
    fun afterAFailedDiscardTheNextDiscardOffersThatSameWalkAgain() {
        val xStart = WatchRecordingFixtures.START_MILLIS - 3_600_000L
        val bStart = WatchRecordingFixtures.START_MILLIS + 3_600_000L
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("b"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("b", "b")),
            startedAtById = mapOf("b" to bStart)
        )
        show(WatchRecordingState.Idle())
        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).performClick()

        // An older rejection appears, and removing b failed: a fresh tap asks about b again.
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("x", "b"),
            rejectedVersions = mapOf("x" to WatchWalkVersion("x", "x"), "b" to WatchWalkVersion("b", "b")),
            startedAtById = mapOf("x" to xStart, "b" to bStart),
            discardFailedWalkId = "b",
            discardFailed = true
        )
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertDoesNotExist()
        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithText("Started at 1:00", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).performClick()
        assertThat(calls).containsExactly("discardRejected:b:b", "discardRejected:b:b").inOrder()
    }

    @Test
    fun cancellingARejectedWalkDiscardLeavesItUntouched() {
        val bStart = WatchRecordingFixtures.START_MILLIS + 3_600_000L
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("a", "b"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("b", "b")),
            startedAtById = mapOf("a" to WatchRecordingFixtures.START_MILLIS, "b" to bStart)
        )
        show(WatchRecordingState.Idle())

        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).performClick()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_DISMISS).performClick()

        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED_CONFIRM).assertDoesNotExist()
        assertThat(calls).isEmpty()
    }

    @Test
    fun aFailedRejectedDiscardShowsTheNoteAndKeepsActionsRetryable() {
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("b"),
            rejectedVersions = mapOf("b" to WatchWalkVersion("b", "b")),
            startedAtById = mapOf("b" to WatchRecordingFixtures.START_MILLIS),
            discardFailed = true
        )
        show(WatchRecordingState.Idle())

        scrollTo(hasTestTag(WatchTestTags.RECORD_REFUSAL))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_REFUSAL)
            .assert(hasTextEqualTo("This watch couldn’t discard the hike. Try again later."))
        composeRule.onNodeWithText("Dismiss").performClick()
        assertThat(calls).containsExactly("acknowledge")

        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_REJECTED).assertExists()
        scrollTo(hasTestTag(WatchTestTags.RECORD_RETRY_REJECTED))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_RETRY_REJECTED).assertExists()
    }
}
