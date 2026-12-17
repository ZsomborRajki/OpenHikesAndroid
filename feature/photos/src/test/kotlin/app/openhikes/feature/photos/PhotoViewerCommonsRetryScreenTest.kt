package app.openhikes.feature.photos

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.PhotoUnavailableReason
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The viewer's Try Again on a saved Commons copy whose picture is not on this device. */
@RunWith(RobolectricTestRunner::class)
class PhotoViewerCommonsRetryScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val copy = HikePhoto(
        id = "commons-copy",
        hikeId = HikeId("h1"),
        capturedAtEpochMillis = 1_000L,
        importedAuthorName = "Clara Berg",
        license = HikePhotoLicense(
            name = "CC BY-SA 4.0",
            sourceUrl = "https://commons.wikimedia.org/wiki/File:Falls.jpg"
        )
    )

    @Test
    fun tryAgainAsksForTheDownloadThenWaitsAndExplainsAHeldBackRequest() {
        var uiState by mutableStateOf(
            HikePhotoViewerUiState(hikeTitle = "Thumsee Loop", photos = listOf(copy), currentPhotoId = copy.id)
        )
        val actions = mutableListOf<HikePhotoViewerAction>()
        composeRule.setContent {
            OpenHikesTheme {
                HikePhotoViewerScreen(
                    uiState = uiState,
                    loadPageContent = { PhotoPageContent.Unavailable(PhotoUnavailableReason.NOT_DOWNLOADED) },
                    onAction = { actions += it },
                    onBack = {},
                    onOpenUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_NOT_DOWNLOADED).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_RETRY_BUTTON).assertIsEnabled().performClick()
        assertThat(actions).contains(HikePhotoViewerAction.RetryDownload(copy.id))

        uiState = uiState.copy(downloadingPhotoIds = setOf(copy.id))
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_RETRY_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithText("Downloading…").assertExists()

        uiState = uiState.copy(downloadingPhotoIds = emptySet(), errorMessage = PhotoViewerError.DOWNLOAD_DATA_SAVER)
        composeRule.onNodeWithText(
            "Data Saver is on, so this photo wasn’t downloaded. Turn off Data Saver to download it from " +
                "Wikimedia Commons."
        ).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_RETRY_BUTTON).assertIsEnabled()
    }
}
