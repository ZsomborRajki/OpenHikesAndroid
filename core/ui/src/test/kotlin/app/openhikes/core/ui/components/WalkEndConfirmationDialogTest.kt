package app.openhikes.core.ui.components

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WalkEndConfirmationDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theShortestHikeThatIsSavedIsInWholeFeetWithMilesChosen() {
        showQuestion(DistanceUnit.IMPERIAL)

        composeRule.onNodeWithText("Hikes shorter than 328 ft aren’t saved.", substring = true)
            .assertIsDisplayed()
            .assertContentDescriptionEquals(
                "Your covered stretches and active time will be saved in History. " +
                    "Hikes shorter than 328 feet aren’t saved."
            )
    }

    @Test
    fun theShortestHikeThatIsSavedIsInMetersWithKilometersChosen() {
        showQuestion(DistanceUnit.METRIC)

        composeRule.onNodeWithText("Hikes shorter than 100 m aren’t saved.", substring = true)
            .assertIsDisplayed()
            .assertContentDescriptionEquals(
                "Your covered stretches and active time will be saved in History. " +
                    "Hikes shorter than 100 meters aren’t saved."
            )
    }

    private fun showQuestion(unit: DistanceUnit) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WalkEndConfirmationDialog(distanceUnit = unit, onConfirm = {}, onDismiss = {})
            }
        }
    }
}
