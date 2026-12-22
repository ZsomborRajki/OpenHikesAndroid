package app.openhikes.core.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.espresso.Espresso
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Back and a tap outside the Save question keep recording, and a tap on the question itself
 * answers nothing, as before it moved into a window of its own (#393).
 */
@RunWith(RobolectricTestRunner::class)
class RecordingStopSaveDialogDismissTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var keepClicks = 0
    private var saveClicks = 0
    private var discardClicks = 0

    @Test
    fun backKeepsRecordingOnce() {
        showQuestion()

        Espresso.pressBack()
        composeRule.waitForIdle()

        assertThat(keepClicks).isEqualTo(1)
        assertThat(saveClicks + discardClicks).isEqualTo(0)
    }

    @Test
    fun aTapOutsideTheQuestionKeepsRecording() {
        showQuestion()

        composeRule.onNode(isDialog()).performTouchInput { click(Offset(OUTSIDE_TAP_PX, OUTSIDE_TAP_PX)) }
        composeRule.waitForIdle()

        assertThat(keepClicks).isEqualTo(1)
        assertThat(saveClicks + discardClicks).isEqualTo(0)
    }

    @Test
    fun aTapOnTheQuestionAwayFromItsControlsAnswersNothing() {
        showQuestion()

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_DIALOG)
            .performTouchInput { click(Offset(centerX, INSIDE_TOP_PX)) }
        composeRule.waitForIdle()

        assertThat(keepClicks + saveClicks + discardClicks).isEqualTo(0)
    }

    private fun showQuestion() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingStopSaveDialog(
                    nameDraft = { "Morning Ridge Hike" },
                    onNameDraftChange = {},
                    onSave = { saveClicks += 1 },
                    onDiscard = { discardClicks += 1 },
                    onKeepRecording = { keepClicks += 1 }
                )
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val OUTSIDE_TAP_PX = 4f
        const val INSIDE_TOP_PX = 8f
    }
}
