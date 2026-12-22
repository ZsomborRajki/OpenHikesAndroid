package app.openhikes.widget

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailWidgetConfigScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theChosenTrailIsTheOneRadioButtonThatIsSelected() {
        val hikes = listOf("h1" to "Thumsee Loop", "h2" to "Predigtstuhl").map { (id, title) ->
            HikeSummary(id = HikeId(id), title = title, distanceMeters = 2_500.0, dateEpochMillis = 0L)
        }
        var state by mutableStateOf(TrailWidgetConfigUiState(hikes = hikes))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailWidgetConfigScreen(
                    state = state,
                    onSelectFollowSelected = { state = state.copy(pinnedHikeId = null) },
                    onSelectHike = { state = state.copy(pinnedHikeId = it) },
                    onRetry = {},
                    onClose = {}
                )
            }
        }
        val followsSelected = composeRule.onNodeWithTag(OpenHikesTestTags.WIDGET_CONFIG_SELECTED_TRAIL)
        val firstHike = composeRule.onNodeWithTag(OpenHikesTestTags.widgetConfigHikeOption("h1"))
        val secondHike = composeRule.onNodeWithTag(OpenHikesTestTags.widgetConfigHikeOption("h2"))
        composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertCountEquals(hikes.size + 1)
        followsSelected.assertIsSelected()
        firstHike.assertIsNotSelected()

        secondHike.performClick()

        // The state says it, so the mark beside it says nothing of its own.
        secondHike.assertIsSelected()
            .assertTextEquals("Predigtstuhl", "2.5 km")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        firstHike.assertIsNotSelected()
        followsSelected.assertIsNotSelected()
    }
}
