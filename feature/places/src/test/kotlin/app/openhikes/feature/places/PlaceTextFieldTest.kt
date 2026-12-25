package app.openhikes.feature.places

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import app.openhikes.core.common.TextBound
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.components.rememberTypedText
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlaceTextFieldTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aLongPasteReachesNeitherTheLayoutNorTheOwnerBeyondTheLastWholeCharacter() {
        var note = ""
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                PlaceTextField(typed = rememberTypedText({ note }) { note = it }, tag = "note")
            }
        }
        val field = composeRule.onNodeWithTag("note")
        val kept = "a".repeat(TextBound.NOTES.characters - 1) + "🇭🇺"
        field.performTextInput(kept + "a".repeat(500_000))
        field.assertTextContains(kept)
        assertThat(note).isEqualTo(kept)
        val warning = composeRule.onNodeWithText("Text limit reached. Some text couldn’t be added.")
        warning.assertExists()
        field.performTextClearance()
        warning.assertDoesNotExist()
        field.performTextInput("Still open")
        assertThat(note).isEqualTo("Still open")
    }

    @Test
    fun pastingIntoANameNeverCutsAwayTheEndOfTheExistingName() {
        var name = "North Peak"
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                PlaceTextField(
                    typed = rememberTypedText({ name }) { name = it },
                    tag = "name",
                    namePlaceholder = "Place"
                )
            }
        }
        val field = composeRule.onNodeWithTag("name")
        field.performTextInputSelection(TextRange(6))
        field.performTextInput("x".repeat(TextBound.TITLE.characters))
        field.assertTextContains("North Peak")
        assertThat(name).isEqualTo("North Peak")
    }
}
