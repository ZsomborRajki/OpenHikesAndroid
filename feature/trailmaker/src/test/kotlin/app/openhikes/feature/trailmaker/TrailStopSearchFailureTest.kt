package app.openhikes.feature.trailmaker

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What the stop search says under its field when it has no place to show. */
@RunWith(RobolectricTestRunner::class)
class TrailStopSearchFailureTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun eachReasonIsSaidInItsOwnWords() {
        var failure by mutableStateOf<MapSearchFailureReason?>(null)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                TrailStopSearchOverlay(
                    stopSearch = {
                        TrailStopSearchUiState(
                            target = TrailStopSearchTarget.Open(TrailStopRole.Start),
                            query = "Hut",
                            failure = failure
                        )
                    },
                    onAction = {}
                )
            }
        }
        val said = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_STOP_SEARCH_FAILED)
        said.assertDoesNotExist()

        val expected = mapOf(
            MapSearchFailureReason.NO_RESULTS to "That place couldn’t be found. Try another search.",
            MapSearchFailureReason.OFFLINE to "Couldn’t search for places. You appear to be offline.",
            MapSearchFailureReason.DATA_SAVER to "Data Saver is on. Turn off Data Saver to search for places.",
            MapSearchFailureReason.THROTTLED to
                "Couldn’t search for places. The map search service is busy. Try again in a moment.",
            MapSearchFailureReason.UNAVAILABLE to "Couldn’t search for places. Try again in a moment."
        )
        for (reason in MapSearchFailureReason.entries) {
            failure = reason
            composeRule.waitForIdle()
            said.assertIsDisplayed().assertTextEquals(expected.getValue(reason))
        }
    }
}
