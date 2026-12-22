package app.openhikes.core.ui.photo

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.core.graphics.createBitmap
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What an open viewer does when its list changes under it. The state here picks a photo as the
 * app's viewers do: by its ID, and the first one when that photo is gone.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class PhotoPagerStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val picture = createBitmap(PICTURE_WIDTH, PICTURE_HEIGHT).asImageBitmap()
    private var photos by mutableStateOf(listOf("A", "B", "C"))
    private var selected by mutableStateOf("B")

    /** Holds back the pages turned to, as a state that takes a moment to answer does. */
    private var holdsReports = false
    private val heldReports = mutableListOf<String>()
    private lateinit var pagerState: PagerState

    @Test
    fun anEarlierPhotoLandingAtRestKeepsTheOpenOneAndItsZoom() {
        showViewer()
        composeRule.onNodeWithContentDescription("Photo B").performCustomAccessibilityActionWithLabel("Zoom in")

        changePhotos("X", "A", "B", "C")

        assertShows("B", title = "3 of 4")
        assertThat(actionsOf("B")).contains("Zoom out")
        swipeToNextPhoto()
        swipeToNextPhoto()
        assertShows("C", title = "4 of 4")
    }

    @Test
    fun aLaterPhotoLandingAtRestKeepsTheOpenOne() {
        showViewer()

        changePhotos("A", "B", "X", "C")

        assertShows("B", title = "2 of 4")
        swipeToNextPhoto()
        assertShows("X", title = "3 of 4")
    }

    @Test
    fun theOpenPhotoDisappearingAtRestShowsTheOneTheStateGoesTo() {
        showViewer(start = "C")

        changePhotos("A", "B")

        assertShows("A", title = "1 of 2")
        swipeToNextPhoto()
        assertShows("B", title = "2 of 2")
    }

    @Test
    fun theListEmptyingAtRestAndFillingAgainFollowsTheState() {
        showViewer()

        changePhotos()
        composeRule.onNodeWithText("0 of 0").assertIsDisplayed()
        changePhotos("X", "A", "B")

        assertShows("B", title = "3 of 3")
    }

    @Test
    fun anEarlierPhotoLandingDuringADragLeavesTheDragWithTheFinger() {
        showViewer()
        holdDrag(HELD_SHORT_OF_THE_TURN)
        val offset = pagerState.currentPageOffsetFraction

        changePhotos("X", "A", "B", "C")

        assertThat(pagerState.currentPageOffsetFraction).isEqualTo(offset)
        assertThat(offset).isGreaterThan(0f)
        assertTitle("B", title = "3 of 4")
        finishDrag()
        assertShows("C", title = "4 of 4")
    }

    @Test
    fun aLaterPhotoLandingDuringADragIsTheOneTheDragTurnsTo() {
        showViewer()
        holdDrag(HELD_SHORT_OF_THE_TURN)
        val offset = pagerState.currentPageOffsetFraction

        changePhotos("A", "B", "X", "C")

        assertThat(pagerState.currentPageOffsetFraction).isEqualTo(offset)
        assertTitle("B", title = "2 of 4")
        finishDrag()
        assertShows("X", title = "3 of 4")
    }

    @Test
    fun theOpenPhotoDisappearingDuringADragShowsTheOneTheStateGoesToAndPagingGoesOn() {
        photos = listOf("A", "B", "C", "D")
        showViewer(start = "C")
        holdDrag(HELD_SHORT_OF_THE_TURN)

        changePhotos("A", "B", "D")

        assertShows("A", title = "1 of 3")
        finishDrag()
        assertShows("A", title = "1 of 3")
        swipeToNextPhoto()
        assertShows("B", title = "2 of 3")
        swipeToNextPhoto()
        assertShows("D", title = "3 of 3")
    }

    @Test
    fun theListEmptyingDuringADragAndFillingAgainFollowsTheState() {
        showViewer()
        holdDrag(HELD_SHORT_OF_THE_TURN)

        changePhotos()
        composeRule.onNodeWithText("0 of 0").assertIsDisplayed()
        changePhotos("X", "A", "B")
        composeRule.onRoot().performTouchInput { up() }
        composeRule.waitForIdle()

        assertShows("B", title = "3 of 3")
    }

    @Test
    fun aListThatChangesBeforeTheStateHeardOfThePageTurnNeverTurnsItBack() {
        showViewer()
        holdsReports = true
        holdDrag(HELD_PAST_THE_TURN)
        assertThat(heldReports).containsExactly("C")

        // The list lands with B still selected, though the finger has already brought C.
        changePhotos("X", "A", "B", "C")
        assertThat(pagerState.currentPageOffsetFraction).isLessThan(0f)
        assertThat(photos[pagerState.currentPage]).isEqualTo("C")

        holdsReports = false
        composeRule.runOnIdle { selected = heldReports.last() }
        finishDrag()
        assertShows("C", title = "4 of 4")
    }

    private fun changePhotos(vararg next: String) {
        composeRule.runOnIdle { photos = next.toList() }
        composeRule.waitForIdle()
    }

    /** Drags left by [fraction] of the page and keeps the finger down. */
    private fun holdDrag(fraction: Float) {
        composeRule.onRoot().performTouchInput {
            down(center)
            dragLeft(fraction)
        }
        composeRule.waitForIdle()
        assertThat(pagerState.isScrollInProgress).isTrue()
    }

    /** Drags the held finger on past the middle of the next page and lets go. */
    private fun finishDrag() {
        composeRule.onRoot().performTouchInput {
            dragLeft(HELD_SHORT_OF_THE_TURN)
            up()
        }
        composeRule.waitForIdle()
    }

    private fun TouchInjectionScope.dragLeft(fraction: Float) =
        repeat(DRAG_STEPS) { moveBy(Offset(-width * fraction / DRAG_STEPS, 0f)) }

    private fun swipeToNextPhoto() {
        composeRule.onRoot().performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
    }

    private fun assertShows(photo: String, title: String) {
        assertThat(pagerState.currentPageOffsetFraction).isEqualTo(0f)
        composeRule.onNodeWithContentDescription("Photo $photo").assertIsDisplayed()
        assertTitle(photo, title)
    }

    private fun assertTitle(photo: String, title: String) {
        assertThat(photos[pagerState.currentPage]).isEqualTo(photo)
        assertThat(photos[selectedIndex()]).isEqualTo(photo)
        composeRule.onNodeWithText(title).assertIsDisplayed()
    }

    private fun actionsOf(photo: String): List<String> =
        composeRule.onNodeWithContentDescription("Photo $photo").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].map { it.label }

    private fun selectedIndex() = photos.indexOf(selected).coerceAtLeast(0)

    private fun showViewer(start: String = "B") {
        selected = start
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val shown = photos
                pagerState = rememberPhotoPagerState(pageKeys = shown, currentPage = selectedIndex()) { page ->
                    if (holdsReports) heldReports += shown[page] else selected = shown[page]
                }
                FullScreenPhotoViewer(
                    pagerState = pagerState,
                    title = if (shown.isEmpty()) "0 of 0" else "${selectedIndex() + 1} of ${shown.size}",
                    onBack = {},
                    pageKey = { index -> shown[index] }
                ) { page ->
                    ZoomablePhoto(bitmap = picture, contentDescription = "Photo ${shown[page]}")
                }
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val PICTURE_WIDTH = 300
        const val PICTURE_HEIGHT = 200
        const val DRAG_STEPS = 10
        const val HELD_SHORT_OF_THE_TURN = 0.35f
        const val HELD_PAST_THE_TURN = 0.7f
    }
}
