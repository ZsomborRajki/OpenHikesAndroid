package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A sheet caught by a finger on its way to another height: its owner learns where it came to rest. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class MapBottomSheetCaughtTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var detent by mutableStateOf(SheetDetent.PEEK)
    private val reported = mutableListOf<SheetDetent>()

    @Test
    fun droppedWhereItCameFromItIsReportedAndRisesForTheNextRequest() {
        showSheet()
        val peekTop = sheetTop()

        catchOnTheWayToHalfAndDrag { height.toFloat() }

        assertThat(sheetTop()).isEqualTo(peekTop)
        assertThat(reported).containsExactly(SheetDetent.PEEK)
        assertThat(detent).isEqualTo(SheetDetent.PEEK)

        composeRule.runOnIdle { detent = SheetDetent.HALF }
        composeRule.waitForIdle()
        assertThat(sheetTop()).isLessThan(peekTop)
    }

    @Test
    fun droppedAtAnotherHeightItIsReportedOnce() {
        showSheet()

        catchOnTheWayToHalfAndDrag { -height.toFloat() }

        assertThat(reported).containsExactly(SheetDetent.EXPANDED)
    }

    @Test
    fun caughtByItsListAndDroppedWhereItCameFromItIsReported() {
        showSheet {
            LazyColumn(Modifier.fillMaxSize().testTag(LIST)) {
                items(LIST_ROWS) { Box(Modifier.height(48.dp)) }
            }
        }
        val peekTop = sheetTop()

        catchOnTheWayToHalfAndDrag(LIST) { height.toFloat() }

        assertThat(sheetTop()).isEqualTo(peekTop)
        assertThat(detent).isEqualTo(SheetDetent.PEEK)
    }

    /** Whichever wins, the finger or the request, the owner and the sheet have to agree once both are done. */
    @Test
    fun askedToRiseWhileAFingerHoldsItItSettlesWhereItsOwnerBelieves() {
        showSheet()
        val peekTop = sheetTop()
        val sheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET)
        sheet.performTouchInput {
            down(topCenter)
            repeat(DRAG_STEPS) { moveBy(Offset(0f, -viewConfiguration.touchSlop / 2)) }
        }

        composeRule.runOnIdle { detent = SheetDetent.HALF }
        composeRule.waitForIdle()
        sheet.performTouchInput { up() }
        composeRule.waitForIdle()

        val restedTop = sheetTop()
        assertThat(detent == SheetDetent.PEEK).isEqualTo(restedTop == peekTop)
        composeRule.runOnIdle { detent = SheetDetent.EXPANDED }
        composeRule.waitForIdle()
        assertThat(sheetTop()).isLessThan(restedTop)
    }

    private fun catchOnTheWayToHalfAndDrag(
        tag: String = OpenHikesTestTags.MAP_SHEET,
        distance: TouchInjectionScope.() -> Float
    ) {
        val restingTop = sheetTop()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { detent = SheetDetent.HALF }
        composeRule.mainClock.advanceTimeUntil { sheetTop() < restingTop }
        composeRule.onNodeWithTag(tag).performTouchInput { down(topCenter) }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag(tag).performTouchInput {
            val step = distance() / DRAG_STEPS
            repeat(DRAG_STEPS) { moveBy(Offset(0f, step)) }
            up()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
    }

    private fun sheetTop(): Dp = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top

    private fun showSheet(content: @Composable () -> Unit = { Box(Modifier.fillMaxSize()) }) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapBottomSheet(
                    detent = detent,
                    onDetentChange = {
                        reported += it
                        detent = it
                    },
                    onSheetTopOffsetChange = {}
                ) {
                    content()
                }
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val DRAG_STEPS = 8
        const val LIST = "list"
        const val LIST_ROWS = 40
    }
}
