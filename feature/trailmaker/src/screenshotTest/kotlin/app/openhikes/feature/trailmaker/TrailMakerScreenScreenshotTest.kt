package app.openhikes.feature.trailmaker

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteElevationSummary
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailStopPlacementHint
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailTravelMode
import com.android.tools.screenshot.PreviewTest

private fun emptyPreviewRows(): List<TrailStopRowItem> = listOf(
    TrailStopRowItem(
        slotId = "open-start",
        position = 0,
        isOpen = true,
        waypointId = null,
        role = TrailStopRole.Start,
        name = "",
        distanceMeters = 0.0,
        arrivingSnap = null,
        pointNumber = null,
        canMoveUp = false,
        canMoveDown = false
    ),
    TrailStopRowItem(
        slotId = "open-end",
        position = 1,
        isOpen = true,
        waypointId = null,
        role = TrailStopRole.End,
        name = "",
        distanceMeters = 0.0,
        arrivingSnap = null,
        pointNumber = null,
        canMoveUp = false,
        canMoveDown = false
    )
)

private fun filledPreviewRows(secondSnap: TrailLegSnap = TrailLegSnap.Snapped): List<TrailStopRowItem> = listOf(
    TrailStopRowItem(
        slotId = "wp-1",
        position = 0,
        isOpen = false,
        waypointId = "wp-1",
        role = TrailStopRole.Start,
        name = "Thumsee Trailhead",
        distanceMeters = 0.0,
        arrivingSnap = null,
        pointNumber = 1,
        canMoveUp = false,
        canMoveDown = true
    ),
    TrailStopRowItem(
        slotId = "wp-2",
        position = 1,
        isOpen = false,
        waypointId = "wp-2",
        role = TrailStopRole.Stop(1),
        name = "Antoniberg Saddle",
        distanceMeters = 2_650.0,
        arrivingSnap = TrailLegSnap.Snapped,
        pointNumber = 2,
        canMoveUp = true,
        canMoveDown = true
    ),
    TrailStopRowItem(
        slotId = "wp-3",
        position = 2,
        isOpen = false,
        waypointId = "wp-3",
        role = TrailStopRole.End,
        name = "Kaitl",
        distanceMeters = 5_420.0,
        arrivingSnap = secondSnap,
        pointNumber = 3,
        canMoveUp = true,
        canMoveDown = false
    )
)

/**
 * Stops named from the map's own data and measured: the start by the path it is on, the unnamed pass
 * along the way by its height, and the destination by the hut beside it.
 */
private fun measuredPreviewRows(): List<TrailStopRowItem> = filledPreviewRows().let { rows ->
    listOf(
        rows[0].copy(name = "Thumsee Shore Path", heightMeters = 612.0),
        rows[1].copy(name = "", heightMeters = 1_420.0),
        rows[2].copy(name = "Lakeshore Hut", heightMeters = 880.0)
    )
}

private fun measuredStopsState(): TrailMakerUiState = TrailMakerUiState(
    travelMode = TrailTravelMode.HIKING,
    rows = measuredPreviewRows(),
    distanceMeters = 5_420.0,
    travelTimeSeconds = 4_878.0,
    canBeSaved = true,
    isEmpty = false,
    canSnapToPaths = true,
    snapsToPaths = true
)

