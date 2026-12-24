package app.openhikes.feature.community

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.CuratedTrailOutage
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Why Community trails are missing, in the list, on an opened trail, and in the line on the map. */
@RunWith(RobolectricTestRunner::class)
class CommunityOutageWordsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var outage by mutableStateOf(CuratedTrailOutage.entries.first())

    @Test
    fun theListWithNoTrailsSaysWhy() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CommunityBrowseScreen(
                    uiState = CommunityBrowseUiState(phase = CommunityBrowsePhase.FAILED, failureOutage = outage),
                    searchQuery = "",
                    onSelectListing = {},
                    onOpenActiveHike = {},
                    onRetry = {}
                )
            }
        }

        assertEachIsShown(
            CuratedTrailOutage.OFFLINE to
                listOf("You’re offline", "Connect to the internet or download this country in Offline Maps."),
            CuratedTrailOutage.DATA_SAVER to
                listOf("Data Saver is on", "Turn off Data Saver or download this country in Offline Maps."),
            CuratedTrailOutage.RATE_LIMITED to
                listOf("OpenStreetMap is busy right now", "Wait a moment and try searching this area again."),
            CuratedTrailOutage.UNAVAILABLE to
                listOf("Couldn’t load community hikes", "Check your connection and try again.")
        )
    }

    @Test
    fun aTrailThatCouldNotBeOpenedSaysWhy() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CommunityTrailPreviewScreen(
                    uiState = CommunityTrailPreviewUiState(
                        listingId = "osm:r/1",
                        phase = CommunityPreviewPhase.FAILED,
                        failureOutage = outage
                    ),
                    scrubDistanceProvider = { 0.0 },
                    onBack = {},
                    onRetry = {},
                    onScrubDistance = {},
                    onImport = {},
                    onRetryFailedPhotos = {},
                    onOpenPhoto = {},
                    onOpenUrl = {}
                )
            }
        }

        assertEachIsShown(
            CuratedTrailOutage.OFFLINE to
                listOf("You’re offline", "Connect to the internet or download this country in Offline Maps."),
            CuratedTrailOutage.DATA_SAVER to
                listOf("Data Saver is on", "Turn off Data Saver or download this country in Offline Maps."),
            CuratedTrailOutage.RATE_LIMITED to
                listOf("OpenStreetMap is busy right now", "Wait a moment and try again."),
            CuratedTrailOutage.UNAVAILABLE to
                listOf("Couldn’t load this trail", "Check your connection and try again.")
        )
    }

    @Test
    fun theLineOnTheMapNamesDataSaverWhetherAllOrSomeTrailsAreMissing() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun said(partial: Boolean) = CuratedTrailOutage.entries.associateWith { outage ->
            CommunityFormatters.formatNotice(context, CuratedTrailNotice.fromOutage(outage, partial))
        }

        assertThat(said(partial = false)).containsExactly(
            CuratedTrailOutage.OFFLINE,
            "OpenStreetMap trails unavailable offline",
            CuratedTrailOutage.DATA_SAVER,
            "OpenStreetMap trails unavailable · Data Saver is on",
            CuratedTrailOutage.RATE_LIMITED,
            "OpenStreetMap trails rate-limited · try again shortly",
            CuratedTrailOutage.UNAVAILABLE,
            "OpenStreetMap trails unavailable"
        )
        assertThat(said(partial = true)).containsExactly(
            CuratedTrailOutage.OFFLINE,
            "Some OpenStreetMap trails unavailable",
            CuratedTrailOutage.DATA_SAVER,
            "Some OpenStreetMap trails unavailable · Data Saver is on",
            CuratedTrailOutage.RATE_LIMITED,
            "OpenStreetMap trails rate-limited · try again shortly",
            CuratedTrailOutage.UNAVAILABLE,
            "Some OpenStreetMap trails unavailable"
        )
    }

    private fun assertEachIsShown(vararg expected: Pair<CuratedTrailOutage, List<String>>) {
        assertThat(expected.map { it.first }).containsExactlyElementsIn(CuratedTrailOutage.entries)
        for ((each, words) in expected) {
            outage = each
            composeRule.waitForIdle()
            for (text in words) composeRule.onNodeWithText(text).assertIsDisplayed()
        }
    }
}
