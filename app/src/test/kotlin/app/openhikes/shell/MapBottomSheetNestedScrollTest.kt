package app.openhikes.shell

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Lists inside the sheet raise and lower it before scrolling themselves, the way Google Maps' sheet
 * behaves.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class MapBottomSheetNestedScrollTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var detent by mutableStateOf(SheetDetent.HALF)
    private val listState = LazyListState()

    @Test
    fun swipingUpOnTheListAtHalfHeightRaisesTheSheetBeforeScrollingTheList() {
        showSheet(SheetDetent.HALF)

        composeRule.onNodeWithTag(LIST_TAG).performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        assertThat(detent).isEqualTo(SheetDetent.EXPANDED)
        assertThat(listState.firstVisibleItemIndex).isEqualTo(0)
        assertThat(listState.firstVisibleItemScrollOffset).isEqualTo(0)
    }

    @Test
    fun onceTheSheetIsUpSwipingUpScrollsTheList() {
        showSheet(SheetDetent.EXPANDED)

        composeRule.onNodeWithTag(LIST_TAG).performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        assertThat(detent).isEqualTo(SheetDetent.EXPANDED)
        assertThat(listState.firstVisibleItemIndex).isGreaterThan(0)
    }

    @Test
    fun swipingDownOnAListAlreadyAtItsTopLowersTheSheet() {
        showSheet(SheetDetent.EXPANDED)

        composeRule.onNodeWithTag(LIST_TAG).performTouchInput { swipeDown() }
        composeRule.waitForIdle()

        assertThat(detent).isNotEqualTo(SheetDetent.EXPANDED)
    }

    @Test
    fun swipingDownOnAScrolledListScrollsItBackBeforeTheSheetMoves() {
        showSheet(SheetDetent.EXPANDED)
        composeRule.onNodeWithTag(LIST_TAG).performScrollToIndex(SCROLLED_INDEX)

        composeRule.onNodeWithTag(LIST_TAG).performTouchInput {
            swipeDown(
                startY = centerY - SHORT_SWIPE_PX,
                endY = centerY + SHORT_SWIPE_PX,
                durationMillis = SLOW_SWIPE_MILLIS
            )
        }
        composeRule.waitForIdle()

        assertThat(detent).isEqualTo(SheetDetent.EXPANDED)
        assertThat(listState.firstVisibleItemIndex).isLessThan(SCROLLED_INDEX)
    }

    @Test
    fun aMouseWheelTickAtHalfHeightSettlesTheSheetAtFullHeightInsteadOfBetweenDetents() {
        showSheet(SheetDetent.HALF)

        composeRule.onNodeWithTag(LIST_TAG).performMouseInput {
            moveTo(center)
            scroll(WHEEL_TICK)
        }
        composeRule.mainClock.advanceTimeBy(WHEEL_SETTLE_WAIT_MILLIS)
        composeRule.waitForIdle()

        assertThat(detent).isEqualTo(SheetDetent.EXPANDED)
        assertThat(listState.firstVisibleItemIndex).isEqualTo(0)
    }

    private fun showSheet(initial: SheetDetent) {
        detent = initial
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapBottomSheet(
                    detent = detent,
                    onDetentChange = { detent = it },
                    onSheetTopOffsetChange = {}
                ) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag(LIST_TAG)) {
                        items(ROW_COUNT) { index ->
                            Text(text = "Row $index", modifier = Modifier.fillMaxWidth().height(56.dp))
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val LIST_TAG = "sheet-test-list"
        const val ROW_COUNT = 80
        const val SCROLLED_INDEX = 30
        const val SHORT_SWIPE_PX = 150f
        const val SLOW_SWIPE_MILLIS = 1_500L
        const val WHEEL_TICK = 1f
        const val WHEEL_SETTLE_WAIT_MILLIS = 1_000L
    }
}