@PreviewTest
@Preview(name = "Trail Maker Light Named And Measured Stops", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun TrailMakerLightMeasuredStopsPreview() {
    TrailMakerPreviewHost(darkTheme = false, uiState = measuredStopsState())
}

@PreviewTest
@Preview(
    name = "Trail Maker Dark Named And Measured Stops 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun TrailMakerDarkMeasuredStopsLargeFontPreview() {
    TrailMakerPreviewHost(darkTheme = true, uiState = measuredStopsState())
}

@PreviewTest
@Preview(name = "Trail Maker Light Empty", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun TrailMakerLightEmptyPreview() {
    TrailMakerPreviewHost(
        darkTheme = false,
        uiState = TrailMakerUiState(
            rows = emptyPreviewRows(),
            canBeSaved = false,
            isEmpty = true,
            canSnapToPaths = true,
            snapsToPaths = true
        )
    )
}

@PreviewTest
@Preview(name = "Trail Maker Drawing", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun TrailMakerDrawingPreview() {
    TrailMakerPreviewHost(
        darkTheme = false,
        uiState = TrailMakerUiState(
            drawing = true,
            rows = emptyPreviewRows(),
            canBeSaved = false,
            isEmpty = true,
            canSnapToPaths = true,
            snapsToPaths = true
        )
    )
}

@PreviewTest
@Preview(name = "Trail Maker Light Stops Follow Paths", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun TrailMakerLightStopsPreview() {
    TrailMakerPreviewHost(
        darkTheme = false,
        uiState = TrailMakerUiState(
            travelMode = TrailTravelMode.HIKING,
            rows = filledPreviewRows(),
            distanceMeters = 5_420.0,
            travelTimeSeconds = 4_878.0,
            canBeSaved = true,
            isEmpty = false,
            canSnapToPaths = true,
            snapsToPaths = true
        )
    )
}

@PreviewTest
@Preview(name = "Trail Maker Light Loop Straight Way Back", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun TrailMakerLightLoopPreview() {
    val straight = TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)
    TrailMakerPreviewHost(
        darkTheme = false,
        uiState = TrailMakerUiState(
            travelMode = TrailTravelMode.HIKING,
            rows = filledPreviewRows().map { row ->
                if (row.role == TrailStopRole.End) row.copy(role = TrailStopRole.Stop(2)) else row
            },
            returnRow = TrailReturnRowState(isClosed = true, loopDistanceMeters = 8_310.0, wayBackSnap = straight),
            distanceMeters = 8_310.0,
            travelTimeSeconds = 7_479.0,
            canBeSaved = true,
            isEmpty = false,
            canSnapToPaths = true,
            snapsToPaths = true,
            worstLegSnap = straight
        )
    )
}

@PreviewTest
@Preview(name = "Trail Maker Dark Offline Notice", showBackground = true, widthDp = 411, heightDp = 760)
@Composable
fun TrailMakerDarkOfflineNoticePreview() {
    val offline = TrailLegSnap.Refused(TrailLegOutage.OFFLINE)
    TrailMakerPreviewHost(
        darkTheme = true,
        uiState = TrailMakerUiState(
            travelMode = TrailTravelMode.HIKING,
            rows = filledPreviewRows(secondSnap = offline),
            distanceMeters = 5_420.0,
            travelTimeSeconds = 4_878.0,
            canBeSaved = true,
            isEmpty = false,
            canSnapToPaths = true,
            snapsToPaths = true,
            hasRetryableLegs = true,
            worstLegSnap = offline
        )
    )
}

@PreviewTest
@Preview(name = "Trail Maker Side Panel", showBackground = true, widthDp = 340, heightDp = 640)
@Composable
fun TrailMakerSidePanelPreview() {
    TrailMakerPreviewHost(
        darkTheme = false,
        uiState = TrailMakerUiState(
            travelMode = TrailTravelMode.HIKING,
            rows = filledPreviewRows(),
            distanceMeters = 5_420.0,
            travelTimeSeconds = 4_878.0,
            canBeSaved = true,
            isEmpty = false,
            canSnapToPaths = true,
            snapsToPaths = true
        )
    )
}

@PreviewTest
@Preview(
    name = "Trail Maker Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun TrailMakerLargeFontPreview() {
    TrailMakerPreviewHost(
        darkTheme = false,
        uiState = TrailMakerUiState(
            travelMode = TrailTravelMode.HIKING,
            rows = filledPreviewRows(),
            distanceMeters = 5_420.0,
            travelTimeSeconds = 4_878.0,
            canBeSaved = true,
            isEmpty = false,
            canSnapToPaths = true,
            snapsToPaths = true
        )
    )
}

@PreviewTest
@Preview(name = "Trail Maker Light Measured Elevation", showBackground = true, widthDp = 411, heightDp = 820)
@Composable
fun TrailMakerLightMeasuredElevationPreview() {
    TrailMakerPreviewHost(
        darkTheme = false,
        uiState = TrailMakerUiState(
            travelMode = TrailTravelMode.HIKING,
            rows = filledPreviewRows(),
            distanceMeters = 5_420.0,
            travelTimeSeconds = 5_880.0,
            elevationSummary = RouteElevationSummary(
                gainMeters = 412.0,
                lossMeters = 185.0,
                highMeters = 1_120.0,
                lowMeters = 708.0
            ),
            canBeSaved = true,
            isEmpty = false,
            canSnapToPaths = true,
            snapsToPaths = true,
            routeColoring = RouteColoring.ELEVATION,
            showsColoringSection = true,
            isElevationColoringAvailable = true
        )
    )
}

@PreviewTest
@Preview(name = "Trail Maker Dark Measured Elevation", showBackground = true, widthDp = 411, heightDp = 820)
@Composable
fun TrailMakerDarkMeasuredElevationPreview() {
    TrailMakerPreviewHost(
        darkTheme = true,
        uiState = TrailMakerUiState(
            travelMode = TrailTravelMode.HIKING,
            rows = filledPreviewRows(),
            distanceMeters = 5_420.0,
            travelTimeSeconds = 5_880.0,
            elevationSummary = RouteElevationSummary(
                gainMeters = 412.0,
                lossMeters = 185.0,
                highMeters = 1_120.0,
                lowMeters = 708.0
            ),
            canBeSaved = true,
            isEmpty = false,
            canSnapToPaths = true,
            snapsToPaths = true,
            routeColoring = RouteColoring.ELEVATION,
            showsColoringSection = true,
            isElevationColoringAvailable = true
        )
    )
}

@Composable
private fun TrailMakerPreviewHost(darkTheme: Boolean, uiState: TrailMakerUiState) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            TrailMakerScreen(
                uiState = uiState,
                onBack = {},
                onCloseRequested = {},
                onDiscardTrail = {},
                onKeepForLater = {},
                onConfirmSave = {},
                onRetryClose = {},
                onSharePlace = { _, _ -> },
                onAction = {}
            )
        }
    }
}

private fun foundPlacesState(notice: TrailPlaceSearchNotice?): TrailMakerPlacesState = TrailMakerPlacesState(
    isAvailable = true,
    shownSymbols = setOf(TrailPlaceSymbol.SHELTER, TrailPlaceSymbol.WATER, TrailPlaceSymbol.SUMMIT),
    canSearchArea = true,
    notice = notice,
    rows = listOf(
        TrailFoundPlaceRow(id = "hut", name = "Lakeshore Hut", symbol = TrailPlaceSymbol.SHELTER, isOnTheLine = true),
        TrailFoundPlaceRow(id = "spring", name = "", symbol = TrailPlaceSymbol.WATER, isOnTheLine = false),
        TrailFoundPlaceRow(id = "summit", name = "Thumsee Kopf", symbol = TrailPlaceSymbol.SUMMIT, isOnTheLine = false)
    ),
    photosAvailable = true,
    photosShown = true,
    photoRows = listOf(
        TrailFoundPhotoRow(
            groupId = "commons-91001",
            coverPhotoId = "commons-91001",
            coverFilePath = null,
            count = 1,
            capturedAtEpochMillis = PREVIEW_CAPTURED_AT,
            isOnTheLine = true
        ),
        TrailFoundPhotoRow(
            groupId = "commons-91100",
            coverPhotoId = "commons-91100",
            coverFilePath = null,
            count = 3,
            capturedAtEpochMillis = PREVIEW_CAPTURED_AT,
            isOnTheLine = false
        )
    )
)

@Composable
private fun TrailMakerPlacesPreviewHost(darkTheme: Boolean, places: TrailMakerPlacesState) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            LazyColumn {
                trailMakerPlacesItems(TrailMakerUiState(places = places), endSpacing = 0.dp, onAction = {})
            }
        }
    }
}

