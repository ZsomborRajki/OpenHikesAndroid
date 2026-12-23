package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The map's mini-player on the map Settings dims: it still tells of the outing, and nothing on it acts. */
@RunWith(RobolectricTestRunner::class)
class MapActivityCapsuleDimmedTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var isEnabled by mutableStateOf(false)

    @Test
    fun inOneRowNothingActsUntilTheMapIsBack() = assertNothingActsUntilTheMapIsBack(width = 400.dp)

    @Test
    fun stackedInANarrowWindowNothingActsUntilTheMapIsBack() = assertNothingActsUntilTheMapIsBack(width = 160.dp)

    private fun assertNothingActsUntilTheMapIsBack(width: Dp) {
        val chrome = MapActivityChromeState(
            recordingSessionFlow = MutableStateFlow(
                RecordingSessionState(
                    phase = RecordingPhase.PAUSED,
                    sessionId = "rec-1",
                    sessionStartedAtEpochMillis = STARTED_AT,
                    isLocationOff = true
                )
            )
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.width(width)) {
                    MapActivityCapsuleSlot(
                        activityChrome = chrome,
                        distanceUnit = DistanceUnit.METRIC,
                        isEnabled = isEnabled
                    )
                }
            }
        }

        composeRule.onNodeWithText("Location is off").assertIsDisplayed()
        BUTTONS.forEach { composeRule.onNodeWithTag(it).assertIsNotEnabled() }

        isEnabled = true
        composeRule.waitForIdle()
        BUTTONS.forEach { composeRule.onNodeWithTag(it).assertIsEnabled() }
    }

    private companion object {
        const val STARTED_AT = 1_781_510_400_000L
        val BUTTONS = listOf(
            OpenHikesTestTags.ACTIVITY_CAPSULE_STOP,
            OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE,
            OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS
        )
    }
}
