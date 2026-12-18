package app.openhikes.core.ui.photo

import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeDown
import androidx.core.graphics.createBitmap
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class FullScreenPhotoViewerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val caption = PhotoCaption(
        headline = "From Wikimedia Commons",
        sourceLink = PhotoCaptionLink(words = "Wikimedia Commons", url = SOURCE_URL),
        detail = "Photo by Clara Berg",
        licenseLink = PhotoCaptionLink(words = "CC BY-SA 4.0", url = LICENSE_URL)
    )
    private val photo = createBitmap(PHOTO_WIDTH, PHOTO_HEIGHT).asImageBitmap()
    private lateinit var pagerState: PagerState
    private var backs = 0
    private val openedUrls = mutableListOf<String>()

    @Test
    fun zoomActionsStepThePhotoInAndOutForTalkBackAndSwitchAccess() {
        showViewer()
        val photo = composeRule.onNodeWithContentDescription("Photo 1")
        photo.assert(hasAction(ZOOM_IN)).assert(hasAction(ZOOM_OUT).not())

        photo.performCustomAccessibilityActionWithLabel(ZOOM_IN)
        photo.assert(hasAction(ZOOM_OUT))

        photo.performCustomAccessibilityActionWithLabel(ZOOM_OUT)
        photo.assert(hasAction(ZOOM_OUT).not())
    }

    @Test
    fun aPinchZoomsThePhotoInsteadOfTurningThePage() {
        showViewer()
        val photo = composeRule.onNodeWithContentDescription("Photo 1")

        photo.performTouchInput {
            pinch(
                start0 = center - Offset(20f, 0f),
                end0 = center - Offset(200f, 0f),
                start1 = center + Offset(20f, 0f),
                end1 = center + Offset(200f, 0f)
            )
        }

        photo.assert(hasAction(ZOOM_OUT))
        assertThat(pagerState.currentPage).isEqualTo(0)
    }

    @Test
    fun pageActionsTurnThePhotosWithoutASwipe() {
        showViewer()
        composeRule.onNodeWithContentDescription("Photo 1")
            .assert(hasAction(PREVIOUS).not())
            .performCustomAccessibilityActionWithLabel(NEXT)
        composeRule.waitForIdle()

        assertThat(pagerState.currentPage).isEqualTo(1)
        composeRule.onNodeWithContentDescription("Photo 2")
            .assert(hasAction(NEXT).not())
            .assert(hasAction(PREVIOUS))
    }

    @Test
    fun aTapOrItsActionClearsTheBarsAndBringsThemBack() {
        showViewer()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).assertExists()

        composeRule.onNodeWithContentDescription("Photo 1").performTouchInput { click(center) }
        // A single tap waits out the double tap it could still become.
        composeRule.mainClock.advanceTimeBy(DOUBLE_TAP_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_CREDIT).assertDoesNotExist()

        composeRule.onNodeWithContentDescription("Photo 1").performCustomAccessibilityActionWithLabel(SHOW_CONTROLS)
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).assertExists()
        composeRule.onNodeWithContentDescription("Photo 1").assert(hasAction(HIDE_CONTROLS))
    }

    @Test
    fun theSourceAndTheLicenseAreEachALinkAndBackCloses() {
        showViewer()

        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_CREDIT).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_LICENSE_CREDIT).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).performClick()

        assertThat(openedUrls).containsExactly(SOURCE_URL, LICENSE_URL).inOrder()
        assertThat(backs).isEqualTo(1)
    }

    @Test
    fun aDragDownClosesTheViewerAndAZoomedPhotoPansInstead() {
        showViewer()
        val photo = composeRule.onNodeWithContentDescription("Photo 1")
        photo.performCustomAccessibilityActionWithLabel(ZOOM_IN)
        photo.performTouchInput { swipeDown(startY = centerY, endY = bottom) }
        composeRule.waitForIdle()
        assertThat(backs).isEqualTo(0)

        photo.performCustomAccessibilityActionWithLabel(ZOOM_OUT)
        photo.performTouchInput { swipeDown(startY = top + height / 4f, endY = bottom) }
        composeRule.waitForIdle()

        assertThat(backs).isEqualTo(1)
    }

    private fun showViewer() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                pagerState = rememberPagerState(pageCount = { 2 })
                FullScreenPhotoViewer(
                    pagerState = pagerState,
                    title = "1 of 2",
                    onBack = { backs += 1 },
                    caption = caption,
                    onOpenUrl = { url -> openedUrls += url }
                ) { page ->
                    ZoomablePhoto(bitmap = photo, contentDescription = "Photo ${page + 1}")
                }
            }
        }
    }

    private fun hasAction(label: String) = SemanticsMatcher("has the $label action") { node ->
        node.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.any { it.label == label }
    }

    private companion object {
        const val SOURCE_URL = "https://commons.wikimedia.org/wiki/File:Gorge.jpg"
        const val LICENSE_URL = "https://creativecommons.org/licenses/by-sa/4.0/"
        const val ZOOM_IN = "Zoom in"
        const val ZOOM_OUT = "Zoom out"
        const val NEXT = "Next photo"
        const val PREVIOUS = "Previous photo"
        const val HIDE_CONTROLS = "Hide controls"
        const val SHOW_CONTROLS = "Show controls"
        const val DOUBLE_TAP_WAIT_MILLIS = 500L
        const val PHOTO_WIDTH = 300
        const val PHOTO_HEIGHT = 200
    }
}
