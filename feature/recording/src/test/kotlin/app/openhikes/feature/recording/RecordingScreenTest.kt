package app.openhikes.feature.recording

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingRecoverySummary
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RouteSegment
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class RecordingScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun controlsReflectPhaseAndDiscardIsHiddenWhileActivelyRecording() {
        val uiState = MutableStateFlow(RecordingUiState(session = RecordingSessionState(phase = RecordingPhase.IDLE)))
        val statsFlow = MutableStateFlow(RecordingStatsSnapshot())
        val actions = mutableListOf<RecordingAction>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = RecordingUiState(session = RecordingSessionState(phase = RecordingPhase.RECORDING)),
                    statsFlow = statsFlow,
                    elapsedSecondsProvider = { 120.0 },
                    onBack = {},
                    onAction = actions::add
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PAUSE_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_DISCARD_BUTTON).assertDoesNotExist()
        assertThat(uiState.value.session.phase).isEqualTo(RecordingPhase.IDLE)
    }

    @Test
    fun firstFixTipAppearsBelowRecordingControlsWithoutShiftingStopButton() {
        val statsFlow = MutableStateFlow(RecordingStatsSnapshot())
        var uiState by mutableStateOf(
            RecordingUiState(
                session = RecordingSessionState(phase = RecordingPhase.RECORDING),
                showAddPlaceTip = false
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.size(width = 360.dp, height = 240.dp)) {
                    RecordingScreen(
                        uiState = uiState,
                        statsFlow = statsFlow,
                        elapsedSecondsProvider = { 10.0 },
                        onBack = {},
                        onAction = {}
                    )
                }
            }
        }

        val stopBefore = composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        uiState = uiState.copy(showAddPlaceTip = true)
        composeRule.waitForIdle()

        val stopAfter = composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertThat(stopAfter.top).isEqualTo(stopBefore.top)

        val tipBoundsBeforeScroll = composeRule.onNodeWithTag(
            OpenHikesTestTags.firstRunTip(FirstRunTip.ADD_PLACE.stableId)
        ).getUnclippedBoundsInRoot()
        assertThat(tipBoundsBeforeScroll.top).isAtLeast(stopAfter.bottom)
        composeRule.onNodeWithTag(OpenHikesTestTags.firstRunTip(FirstRunTip.ADD_PLACE.stableId))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun pausedPhaseExposesResumeStopDiscardAndMultipleSegments() {
        val statsFlow = MutableStateFlow(
            RecordingStatsSnapshot(
                distanceMeters = 1_450.0,
                recordedDurationSeconds = 960.0,
                movingSeconds = 800.0,
                pointCount = 12,
                segments = listOf(
                    RouteSegment(distanceMeters = 800.0, durationSeconds = 420.0, stopSeconds = 160.0),
                    RouteSegment(distanceMeters = 650.0, durationSeconds = 380.0)
                )
            )
        )
        val actions = mutableListOf<RecordingAction>()

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = RecordingUiState(
                        session = RecordingSessionState(
                            phase = RecordingPhase.PAUSED,
                            sessionId = "rec-paused",
                            isAutoPaused = true,
                            recoveryState = RecordingRecoveryState.NeedsDecision(
                                RecordingRecoverySummary(
                                    startedAtEpochMillis = 1_781_510_400_000L,
                                    lastUpdatedAtEpochMillis = 1_781_511_000_000L,
                                    distanceMeters = 1_450.0,
                                    pointCount = 12
                                )
                            )
                        )
                    ),
                    statsFlow = statsFlow,
                    elapsedSecondsProvider = { 960.0 },
                    onBack = {},
                    onAction = actions::add
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_RESUME_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_DISCARD_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_RECOVERY_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_CONDITIONS_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeSegment(1)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeSegment(2)).performScrollTo().assertIsDisplayed()

        assertThat(actions).containsExactly(RecordingAction.Resume, RecordingAction.RequestDiscard).inOrder()
    }

    @Test
    fun aStorageFailureSaysWhatHappenedWithoutTheExceptionsEnglish() {
        val uiState = RecordingUiState(
            session = RecordingSessionState(
                phase = RecordingPhase.FAILED,
                sessionId = "rec-storage",
                failure = RecordingFailure.Storage("Journal flush failed")
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = uiState,
                    statsFlow = MutableStateFlow(RecordingStatsSnapshot()),
                    elapsedSecondsProvider = { 0.0 },
                    onBack = {},
                    onAction = {}
                )
            }
        }

        composeRule.onNodeWithText("The recording could not be written safely.").assertIsDisplayed()
        composeRule.onNodeWithText("Journal flush failed", substring = true).assertDoesNotExist()
    }

    @Test
    fun aPhoneOutOfStorageSaysWhatTheHikerCanDoAboutIt() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = RecordingUiState(
                        session = RecordingSessionState(
                            phase = RecordingPhase.FAILED,
                            sessionId = "rec-full",
                            failure = RecordingFailure.Storage("write failed: ENOSPC", isPhoneFull = true)
                        )
                    ),
                    statsFlow = MutableStateFlow(RecordingStatsSnapshot()),
                    elapsedSecondsProvider = { 0.0 },
                    onBack = {},
                    onAction = {}
                )
            }
        }

        composeRule.onNodeWithText("This phone is out of storage. Free up some space, then try again.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_TRY_AGAIN_BUTTON).assertIsDisplayed()
    }

    @Test
    fun aResumeAndroidRefusedSaysTheHikeIsStillPausedAboveItsControls() =
        assertSaysTheHikeIsStillPaused(RecordingFailure.ResumeRefused)

    @Test
    fun aRecordingRefusedAsItTookOverFromATrailSaysTheSame() =
        assertSaysTheHikeIsStillPaused(RecordingFailure.TakeOverRefused)

    private fun assertSaysTheHikeIsStillPaused(failure: RecordingFailure) {
        val uiState = RecordingUiState(
            session = RecordingSessionState(phase = RecordingPhase.PAUSED, sessionId = "rec-refused", failure = failure)
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = uiState,
                    statsFlow = MutableStateFlow(RecordingStatsSnapshot()),
                    elapsedSecondsProvider = { 0.0 },
                    onBack = {},
                    onAction = {}
                )
            }
        }

        composeRule.onNodeWithText("Your hike is still paused. Try resuming it again in a moment.").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_RESUME_BUTTON).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun locationUnavailableFailureShowsRetryableBanner() {
        var retried = false
        val uiState = RecordingUiState(
            session = RecordingSessionState(
                sessionId = "s-gps",
                phase = RecordingPhase.FAILED,
                failure = RecordingFailure.LocationUnavailable
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = uiState,
                    statsFlow = MutableStateFlow(RecordingStatsSnapshot()),
                    elapsedSecondsProvider = { 0.0 },
                    onBack = {},
                    onAction = { action ->
                        if (action == RecordingAction.TryAgain) {
                            retried = true
                        }
                    }
                )
            }
        }

        composeRule.onNodeWithText(
            "GPS location isn’t available on this device right now. Turn on Location and try again."
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Try again").performClick()
        assertThat(retried).isTrue()
    }

    /**
     * A launch that could not open the saved hikes records into the journal alone: the screen says
     * the recording is kept on the device and offers no photo or place, which would have no hike to
     * join until a later launch saves it.
     */
    @Test
    fun aRecordingOnALaunchThatCannotOpenTheLibrarySaysItIsKeptAndTakesNoKeepsakes() {
        val uiState = RecordingUiState(
            session = RecordingSessionState(
                phase = RecordingPhase.RECORDING,
                sessionId = "rec-temporary",
                libraryUnavailable = true
            )
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = uiState,
                    statsFlow = MutableStateFlow(RecordingStatsSnapshot()),
                    elapsedSecondsProvider = { 0.0 },
                    onBack = {},
                    onAction = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_LIBRARY_UNAVAILABLE_NOTICE)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("This recording stays on this device", substring = true).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON).assertExists()
        val chips = uiState.sheetContextActions {}
        assertThat(chips.showPhotoActions).isFalse()
        assertThat(chips.showAddPlace).isFalse()
    }

    /** The kept recording holds the journal a new one would replace, so it stands where Start was. */
    @Test
    fun aKeptRecordingStandsWhereStartWasAndSaysWhy() {
        val actions = mutableListOf<RecordingAction>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = RecordingUiState(
                        session = RecordingSessionState(
                            libraryUnavailable = true,
                            keptRecording = KeptRecording("rec-kept")
                        )
                    ),
                    statsFlow = MutableStateFlow(RecordingStatsSnapshot()),
                    elapsedSecondsProvider = { 0.0 },
                    onBack = {},
                    onAction = actions::add
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_KEPT_NOTICE).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Hike kept on this device").assertExists()
        composeRule.onNodeWithText("because it would replace this one", substring = true).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_START_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_LIBRARY_UNAVAILABLE_NOTICE).assertDoesNotExist()
        // The live count starts again at zero; the kept hike's points are not zero.
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_POINT_COUNT).assertDoesNotExist()
        assertThat(actions).isEmpty()
    }

    @Test
    fun stopDialogTypingAndRetryBannerEmitExpectedActions() {
        val statsFlow = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 400.0, pointCount = 4))
        val actions = mutableListOf<RecordingAction>()
        var uiState by mutableStateOf(
            RecordingUiState(
                session = RecordingSessionState(
                    phase = RecordingPhase.FAILED,
                    sessionId = "rec-fail",
                    failure = RecordingFailure.Save("Failed"),
                    canRetrySave = true
                )
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = uiState,
                    statsFlow = statsFlow,
                    elapsedSecondsProvider = { 300.0 },
                    onBack = {},
                    onAction = { action ->
                        actions.add(action)
                        if (action is RecordingAction.StopNameChanged) {
                            uiState = uiState.copy(stopNameDraft = action.value)
                        }
                    }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_RETRY_SAVE).assertIsDisplayed().performClick()

        val offered = "Morning Hike – Jun 15, 2026"
        uiState = uiState.copy(
            stopDialogStep = RecordingStopStep.ASK_NAME,
            offeredTitle = offered,
            stopNameDraft = offered
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD).performTextReplacement("Alpine Loop")
        composeRule.onNodeWithText("Save").performClick()

        assertThat(actions.any { it is RecordingAction.RetrySave }).isTrue()
        assertThat(uiState.stopNameDraft).isEqualTo("Alpine Loop")
        assertThat(actions.last()).isEqualTo(RecordingAction.ConfirmStopSave)
    }
}
