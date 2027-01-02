package app.openhikes.feature.trailmaker

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.testing.android.assertWordsAreWhole
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The stop search keeps its title and Cancel whole at large text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths: title and Cancel together have to fill the row.
class TrailStopSearchHeaderTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "ru-w360dp-h800dp-port", fontScale = 2f)
    fun aLongTitleLeavesCancelWhole() {
        val actions = mutableListOf<TrailMakerAction>()
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailStopSearchOverlay(
                    stopSearch = { TrailStopSearchUiState(target = TrailStopSearchTarget.NewStop) },
                    onAction = { actions += it }
                )
            }
        }

        composeRule.onNodeWithText("Добавить остановку").assertIsDisplayed().assertWordsAreWhole()
        composeRule.onNodeWithText("Отменить", useUnmergedTree = true).assertIsDisplayed().assertWordsAreWhole()
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_STOP_SEARCH_CANCEL)
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertThat(actions).containsExactly(TrailMakerAction.CloseStopSearch)
    }
}
