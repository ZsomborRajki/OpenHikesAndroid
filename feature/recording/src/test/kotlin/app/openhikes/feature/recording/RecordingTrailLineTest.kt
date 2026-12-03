package app.openhikes.feature.recording

import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingTrailContext
import app.openhikes.core.model.TrailDifficulty
import app.openhikes.core.model.TrailSurface
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingTrailLineTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rendersCurrentTrailNameWithSurveyedDescriptorsAndSpokenCopy() {
        val statsFlow = MutableStateFlow(
            RecordingStatsSnapshot(
                currentTrail = RecordingTrailContext(
                    name = "Thumsee Ridge Path",
                    surface = TrailSurface.GRAVEL,
                    difficulty = TrailDifficulty.MOUNTAIN_HIKING
                )
            )
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingTrailLine(phase = RecordingPhase.RECORDING, statsFlow = statsFlow)
            }
        }

        val node = composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_CURRENT_TRAIL)
        node.assertIsDisplayed()
        node.assertContentDescriptionContains("On Thumsee Ridge Path", substring = true)
        node.assertContentDescriptionContains("Gravel", substring = true)
    }

    @Test
    fun fallsBackToFollowedDominantTrailNameWhenOffActiveTrail() {
        val statsFlow = MutableStateFlow(
            RecordingStatsSnapshot(dominantTrailName = "Thumsee Ridge Path")
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingTrailLine(phase = RecordingPhase.RECORDING, statsFlow = statsFlow)
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_CURRENT_TRAIL)
            .assertIsDisplayed()
            .assertContentDescriptionContains("Followed: Thumsee Ridge Path", substring = true)
    }

    @Test
    fun hidesTrailLineWhenIdle() {
        val statsFlow = MutableStateFlow(
            RecordingStatsSnapshot(currentTrail = RecordingTrailContext(name = "Thumsee Ridge Path"))
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingTrailLine(phase = RecordingPhase.IDLE, statsFlow = statsFlow)
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_CURRENT_TRAIL).assertDoesNotExist()
    }
}
