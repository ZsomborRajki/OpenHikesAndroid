package app.openhikes.shell

import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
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

/** The map and docked chrome keep the same top-edge provider through detent and window changes. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port")
class MapBottomSheetTopEdgeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var detent by mutableStateOf(SheetDetent.PEEK)
    private var expandedTop by mutableStateOf(SheetTopSafeMargin)
    private var isHidden by mutableStateOf(false)
    private var windowHeight by mutableStateOf(800.dp)
    private val reportedEdges = mutableListOf<() -> Float>()
    private lateinit var insetsView: View

    @Test
    fun oneTopEdgeFollowsTheSheetThroughDetentsAnchorsHidingAndWindowChanges() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val view = LocalView.current
                SideEffect { insetsView = view }
                MapBottomSheet(
                    detent = detent,
                    onDetentChange = { detent = it },
                    onSheetTopOffsetChange = { reportedEdges += it },
                    modifier = Modifier.height(windowHeight),
                    expandedTop = expandedTop,
                    isHidden = isHidden
                ) { Box {} }
            }
        }
        assertDockOffsetFromSheet()

        SheetDetent.entries.forEach { next ->
            composeRule.runOnIdle { detent = next }
            assertDockOffsetFromSheet()
        }

        composeRule.runOnIdle {
            detent = SheetDetent.EXPANDED
            expandedTop = LOWER_EXPANDED_TOP
        }
        assertDockOffsetFromSheet()
        assertThat(edgePx()).isWithin(1f).of(with(composeRule.density) { LOWER_EXPANDED_TOP.toPx() })

        composeRule.runOnIdle {
            setBottomInset(INITIAL_BOTTOM_INSET_PX)
            isHidden = true
        }
        assertDockOffsetFromSheet(INITIAL_BOTTOM_INSET_PX)

        composeRule.runOnIdle { windowHeight = RESIZED_WINDOW_HEIGHT }
        assertDockOffsetFromSheet(INITIAL_BOTTOM_INSET_PX)
        assertThat(sheetTopPx()).isWithin(1f).of(with(composeRule.density) { RESIZED_WINDOW_HEIGHT.toPx() })

        composeRule.runOnIdle { setBottomInset(NEW_BOTTOM_INSET_PX) }
        assertDockOffsetFromSheet(NEW_BOTTOM_INSET_PX)
        assertThat(reportedEdges).hasSize(1)
    }

    private fun setBottomInset(bottomPx: Int) {
        val navigationBars = WindowInsets.Type.navigationBars()
        insetsView.dispatchApplyWindowInsets(
            WindowInsets.Builder()
                .setInsets(navigationBars, Insets.of(0, 0, 0, bottomPx))
                .setVisible(navigationBars, true)
                .build()
        )
    }

    private fun assertDockOffsetFromSheet(offsetPx: Int = 0) {
        composeRule.waitForIdle()
        assertThat(edgePx()).isWithin(1f).of(sheetTopPx() - offsetPx)
    }

    private fun sheetTopPx(): Float {
        val sheetTop = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top
        return with(composeRule.density) { sheetTop.toPx() }
    }

    private fun edgePx(): Float = composeRule.runOnIdle { reportedEdges.last()() }

    private companion object {
        const val INITIAL_BOTTOM_INSET_PX = 24
        const val NEW_BOTTOM_INSET_PX = 40
        val LOWER_EXPANDED_TOP = 140.dp
        val RESIZED_WINDOW_HEIGHT = 600.dp
    }
}
