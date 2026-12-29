package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchStartRefusal
import app.openhikes.wear.record.WatchStopOutcome
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class WatchRecordingScreenTest : WatchRecordingScreenHarness() {
    @Test
    fun aRecordingSaysItIsOnThisWatchAndStopAsksFirst() {
        show(WatchRecordingFixtures.active(distanceMeters = 2_414.0))

        composeRule.onNodeWithText("On this watch").assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_CLOCK)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Time hiking 12:34")))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISTANCE).assert(hasTextEqualTo("2.4 km"))

        composeRule.onNodeWithContentDescription("Stop recording on this watch").performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()
        assertThat(calls).isEmpty()

        composeRule.onNodeWithTag(WatchTestTags.RECORD_STOP_CONFIRM).performClick()
        assertThat(calls).containsExactly("stop")
    }

    @Test
    fun pauseAndResumeActAtOnce() {
        show(WatchRecordingFixtures.active())
        composeRule.onNodeWithContentDescription("Pause recording on this watch").performClick()

        screenState = WatchRecordingFixtures.active(isPaused = true)
        composeRule.onNodeWithText("Paused on this watch").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Resume recording on this watch").performClick()

        assertThat(calls).containsExactly("pause", "resume").inOrder()
    }

    @Test
    fun aWalkThatPausedItselfSaysSoAndThatItGoesOnWhenTheHikerDoesAndStillOffersResume() {
        show(WatchRecordingFixtures.active(isAutoPaused = true))

        composeRule.onNodeWithText("Auto-paused").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Resume recording on this watch").performClick()
        assertThat(calls).containsExactly("resume")
        scrollTo(hasTextEqualTo("Auto-paused. Recording resumes when you walk on."))
        composeRule.onNodeWithText("Paused. The ground you cover now isn’t part of the hike.").assertDoesNotExist()
    }

    @Test
    fun beforeTheFirstFixTheScreenSaysItIsLooking() {
        show(WatchRecordingFixtures.active(hasFix = false))

        scrollTo(hasTestTag(WatchTestTags.RECORD_PRIMARY))
        composeRule.onNodeWithText("Finding your location…").assertExists()
    }

    @Test
    fun startStartsAndSaysWhatTheWatchIsWaitingFor() {
        show(WatchRecordingState.Idle())
        composeRule.onNodeWithTag(WatchTestTags.RECORD_START).performClick()
        assertThat(calls).containsExactly("start")

        screenState = WatchRecordingState.Idle(isStarting = true)
        composeRule.onNodeWithTag(WatchTestTags.RECORD_START).assertIsNotEnabled()
        composeRule.onNodeWithText("Starting…").assertExists()
    }

    @Test
    fun aPhoneRecordingSaysWhyNothingStartedUntilDismissed() {
        show(WatchRecordingState.Idle(WatchStartRefusal.PHONE_RECORDING))

        composeRule.onNodeWithTag(WatchTestTags.RECORD_REFUSAL)
            .assert(hasTextEqualTo("Your phone is recording a hike. Stop it there to record on this watch."))
        composeRule.onNodeWithText("Dismiss").performClick()

        assertThat(calls).containsExactly("acknowledge")
    }

    @Test
    fun aStartAndroidRefusedSaysSo() {
        show(WatchRecordingState.Idle(WatchStartRefusal.SERVICE))

        composeRule.onNodeWithTag(WatchTestTags.RECORD_REFUSAL)
            .assert(hasTextEqualTo("This watch couldn’t start recording. Try again."))
    }

    @Test
    fun aWalkPausedForItsLostServiceSaysWhyAndResumeIsOneTapAway() {
        show(WatchRecordingFixtures.active(isPaused = true).copy(serviceRefused = true))

        composeRule.onNodeWithText("Paused on this watch").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Resume recording on this watch").performClick()
        scrollTo(hasTestTag(WatchTestTags.RECORD_SERVICE_NOTE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_SERVICE_NOTE).assert(
            isReadOutAs("Paused because this watch couldn’t keep recording with the screen off. Resume to carry on.")
        )

        assertThat(calls).containsExactly("resume")
    }

    @Test
    fun aWalkPausedForEndedLocationSaysWhyAndOffersResumeAndStop() {
        show(WatchRecordingFixtures.active(isPaused = true).copy(locationUnavailable = true))

        composeRule.onNodeWithText("Paused on this watch").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Resume recording on this watch").performClick()
        scrollTo(hasTestTag(WatchTestTags.RECORD_LOCATION_NOTE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_LOCATION_NOTE).assert(
            isReadOutAs("Paused because this watch couldn’t get your location. Resume to try again.")
        )
        composeRule.onNodeWithText("Paused. The ground you cover now isn’t part of the hike.").assertDoesNotExist()

        assertThat(calls).containsExactly("resume")
    }

    @Test
    fun aResumeRefusedLocationSaysHowAndKeepsResumeAndStop() {
        needsPermission = true
        show(WatchRecordingFixtures.active(isPaused = true).copy(locationUnavailable = true))

        scrollTo(hasTestTag(WatchTestTags.RECORD_PERMISSION_NOTE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_PERMISSION_NOTE).assert(isReadOut)
        composeRule.onNodeWithTag(WatchTestTags.RECORD_LOCATION_NOTE).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Resume recording on this watch").performClick()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STOP).assertExists()

        assertThat(calls).containsExactly("resume")
    }

    @Test
    fun aStartLocationOffStoppedOffersTheSettingUntilItIsOnThenStartAgain() {
        isLocationOff = true
        show(WatchRecordingState.Idle())
        // Said only of a Start that was tapped.
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_OFF_NOTE).assertDoesNotExist()

        screenState = WatchRecordingState.Idle(WatchStartRefusal.LOCATION_OFF)
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_OFF_NOTE).assert(isReadOutAs(LOCATION_OFF_NOTE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_START).assertDoesNotExist()
        scrollTo(hasTestTag(WatchTestTags.LOCATION_SETTINGS))
        composeRule.onNodeWithText("Open Settings").performClick()
        assertThat(calls).containsExactly("locationSettings")

        isLocationOff = false
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_OFF_NOTE).assertDoesNotExist()
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_SETTINGS).assertDoesNotExist()
        assertThat(calls).containsExactly("locationSettings")
        composeRule.onNodeWithText("Start hike").performClick()
        assertThat(calls).containsExactly("locationSettings", "start").inOrder()
    }

    @Test
    fun aContinueLocationOffStoppedOffersTheSettingAndStillSavesOrDiscards() {
        isLocationOff = true
        show(
            WatchRecordingState.Interrupted(
                distanceMeters = 2_414.0,
                stoppedAtEpochMillis = WatchRecordingFixtures.START_MILLIS + 3_600_000L,
                refusal = WatchStartRefusal.LOCATION_OFF
            )
        )

        scrollTo(hasTestTag(WatchTestTags.LOCATION_OFF_NOTE))
        scrollTo(hasTestTag(WatchTestTags.LOCATION_SETTINGS))
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_SETTINGS).performClick()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_CONTINUE).assertDoesNotExist()
        scrollTo(hasTestTag(WatchTestTags.RECORD_SAVE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_SAVE).performClick()
        assertThat(calls).containsExactly("locationSettings", "save").inOrder()

        isLocationOff = false
        scrollTo(hasTestTag(WatchTestTags.RECORD_CONTINUE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_CONTINUE).assert(hasTextEqualTo("Continue"))
    }

    @Test
    fun aWalkPausedAsLocationWentOffSaysSoInViewAndOffersTheSettingBesideResumeAndStop() {
        isLocationOff = true
        show(WatchRecordingFixtures.active(isPaused = true).copy(locationUnavailable = true))

        composeRule.onNodeWithText("Location is off").assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_PRIMARY).assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STOP).assertIsDisplayed()
        scrollTo(hasTestTag(WatchTestTags.LOCATION_OFF_NOTE))
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_OFF_NOTE).assert(isReadOutAs(LOCATION_OFF_NOTE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_LOCATION_NOTE).assertDoesNotExist()
        scrollTo(hasTestTag(WatchTestTags.LOCATION_SETTINGS))
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_SETTINGS).performClick()
        assertThat(calls).containsExactly("locationSettings")

        // Back on, it is still paused, for a location it could not get.
        isLocationOff = false
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_SETTINGS).assertDoesNotExist()
        scrollTo(hasTestTag(WatchTestTags.RECORD_LOCATION_NOTE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_LOCATION_NOTE).assert(
            hasTextEqualTo("Paused because this watch couldn’t get your location. Resume to try again.")
        )
        assertThat(calls).containsExactly("locationSettings")
    }

    @Test
    fun aWalkPausedByHandWithLocationOffSaysOnlyThatItIsPausedAndOneLookingForAFixNeverSaysOff() {
        isLocationOff = true
        show(WatchRecordingFixtures.active(isPaused = true))
        composeRule.onNodeWithText("Paused on this watch").assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_OFF_NOTE).assertDoesNotExist()

        isLocationOff = false
        screenState = WatchRecordingFixtures.active(hasFix = false)
        scrollTo(hasText("Finding your location…"))
        composeRule.onNodeWithText("Location is off").assertDoesNotExist()
        composeRule.onNodeWithTag(WatchTestTags.LOCATION_OFF_NOTE).assertDoesNotExist()
    }

    @Test
    fun aFullDiskMidWalkIsSaidOnTheRecordingScreen() {
        show(WatchRecordingFixtures.active().copy(storageFull = true))

        scrollTo(hasTestTag(WatchTestTags.RECORD_STORAGE_NOTE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STORAGE_NOTE)
            .assert(isReadOutAs("This watch is out of storage, so new positions aren’t being saved."))
    }

    @Test
    fun aWalkPausedWithTheStorageFullSaysSoAndKeepsResumeAndStop() {
        show(WatchRecordingFixtures.active(isPaused = true).copy(storageFull = true))

        composeRule.onNodeWithText("Watch storage full").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Resume recording on this watch").performClick()
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STOP).assertExists()
        scrollTo(hasTestTag(WatchTestTags.RECORD_STORAGE_NOTE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STORAGE_NOTE)
            .assert(isReadOutAs("This watch is out of storage. Free up some space, then try again."))

        assertThat(calls).containsExactly("resume")
    }

    @Test
    fun withoutLocationStartAsksForItAndSaysWhy() {
        needsPermission = true
        show(WatchRecordingState.Idle())

        composeRule.onNodeWithTag(WatchTestTags.RECORD_PERMISSION_NOTE).assert(isReadOut)
        composeRule.onNodeWithText("Allow").performClick()

        assertThat(calls).containsExactly("start")
    }

    @Test
    fun aWalkTooShortToKeepSaysSo() {
        show(WatchRecordingState.Stopped(WatchStopOutcome.TooShort))

        composeRule.onNodeWithTag(WatchTestTags.RECORD_STATUS).assert(isReadOutAs("That hike was too short to keep."))
    }

    @Test
    fun anInterruptedWalkOffersContinueSaveAndDiscardWhichAsksFirst() {
        show(
            WatchRecordingState.Interrupted(
                distanceMeters = 2_414.0,
                stoppedAtEpochMillis = WatchRecordingFixtures.START_MILLIS + 3_600_000L
            )
        )

        composeRule.onNodeWithText("Hike interrupted").assertIsDisplayed()
        // The time of day alone, since it was today; the space before AM is the locale's own.
        scrollTo(hasText("Recording stopped at 1:00", substring = true))
        composeRule.onNodeWithText("Everything before then is kept.", substring = true).assert(isReadOut)
        composeRule.onNodeWithText("/", substring = true).assertDoesNotExist()
        scrollTo(hasTestTag(WatchTestTags.RECORD_CONTINUE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_CONTINUE).performClick()
        scrollTo(hasTestTag(WatchTestTags.RECORD_SAVE))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_SAVE).performClick()
        scrollTo(hasTestTag(WatchTestTags.RECORD_DISCARD))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD).performClick()
        composeRule.onNodeWithText("Discard this hike?").assertIsDisplayed()
        assertThat(calls).containsExactly("continue", "save").inOrder()

        composeRule.onNodeWithTag(WatchTestTags.RECORD_DISCARD_CONFIRM).performClick()
        assertThat(calls).containsExactly("continue", "save", "discard").inOrder()
    }

    @Test
    fun aJournalThatCannotBeReadOffersTryAgainAndDiscard() {
        show(WatchRecordingState.Unreadable())

        composeRule.onNodeWithText("This watch can’t read the interrupted hike right now.", substring = true)
            .assert(isReadOut)
        scrollTo(hasTestTag(WatchTestTags.RECORD_RETRY))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_RETRY).performClick()

        assertThat(calls).containsExactly("retryRead")
    }

    @Test
    fun aWalkThatCouldNotBeSavedOffersTryAgain() {
        show(WatchRecordingState.Unsaved(2_414.0, discardFailed = true))

        composeRule.onNodeWithText("Hike not saved").assertIsDisplayed()
        composeRule.onNodeWithText("This watch is out of storage. Free up some space, then try again.")
            .assert(isReadOut)
        scrollTo(hasTestTag(WatchTestTags.RECORD_REFUSAL))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_REFUSAL)
            .assert(hasTextEqualTo("This watch couldn’t discard the hike. Try again later."))
        scrollTo(hasTestTag(WatchTestTags.RECORD_RETRY))
        composeRule.onNodeWithTag(WatchTestTags.RECORD_RETRY).performClick()

        assertThat(calls).containsExactly("retrySave")
    }

    /**
     * A glance at the wrist, with no scroll, on the smallest round watch at the largest font: the
     * clock and the distance, and Pause and Stop whole inside the round screen.
     */
    @Test
    @Config(qualifiers = "w192dp-h192dp-round-watch")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aGlanceOnASmallWatchShowsTheClockTheDistanceAndBothButtons() {
        RuntimeEnvironment.setFontScale(LARGEST_FONT_SCALE)
        show(WatchRecordingFixtures.active(distanceMeters = 12_414.0, isPaused = true))

        val screen = composeRule.onRoot().fetchSemanticsNode().size
        val radius = screen.width / 2f
        val center = Offset(radius, screen.height / 2f)
        for (tag in listOf(WatchTestTags.RECORD_CLOCK, WatchTestTags.RECORD_DISTANCE)) {
            val bounds = unclippedBounds(tag)
            assertWithMessage("$tag at $bounds on a $screen screen")
                .that(bounds.top >= 0f && bounds.bottom <= screen.height)
                .isTrue()
        }
        for (tag in listOf(WatchTestTags.RECORD_PRIMARY, WatchTestTags.RECORD_STOP)) {
            val bounds = unclippedBounds(tag)
            val reach = (bounds.center - center).getDistance() + bounds.minDimension / 2f
            assertWithMessage("$tag at $bounds on a $screen screen").that(reach).isAtMost(radius)
            assertThat(bounds.minDimension).isAtLeast(MIN_TOUCH_TARGET_DP * composeRule.density.density)
        }
    }

    /** Where the node is laid out, including any part the list or the screen cuts off. */
    private fun unclippedBounds(tag: String): Rect {
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    /** TalkBack reads it out as it comes, after what it is saying. */
    private val isReadOut = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    private fun isReadOutAs(text: String) = hasTextEqualTo(text) and isReadOut

    private companion object {
        /** The largest of Wear OS's font sizes. */
        const val LARGEST_FONT_SCALE = 1.24f
        const val MIN_TOUCH_TARGET_DP = 48f
        const val LOCATION_OFF_NOTE = "Location is off on this watch. Turn it on in Settings, then come back here."
    }
}
