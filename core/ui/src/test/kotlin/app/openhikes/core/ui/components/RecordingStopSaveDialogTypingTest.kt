package app.openhikes.core.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

    private val names = mutableListOf(OFFERED)
    private var answer by mutableStateOf(OFFERED)

    @Test
    fun aNameTypedFasterThanItComesBackKeepsEveryLetter() {
        showQuestion()

        composeRule.onNodeWithContentDescription("Clear hike name").performClick()
        assertThat(names.last()).isEmpty()
        "Thumsee".forEachIndexed { index, letter ->
            nameField().performTextInput(letter.toString())
            answer = "Thumsee".take(index)
            composeRule.waitForIdle()
        }

        nameField().assertTextContains("Thumsee")
        assertThat(names.last()).isEqualTo("Thumsee")
    }

    @Test
    fun askingAgainOverTheOpenQuestionOffersTheTitleAnew() {
        showQuestion()
        nameField().performTextInput(" on foot")

        // As a second Stop from the Quick Settings tile does.
        composeRule.runOnIdle {
            names += "Evening Hike"
            answer = "Evening Hike"
        }

        nameField().assertTextContains("Evening Hike")
    }

    private fun nameField() = composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD)

    private fun showQuestion() = composeRule.setContent {
        OpenHikesTheme(dynamicColor = false) {
            RecordingStopSaveDialog(
                nameDraft = { answer.let { names.last() } },
                onNameDraftChange = { names += it },
                onSave = {},
                onDiscard = {},
                onKeepRecording = {}
            )
        }
    }

    private companion object {
        const val OFFERED = "Morning Hike"
    }
}
