package app.openhikes.core.ui.photo

import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.LayoutDirection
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
    fun aViewerOpenedWithItsBarsClearedShowsThePhotoAloneUntilATap() {
        showViewer(barsInitiallyVisible = false)
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_CREDIT).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Photo 1").assert(hasAction(SHOW_CONTROLS))

        composeRule.onNodeWithContentDescription("Photo 1").performTouchInput { click(center) }
        composeRule.mainClock.advanceTimeBy(DOUBLE_TAP_WAIT_MILLIS)

        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_CREDIT).assertExists()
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

    @Test
    fun theArrowKeysTurnThePhotoThePageKeysTooAndEscapeCloses() {
        showViewer(pageCount = 3)

        // Focus starts on the photo, so the first key press already turns it.
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        assertThat(pagerState.currentPage).isEqualTo(1)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        assertThat(pagerState.currentPage).isEqualTo(0)

        // On the bar, the arrows move between its buttons and the page keys still turn the photo.
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).requestFocus()
        composeRule.onRoot().performKeyInput { pressKey(Key.PageDown) }
        composeRule.waitForIdle()
        assertThat(pagerState.currentPage).isEqualTo(1)
        composeRule.onRoot().performKeyInput { pressKey(Key.PageDown) }
        composeRule.waitForIdle()
        assertThat(pagerState.currentPage).isEqualTo(2)
        composeRule.onRoot().performKeyInput { pressKey(Key.PageUp) }
        composeRule.waitForIdle()
        assertThat(pagerState.currentPage).isEqualTo(1)
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).assertIsFocused()

        composeRule.onRoot().performKeyInput { pressKey(Key.Escape) }
        assertThat(backs).isEqualTo(1)
    }

    @Test
    fun inARightToLeftLanguageTheLeftArrowTurnsToTheNextPhoto() {
        showViewer(pageCount = 3, layoutDirection = LayoutDirection.Rtl)

        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        assertThat(pagerState.currentPage).isEqualTo(1)
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        assertThat(pagerState.currentPage).isEqualTo(0)
    }

    @Test
    fun aTurnOfThePageSaysWhichPhotoIsShowing() {
        showViewer()
        val title = composeRule.onNodeWithText("1 of 2")
        title.assert(hasLiveRegion()).assert(hasContentDescription("Photo 1 of 2, Photo by Clara Berg"))

        composeRule.onNodeWithContentDescription("Photo 1").performCustomAccessibilityActionWithLabel(NEXT)
        composeRule.waitForIdle()

        title.assert(hasContentDescription("Photo 2 of 2, Photo by Clara Berg"))
    }

    @Test
    fun aTurnOfThePageIsSpokenOnceItSettlesNeverWithTheNextPhotosCredit() {
        showViewer(captionOfPage = { page -> PhotoCaption(headline = "Photo by ${AUTHORS[page]}") })
        val title = composeRule.onNodeWithText("1 of 2")
        title.assert(hasContentDescription("Photo 1 of 2, Photo by Clara Berg"))

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithContentDescription("Photo 1").performCustomAccessibilityActionWithLabel(NEXT)
        // Halfway through the turn the pager, and so the credit, is already on the next photo.
        repeat(MAX_TURN_FRAMES) {
            if (pagerState.currentPage == 0) composeRule.mainClock.advanceTimeByFrame()
        }
        assertThat(pagerState.currentPage).isEqualTo(1)
        assertThat(pagerState.isScrollInProgress).isTrue()
        title.assert(hasContentDescription("Photo 1 of 2, Photo by Clara Berg"))

        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        title.assert(hasContentDescription("Photo 2 of 2, Photo by Ana Ruiz"))
    }

    @Test
    fun theBackButtonTappedWhileADragDownClosesTheViewerClosesItOnce() {
        showViewer()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithContentDescription("Photo 1").performTouchInput {
            swipeDown(startY = top + height / 4f, endY = bottom)
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).performClick()

        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertThat(backs).isEqualTo(1)
    }

    @Test
    fun aTapLeavesTheBarsUpWhileAScreenReaderOrSwitchAccessIsOn() {
        showViewer(assistiveServiceOn = true)

        composeRule.onNodeWithContentDescription("Photo 1").performTouchInput { click(center) }
        composeRule.mainClock.advanceTimeBy(DOUBLE_TAP_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).assertExists()

        // Put away on purpose, a tap still brings them back.
        composeRule.onNodeWithContentDescription("Photo 1").performCustomAccessibilityActionWithLabel(HIDE_CONTROLS)
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Photo 1").performTouchInput { click(center) }
        composeRule.mainClock.advanceTimeBy(DOUBLE_TAP_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).assertExists()
    }

    @Test
    fun aDragDownTheSystemCallsOffSpringsBackInsteadOfClosing() {
        showViewer()
        val photo = composeRule.onNodeWithContentDescription("Photo 1")
        val restingTop = photo.getBoundsInRoot().top

        photo.performTouchInput {
            down(center)
            repeat(3) { moveBy(Offset(0f, 60f)) }
            cancel()
        }
        composeRule.waitForIdle()

        assertThat(backs).isEqualTo(0)
        assertThat(photo.getBoundsInRoot().top).isEqualTo(restingTop)
    }

    private fun showViewer(
        pageCount: Int = 2,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        assistiveServiceOn: Boolean = false,
        barsInitiallyVisible: Boolean = true,
        captionOfPage: ((Int) -> PhotoCaption)? = null
    ) {
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                OpenHikesTheme(dynamicColor = false) {
                    pagerState = rememberPagerState(pageCount = { pageCount })
                    FullScreenPhotoViewer(
                        pagerState = pagerState,
                        title = "1 of $pageCount",
                        onBack = { backs += 1 },
                        // As the app's viewers do, the credit follows the page the pager is on.
                        caption = captionOfPage?.invoke(pagerState.currentPage) ?: caption,
                        onOpenUrl = { url -> openedUrls += url },
                        assistiveServiceOn = assistiveServiceOn,
                        barsInitiallyVisible = barsInitiallyVisible
                    ) { page ->
                        ZoomablePhoto(bitmap = photo, contentDescription = "Photo ${page + 1}")
                    }
                }
            }
        }
    }

    private fun hasLiveRegion() = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    private fun hasContentDescription(text: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(text))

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
        const val MAX_TURN_FRAMES = 60
        val AUTHORS = listOf("Clara Berg", "Ana Ruiz")
    }
}
