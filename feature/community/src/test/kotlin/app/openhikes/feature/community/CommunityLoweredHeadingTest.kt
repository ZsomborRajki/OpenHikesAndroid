package app.openhikes.feature.community

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.testing.android.textLayout
import app.openhikes.core.ui.components.LocalSheetHidesCutRows
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** An area's name of three lines or more at double the text size, on the lowered and the raised sheet. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-port", fontScale = 2f)
class CommunityLoweredHeadingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var sheetHeight by mutableStateOf(LOWERED_HEIGHT)

    @Test
    fun aLongAreaNameEndsInAnEllipsisUntilTheSheetIsRaised() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalSheetHidesCutRows provides true) {
                    Box(Modifier.height(sheetHeight)) {
                        CommunityBrowseScreen(
                            uiState = CommunityBrowseUiState(areaName = AREA),
                            onSelectListing = {},
                            onOpenActiveHike = {},
                            onRetry = {}
                        )
                    }
                }
            }
        }

        val heading = composeRule.onNodeWithText(AREA, substring = true)
        val lowered = heading.textLayout()
        assertThat(lowered.lineCount).isEqualTo(2)
        assertThat(lowered.isLineEllipsized(1)).isTrue()
        assertThat(heading.getUnclippedBoundsInRoot().bottom).isAtMost(LOWERED_HEIGHT)

        composeRule.runOnIdle { sheetHeight = 260.dp }
        composeRule.waitForIdle()

        val raised = heading.textLayout()
        assertThat(raised.lineCount).isAtLeast(3)
        assertThat(raised.hasVisualOverflow).isFalse()
    }

    private companion object {
        const val AREA = "Verwaltungsgemeinschaft Bischofswiesen und Ramsau bei Berchtesgaden"

        /** What the lowered sheet leaves the list under its handle at this text size. */
        val LOWERED_HEIGHT = 98.dp
    }
}
