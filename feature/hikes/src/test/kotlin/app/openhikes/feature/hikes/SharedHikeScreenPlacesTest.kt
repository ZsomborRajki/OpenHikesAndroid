package app.openhikes.feature.hikes

import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The places of a hike opened from a link, which are as many as its sender put in it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SharedHikeScreenPlacesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aLinkFullOfPlacesBuildsOnlyTheRowsInViewAndReachesTheLast() {
        show(places = List(SharedHikeDocument.MAXIMUM_PLACES) { index -> row(index) })

        val built = composeRule.onAllNodesWithTag(OpenHikesTestTags.SHARED_HIKE_PLACE).fetchSemanticsNodes().size
        assertThat(built).isIn(1..MOST_ROWS_IN_VIEW)

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Spring 499"))
        composeRule.onNode(hasText("Spring 499")).assertHasNoClickAction()
    }

    @Test
    fun aRowReadsTheNameAndTheWholeNote() {
        val note = "Cold and clear. ".repeat(20).trim()
        show(places = listOf(row(0, note = note)))

        composeRule.onNodeWithTag(OpenHikesTestTags.SHARED_HIKE_PLACE).assertTextEquals("Spring 0", note)
    }

    private fun show(places: List<TrailPlaceRow>) {
        val summary = SharedHikeSummary(
            title = "Thumsee Loop",
            day = LocalDate.of(2026, 6, 12),
            distanceMeters = 5_257.0,
            ascentMeters = 202.0,
            sharedBy = null,
            notes = null,
            places = places
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                SharedHikeScreen(
                    uiState = SharedHikeUiState(
                        phase = SharedHikePhase.Loaded(summary),
                        library = LibraryStorageState.DURABLE
                    ),
                    onClose = {},
                    onTryAgain = {},
                    onAddOrOpen = {}
                )
            }
        }
    }

    private fun row(index: Int, note: String = "") = TrailPlaceRow(
        TrailPoint(
            id = "$index",
            hikeId = HikeId("shared"),
            coordinate = GeoCoordinate(47.7165, 12.8411),
            name = "Spring $index",
            symbol = "Water",
            note = note
        )
    )

    private companion object {
        const val MOST_ROWS_IN_VIEW = 20
    }
}
