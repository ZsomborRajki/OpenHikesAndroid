package app.openhikes.feature.map

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityOrigin
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TrailWaymark
import app.openhikes.core.model.WaymarkColor
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Unified Map Search Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun MapSearchResultsLightPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            MapSearchResultsPane(
                uiState = sampleUnifiedState(),
                onSelectHike = {},
                onSelectCommunityListing = {},
                onSelectPlace = {},
                onSubmitQuery = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Unified Map Search Dark Fallback", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun MapSearchFallbackDarkPreview() {
    OpenHikesTheme(darkTheme = true, dynamicColor = false) {
        Surface {
            MapSearchResultsPane(
                uiState = MapSearchUiState(
                    query = "Sisakvirág",
                    isBrowsingCommunity = true,
                    nearbyCommunityListings = listOf(sampleCommunityTrail())
                ),
                onSelectHike = {},
                onSelectCommunityListing = {},
                onSelectPlace = {},
                onSubmitQuery = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Unified Map Search Large Font 200%", showBackground = true, widthDp = 411, heightDp = 760, fontScale = 2f)
@Composable
fun MapSearchResultsLargeFontPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            MapSearchResultsPane(
                uiState = sampleUnifiedState(),
                onSelectHike = {},
                onSelectCommunityListing = {},
                onSelectPlace = {},
                onSubmitQuery = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Map Search Offline Dialog", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun MapSearchOfflineDialogPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            MapSearchFailureDialog(
                failure = MapSearchFailure(MapSearchFailureReason.OFFLINE),
                onDismiss = {}
            )
        }
    }
}

private fun sampleUnifiedState(): MapSearchUiState {
    val savedHike = HikeSummary(
        id = HikeId("h-thumsee"),
        title = "Thumsee Loop",
        distanceMeters = 5_240.0,
        dateEpochMillis = 1_767_225_600_000L
    )
    return MapSearchUiState(
        query = "Thumsee",
        matchingHikes = listOf(savedHike),
        matchingCommunityListings = listOf(sampleCommunityTrail()),
        placeSuggestions = listOf(
            MapPlaceSuggestion(
                id = "p-1",
                title = "Thumsee",
                subtitle = "Bad Reichenhall, Bavaria, Germany",
                coordinate = GeoCoordinate(47.7215, 12.8250)
            ),
            MapPlaceSuggestion(
                id = "p-2",
                title = "Berchtesgaden",
                subtitle = "Bavaria, Germany",
                coordinate = GeoCoordinate(47.6302, 13.0018)
            )
        ),
        importedHikesByListingId = mapOf("osm:r/4811001" to savedHike.id)
    )
}

private fun sampleCommunityTrail(): CommunityListing = CommunityListing(
    id = "osm:r/4811001",
    origin = CommunityOrigin.CURATED,
    title = "Lattenberg Rundweg",
    distanceMeters = 8_600.0,
    trailhead = GeoCoordinate(47.7215, 12.8250),
    facts = CuratedTrailFacts(
        waymark = TrailWaymark(color = WaymarkColor.RED, ref = "7"),
        from = "Schwarzbachwacht",
        to = "Steinerne Agnes"
    ),
    relationId = 4_811_001L
)
