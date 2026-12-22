package app.openhikes.core.ui.components

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The name comes back through the recording's state, and typing is faster than that. */
@RunWith(RobolectricTestRunner::class)
class RecordingStopSaveDialogTypingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aNameTypedFasterThanItComesBackKeepsEveryLetter() {
        val names = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                RecordingStopSaveDialog(
                    nameDraft = "Morning Hike",
                    onNameDraftChange = { names += it },
                    onSave = {},
                    onDiscard = {},
                    onKeepRecording = {}
                )
            }
        }

        val field = composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD)
        composeRule.onNodeWithContentDescription("Clear hike name").performClick()
        "Thumsee".forEach { letter -> field.performTextInput(letter.toString()) }

        field.assertTextContains("Thumsee")
        assertThat(names.first()).isEmpty()
        assertThat(names.last()).isEqualTo("Thumsee")
    }
}
