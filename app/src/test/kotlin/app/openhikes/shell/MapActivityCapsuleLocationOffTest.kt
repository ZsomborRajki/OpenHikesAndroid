package app.openhikes.shell

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.CapsulePauseControl
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The map's mini-player for an outing that waits for Location, which is off on the phone. */
@RunWith(RobolectricTestRunner::class)
class MapActivityCapsuleLocationOffTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aRecordingSaysLocationIsOffAndCanBePaused() {
        assertCapsuleSaysLocationIsOffAndPauses(
            MapActivityChromeState(
                recordingSessionFlow = MutableStateFlow(
                    RecordingSessionState(
                        phase = RecordingPhase.PAUSED,
                        sessionId = "rec-1",
                        sessionStartedAtEpochMillis = STARTED_AT,
                        isLocationOff = true
                    )
                )
            )
        )
    }

    @Test
    fun aWalkSaysLocationIsOffAndCanBePaused() {
        assertCapsuleSaysLocationIsOffAndPauses(
            MapActivityChromeState(
                walkSession = TrailWalkSessionState(
                    walkedHikeId = HikeId("hike-1"),
                    phase = TrailWalkPhase.PAUSED,
                    walkStartedAtEpochMillis = STARTED_AT,
                    isLocationOff = true
                )
            )
        )
    }

    private fun assertCapsuleSaysLocationIsOffAndPauses(chrome: MapActivityChromeState) {
        val asked = mutableListOf<CapsulePauseControl?>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapActivityCapsuleSlot(
                    activityChrome = chrome.copy(onTogglePause = { asked += it.pause }),
                    distanceUnit = DistanceUnit.METRIC
                )
            }
        }

        composeRule.onNodeWithText("Location is off").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE).performClick()
        assertThat(asked).containsExactly(CapsulePauseControl.PAUSE)
    }

    private companion object {
        const val STARTED_AT = 1_781_510_400_000L
    }
}
