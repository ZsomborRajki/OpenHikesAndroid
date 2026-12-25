package app.openhikes.feature.hikes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeGpxLimitDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w800dp-h400dp-land", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun offersToCancelOrContinueWithTheFullFileForTheRequestedAction() {
        var target by mutableStateOf(HikeGpxLimitPrompt.SAVE)
        val choices = mutableListOf<Boolean>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                HikeGpxLimitDialog(target = target, onChoice = { choices += it })
            }
        }

        composeRule.onNodeWithText("GPX Exceeds Import Limits").assertExists()
        composeRule.onNodeWithText("OpenHikes can’t reopen this GPX", substring = true)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Save Full GPX").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed().performClick()

        composeRule.runOnIdle { target = HikeGpxLimitPrompt.SHARE }
        composeRule.onNodeWithText("Share Full GPX").assertIsDisplayed().performClick()

        assertThat(choices).containsExactly(false, true).inOrder()
    }
}
