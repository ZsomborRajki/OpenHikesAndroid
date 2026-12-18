package app.openhikes.feature.photos

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The viewer is black in either theme, so Delete keeps one light red there. The icon is too small a
 * share of any golden for the screenshot limit to notice its color, so this reads its pixels.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class HikePhotoViewerDeleteTintTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun deleteIsDrawnInTheViewersLightRedInTheDarkTheme() {
        assertThat(deleteIconColors(darkTheme = true)).contains(ViewerDestructiveContent)
    }

    @Test
    fun deleteIsDrawnInTheViewersLightRedInTheLightTheme() {
        assertThat(deleteIconColors(darkTheme = false)).contains(ViewerDestructiveContent)
    }

    /** The fully opaque colors the Delete button is drawn with, its black ground left out. */
    private fun deleteIconColors(darkTheme: Boolean): Set<Color> {
        val hikeId = HikeId("tint-hike")
        val photo = HikePhoto(id = "tint-photo", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        composeRule.setContent {
            OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
                HikePhotoViewerScreen(
                    uiState = HikePhotoViewerUiState(
                        hikeTitle = "Thumsee Loop",
                        photos = listOf(photo),
                        currentPhotoId = photo.id
                    ),
                    loadPageContent = { PhotoPageContent.Loading },
                    onAction = {},
                    onBack = {},
                    onOpenUrl = {},
                    zoneId = ZoneId.of("UTC")
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON))
        val pixels = composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON).captureToImage().toPixelMap()
        val colors = mutableSetOf<Color>()
        for (x in 0 until pixels.width) {
            for (y in 0 until pixels.height) {
                val color = pixels[x, y]
                if (color.alpha == 1f && color != Color.Black) colors += color
            }
        }
        return colors
    }
}
