package app.openhikes.feature.settings

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.BackgroundTrailTrackingTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The disclosure on a phone held sideways: Google Play requires all of it to be readable before
 * Android is asked for location all the time, so the text scrolls to its last line while *Continue*
 * and *Not Now* stay in sight.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w800dp-h400dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Text measured with real glyphs, so it wraps and overflows as on a phone.
class BackgroundTrackingDisclosureDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(fontScale = 2.0f)
    fun landscapePhoneAtLargeTextScrollsToTheSteps() {
        assertScrollsToTheStepsWithTheButtonsInSight()
    }

    @Test
    fun landscapePhoneAtNormalTextScrollsToTheSteps() {
        assertScrollsToTheStepsWithTheButtonsInSight()
    }

    /**
     * The size Android gives a dialog on a phone held sideways, which Robolectric leaves wider: here
     * the title takes four lines, and held in place it would leave the text no room at all.
     */
    @Test
    @Config(qualifiers = "w320dp-h360dp", fontScale = 2.0f)
    fun aDialogAsNarrowAsAPhonesAtLargeTextScrollsToTheSteps() {
        assertScrollsToTheStepsWithTheButtonsInSight()
    }

    private fun assertScrollsToTheStepsWithTheButtonsInSight() {
        var continued = 0
        var dismissed = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                BackgroundTrackingDisclosureDialog(
                    optionLabel = "Allow all the time",
                    onContinue = { continued++ },
                    onDismiss = { dismissed++ }
                )
            }
        }
        val steps = composeRule.onNodeWithText("choose “Allow all the time”", substring = true)
        val continueButton = composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.DISCLOSURE_CONTINUE)
        val notNowButton = composeRule.onNodeWithTag(BackgroundTrailTrackingTestTags.DISCLOSURE_NOT_NOW)
        assertButtonInSight(continueButton)
        assertButtonInSight(notNowButton)

        steps.performScrollTo().assertIsDisplayed()
        // The rest of them, when they are taller than the dialog has room for.
        composeRule.onNode(hasScrollAction()).performTouchInput { swipeUp() }

        val visible = steps.getBoundsInRoot()
        val whole = steps.getUnclippedBoundsInRoot()
        assertThat(visible.bottom).isEqualTo(whole.bottom)
        assertThat(visible.height).isAtLeast(minOf(whole.height, READABLE_HEIGHT))
        assertButtonInSight(continueButton)
        assertButtonInSight(notNowButton)
        notNowButton.performClick()
        continueButton.performClick()
        assertThat(dismissed).isEqualTo(1)
        assertThat(continued).isEqualTo(1)
    }

    private fun assertButtonInSight(button: SemanticsNodeInteraction) {
        button.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    private companion object {
        /** Three lines at 200% text: a gap of less than one line would scroll too, and show nothing to read. */
        val READABLE_HEIGHT = 114.dp
    }
}
