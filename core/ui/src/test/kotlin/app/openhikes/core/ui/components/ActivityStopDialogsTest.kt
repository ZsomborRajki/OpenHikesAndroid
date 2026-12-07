package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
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
class ActivityStopDialogsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun shortLandscapeWindowAtDoubleFontScaleKeepsAllSaveDialogActionsReachable() {
        var discardClicks = 0
        var keepClicks = 0
        var saveClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.size(width = 700.dp, height = 320.dp)) {
                        RecordingStopSaveDialog(
                            nameDraft = "Morning Ridge Hike",
                            onNameDraftChange = {},
                            onSave = { saveClicks += 1 },
                            onDiscard = { discardClicks += 1 },
                            onKeepRecording = { keepClicks += 1 }
                        )
                    }
                }
            }
        }

        val nameField = composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD)
        val discardButton = composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_DISCARD_BUTTON)
        val keepButton = composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_KEEP_BUTTON)
        val saveButton = composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON)

        nameField.assertIsDisplayed()
        discardButton.assertIsDisplayed()
        keepButton.assertIsDisplayed()
        saveButton.assertIsDisplayed()

        val discardBounds = discardButton.getUnclippedBoundsInRoot()
        val keepBounds = keepButton.getUnclippedBoundsInRoot()
        val saveBounds = saveButton.getUnclippedBoundsInRoot()
        assertThat(discardBounds.height.value).isAtLeast(48f)
        assertThat(keepBounds.height.value).isAtLeast(48f)
        assertThat(saveBounds.height.value).isAtLeast(48f)
        assertThat(discardBounds.bottom.value).isAtMost(320f)
        assertThat(keepBounds.bottom.value).isAtMost(320f)
        assertThat(saveBounds.bottom.value).isAtMost(320f)

        discardButton.performClick()
        keepButton.performClick()
        saveButton.performClick()

        assertThat(discardClicks).isEqualTo(1)
        assertThat(keepClicks).isEqualTo(1)
        assertThat(saveClicks).isEqualTo(1)
    }

    @Test
    fun narrowPortraitWindowAtDoubleFontScaleKeepsAllSaveDialogActionsReachable() {
        var discardClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.size(width = 360.dp, height = 640.dp)) {
                        RecordingStopSaveDialog(
                            nameDraft = "Morning Ridge Hike",
                            onNameDraftChange = {},
                            onSave = {},
                            onDiscard = { discardClicks += 1 },
                            onKeepRecording = {}
                        )
                    }
                }
            }
        }

        val discardButton = composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_DISCARD_BUTTON)
        discardButton.assertIsDisplayed()
        assertThat(discardButton.getUnclippedBoundsInRoot().height.value).isAtLeast(48f)
        assertThat(discardButton.getUnclippedBoundsInRoot().bottom.value).isAtMost(640f)
        discardButton.performClick()
        assertThat(discardClicks).isEqualTo(1)
    }
}
