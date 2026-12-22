package app.openhikes.feature.community

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.graphics.createBitmap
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
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailShape
import app.openhikes.core.model.TrailWaymark
import app.openhikes.core.model.WaymarkColor
import app.openhikes.core.ui.components.HikeLineLookup
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.awaitCancellation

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

/** Each listing's line as the session store fits it; the ridge was found by name only and has none. */
private val PreviewBrowseLines: HikeLineLookup<String> = run {
    val sketches = PreviewBrowseListings.mapNotNull { listing ->
        HikeLineSketch.fitRoute(listing.route)?.let { listing.id to it }
    }.toMap()
    HikeLineLookup { listingId -> sketches[listingId] }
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

/** A Commons photo credited to an institution, the longest kind of author line. */
private val PreviewLongCreditPhoto = CommonsTrailPhoto(
    id = "commons:9003",
    pageId = 9003,
    coordinate = GeoCoordinate(47.6750, 13.0240),
    capturedAtEpochMillis = 1_720_000_120_000L,
    thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/c/c3/Klause.jpg/960px-Klause.jpg",
    credit = CommonsPhotoCredit(
        author = "Bayerisches Landesamt für Denkmalpflege, Außenstelle Berchtesgaden",
        license = CommonsPhotoLicense(
            name = "CC BY-SA 3.0 DE",
            url = "https://creativecommons.org/licenses/by-sa/3.0/de/",
            sourceUrl = "https://commons.wikimedia.org/wiki/File:Klause.jpg"
        )
    ),
    distanceAlongRouteMeters = 2_600.0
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
                    listings = PreviewBrowseListings,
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
                    listings = PreviewBrowseListings,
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
@Preview(
    name = "Community Browse 200% Font Scale",
    showBackground = true,
    widthDp = 411,
    heightDp = 1100,
    fontScale = 2.0f
)
@Composable
fun CommunityBrowseLargeFontPreview() {
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        Surface {
            CommunityBrowseScreen(
                uiState = CommunityBrowseUiState(
                    phase = CommunityBrowsePhase.LOADED,
                    listings = PreviewBrowseListings,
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
@Preview(
    name = "Community Preview 200% Font Scale",
    showBackground = true,
    widthDp = 411,
    heightDp = 1100,
    fontScale = 2.0f
)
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
@Preview(name = "Community Photo Viewer Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun CommunityPhotoViewerPortraitPreview() {
    LoadedCommunityPhotoViewerPreview(currentIndex = 0)
}

@PreviewTest
@Preview(name = "Community Photo Viewer Landscape Dark", showBackground = true, widthDp = 800, heightDp = 400)
@Composable
fun CommunityPhotoViewerLandscapePreview() {
    LoadedCommunityPhotoViewerPreview(currentIndex = 1)
}

/** The viewer is black in both themes: the light one pins that it never takes the sheet's colors. */
@PreviewTest
@Preview(name = "Community Photo Viewer Light", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun CommunityPhotoViewerPortraitLightPreview() {
    LoadedCommunityPhotoViewerPreview(currentIndex = 0, darkTheme = false)
}

@PreviewTest
@Preview(name = "Community Photo Viewer Landscape Light", showBackground = true, widthDp = 800, heightDp = 400)
@Composable
fun CommunityPhotoViewerLandscapeLightPreview() {
    LoadedCommunityPhotoViewerPreview(currentIndex = 1, darkTheme = false)
}

/** At 200% a long author's credit wraps and the license link moves under it. */
@PreviewTest
@Preview(
    name = "Community Photo Viewer 200% Font Scale",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun CommunityPhotoViewerLargeFontPreview() {
    LoadedCommunityPhotoViewerPreview(
        currentIndex = PreviewPhotos.size,
        photos = PreviewPhotos + PreviewLongCreditPhoto
    )
}

/** A tap on the photo clears both bars away, leaving the photo alone on black. */
@PreviewTest
@Preview(name = "Community Photo Viewer Bars Hidden Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun CommunityPhotoViewerBarsHiddenPreview() {
    LoadedCommunityPhotoViewerPreview(currentIndex = 0, barsInitiallyVisible = false)
}

/** A photo whose downloaded copy cannot be read says so in its place; its credit stays. */
@PreviewTest
@Preview(name = "Community Photo Viewer Unavailable Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun CommunityPhotoViewerUnavailablePreview() {
    LoadedCommunityPhotoViewerPreview(currentIndex = 1, decodedPhotoIds = setOf(PreviewPhotos.first().id))
}

/** The second photo's picture is still being read from disk: a spinner, never the notice. */
@PreviewTest
@Preview(name = "Community Photo Viewer Loading Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun CommunityPhotoViewerLoadingPreview() {
    LoadedCommunityPhotoViewerPreview(
        currentIndex = 1,
        decodedPhotoIds = setOf(PreviewPhotos.first().id),
        loadPhoto = { awaitCancellation() }
    )
}

/** The trail's photos are gone from the session, so the viewer has none to show. */
@PreviewTest
@Preview(name = "Community Photo Viewer Empty Dark", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun CommunityPhotoViewerEmptyPreview() {
    LoadedCommunityPhotoViewerPreview(currentIndex = 0, photos = emptyList())
}

/**
 * [decodedPhotoIds] are the photos whose picture is ready; any other is read with [loadPhoto], which
 * by default finds nothing, so the page shows the viewer's notice.
 */
@Composable
private fun LoadedCommunityPhotoViewerPreview(
    currentIndex: Int,
    darkTheme: Boolean = true,
    photos: List<CommonsTrailPhoto> = PreviewPhotos,
    decodedPhotoIds: Set<String> = photos.map { it.id }.toSet(),
    barsInitiallyVisible: Boolean = true,
    loadPhoto: suspend (CommonsTrailPhoto) -> ImageBitmap? = { null }
) {
    val picture = remember { previewGorgePicture() }
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            CommunityPhotoViewerScreen(
                uiState = CommunityPhotoViewerUiState(photos = photos, currentIndex = currentIndex),
                onSelectPhoto = {},
                onShowOnMap = {},
                onShare = {},
                onBack = {},
                onOpenUrl = {},
                decodedPhotos = photos.filter { it.id in decodedPhotoIds }.associate { it.id to picture },
                barsInitiallyVisible = barsInitiallyVisible,
                loadPhoto = loadPhoto
            )
        }
    }
}

/**
 * A gorge under a summit, drawn opaque in level-edged bands only, so the golden renders the same
 * on every machine.
 */
private fun previewGorgePicture(): ImageBitmap {
    val bitmap = createBitmap(800, 1000, Bitmap.Config.RGB_565)
    val canvas = Canvas(bitmap)
    val paint = Paint()
    fun band(color: Long, left: Int, top: Int, right: Int, bottom: Int) {
        paint.color = color.toInt()
        canvas.drawRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), paint)
    }
    band(0xFFA9D3EE, 0, 0, 800, 1000)
    band(0xFFF2F4F6, 340, 120, 460, 200)
    band(0xFF7D8D9E, 260, 200, 540, 320)
    band(0xFF5E4B3C, 0, 260, 240, 1000)
    band(0xFF6E5A48, 560, 220, 800, 1000)
    band(0xFF4C7A3A, 240, 640, 560, 820)
    band(0xFF2F7FA0, 240, 820, 560, 1000)
    return bitmap.asImageBitmap()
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
