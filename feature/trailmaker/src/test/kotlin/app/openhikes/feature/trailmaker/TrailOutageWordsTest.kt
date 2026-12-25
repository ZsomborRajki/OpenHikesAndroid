package app.openhikes.feature.trailmaker

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.ui.testing.OpenHikesTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What Trail Maker says when it has no path, place, or photo to show. */
@RunWith(RobolectricTestRunner::class)
class TrailOutageWordsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aPathThatCouldNotBeAskedForSaysWhy() {
        var outage by mutableStateOf(TrailLegOutage.entries.first())
        composeRule.setContent { Text(text = legNoticeText(TrailLegSnap.Refused(outage)).orEmpty()) }

        val expected = mapOf(
            TrailLegOutage.OFFLINE to "Offline — couldn’t reach OpenStreetMap",
            TrailLegOutage.DATA_SAVER to "Data Saver is on. Turn off Data Saver to find a path here.",
            TrailLegOutage.RATE_LIMITED to "OpenStreetMap is busy right now",
            TrailLegOutage.UNAVAILABLE to "OpenStreetMap couldn’t be reached right now"
        )
        for (each in TrailLegOutage.entries) {
            outage = each
            composeRule.waitForIdle()
            composeRule.onNodeWithText(expected.getValue(each)).assertIsDisplayed()
        }
    }

    @Test
    fun eachNoticeOfTheAreaSearchIsSaidInItsOwnWords() {
        var notice by mutableStateOf(TrailPlaceSearchNotice.entries.first())
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                val uiState = TrailMakerUiState(places = TrailMakerPlacesState(isAvailable = true, notice = notice))
                LazyColumn { trailMakerPlacesItems(uiState = uiState, endSpacing = 0.dp, onAction = {}) }
            }
        }

        val expected = mapOf(
            TrailPlaceSearchNotice.NOTHING_HERE to "Nothing mapped here — try another area",
            TrailPlaceSearchNotice.EVERYTHING_HELD to "Every place mapped here is already on the trail",
            TrailPlaceSearchNotice.OFFLINE to "Offline — couldn’t reach OpenStreetMap",
            TrailPlaceSearchNotice.DATA_SAVER to "Data Saver is on. Turn off Data Saver to search for places.",
            TrailPlaceSearchNotice.RATE_LIMITED to "OpenStreetMap is busy right now",
            TrailPlaceSearchNotice.UNAVAILABLE to "OpenStreetMap couldn’t be reached right now",
            TrailPlaceSearchNotice.PHOTOS_OFFLINE to "Offline — couldn’t reach Wikimedia Commons",
            TrailPlaceSearchNotice.PHOTOS_DATA_SAVER to "Data Saver is on. Turn off Data Saver to search for photos.",
            TrailPlaceSearchNotice.PHOTOS_RATE_LIMITED to "Wikimedia Commons is busy right now",
            TrailPlaceSearchNotice.PHOTOS_UNAVAILABLE to "Wikimedia Commons couldn’t be reached right now"
        )
        for (each in TrailPlaceSearchNotice.entries) {
            notice = each
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_PLACES_STATUS)
                .assertIsDisplayed()
                .assertTextEquals(expected.getValue(each))
        }
    }
}
