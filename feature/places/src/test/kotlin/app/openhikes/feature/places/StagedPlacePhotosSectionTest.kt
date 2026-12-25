package app.openhikes.feature.places

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StagedPlacePhotosSectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun removingTheMiddlePhotoLeavesTwoNumberedButtons() {
        var photos by mutableStateOf(List(3) { StagedPlacePhoto("photo-$it", null, fromCamera = true) })
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                StagedPlacePhotosSection(
                    stagedPhotos = photos,
                    isBusy = false,
                    onTakePhoto = {},
                    onAddPhotos = {},
                    onRemoveStagedPhoto = { id -> photos = photos.filterNot { it.id == id } }
                )
            }
        }

        composeRule.onNodeWithContentDescription("Remove photo 2 of 3")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithContentDescription("Remove photo 2 of 2").assertExists()
        assertThat(photos.map { it.id }).containsExactly("photo-0", "photo-2").inOrder()
    }
}
