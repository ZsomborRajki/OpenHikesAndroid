package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SheetContextActionRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun noApplicableActionRendersNothing() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SheetContextActionRow(actions = SheetContextActions())
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_CAMERA_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_PHOTO_LIBRARY_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON).assertDoesNotExist()
    }

    @Test
    fun photoAndPlaceChipsAreLabeledFullSizeTargetsThatForwardTaps() {
        val taps = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SheetContextActionRow(
                    actions = SheetContextActions(
                        showPhotoActions = true,
                        onTakePhoto = { taps += "camera" },
                        onAddPhotosFromLibrary = { taps += "library" },
                        showAddPlace = true,
                        onAddPlace = { taps += "place" }
                    )
                )
            }
        }

        composeRule.onNodeWithText("Take Photo").assertIsDisplayed()
        composeRule.onNodeWithText("Add Photos").assertIsDisplayed()
        composeRule.onNodeWithText("Add Place").assertIsDisplayed()
        listOf(
            OpenHikesTestTags.MAP_CAMERA_BUTTON,
            OpenHikesTestTags.MAP_PHOTO_LIBRARY_BUTTON,
            OpenHikesTestTags.MAP_ADD_PLACE_BUTTON
        ).forEach { tag ->
            // The painted pill is smaller than what answers a tap.
            val touchBounds = composeRule.onNodeWithTag(tag).fetchSemanticsNode().touchBoundsInRoot
            assertThat(touchBounds.height / composeRule.density.density).isAtLeast(MIN_TOUCH_TARGET_DP)
            composeRule.onNodeWithTag(tag).performClick()
        }

        assertThat(taps).containsExactly("camera", "library", "place").inOrder()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON).assertDoesNotExist()
    }

    @Test
    fun junctionWarningsChipReflectsAndTogglesItsState() {
        var isEnabled by mutableStateOf(false)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SheetContextActionRow(
                    actions = SheetContextActions(
                        junctionWarnings = JunctionWarningsAction(
                            isEnabled = isEnabled,
                            onToggle = { isEnabled = !isEnabled }
                        )
                    )
                )
            }
        }

        composeRule.onNodeWithText("Junction Warnings").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON).assertIsNotSelected().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON).assertIsSelected().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON).assertIsNotSelected()
    }

    @Test
    fun rowScrollsSidewaysSoEveryActionStaysReachableOnANarrowSheet() {
        var placeTaps = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.width(NARROW_SHEET_WIDTH_DP.dp)) {
                    SheetContextActionRow(
                        actions = SheetContextActions(
                            showPhotoActions = true,
                            showAddPlace = true,
                            onAddPlace = { placeTaps += 1 },
                            junctionWarnings = JunctionWarningsAction(isEnabled = true, onToggle = {})
                        )
                    )
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).performScrollTo().performClick()
        assertThat(placeTaps).isEqualTo(1)
    }

    @Test
    fun unsupportedSpeechLanguageShowsNoticeWithoutRetryButtonAndMarksChipUnavailable() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SheetContextActionRow(
                    actions = SheetContextActions(
                        junctionWarnings = JunctionWarningsAction(
                            isEnabled = true,
                            onToggle = {},
                            speechStatus = JunctionSpeechStatus.UNSUPPORTED_LANGUAGE
                        )
                    )
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Speech unavailable"))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_UNAVAILABLE)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Spoken warnings aren’t available in this language.").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_RETRY).assertDoesNotExist()
    }

    @Test
    fun failedSpeechShowsRetryControlThatInvokesCallbackAndRespectsLargeFontScale() {
        var retryCalls = 0
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = LARGE_FONT_SCALE)
            ) {
                OpenHikesTheme(dynamicColor = false) {
                    SheetContextActionRow(
                        actions = SheetContextActions(
                            junctionWarnings = JunctionWarningsAction(
                                isEnabled = true,
                                onToggle = {},
                                speechStatus = JunctionSpeechStatus.FAILED,
                                onRetrySpeech = { retryCalls += 1 }
                            )
                        )
                    )
                }
            }
        }

        composeRule.onNodeWithText("Spoken warnings aren’t available right now.").assertIsDisplayed()
        val retryNode = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_RETRY)
        retryNode.assertIsDisplayed()
        assertThat(retryNode.getUnclippedBoundsInRoot().height.value).isAtLeast(MIN_TOUCH_TARGET_DP)
        retryNode.performClick()
        assertThat(retryCalls).isEqualTo(1)
    }

    @Test
    fun unavailableNoticeStaysHiddenWhenJunctionWarningsDisabled() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SheetContextActionRow(
                    actions = SheetContextActions(
                        junctionWarnings = JunctionWarningsAction(
                            isEnabled = false,
                            onToggle = {},
                            speechStatus = JunctionSpeechStatus.FAILED
                        )
                    )
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_UNAVAILABLE).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_RETRY).assertDoesNotExist()
    }

    @Test
    fun missingTrailDataIsToldWhileWarningsAreOnAndTheVoiceWorks() {
        var action by mutableStateOf(
            JunctionWarningsAction(isEnabled = true, onToggle = {}, coverage = TrailJunctionCoverage.NONE)
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SheetContextActionRow(actions = SheetContextActions(junctionWarnings = action))
            }
        }

        composeRule.onNodeWithText("No trail data for this trail yet, so junctions won’t be announced.")
            .assertIsDisplayed()

        action = action.copy(coverage = TrailJunctionCoverage.PARTIAL)
        composeRule.onNodeWithText("Part of this trail has no trail data yet, so junctions there won’t be announced.")
            .assertIsDisplayed()

        action = action.copy(coverage = TrailJunctionCoverage.COMPLETE)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_COVERAGE_NOTICE).assertDoesNotExist()

        // Off, nothing is announced anyway; with no voice, the speech notice says what matters.
        action = action.copy(isEnabled = false, coverage = TrailJunctionCoverage.NONE)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_COVERAGE_NOTICE).assertDoesNotExist()
        action = action.copy(isEnabled = true, speechStatus = JunctionSpeechStatus.FAILED)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_COVERAGE_NOTICE).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_UNAVAILABLE).assertIsDisplayed()
    }

    @Test
    fun theChipOffersTheSensorsAndForwardsItsTap() {
        var taps = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SheetContextActionRow(
                    actions = SheetContextActions(showMotionSensors = true, onMotionSensors = {
                        taps++
                    })
                )
            }
        }

        composeRule.onNodeWithText("Motion Sensors").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.MOTION_SENSORS_CHIP).performClick()
        assertThat(taps).isEqualTo(1)
    }

    private companion object {
        const val MIN_TOUCH_TARGET_DP = 48f
        const val NARROW_SHEET_WIDTH_DP = 240
        const val LARGE_FONT_SCALE = 2.0f
    }
}
