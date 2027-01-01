package app.openhikes.feature.recording

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingEnergyReason
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The note about how GPS is used, which is there only while it is used that way. */
@RunWith(RobolectricTestRunner::class)
class RecordingConditionsNoticeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aNoteAboutFewerFixesGoesAwayWhileTheRecordingIsPausedByHand() {
        val recording = RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "rec-1")
        var session by mutableStateOf(recording)
        composeRule.setContent { OpenHikesTheme(dynamicColor = false) { RecordingConditionsNotice(session) } }

        for (reason in GPS_REASONS) {
            val saving = recording.copy(energyProfile = RecordingEnergyProfile.Precise.copy(reason = reason))
            session = saving
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_CONDITIONS_NOTICE).assertIsDisplayed()
            session = saving.copy(phase = RecordingPhase.PAUSED)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_CONDITIONS_NOTICE).assertDoesNotExist()
            session = saving.copy(phase = RecordingPhase.PAUSED, isAutoPaused = true)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_CONDITIONS_NOTICE).assertIsDisplayed()
        }
    }

    private companion object {
        val GPS_REASONS = listOf(
            RecordingEnergyReason.LOW_POWER_AND_HOT,
            RecordingEnergyReason.LOW_POWER,
            RecordingEnergyReason.THERMAL,
            RecordingEnergyReason.STATIONARY
        )
    }
}