@PreviewTest
@Preview(name = "Trail Maker Light Found Places", showBackground = true, widthDp = 411)
@Composable
fun TrailMakerLightFoundPlacesPreview() {
    TrailMakerPlacesPreviewHost(darkTheme = false, places = foundPlacesState(notice = null))
}

@PreviewTest
@Preview(
    name = "Trail Maker Dark Found Places Offline Large Font",
    showBackground = true,
    widthDp = 411,
    fontScale = 2.0f
)
@Composable
fun TrailMakerDarkFoundPlacesOfflineLargeFontPreview() {
    TrailMakerPlacesPreviewHost(darkTheme = true, places = foundPlacesState(notice = TrailPlaceSearchNotice.OFFLINE))
}

private fun searchedAreaState(places: TrailMakerPlacesState): TrailMakerUiState = TrailMakerUiState(
    travelMode = TrailTravelMode.HIKING,
    rows = filledPreviewRows(),
    distanceMeters = 5_420.0,
    travelTimeSeconds = 4_878.0,
    canBeSaved = true,
    isEmpty = false,
    canSnapToPaths = true,
    snapsToPaths = true,
    showsColoringSection = true,
    isElevationColoringAvailable = true,
    places = places
)

/** The found places' card between its neighbors: tall enough for the whole list. */
@PreviewTest
@Preview(name = "Trail Maker Light Found Places In The List", showBackground = true, widthDp = 411, heightDp = 1600)
@Composable
fun TrailMakerLightFoundPlacesInTheListPreview() {
    TrailMakerPreviewHost(darkTheme = false, uiState = searchedAreaState(foundPlacesState(notice = null)))
}

