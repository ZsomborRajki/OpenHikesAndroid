package app.openhikes.feature.places

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class StagedPlacePhotoAccessibilityTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aPlaceWithAnAddedPhotoOffersAnAccessibleRemoveButton() {
        composeRule.enableAccessibilityChecks()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                StagedPlacePhotosSection(
                    stagedPhotos = listOf(StagedPlacePhoto("photo", null, fromCamera = true)),
                    isBusy = false,
                    onTakePhoto = {},
                    onAddPhotos = {},
                    onRemoveStagedPhoto = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_REMOVE_PHOTO).assertIsDisplayed()
        composeRule.onRoot().tryPerformAccessibilityChecks()
    }
}
