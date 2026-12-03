package app.openhikes.feature.community

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityOrigin
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailShape
import app.openhikes.core.model.TrailWaymark
import app.openhikes.core.model.WaymarkColor
import com.android.tools.screenshot.PreviewTest

private val PreviewRoute = listOf(
    RouteCoordinate(47.6680, 13.0250, elevationMeters = 560.0),
    RouteCoordinate(47.6740, 13.0190, elevationMeters = 650.0),
    RouteCoordinate(47.6810, 13.0120, elevationMeters = 740.0),
    RouteCoordinate(47.6750, 13.0240, elevationMeters = 640.0),
    RouteCoordinate(47.6682, 13.0249, elevationMeters = 565.0)
)

private val PreviewListing = CommunityListing(
    id = "osm:r/10411",
    origin = CommunityOrigin.CURATED,
    title = "Almbachklamm Trail",
    distanceMeters = 6_400.0,
    trailhead = PreviewRoute.first().coordinate,
    route = PreviewRoute,
    bounds = CuratedTrailBoundingBox.from(PreviewRoute.map { it.coordinate }),
    facts = CuratedTrailFacts(
        waymark = TrailWaymark(color = WaymarkColor.RED, ref = "411"),
        shape = TrailShape.LOOP,
        from = "Kugelmühle",
        to = "Theresienklause",
        via = "Sulzer Waterfall",
        operatorName = "DAV Berchtesgaden",
        websiteUrl = "https://example.org/almbachklamm"
    ),
    notes = "Gorge boardwalk trail with wooden bridges and waterfall overlooks.",
    relationId = 10_411L
)

private val PreviewSecondListing = CommunityListing(
    id = "osm:r/10446",
    origin = CommunityOrigin.CURATED,
    title = "Grünstein Ridge",
    distanceMeters = 8_200.0,
    trailhead = GeoCoordinate(47.6100, 12.9780),
    facts = CuratedTrailFacts(
        waymark = TrailWaymark(color = WaymarkColor.BLUE, ref = "446"),
        shape = TrailShape.POINT_TO_POINT,
        from = "Hammerstiel",
        to = "Grünsteinhütte"
    ),
    relationId = 10_446L
)

private val PreviewPhotos = listOf(
    CommonsTrailPhoto(
        id = "commons:9001",
        pageId = 9001,
        coordinate = GeoCoordinate(47.6740, 13.0190),
        capturedAtEpochMillis = 1_720_000_000_000L,
        thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Gorge.jpg/960px-Gorge.jpg",
        credit = CommonsPhotoCredit(
            author = "Clara Berg",
            license = CommonsPhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Gorge.jpg"
            )
        ),
        distanceAlongRouteMeters = 800.0
    ),
    CommonsTrailPhoto(
        id = "commons:9002",
        pageId = 9002,
        coordinate = GeoCoordinate(47.6810, 13.0120),
        capturedAtEpochMillis = 1_720_000_060_000L,
        thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/b/b2/Falls.jpg/960px-Falls.jpg",
        credit = CommonsPhotoCredit(
            author = "Lukas Weber",
            license = CommonsPhotoLicense(
                name = "CC BY 4.0",
                url = "https://creativecommons.org/licenses/by/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Falls.jpg"
            )
        ),
        distanceAlongRouteMeters = 1_800.0
    )
)

@PreviewTest
@Preview(name = "Community Browse Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun CommunityBrowseLightPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            CommunityBrowseScreen(
                uiState = CommunityBrowseUiState(
                    phase = CommunityBrowsePhase.LOADED,
                    listings = listOf(PreviewListing, PreviewSecondListing),
                    importedHikesByListingId = mapOf(PreviewSecondListing.id to HikeId("saved-1")),
                    areaName = "Berchtesgaden",
                    distanceUnit = DistanceUnit.METRIC
                ),
                searchQuery = "",
                onSelectListing = {},
                onOpenActiveHike = {},
                onRetry = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Community Browse Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun CommunityBrowseDarkPreview() {
    OpenHikesTheme(darkTheme = true, dynamicColor = false) {
        Surface {
            CommunityBrowseScreen(
                uiState = CommunityBrowseUiState(
                    phase = CommunityBrowsePhase.LOADED,
                    listings = listOf(PreviewListing, PreviewSecondListing),
                    areaName = "Berchtesgaden",
                    distanceUnit = DistanceUnit.METRIC
                ),
                searchQuery = "",
                onSelectListing = {},
                onOpenActiveHike = {},
                onRetry = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Community Preview Light", showBackground = true, widthDp = 411, heightDp = 960)
@Composable
fun CommunityTrailPreviewLightPreview() {
    val profile = RouteProfile.from(PreviewRoute)
    val stats = HikeRouteStatistics.from(PreviewListing.distanceMeters, PreviewRoute)
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            CommunityTrailPreviewScreen(
                uiState = CommunityTrailPreviewUiState(
                    listingId = PreviewListing.id,
                    phase = CommunityPreviewPhase.LOADED,
                    listing = PreviewListing,
                    route = PreviewRoute,
                    profile = profile,
                    statistics = stats,
                    hasFilledElevation = true,
                    photos = PreviewPhotos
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
}

@PreviewTest
@Preview(name = "Community Preview 200% Font Scale", showBackground = true, widthDp = 411, heightDp = 1100, fontScale = 2.0f)
@Composable
fun CommunityTrailPreviewLargeFontPreview() {
    val profile = RouteProfile.from(PreviewRoute)
    val stats = HikeRouteStatistics.from(PreviewListing.distanceMeters, PreviewRoute)
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            CommunityTrailPreviewScreen(
                uiState = CommunityTrailPreviewUiState(
                    listingId = PreviewListing.id,
                    phase = CommunityPreviewPhase.LOADED,
                    listing = PreviewListing,
                    route = PreviewRoute,
                    profile = profile,
                    statistics = stats,
                    hasFilledElevation = true,
                    photos = PreviewPhotos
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
}

@PreviewTest
@Preview(name = "Community Photo Viewer Landscape Dark", showBackground = true, widthDp = 800, heightDp = 400)
@Composable
fun CommunityPhotoViewerLandscapePreview() {
    OpenHikesTheme(darkTheme = true, dynamicColor = false) {
        Surface {
            CommunityPhotoViewerScreen(
                uiState = CommunityPhotoViewerUiState(
                    photos = PreviewPhotos,
                    currentIndex = 0
                ),
                onSelectIndex = {},
                onStepPrevious = {},
                onStepNext = {},
                onShowOnMap = {},
                onShare = {},
                onTapSurface = {},
                onBack = {},
                onOpenUrl = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Commons Photo Detail Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun CommonsPhotoDetailLightPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            CommonsPhotoDetailScreen(
                uiState = CommonsPhotoDetailUiState(
                    photo = PreviewPhotos.first(),
                    placeName = "Almbachklamm, Marktschellenberg"
                ),
                onBack = {},
                onOpenViewer = {},
                onPlanTrailHere = {},
                onShowOnMap = {},
                onShare = {},
                onOpenUrl = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Commons Photo Group Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun CommonsPhotoGroupDarkPreview() {
    OpenHikesTheme(darkTheme = true, dynamicColor = false) {
        Surface {
            CommonsPhotoGroupScreen(
                group = CommonsAreaPhotoGroup(
                    id = "group:9001",
                    coordinate = PreviewPhotos.first().coordinate,
                    photos = PreviewPhotos
                ),
                onBack = {},
                onOpenPhoto = {}
            )
        }
    }
}
