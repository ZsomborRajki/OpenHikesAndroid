package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The map and the chrome docked to the sheet hold the top edge it reports. It is one lambda that
 * reads where the sheet is, so none of them runs again when the sheet takes another detent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class MapBottomSheetTopEdgeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var detent by mutableStateOf(SheetDetent.PEEK)
    private var expandedTop by mutableStateOf(SheetTopSafeMargin)
    private var isHidden by mutableStateOf(false)
    private val reportedEdges = mutableListOf<() -> Float>()

    @Test
    fun oneTopEdgeFollowsTheSheetThroughDetentsAnchorsAndHiding() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapBottomSheet(
                    detent = detent,
                    onDetentChange = { detent = it },
                    onSheetTopOffsetChange = { reportedEdges += it },
                    expandedTop = expandedTop,
                    isHidden = isHidden
                ) { Box {} }
            }
        }
        assertEdgeIsWhereTheSheetIs()

        SheetDetent.entries.forEach { next ->
            composeRule.runOnIdle { detent = next }
            assertEdgeIsWhereTheSheetIs()
        }

        composeRule.runOnIdle {
            detent = SheetDetent.EXPANDED
            expandedTop = LOWER_EXPANDED_TOP
        }
        assertEdgeIsWhereTheSheetIs()
        assertThat(edgePx()).isWithin(1f).of(with(composeRule.density) { LOWER_EXPANDED_TOP.toPx() })

        composeRule.runOnIdle { isHidden = true }
        assertEdgeIsWhereTheSheetIs()
        assertThat(reportedEdges).hasSize(1)
    }

    private fun assertEdgeIsWhereTheSheetIs() {
        composeRule.waitForIdle()
        val sheetTop = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top
        assertThat(edgePx()).isWithin(1f).of(with(composeRule.density) { sheetTop.toPx() })
    }

    private fun edgePx(): Float = composeRule.runOnIdle { reportedEdges.last()() }

    private companion object {
        val LOWER_EXPANDED_TOP = 140.dp
    }
}
