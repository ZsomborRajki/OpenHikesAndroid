package app.openhikes.feature.community

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class CommunityPhotoViewerScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val photo = CommonsTrailPhoto(
        id = "commons:9001",
        pageId = 9001,
        coordinate = GeoCoordinate(47.6740, 13.0190),
        capturedAtEpochMillis = 1_720_000_000_000L,
        thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Gorge.jpg/960px-Gorge.jpg",
        localFilePath = "/photos/gorge.jpg",
        credit = CommonsPhotoCredit(
            author = "Clara Berg",
            license = CommonsPhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Gorge.jpg"
            )
        )
    )

    private val spinner = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
    private val unavailableNotice = hasText("Couldn’t display this photo.")

    @Test
    @Config(qualifiers = "w320dp-h360dp", fontScale = 2f)
    fun bothCreditLinksScrollIntoReachWithCloseStillInSight() {
        val opened = mutableListOf<String>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CommonsLicenseDialog(photo.credit, onOpenUrl = { opened += it }, onDismiss = {})
            }
        }

        composeRule.onNodeWithText("View on Wikimedia Commons").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText("View License (CC BY-SA 4.0)").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Close").assertIsDisplayed()
        assertThat(opened).containsExactly(photo.credit.license.sourceUrl, photo.credit.license.url).inOrder()
    }

    @Test
    fun aPageStillReadingItsPictureShowsASpinnerAndNotTheNotice() {
        val picture = CompletableDeferred<ImageBitmap?>()
        setViewer(loadPhoto = { picture.await() })

        composeRule.waitUntilExactlyOneExists(spinner)
        composeRule.onAllNodes(unavailableNotice).assertCountEquals(0)

        picture.complete(null)
        composeRule.waitUntilExactlyOneExists(unavailableNotice)
        composeRule.onAllNodes(spinner).assertCountEquals(0)
    }

    @Test
    fun aPageWhosePictureIsReadShowsItWithoutTheNotice() {
        val picture = CompletableDeferred<ImageBitmap?>()
        setViewer(loadPhoto = { picture.await() })
        composeRule.waitUntilExactlyOneExists(spinner)

        picture.complete(ImageBitmap(width = 40, height = 30))
        composeRule.waitUntilDoesNotExist(spinner)
        composeRule.onAllNodes(unavailableNotice).assertCountEquals(0)
    }

    private fun setViewer(loadPhoto: suspend (CommonsTrailPhoto) -> ImageBitmap?) {
        composeRule.setContent {
            OpenHikesTheme(darkTheme = true, dynamicColor = false) {
                CommunityPhotoViewerScreen(
                    uiState = CommunityPhotoViewerUiState(photos = listOf(photo), currentIndex = 0),
                    onSelectPhoto = {},
                    onShowOnMap = {},
                    onShare = {},
                    onBack = {},
                    onOpenUrl = {},
                    loadPhoto = loadPhoto
                )
            }
        }
    }
}
