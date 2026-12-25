package app.openhikes.feature.recording

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.KeptRecordingSummary
import app.openhikes.core.location.KeptRecordingWait
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The card a kept hike stands in where Start would: which hike waits, why nothing else can be
 * recorded, when it is saved without the hiker, and its way out, *Share GPX File* and *Discard*
 * behind a question that names it. A hike whose save failed is offered Try again; one whose journal
 * could not be read has nothing to share.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class RecordingKeptCardTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val actions = mutableListOf<RecordingAction>()

    @Test
    fun aKeptHikeShowsWhichHikeWaitsWhyAndItsTwoActions() {
        show(KeptRecording(sessionId = "kept", summary = SUMMARY))

        composeRule.onNodeWithText("Ridge Loop").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_SUMMARY, useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("added to them by itself", substring = true).assertExists()
        composeRule.onNodeWithText("because it would replace this one", substring = true).assertExists()
        composeRule.onNodeWithText("Share it as a GPX file to keep a copy now", substring = true).assertExists()
        composeRule.onNodeWithText("Photos and their locations are left out.", substring = true).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_TRY_AGAIN_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_START_BUTTON).assertDoesNotExist()

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_SHARE_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertThat(actions).containsExactly(
            RecordingAction.ShareKeptRecording,
            RecordingAction.RequestDiscardKeptRecording
        ).inOrder()
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theDiscardQuestionNamesTheHikeAndSaysItCannotBeUndone() {
        show(KeptRecording(sessionId = "kept", summary = SUMMARY), KeptRecordingCardState(showDiscardDialog = true))

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("“Ridge Loop” will be removed from this device", substring = true).assertExists()
        composeRule.onNodeWithText("This can’t be undone.", substring = true).assertExists()
        composeRule.onNode(
            hasText("Photos and their locations are left out.", substring = true) and
                hasAnyAncestor(hasTestTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_DIALOG))
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_CANCEL_BUTTON)
            .assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_CONFIRM_BUTTON)
            .assertIsDisplayed().performClick()

        assertThat(actions).containsExactly(
            RecordingAction.DismissDiscardKeptRecording,
            RecordingAction.ConfirmDiscardKeptRecording
        ).inOrder()
    }

    @Test
    fun theCardWarnsWhenOnlyTheRouteCanBeShared() {
        show(KeptRecording(sessionId = "kept", summary = SUMMARY.copy(placesAvailable = false)))

        composeRule.onNodeWithText("The GPX file contains only the route. Places are unavailable.", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun aHikeWhoseSaveFailedOffersTryAgain() {
        show(KeptRecording(sessionId = "kept", summary = SUMMARY, waitsFor = KeptRecordingWait.SAVE_RETRY))

        composeRule.onNodeWithText("couldn’t add this hike to your saved hikes yet", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_TRY_AGAIN_BUTTON).performScrollTo().performClick()

        assertThat(actions).containsExactly(RecordingAction.TryAgainKeptRecording)
    }

    @Test
    fun aJournalThatCouldNotBeReadOffersTryAgainAndDiscardButNothingToShare() {
        show(KeptRecording(sessionId = null, waitsFor = KeptRecordingWait.SAVE_RETRY))

        composeRule.onNodeWithText("couldn’t read the hike waiting on this device", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_SHARE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_SUMMARY, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_TRY_AGAIN_BUTTON).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_BUTTON).assertExists()
    }

    @Test
    fun aShareUnderWayHoldsTheButtonsAndAFailureSaysSo() {
        var cardState by mutableStateOf(KeptRecordingCardState(isSharing = true))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = RecordingUiState(
                        session = keptSession(KeptRecording(sessionId = "kept", summary = SUMMARY)),
                        keptCard = cardState
                    ),
                    statsFlow = MutableStateFlow(RecordingStatsSnapshot()),
                    elapsedSecondsProvider = { 0.0 },
                    onBack = {},
                    onAction = actions::add
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_SHARE_BUTTON).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_DISCARD_BUTTON).assertIsNotEnabled()

        cardState = KeptRecordingCardState(problem = KeptRecordingProblem.SHARE_FAILED)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_PROBLEM).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Couldn’t prepare this hike to share", substring = true).assertExists()
    }

    private fun show(kept: KeptRecording, cardState: KeptRecordingCardState = KeptRecordingCardState()) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = RecordingUiState(session = keptSession(kept), keptCard = cardState),
                    statsFlow = MutableStateFlow(RecordingStatsSnapshot()),
                    elapsedSecondsProvider = { 0.0 },
                    onBack = {},
                    onAction = actions::add
                )
            }
        }
    }

    private fun keptSession(kept: KeptRecording) = RecordingSessionState(
        libraryUnavailable = kept.waitsFor == KeptRecordingWait.LIBRARY,
        keptRecording = kept
    )

    private companion object {
        val SUMMARY = KeptRecordingSummary(
            name = "Ridge Loop",
            startedAtEpochMillis = 1_781_510_400_000L,
            distanceMeters = 8_412.0,
            recordedSeconds = 9_840.0,
            placesAvailable = true
        )
    }
}
