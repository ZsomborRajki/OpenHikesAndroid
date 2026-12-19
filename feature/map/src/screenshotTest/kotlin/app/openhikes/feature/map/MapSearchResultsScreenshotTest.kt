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
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWaymark
import app.openhikes.core.model.WaymarkColor
import app.openhikes.core.ui.components.HikeLineLookup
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
                onSubmitQuery = {},
                lines = sampleLines,
                communityLines = sampleCommunityLines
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
                onSubmitQuery = {},
                communityLines = sampleCommunityLines
            )
        }
    }
}

@PreviewTest
@Preview(
    name = "Unified Map Search Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 760,
    fontScale = 2f
)
@Composable
fun MapSearchResultsLargeFontPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            MapSearchResultsPane(
                uiState = sampleUnifiedState(),
                onSelectHike = {},
                onSelectCommunityListing = {},
                onSelectPlace = {},
                onSubmitQuery = {},
                lines = sampleLines,
                communityLines = sampleCommunityLines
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

private val savedHikeId = HikeId("h-thumsee")

/** The saved hike's loop round the lake, as its row draws it. */
private val sampleLines: HikeLineLookup<HikeId> = run {
    val loop = HikeLineSketch.fit(
        listOf(
            listOf(
                GeoCoordinate(47.7170, 12.8280),
                GeoCoordinate(47.7195, 12.8240),
                GeoCoordinate(47.7230, 12.8235),
                GeoCoordinate(47.7262, 12.8268),
                GeoCoordinate(47.7270, 12.8320),
                GeoCoordinate(47.7248, 12.8372),
                GeoCoordinate(47.7212, 12.8390),
                GeoCoordinate(47.7180, 12.8365),
                GeoCoordinate(47.7165, 12.8322),
                GeoCoordinate(47.7170, 12.8280)
            )
        )
    )
    HikeLineLookup { hikeId -> loop.takeIf { hikeId == savedHikeId } }
}

/** The community trail's line, fitted as the session store fits it; one found by name only has none. */
private val sampleCommunityLines: HikeLineLookup<String> = run {
    val trail = requireNotNull(HikeLineSketch.fitRoute(sampleCommunityTrail().route))
    HikeLineLookup { listingId -> trail.takeIf { listingId == sampleCommunityTrail().id } }
}

private fun sampleUnifiedState(): MapSearchUiState {
    val savedHike = HikeSummary(
        id = savedHikeId,
        title = "Thumsee Loop",
        distanceMeters = 5_240.0,
        dateEpochMillis = 1_767_225_600_000L
    )
    return MapSearchUiState(
        query = "Thumsee",
        matchingHikes = listOf(savedHike),
        matchingCommunityListings = listOf(sampleCommunityTrail(), sampleNameOnlyTrail()),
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
    route = listOf(
        RouteCoordinate(47.7215, 12.8250),
        RouteCoordinate(47.7160, 12.8330),
        RouteCoordinate(47.7090, 12.8360),
        RouteCoordinate(47.7030, 12.8450),
        RouteCoordinate(47.6960, 12.8480),
        RouteCoordinate(47.6900, 12.8560)
    ),
    facts = CuratedTrailFacts(
        waymark = TrailWaymark(color = WaymarkColor.RED, ref = "7"),
        from = "Schwarzbachwacht",
        to = "Steinerne Agnes"
    ),
    relationId = 4_811_001L
)

/** A trail found by its name whose route did not come: its row keeps the route symbol. */
private fun sampleNameOnlyTrail(): CommunityListing = CommunityListing(
    id = "osm:r/4811002",
    origin = CommunityOrigin.CURATED,
    title = "Thumsee Uferweg",
    distanceMeters = 3_100.0,
    trailhead = GeoCoordinate(47.7230, 12.8235),
    facts = CuratedTrailFacts(waymark = TrailWaymark(color = WaymarkColor.BLUE, ref = "12")),
    relationId = 4_811_002L
)
