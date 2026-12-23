package app.openhikes.feature.hikes

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteAssembly
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteIndexRange
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteShape
import com.android.tools.screenshot.PreviewTest
import java.time.ZoneId

@PreviewTest
@Preview(name = "Hike Detail Check Route Light", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun HikeDetailCheckRouteLightPreview() {
    HikeDetailCheckRouteHost(darkTheme = false)
}

@PreviewTest
@Preview(name = "Hike Detail Check Route Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun HikeDetailCheckRouteDarkPreview() {
    HikeDetailCheckRouteHost(darkTheme = true)
}

private val previewRoute = listOf(
    RouteCoordinate(47.7176, 12.8257, elevationMeters = 532.0, timestampEpochMillis = 1_767_268_800_000L),
    RouteCoordinate(47.7195, 12.8290, elevationMeters = 568.0, timestampEpochMillis = 1_767_269_700_000L),
    RouteCoordinate(47.7215, 12.8330, elevationMeters = 612.0, timestampEpochMillis = 1_767_270_600_000L),
    RouteCoordinate(47.7200, 12.8365, elevationMeters = 584.0, timestampEpochMillis = 1_767_271_500_000L),
    RouteCoordinate(47.7178, 12.8300, elevationMeters = 534.0, timestampEpochMillis = 1_767_272_400_000L)
)

private val previewRouteEdit = RouteEdit(
    assembly = RouteAssembly(
        pieces = listOf(RouteAssembly.Piece.Check(0), RouteAssembly.Piece.Check(1)),
        checks = listOf(
            RouteCheck(
                id = 0,
                kind = RouteCheck.Kind.SNAPPED,
                savedChoice = RouteCheck.Choice.Matched,
                savedRange = RouteIndexRange(0, 2),
                rawRange = RouteIndexRange(0, 2),
                trailName = "Thumsee Ridge Path"
            ),
            RouteCheck(
                id = 1,
                kind = RouteCheck.Kind.GAP,
                savedChoice = RouteCheck.Choice.Matched,
                savedRange = RouteIndexRange(2, 4),
                rawRange = RouteIndexRange(2, 4),
                unobservedSeconds = 360.0,
                isBridged = true
            )
        )
    ),
    notOnFoot = RouteEdit.NotOnFoot(trailingMeters = 1_200.0, isChecked = false)
)

@Composable
private fun HikeDetailCheckRouteHost(darkTheme: Boolean) {
    val distance = RouteGeometry.routeLengthMeters(previewRoute)
    val hike = Hike(
        id = HikeId("preview-check-route"),
        title = "Thumsee Ridge Path – Jun 15",
        distanceMeters = distance,
        durationSeconds = 3_600.0,
        dateEpochMillis = 1_767_268_800_000L,
        route = previewRoute,
        routeEdit = previewRouteEdit
    )
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        PreviewSheetSurface(hike.id, inSidePanel = false) { mapActions ->
            HikeDetailScreen(
                mapActions = mapActions,
                uiState = HikeDetailUiState(
                    hikeId = hike.id,
                    hike = hike,
                    shape = RouteShape.of(previewRoute),
                    profile = RouteProfile.from(previewRoute),
                    statistics = HikeRouteStatistics.from(distance, previewRoute),
                    distanceUnit = DistanceUnit.METRIC,
                    isLoaded = true
                ),
                scrubDistanceProvider = { distance * 0.4 },
                onScrubDistance = {},
                onBack = {},
                onZoomToRoute = {},
                onShareAction = {},
                onOpenRouteStyle = {},
                onStartRename = {},
                onTitleDraftChange = {},
                onCommitRename = {},
                onCancelRename = {},
                onRequestDelete = {},
                onConfirmDelete = {},
                onCancelDelete = {},
                zoneId = ZoneId.of("UTC"),
                is24Hour = false
            )
        }
    }
}
