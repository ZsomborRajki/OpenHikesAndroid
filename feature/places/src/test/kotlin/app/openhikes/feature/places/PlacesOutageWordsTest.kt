package app.openhikes.feature.places

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.model.PlaceSearchOutage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Why a list of places may be short, as Places Around, Places Nearby, and the recording's Add Place say it. */
@RunWith(RobolectricTestRunner::class)
class PlacesOutageWordsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun eachOutageIsSaidInItsOwnWords() {
        var outage by mutableStateOf(PlaceSearchOutage.entries.first())
        composeRule.setContent { Text(text = outageMessage(outage)) }

        val expected = mapOf(
            PlaceSearchOutage.OFFLINE to "You’re offline. Showing any places already on this device.",
            PlaceSearchOutage.DATA_SAVER to "Data Saver is on. Showing any places already on this device. " +
                "Turn off Data Saver to search for more places.",
            PlaceSearchOutage.RATE_LIMITED to "OpenStreetMap is busy right now. Try again in a moment.",
            PlaceSearchOutage.UNAVAILABLE to "OpenStreetMap couldn’t be reached right now."
        )
        for (each in PlaceSearchOutage.entries) {
            outage = each
            composeRule.waitForIdle()
            composeRule.onNodeWithText(expected.getValue(each)).assertIsDisplayed()
        }
    }
}
