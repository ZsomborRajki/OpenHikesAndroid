package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.openhikes.core.designsystem.theme.OpenHikesTheme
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
            val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertThat(bounds.height.value).isAtLeast(MIN_TOUCH_TARGET_DP)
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

    private companion object {
        const val MIN_TOUCH_TARGET_DP = 48f
        const val NARROW_SHEET_WIDTH_DP = 240
    }
}
