package app.openhikes.feature.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What the home search says when it has no place to show. */
@RunWith(RobolectricTestRunner::class)
class MapSearchFailureDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun eachReasonIsSaidInItsOwnWords() {
        var reason by mutableStateOf(MapSearchFailureReason.entries.first())
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapSearchFailureDialog(failure = MapSearchFailure(reason), onDismiss = {})
            }
        }

        val notSearched = "Couldn’t search for places."
        val expected = mapOf(
            MapSearchFailureReason.NO_RESULTS to
                ("No places matched that search." to "Try a different name, or a nearby town."),
            MapSearchFailureReason.OFFLINE to
                (notSearched to "You appear to be offline. Saved hikes and downloaded maps still work."),
            MapSearchFailureReason.DATA_SAVER to
                (notSearched to "Data Saver is on. Turn off Data Saver to search for places."),
            MapSearchFailureReason.THROTTLED to
                (notSearched to "The map search service is busy. Try again in a moment."),
            MapSearchFailureReason.UNAVAILABLE to (notSearched to "Try again in a moment.")
        )
        for (each in MapSearchFailureReason.entries) {
            reason = each
            composeRule.waitForIdle()
            val (title, body) = expected.getValue(each)
            composeRule.onNodeWithText(title).assertIsDisplayed()
            composeRule.onNodeWithText(body).assertIsDisplayed()
        }
    }
}
