package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.testing.android.RecordingHapticFeedback
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HikeLibrarySortBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun historyAnswersEachToggleAndTheOrderOnlyAnswersANewChoice() {
        val feedback = RecordingHapticFeedback()
        val history = mutableStateOf(false)
        val sort = mutableStateOf(HikeListSort.NEWEST)
        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                OpenHikesTheme(dynamicColor = false) {
                    HikeLibrarySortBar(
                        sort = sort.value,
                        isCustomOrder = false,
                        isReordering = false,
                        canReorder = true,
                        onSelectSort = { sort.value = it },
                        onEnterReorderMode = {},
                        onExitReorderMode = {},
                        onOpenTotals = {},
                        isHistoryShown = history.value,
                        onToggleHistory = { history.value = !history.value }
                    )
                }
            }
        }

        val toggle = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON)
        toggle.performTouchInput { click() }
        composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_TOTALS_BUTTON).performClick()
        assertThat(feedback.types).containsExactly(HapticFeedbackType.ToggleOn)
        toggle.performClick()
        val order = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON)
        order.performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeSortOption(HikeListSort.NEWEST.rawValue)).performClick()
        assertThat(feedback.types).containsExactly(HapticFeedbackType.ToggleOn, HapticFeedbackType.ToggleOff).inOrder()

        order.performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.hikeSortOption(HikeListSort.LONGEST.rawValue)).performClick()
        assertThat(sort.value).isEqualTo(HikeListSort.LONGEST)
        // Restoring another selection without a tap must not play it.
        history.value = true
        sort.value = HikeListSort.ALPHABETICAL
        composeRule.waitForIdle()
        assertThat(feedback.types).containsExactly(
            HapticFeedbackType.ToggleOn,
            HapticFeedbackType.ToggleOff,
            HapticFeedbackType.SegmentTick
        ).inOrder()
    }

    @Test
    fun theHistorySwitchStandsAsHighAsTheOrderAndTotalsAtDoubleText() {
        val isHistoryShown = mutableStateOf(false)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = DOUBLE_TEXT)) {
                OpenHikesTheme(dynamicColor = false) {
                    HikeLibrarySortBar(
                        sort = HikeListSort.NEWEST,
                        isCustomOrder = false,
                        isReordering = false,
                        canReorder = true,
                        onSelectSort = {},
                        onEnterReorderMode = {},
                        onExitReorderMode = {},
                        onOpenTotals = {},
                        isHistoryShown = isHistoryShown.value,
                        onToggleHistory = {}
                    )
                }
            }
        }

        assertThat(heightOf(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON))
            .isEqualTo(heightOf(OpenHikesTestTags.HIKE_ORDER_BUTTON))

        isHistoryShown.value = true
        composeRule.waitForIdle()
        assertThat(heightOf(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON))
            .isEqualTo(heightOf(OpenHikesTestTags.LIBRARY_TOTALS_BUTTON))
    }

    @Test
    fun sortControlsWaitUntilTheirFullHeightFitsAtDoubleText() {
        val maxHeight = mutableStateOf(Dp.Unspecified)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = DOUBLE_TEXT)) {
                OpenHikesTheme(dynamicColor = false) {
                    HikeLibrarySortBar(
                        sort = HikeListSort.NEWEST,
                        isCustomOrder = false,
                        isReordering = false,
                        canReorder = true,
                        onSelectSort = {},
                        onEnterReorderMode = {},
                        onExitReorderMode = {},
                        onOpenTotals = {},
                        modifier = Modifier.heightIn(max = maxHeight.value)
                    )
                }
            }
        }

        val order = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_ORDER_BUTTON)
        val history = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_HISTORY_BUTTON)
        val fullHeight = maxOf(order.getBoundsInRoot().height, history.getBoundsInRoot().height)
        assertThat(fullHeight).isGreaterThan(48.dp)

        maxHeight.value = fullHeight - 1.dp
        order.assertIsNotDisplayed()
        history.assertIsNotDisplayed()

        maxHeight.value = fullHeight
        order.assertIsDisplayed()
        history.assertIsDisplayed()
    }

    private fun heightOf(tag: String) = composeRule.onNodeWithTag(tag).getBoundsInRoot().height

    private companion object {
        const val DOUBLE_TEXT = 2f
    }
}