/** The same card with nothing found, closed under its chips. */
@PreviewTest
@Preview(name = "Trail Maker Dark Nothing Found In The List", showBackground = true, widthDp = 411, heightDp = 1300)
@Composable
fun TrailMakerDarkNothingFoundInTheListPreview() {
    val nothingFound = foundPlacesState(notice = TrailPlaceSearchNotice.NOTHING_HERE)
        .copy(rows = emptyList(), photoRows = emptyList())
    TrailMakerPreviewHost(darkTheme = true, uiState = searchedAreaState(nothingFound))
}

/** Noon UTC, so the date reads the same in every time zone a golden is recorded in. */
private const val PREVIEW_CAPTURED_AT = 1_717_243_200_000L

private fun photoCardState(): TrailPlaceCardState = TrailPlaceCardState(
    isDroppedPin = false,
    waypointId = null,
    role = null,
    title = "",
    offersClosingLoop = false,
    placementHint = TrailStopPlacementHint.Between(fromRole = TrailStopRole.Start, toRole = TrailStopRole.End),
    nameForStop = "",
    distanceAlongRouteMeters = null,
    coordinate = GeoCoordinate(47.7175, 12.828),
    address = "Thumseestraße, Bad Reichenhall",
    preferredLegEnds = null,
    photo = TrailPlaceCardPhoto(
        photoId = "commons-91101",
        filePath = null,
        capturedAtEpochMillis = PREVIEW_CAPTURED_AT,
        credit = CommonsPhotoCredit(
            author = "Clara Berg",
            license = CommonsPhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Thumsee_shore.jpg"
            )
        ),
        position = 2,
        count = 3,
        previousPhotoId = "commons-91100",
        nextPhotoId = "commons-91102"
    )
)

@Composable
private fun TrailPhotoCardPreviewHost(darkTheme: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            TrailPlaceCardContent(
                card = photoCardState(),
                distanceUnit = DistanceUnit.METRIC,
                onShare = { _, _ -> },
                onAction = {}
            )
        }
    }
}

@PreviewTest
@Preview(name = "Trail Maker Light Photo Card", showBackground = true, widthDp = 360)
@Composable
fun TrailMakerLightPhotoCardPreview() {
    TrailPhotoCardPreviewHost(darkTheme = false)
}

@PreviewTest
@Preview(name = "Trail Maker Dark Photo Card Large Font", showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
fun TrailMakerDarkPhotoCardLargeFontPreview() {
    TrailPhotoCardPreviewHost(darkTheme = true)
}
