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
import app.openhikes.core.model.CommunityPublication
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.SharedPhotoAuthor
import app.openhikes.core.model.TrailShape
import app.openhikes.core.model.TrailWaymark
import app.openhikes.core.model.WaymarkColor
import app.openhikes.core.ui.components.HikeLineLookup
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

/** A published hike walked in two stages: the second begins at a break, never joined to the first. */
private val PreviewTwoStageRoute = listOf(
    RouteCoordinate(47.6300, 12.9900),
    RouteCoordinate(47.6360, 12.9960),
    RouteCoordinate(47.6340, 13.0040),
    RouteCoordinate(47.6400, 13.0110),
    RouteCoordinate(47.6420, 13.0160, boundary = RouteBoundary.PAUSED),
    RouteCoordinate(47.6480, 13.0190),
    RouteCoordinate(47.6530, 13.0280)
)

private val PreviewTwoStageListing = CommunityListing(
    id = "community:two-stage",
    origin = CommunityOrigin.COMMUNITY,
    title = "Untersberg in Two Days",
    distanceMeters = 5_900.0,
    trailhead = PreviewTwoStageRoute.first().coordinate,
    route = PreviewTwoStageRoute
)

private val PreviewBrowseListings = listOf(PreviewListing, PreviewTwoStageListing, PreviewSecondListing)

private val PreviewSunriseRoute = listOf(
    RouteCoordinate(47.6380, 12.9840, elevationMeters = 610.0),
    RouteCoordinate(47.6420, 12.9880, elevationMeters = 720.0),
    RouteCoordinate(47.6450, 12.9930, elevationMeters = 860.0),
    RouteCoordinate(47.6490, 12.9990, elevationMeters = 1_010.0)
)

/** A hike another hiker shared and a person published; walked on a day noon UTC keeps the same anywhere. */
private val PreviewSunriseListing = CommunityListing(
    id = "community:sunrise",
    origin = CommunityOrigin.COMMUNITY,
    title = "Sunrise on the Untersberg",
    distanceMeters = 1_700.0,
    trailhead = PreviewSunriseRoute.first().coordinate,
    route = PreviewSunriseRoute,
    notes = "Left at four to reach the ridge for sunrise.",
    publication = CommunityPublication(
        submissionId = "submission-sunrise",
        authorId = "_author-anna",
        authorName = "Anna",
        hikeDateEpochMillis = 1_720_008_000_000L,
        photoCount = 2
    )
)

/**
 * The browse list as the merge hands it over: published hikes take their places in the page first,
 * curated trails fill the rest, and the list runs nearest first, so here, nearer, the published lead.
 */
private val PreviewPublishedBrowseListings = listOf(
    PreviewSunriseListing,
    PreviewTwoStageListing.copy(
        publication = CommunityPublication(
            submissionId = "submission-two-stage",
            authorId = "_author-jonas",
            authorName = "Jonas"
        )
    ),
    PreviewListing,
    PreviewSecondListing
)

/** Each listing's line as the session store fits it; the ridge was found by name only and has none. */
private val PreviewBrowseLines: HikeLineLookup<String> = run {
    val sketches = (PreviewBrowseListings + PreviewSunriseListing).mapNotNull { listing ->
        HikeLineSketch.fitRoute(listing.route)?.let { listing.id to it }
    }.toMap()
    HikeLineLookup { listingId -> sketches[listingId] }
}

/**
 * Photos the hiker shared with the hike: theirs, with no license. The first is still decoding; the
 * second came with no pin and did not download, so it stays in its place marked as missing.
 */
