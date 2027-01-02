package app.openhikes.feature.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SearchedPlaceScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var sheetHeight by mutableStateOf(400.dp)

    @Test
    fun aLoweredSheetCutsTheButtonsAtItsEdgeAndNeverSquashesThem() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box(Modifier.height(sheetHeight)) {
                    SearchedPlaceScreen(
                        title = "Dropped pin",
                        subtitle = "",
                        coordinate = GeoCoordinate(latitude = 47.721204, longitude = 12.833015),
                        actions = SearchedPlaceActions()
                    )
                }
            }
        }
        val raised = weatherButtonHeight()

        // The header takes 64dp, which leaves the row about a third of its height.
        composeRule.runOnIdle { sheetHeight = 84.dp }

        assertThat(weatherButtonHeight()).isEqualTo(raised)
    }

    private fun weatherButtonHeight(): Dp =
        composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_WEATHER).getUnclippedBoundsInRoot().height
}
