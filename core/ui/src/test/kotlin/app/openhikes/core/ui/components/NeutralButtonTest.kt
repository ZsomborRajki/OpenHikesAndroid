package app.openhikes.core.ui.components

import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val BUTTON_TAG = "neutral-button"
private const val MIN_TOUCH_TARGET_DP = 48f

@RunWith(RobolectricTestRunner::class)
class NeutralButtonTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aFullTouchTargetSurroundsThePaintedPill() {
        var clicks = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                NeutralButton(onClick = { clicks++ }, modifier = Modifier.testTag(BUTTON_TAG)) { Text("Share") }
            }
        }

        val button = composeRule.onNodeWithTag(BUTTON_TAG)
        val touchBounds = button.fetchSemanticsNode().touchBoundsInRoot
        assertThat(touchBounds.height / composeRule.density.density).isAtLeast(MIN_TOUCH_TARGET_DP)
        button.performTouchInput { click(topCenter.copy(y = 1f)) }
        composeRule.runOnIdle { assertThat(clicks).isEqualTo(1) }
    }

    @Test
    fun aDisabledButtonIgnoresTaps() {
        var clicks = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                NeutralButton(onClick = { clicks++ }, enabled = false, modifier = Modifier.testTag(BUTTON_TAG)) {
                    Text("Share")
                }
            }
        }

        composeRule.onNodeWithTag(BUTTON_TAG).assertIsNotEnabled().performTouchInput { click() }
        composeRule.runOnIdle { assertThat(clicks).isEqualTo(0) }
    }
}
