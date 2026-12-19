package app.openhikes.core.ui.components

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MotionSensorsDisclosureDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun explainsWhatIsReadAndWhyAndThatItStaysOnThePhone() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MotionSensorsDisclosureDialog(onContinue = {}, onNotNow = {}, onDismiss = {})
            }
        }

        composeRule.onNodeWithText("Use Motion Sensors While Recording?").assertIsDisplayed()
        composeRule.onNodeWithText("step counter", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("which of two paths you took", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Step counts stay on this phone", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("kept only until the recording ends", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("still drawn from GPS and the map", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("on GPS alone", substring = true).assertIsDisplayed()
    }

    @Test
    fun eachButtonForwardsItsOwnAnswer() {
        val answers = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MotionSensorsDisclosureDialog(
                    onContinue = { answers += "continue" },
                    onNotNow = { answers += "not now" },
                    onDismiss = { answers += "dismiss" }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MOTION_SENSORS_DISCLOSURE_NOT_NOW).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.MOTION_SENSORS_DISCLOSURE_CONTINUE).performClick()

        assertThat(answers).containsExactly("not now", "continue").inOrder()
    }
}