private val PreviewSharedPhotos = List(2) { index ->
    CommonsTrailPhoto(
        id = "community:sunrise:$index",
        pageId = 0,
        coordinate = PreviewSunriseRoute[index + 1].coordinate,
        capturedAtEpochMillis = 1_720_008_000_000L + index * 60_000L,
        thumbnailUrl = "",
        credit = CommonsPhotoCredit(author = "Anna", license = CommonsPhotoLicense(name = "", url = "", sourceUrl = "")),
        localFilePath = if (index == 0) "staged/sunrise-0.jpeg" else null,
        sharedBy = SharedPhotoAuthor(
            authorId = "_author-anna",
            name = "Anna",
            listingId = PreviewSunriseListing.id,
            hasLocation = index == 0
        )
    )
}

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
                    listings = PreviewPublishedBrowseListings,
                    importedHikesByListingId = mapOf(PreviewSecondListing.id to HikeId("saved-1")),
                    areaName = "Berchtesgaden",
                    distanceUnit = DistanceUnit.METRIC
                ),
                searchQuery = "",
                onSelectListing = {},
                onOpenActiveHike = {},
                onRetry = {},
                lines = PreviewBrowseLines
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
                    listings = PreviewPublishedBrowseListings,
                    areaName = "Berchtesgaden",
                    distanceUnit = DistanceUnit.METRIC
                ),
                searchQuery = "",
                onSelectListing = {},
                onOpenActiveHike = {},
                onRetry = {},
                lines = PreviewBrowseLines
            )
        }
    }
}

@PreviewTest
@Preview(name = "Community Browse 200% Font Scale", showBackground = true, widthDp = 411, heightDp = 1100, fontScale = 2.0f)
@Composable
fun CommunityBrowseLargeFontPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            CommunityBrowseScreen(
                uiState = CommunityBrowseUiState(
                    phase = CommunityBrowsePhase.LOADED,
                    listings = PreviewPublishedBrowseListings,
                    importedHikesByListingId = mapOf(PreviewSecondListing.id to HikeId("saved-1")),
                    areaName = "Berchtesgaden",
                    distanceUnit = DistanceUnit.METRIC
                ),
                searchQuery = "",
                onSelectListing = {},
                onOpenActiveHike = {},
                onRetry = {},
                lines = PreviewBrowseLines
            )
        }
    }
}

/** Reorder mode at 200% font scale: the longest titles beside Move up and Move down. */
@PreviewTest
@Preview(
    name = "Community Browse Reordering 200% Font Scale",
    showBackground = true,
    widthDp = 411,
    heightDp = 1100,
    fontScale = 2.0f
)
@Composable
fun CommunityBrowseReorderingLargeFontPreview() {
    CommunityBrowseReorderingContent()
}

/** Reorder mode in the docked side panel an 800 × 400 dp landscape phone gives the list. */
@PreviewTest
@Preview(name = "Community Browse Reordering Side Panel", showBackground = true, widthDp = 336, heightDp = 376)
@Composable
fun CommunityBrowseReorderingSidePanelPreview() {
    CommunityBrowseReorderingContent()
}

@Composable
private fun CommunityBrowseReorderingContent() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            CommunityBrowseScreen(
                uiState = CommunityBrowseUiState(
                    phase = CommunityBrowsePhase.LOADED,
                    listings = PreviewBrowseListings,
                    importedHikesByListingId = mapOf(PreviewSecondListing.id to HikeId("saved-1")),
                    areaName = "Berchtesgaden",
                    distanceUnit = DistanceUnit.METRIC,
                    isReordering = true
                ),
                searchQuery = "",
                onSelectListing = {},
                onOpenActiveHike = {},
                onRetry = {},
                lines = PreviewBrowseLines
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

/** A published hike: who shared it and when, their photos, and Report and Block in the More menu. */
@PreviewTest
@Preview(name = "Community Published Preview Light", showBackground = true, widthDp = 411, heightDp = 960)
@Composable
fun CommunityPublishedTrailPreviewLightPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            CommunityTrailPreviewScreen(
                uiState = CommunityTrailPreviewUiState(
                    listingId = PreviewSunriseListing.id,
                    phase = CommunityPreviewPhase.LOADED,
                    listing = PreviewSunriseListing,
                    route = PreviewSunriseRoute,
                    profile = RouteProfile.from(PreviewSunriseRoute),
                    statistics = HikeRouteStatistics.from(PreviewSunriseListing.distanceMeters, PreviewSunriseRoute),
                    photos = PreviewSharedPhotos
                ),
                scrubDistanceProvider = { 0.0 },
                onBack = {},
                onRetry = {},
                onScrubDistance = {},
                onImport = {},
                onRetryFailedPhotos = {},
                onOpenPhoto = {},
                onOpenUrl = {},
                onReport = {},
                onBlock = {}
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
