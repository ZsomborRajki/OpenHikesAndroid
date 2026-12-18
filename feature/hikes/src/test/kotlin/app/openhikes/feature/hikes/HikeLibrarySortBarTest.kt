package app.openhikes.feature.hikes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.height
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HikeLibrarySortBarTest {
    @get:Rule
    val composeRule = createComposeRule()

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

    private fun heightOf(tag: String) = composeRule.onNodeWithTag(tag).getBoundsInRoot().height

    private companion object {
        const val DOUBLE_TEXT = 2f
    }
}
