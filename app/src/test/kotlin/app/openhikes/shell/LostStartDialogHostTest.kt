package app.openhikes.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A recording that never began has no capsule on the map, so the map says it in a dialog. */
@RunWith(RobolectricTestRunner::class)
class LostStartDialogHostTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var isStartLost by mutableStateOf(false)
    private var isRecordingOnTop by mutableStateOf(true)

    @Test
    fun theMapSaysItOnceTheRecordingScreenIsClosedAndUntilItIsDismissed() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                LostStartDialogHost(isStartLost, isRecordingOnTop, onDismiss = { isStartLost = false })
            }
        }
        // The recording screen shows the failure itself, with why and Try again.
        isStartLost = true
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_START_REFUSED_DIALOG).assertDoesNotExist()

        isRecordingOnTop = false
        composeRule.onNodeWithText("Couldn’t start hike").assertIsDisplayed()

        composeRule.onNodeWithText("OK").performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_START_REFUSED_DIALOG).assertDoesNotExist()
    }
}
