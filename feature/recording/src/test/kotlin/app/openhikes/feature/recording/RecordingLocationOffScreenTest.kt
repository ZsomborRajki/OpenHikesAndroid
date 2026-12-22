package app.openhikes.feature.recording

import android.app.Application
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The recording page while the recording waits for Location, which is off on the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class RecordingLocationOffScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun itSaysLocationIsOffOffersTheSwitchAndPausesOrStopsAsARunningRecording() {
        val actions = mutableListOf<RecordingAction>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingScreen(
                    uiState = RecordingUiState(
                        session = RecordingSessionState(
                            phase = RecordingPhase.PAUSED,
                            sessionId = "rec-1",
                            isLocationOff = true
                        )
                    ),
                    statsFlow = MutableStateFlow(RecordingStatsSnapshot(distanceMeters = 1_450.0, pointCount = 12)),
                    elapsedSecondsProvider = { 120.0 },
                    onBack = {},
                    onAction = actions::add
                )
            }
        }

        composeRule.onNodeWithText("Location is off", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.LOCATION_OFF_NOTICE).assertIsDisplayed()
        // It goes on by itself, so there is nothing to resume.
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_RESUME_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PAUSE_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_BUTTON).performClick()
        assertThat(actions).containsExactly(RecordingAction.Pause, RecordingAction.Stop).inOrder()

        val application = shadowOf(ApplicationProvider.getApplicationContext<Application>())
        assertThat(application.nextStartedActivity).isNull()
        composeRule.onNodeWithTag(OpenHikesTestTags.LOCATION_OFF_TURN_ON).performClick()
        assertThat(application.nextStartedActivity.action).isEqualTo(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
    }
}
