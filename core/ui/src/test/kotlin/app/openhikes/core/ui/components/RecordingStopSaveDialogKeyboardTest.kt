package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Save question after Stop holds the keyboard (#393): typed keys and focus moves never reach a
 * control on the screen behind it, and its name field takes typed text without a tap first.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class RecordingStopSaveDialogKeyboardTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var nameDraft by mutableStateOf("Morning Ridge Hike")
    private var behindClicks = 0
    private var keepClicks = 0
    private var saveClicks = 0
    private var discardClicks = 0

    @Test
    fun theNameFieldHasFocusWhenTheQuestionOpensAndTakesTypedText() {
        showQuestion(initialName = "")

        nameField().assertIsFocused()
        question().performKeyInput { typeText("Ridge Loop") }

        assertThat(nameDraft).isEqualTo("Ridge Loop")
        assertNothingBehindReacted()
    }

    @Test
    fun typingAfterATapOnTheQuestionAwayFromTheFieldNeverReachesTheScreenBehind() {
        showQuestion()

        question().performClick()
        // A hardware keyboard's first key takes the window out of touch mode and moves focus.
        question().performKeyInput { pressKey(Key.Tab) }
        question().performKeyInput { typeText(" Ridge Loop ") }

        assertNothingBehindReacted()
        assertThat(saveClicks + discardClicks + keepClicks).isEqualTo(0)
    }

    @Test
    fun clearingTheNameLeavesFocusInTheFieldForWhatIsTypedNext() {
        showQuestion()

        composeRule.onNodeWithContentDescription("Clear hike name").performClick()
        composeRule.waitForIdle()

        nameField().assertIsFocused()
        question().performKeyInput { typeText("Ridge Loop") }
        assertThat(nameDraft).isEqualTo("Ridge Loop")
        assertNothingBehindReacted()
    }

    @Test
    fun tabNeverMovesFocusOutOfTheQuestion() {
        showQuestion()

        repeat(TRAVERSAL_PRESSES) {
            question().performKeyInput { pressKey(Key.Tab) }
            behindButton().assertIsNotFocused()
            assertFocusIsInTheQuestion()
        }
        assertNothingBehindReacted()
    }

    @Test
    fun shiftTabNeverMovesFocusOutOfTheQuestion() {
        showQuestion()

        repeat(TRAVERSAL_PRESSES) {
            question().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
            behindButton().assertIsNotFocused()
            assertFocusIsInTheQuestion()
        }
        assertNothingBehindReacted()
    }

    @Test
    fun arrowKeysNeverMoveFocusOutOfTheQuestion() {
        showQuestion()
        // Arrows move focus between controls, not within the text, from a button.
        question().performKeyInput { pressKey(Key.Tab) }

        for (arrow in listOf(Key.DirectionUp, Key.DirectionLeft, Key.DirectionDown, Key.DirectionRight)) {
            repeat(TRAVERSAL_PRESSES) {
                question().performKeyInput { pressKey(arrow) }
                behindButton().assertIsNotFocused()
                assertFocusIsInTheQuestion()
            }
        }
        assertNothingBehindReacted()
    }

    @Test
    fun theQuestionIsAWindowOfItsOwnSoAScreenReaderStaysInIt() {
        showQuestion()

        // A dialog window: TalkBack and Switch Access move into it and keep to it, and the screen
        // behind is in another window that holds no focus while the question is up.
        composeRule.onNode(isDialog()).assertExists()
        composeRule.onNode(
            hasTestTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD) and hasAnyAncestor(isDialog())
        ).assertExists()
        composeRule.onNode(
            hasTestTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON) and hasAnyAncestor(isDialog())
        ).assertExists()
        composeRule.onNode(hasTestTag(BEHIND_BUTTON) and hasAnyAncestor(isDialog())).assertDoesNotExist()
    }

    private fun showQuestion(initialName: String = "Morning Ridge Hike") {
        nameDraft = initialName
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(modifier = Modifier.fillMaxSize()) {
                    // A control on the screen behind the question, as the map chrome's weather badge is.
                    Button(
                        onClick = { behindClicks += 1 },
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .testTag(BEHIND_BUTTON)
                    ) {
                        Text("Weather")
                    }
                    RecordingStopSaveDialog(
                        nameDraft = { nameDraft },
                        onNameDraftChange = { nameDraft = it },
                        onSave = { saveClicks += 1 },
                        onDiscard = { discardClicks += 1 },
                        onKeepRecording = { keepClicks += 1 }
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun question(): SemanticsNodeInteraction =
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_DIALOG)

    private fun nameField(): SemanticsNodeInteraction =
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD)

    private fun behindButton(): SemanticsNodeInteraction = composeRule.onNodeWithTag(BEHIND_BUTTON)

    private fun assertFocusIsInTheQuestion() {
        val focused = composeRule.onAllNodes(isFocused()).fetchSemanticsNodes()
        val focusedInQuestion = composeRule.onAllNodes(
            isFocused() and hasAnyAncestor(hasTestTag(OpenHikesTestTags.RECORDING_STOP_DIALOG))
        ).fetchSemanticsNodes()
        assertThat(focusedInQuestion.size).isEqualTo(focused.size)
    }

    private fun assertNothingBehindReacted() {
        composeRule.waitForIdle()
        behindButton().assertIsNotFocused()
        assertThat(behindClicks).isEqualTo(0)
    }

    private fun KeyInjectionScope.typeText(text: String) {
        for (char in text) {
            val key = KEYS.getValue(char.lowercaseChar())
            if (char.isUpperCase()) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key)
        }
    }

    private companion object {
        const val BEHIND_BUTTON = "behind-button"
        const val TRAVERSAL_PRESSES = 8
        val KEYS = mapOf(
            ' ' to Key.Spacebar,
            'd' to Key.D,
            'e' to Key.E,
            'g' to Key.G,
            'i' to Key.I,
            'l' to Key.L,
            'o' to Key.O,
            'p' to Key.P,
            'r' to Key.R
        )
    }
}
