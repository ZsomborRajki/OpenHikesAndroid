package app.openhikes.widget

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.openhikes.R
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.testing.android.assertWordsAreWhole
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The widget setup's title and its Close button share the top bar at large text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths: the title has to fill the bar.
class TrailWidgetConfigTopBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(sdk = [36], qualifiers = "es-w360dp-h800dp-port", fontScale = 2f)
    fun aLongTitleLeavesRoomForClose() {
        var closes = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailWidgetConfigScreen(
                    state = TrailWidgetConfigUiState(titleRes = R.string.trail_stats_widget_name),
                    onSelectFollowSelected = {},
                    onSelectHike = {},
                    onRetry = {},
                    onClose = { closes += 1 }
                )
            }
        }

        composeRule.onNodeWithText("Estadísticas del sendero").assertIsDisplayed().assertWordsAreWhole()
        composeRule.onNodeWithContentDescription("Cerrar")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertThat(closes).isEqualTo(1)
    }
}
