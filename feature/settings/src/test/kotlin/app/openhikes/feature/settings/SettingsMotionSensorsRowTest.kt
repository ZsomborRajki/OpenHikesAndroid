package app.openhikes.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MotionSensorsDisclosure
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The Motion Sensors row under Auto-Pause in Settings. */
@RunWith(RobolectricTestRunner::class)
class SettingsMotionSensorsRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun motionSensorsRowAsksUntilAllowedThenOpensSystemSettingsAndHidesWithoutACounter() {
        var uiState by mutableStateOf(
            SettingsUiState(
                isLoaded = true,
                motionSensors = MotionSensorsSetting(isSupported = true, isGranted = false)
            )
        )
        var clicks = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SettingsScreen(
                    uiState = uiState,
                    onClose = {},
                    onDistanceUnitChange = {},
                    onAutoPauseChange = {},
                    onHikeRemindersChange = {},
                    onLiveUpdatesChange = {},
                    onKeepScreenAwakeChange = {},
                    onSavePhotosToLibraryChange = {},
                    onOpenUrl = {},
                    onMotionSensorsClick = { clicks += 1 }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MOTION_SENSORS_ROW)
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(hasText("Allow OpenHikes to read your step counter", substring = true))
            .assert(hasText("Allow"))
            .performClick()
        assertThat(clicks).isEqualTo(1)

        // Allowed after the explanation that named Auto-Pause alone: the summary claims only that
        // use and says what Allow adds, and a tap shows the explanation as it is now.
        uiState = uiState.copy(motionSensors = MotionSensorsSetting(isSupported = true, isGranted = true))
        composeRule.onNodeWithTag(OpenHikesTestTags.MOTION_SENSORS_ROW)
            .assert(
                hasText(
                    "OpenHikes reads your step counter while you record with Auto-Pause on, so it can tell a rest " +
                        "from a walk. Allow it to also tell which path you took when GPS can’t."
                )
            )
            .assert(hasText("Allow"))
            .assert(
                SemanticsMatcher("allows") { node ->
                    SemanticsActions.OnClick in node.config && node.config[SemanticsActions.OnClick].label == "Allow"
                }
            )

        uiState = uiState.copy(
            settings = uiState.settings.copy(motionDisclosureAcceptedVersion = MotionSensorsDisclosure.CURRENT_VERSION)
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.MOTION_SENSORS_ROW)
            .assert(hasText("and which path you took, even when GPS can’t", substring = true))
            .assert(
                SemanticsMatcher("opens system settings") { node ->
                    SemanticsActions.OnClick in node.config &&
                        node.config[SemanticsActions.OnClick].label == "Opens system settings"
                }
            )
            .performClick()
        assertThat(clicks).isEqualTo(2)

        uiState = uiState.copy(motionSensors = MotionSensorsSetting(isSupported = false))
        composeRule.onNodeWithTag(OpenHikesTestTags.MOTION_SENSORS_ROW).assertDoesNotExist()
    }
}
