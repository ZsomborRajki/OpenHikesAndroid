package app.openhikes.core.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class FocusReturnTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var covered by mutableStateOf(false)

    @Test
    fun aControlOpenedFromTheKeyboardHasFocusAgainOnceTheScreenOverItCloses() {
        showScreens()
        composeRule.onNodeWithTag(SECOND_TILE).requestFocus()

        composeRule.onRoot().performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SECOND_TILE).assertDoesNotExist()

        covered = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SECOND_TILE).assertIsFocused()
    }

    @Test
    fun aControlOpenedByTouchLeavesFocusAlone() {
        showScreens()

        composeRule.onNodeWithTag(SECOND_TILE).performClick()
        composeRule.waitForIdle()
        covered = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SECOND_TILE).assertIsNotFocused()
        composeRule.onNodeWithTag(FIRST_TILE).assertIsNotFocused()
    }

    /** Two tiles on a screen that a second screen replaces, as the back stack swaps them. */
    private fun showScreens() {
        composeRule.setContent {
            val holder = rememberSaveableStateHolder()
            if (covered) {
                holder.SaveableStateProvider("viewer") { Text("Photo") }
            } else {
                holder.SaveableStateProvider("hike") {
                    Column {
                        listOf(FIRST_TILE, SECOND_TILE).forEach { tag ->
                            val focusReturn = rememberFocusReturn()
                            Text(
                                text = tag,
                                modifier = Modifier
                                    .size(48.dp)
                                    .then(focusReturn.modifier)
                                    .clickable {
                                        focusReturn.opening()
                                        covered = true
                                    }
                                    .testTag(tag)
                            )
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val FIRST_TILE = "first"
        const val SECOND_TILE = "second"
    }
}
