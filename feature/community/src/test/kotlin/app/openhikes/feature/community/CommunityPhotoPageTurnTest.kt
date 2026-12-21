package app.openhikes.feature.community

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.After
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
class CommunityPhotoPageTurnTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val photos = listOf("Gorge", "Lake", "Summit").mapIndexed { index, name -> photo(9001 + index, name) }
    private var uiState by mutableStateOf(CommunityPhotoViewerUiState(photos = photos, currentIndex = 0))
    private val shared = mutableListOf<CommonsTrailPhoto>()
    private var viewerRuns: ComposableRunWatch? = null

    @After
    fun tearDown() {
        viewerRuns?.close()
    }

    @Test
    fun eachPageTurnComposesTheViewerOnce() {
        setViewer()
        composeRule.onNodeWithText("1 of 3").assertIsDisplayed()

        // Two turns: a viewer left watching the pager by the first would run twice on the second.
        val viewer = ComposableRunWatch.open(VIEWER_SCREEN).also { watch -> viewerRuns = watch }
        turnToNextPage()
        composeRule.onNodeWithText("2 of 3").assertIsDisplayed()
        turnToNextPage()
        composeRule.onNodeWithText("3 of 3").assertIsDisplayed()
        viewer.close()

        assertThat(viewer.runs).hasSize(2)
    }

    @Test
    fun shareSendsThePhotoShownAfterTheOpenOneLeftTheGalleryDuringASwipe() {
        uiState = uiState.copy(currentIndex = 2)
        setViewer()
        composeRule.onRoot().performTouchInput {
            down(center)
            repeat(3) { moveBy(Offset(width / 10f, 0f)) }
        }

        // As the ViewModel answers when the selected photo is gone: with the first.
        uiState = CommunityPhotoViewerUiState(photos = photos.take(2), currentIndex = 0)
        composeRule.onNodeWithText("1 of 2").assertIsDisplayed()
        composeRule.onRoot().performTouchInput { up() }
        turnToNextPage()

        composeRule.onNodeWithText("2 of 2").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_SHARE_BUTTON).performClick()
        assertThat(shared.map { it.id }).containsExactly(photos[1].id)
    }

    private fun turnToNextPage() {
        composeRule.onRoot().performKeyInput { pressKey(Key.PageDown) }
        composeRule.waitForIdle()
    }

    private fun setViewer() {
        composeRule.setContent {
            OpenHikesTheme(darkTheme = true, dynamicColor = false) {
                CommunityPhotoViewerScreen(
                    uiState = uiState,
                    onSelectPhoto = { id ->
                        uiState = uiState.copy(currentIndex = uiState.photos.indexOfFirst { it.id == id })
                    },
                    onShowOnMap = {},
                    onShare = { shared += it },
                    onBack = {},
                    onOpenUrl = {},
                    loadPhoto = { null }
                )
            }
        }
    }

    private fun photo(pageId: Int, name: String) = CommonsTrailPhoto(
        id = "commons:$pageId",
        pageId = pageId,
        coordinate = GeoCoordinate(47.6740, 13.0190),
        capturedAtEpochMillis = 1_720_000_000_000L,
        thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/$name.jpg/960px-$name.jpg",
        localFilePath = "/photos/$name.jpg",
        credit = CommonsPhotoCredit(
            author = "Clara Berg",
            license = CommonsPhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:$name.jpg"
            )
        )
    )

    private companion object {
        const val VIEWER_SCREEN = "app.openhikes.feature.community.CommunityPhotoViewerScreen ("
    }
}
