package app.openhikes.feature.walks

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationChartCoverage
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.climb
import com.android.tools.screenshot.PreviewTest
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@PreviewTest
@Preview(name = "Walk Summary Half Walk", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkSummaryLightPreview() {
    WalkSummaryPreviewHost(darkTheme = false, uiState = sampleWalkState(HALF_WALK))
}

@PreviewTest
@Preview(name = "Walk Summary Full Walk Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkSummaryDarkPreview() {
    WalkSummaryPreviewHost(darkTheme = true, uiState = sampleWalkState(FULL_WALK))
}

@PreviewTest
@Preview(name = "Walk Summary No Heights", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkSummaryNoHeightsPreview() {
    WalkSummaryPreviewHost(
        darkTheme = false,
        uiState = sampleWalkState(HALF_WALK).copy(graph = WalkSummaryGraph.Bar, trailAscentMeters = null)
    )
}

@PreviewTest
@Preview(name = "Walk Summary Route Changed", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkSummaryRouteChangedPreview() {
    val state = sampleWalkState(HALF_WALK)
    val profile = (state.graph as WalkSummaryGraph.Profile).profile
    WalkSummaryPreviewHost(
        darkTheme = false,
        uiState = state.copy(
            graph = WalkSummaryGraph.Profile(profile, ElevationChartCoverage(emptyList())),
            figures = WalkShareFigures.from(checkNotNull(state.walk), title = "", profile = null),
            trailAscentMeters = null,
            isRouteChanged = true,
            canShowOnMap = false
        ),
        scrubFraction = 0.0
    )
}

@PreviewTest
@Preview(
    name = "Walk Summary Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun WalkSummaryLargeFontPreview() {
    WalkSummaryPreviewHost(darkTheme = false, uiState = sampleWalkState(HALF_WALK))
}

@Composable
private fun WalkSummaryPreviewHost(darkTheme: Boolean, uiState: WalkSummaryUiState, scrubFraction: Double? = null) {
    val walk = checkNotNull(uiState.walk)
    val scrubMeters = scrubFraction?.let { it * walk.routeDistanceMeters } ?: walk.furthestDistanceMeters
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            WalkSummaryScreen(
                uiState = uiState,
                onBack = {},
                onShowOnMap = {},
                scrubDistanceProvider = { scrubMeters },
                zoneId = ZoneId.of("UTC")
            )
        }
    }
}

private const val HALF_WALK = 0.5
private const val FULL_WALK = 1.0

/**
 * A walk over the first [fraction] of a lake loop with heights, as the summary shows it once the
 * walk and its trail have loaded.
 */
private fun sampleWalkState(fraction: Double): WalkSummaryUiState {
    val profile = RouteProfile.from(sampleLoop())
    val length = profile.totalDistanceMeters
    val covered = length * fraction
    val walk = HikeWalk(
        id = "preview-walk",
        hikeId = HikeId("preview-thumsee"),
        startedAtEpochMillis = 1_767_268_800_000L,
        endedAtEpochMillis = 1_767_268_800_000L + (5_400_000L * fraction).toLong(),
        distanceMeters = covered,
        durationSeconds = 5_400.0 * fraction,
        coveredIntervals = listOf(0.0, covered),
        furthestDistanceMeters = covered,
        routeDistanceMeters = length,
        endReason = if (fraction >= 1.0) TrailWalkEndReason.REACHED_END else TrailWalkEndReason.ENDED
    )
    return WalkSummaryUiState(
        hikeId = walk.hikeId,
        walkId = walk.id,
        hikeTitle = "Thumsee Loop",
        walk = walk,
        graph = WalkSummaryGraph.Profile(profile, ElevationChartCoverage(walk.coverage.ranges)),
        figures = WalkShareFigures.from(walk, title = "", profile = profile),
        trailAscentMeters = profile.climb(0.0, length)?.gainMeters,
        distanceUnit = DistanceUnit.METRIC,
        canShowOnMap = true,
        canShare = true,
        hasHike = true,
        isLoaded = true
    )
}

/** A loop of about five kilometers around a lake, climbing twice. */
private fun sampleLoop(): List<RouteCoordinate> = (0..LOOP_POINTS).map { index ->
    val angle = 2.0 * PI * index / LOOP_POINTS
    RouteCoordinate(
        latitude = 47.7200 + 0.0075 * sin(angle),
        longitude = 12.8300 + 0.0110 * cos(angle),
        elevationMeters = 560.0 + 45.0 * sin(2.0 * angle) + 18.0 * sin(5.0 * angle)
    )
}

private const val LOOP_POINTS = 48
