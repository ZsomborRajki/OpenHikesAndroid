package app.openhikes.feature.hikes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationChartShade
import app.openhikes.core.model.ElevationChartShading
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteShade
import app.openhikes.core.model.RouteShape
import app.openhikes.core.ui.components.SheetContextActionRow
import app.openhikes.core.ui.navigation.HikeDetailMapActions
import com.android.tools.screenshot.PreviewTest
import java.time.ZoneId

@PreviewTest
@Preview(name = "Hike Detail Light", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun HikeDetailLightPreview() {
    HikeDetailPreviewSurface(darkTheme = false)
}

@PreviewTest
@Preview(name = "Hike Detail Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun HikeDetailDarkPreview() {
    HikeDetailPreviewSurface(darkTheme = true)
}

@PreviewTest
@Preview(
    name = "Hike Detail Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun HikeDetailLargeFontPreview() {
    HikeDetailPreviewSurface(darkTheme = false)
}

// A long hike name stays whole: the header's actions move under it at 200%, and at normal size too
// once two lines beside them are not enough.
@PreviewTest
@Preview(name = "Hike Detail Long Name", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun HikeDetailLongNamePreview() {
    HikeDetailPreviewSurface(darkTheme = false, title = LONG_HIKE_NAME)
}

@PreviewTest
@Preview(
    name = "Hike Detail Long Name Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
    fontScale = 2.0f
)
@Composable
fun HikeDetailLongNameLargeFontPreview() {
    HikeDetailPreviewSurface(darkTheme = false, title = LONG_HIKE_NAME)
}

// A landscape phone docks the sheet in a side panel beside the map. At 200% a long name ends after
// one line there, so the header leaves the hike's own list most of the panel.
@PreviewTest
@Preview(
    name = "Hike Detail Long Name Side Panel Large Font 200%",
    showBackground = true,
    widthDp = 800,
    heightDp = 400,
    fontScale = 2.0f
)
@Composable
fun HikeDetailLongNameSidePanelLargeFontPreview() {
    HikeDetailPreviewSurface(darkTheme = false, title = LONG_HIKE_NAME, inSidePanel = true)
}

// A compact phone in the languages whose action labels run longest: they wrap instead of being cut.
@PreviewTest
@Preview(name = "Hike Detail Compact French", showBackground = true, widthDp = 393, heightDp = 851, locale = "fr")
@Composable
fun HikeDetailCompactFrenchPreview() {
    HikeDetailPreviewSurface(darkTheme = false)
}

@PreviewTest
@Preview(name = "Hike Detail Compact Greek", showBackground = true, widthDp = 393, heightDp = 851, locale = "el")
@Composable
fun HikeDetailCompactGreekPreview() {
    HikeDetailPreviewSurface(darkTheme = false)
}

@PreviewTest
@Preview(name = "Hike Detail Compact Russian", showBackground = true, widthDp = 393, heightDp = 851, locale = "ru")
@Composable
fun HikeDetailCompactRussianPreview() {
    HikeDetailPreviewSurface(darkTheme = false)
}

// *Color By* on: the chart is in the colors the map draws the line in, which run from a pale yellow to
// near-black, and in the hike's own along the stretch the map could not measure.
@PreviewTest
@Preview(name = "Hike Detail Colored Chart Light", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun HikeDetailColoredChartLightPreview() {
    HikeDetailPreviewSurface(darkTheme = false, chartShadeShares = EveryShadeThenAGap)
}

@PreviewTest
@Preview(name = "Hike Detail Colored Chart Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun HikeDetailColoredChartDarkPreview() {
    HikeDetailPreviewSurface(darkTheme = true, chartShadeShares = EveryShadeThenAGap)
}

private val EveryShadeThenAGap: List<Pair<ClosedFloatingPointRange<Double>, RouteShade>> =
    RouteShade.entries.mapIndexed { index, shade -> index * 0.14..(index + 1) * 0.14 to shade }

private const val LONG_HIKE_NAME = "Thumsee, Listsee and Höllenbachalm Loop from Bad Reichenhall"

@Composable
private fun HikeDetailPreviewSurface(
    darkTheme: Boolean,
    title: String = "Thumsee Loop",
    inSidePanel: Boolean = false,
    chartShadeShares: List<Pair<ClosedFloatingPointRange<Double>, RouteShade>> = emptyList()
) {
    val route = sampleDetailRoute()
    val distance = RouteGeometry.routeLengthMeters(route)
    val hike = Hike(
        id = HikeId("preview-thumsee"),
        title = title,
        distanceMeters = distance,
        durationSeconds = 3_600.0,
        dateEpochMillis = 1_767_268_800_000L,
        trackDescription = "Forest loop circling the emerald mountain lake.",
        author = "OpenHikes",
        keywords = "lake,forest,loop",
        route = route
    )
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        PreviewSheetSurface(hike.id, inSidePanel = inSidePanel) { mapActions ->
            HikeDetailScreen(
                mapActions = mapActions,
                uiState = HikeDetailUiState(
                    hikeId = hike.id,
                    hike = hike,
                    shape = RouteShape.of(route),
                    profile = RouteProfile.from(route),
                    chartShading = ElevationChartShading(
                        coloring = RouteColoring.ELEVATION,
                        shades = chartShadeShares.map { (share, shade) ->
                            ElevationChartShade(
                                meters = share.start * distance..share.endInclusive * distance,
                                shade = shade
                            )
                        }
                    ),
                    statistics = HikeRouteStatistics.from(distance, route),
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

/**
 * The sheet's surface: the whole preview, or the shell's docked side panel (the width it takes in an
 * 800dp window, inside its 12dp margin and 16dp top inset) beside a stand-in for the map.
 */
@Composable
internal fun PreviewSheetSurface(
    hikeId: HikeId,
    inSidePanel: Boolean,
    content: @Composable (HikeDetailMapActions?) -> Unit
) {
    if (!inSidePanel) {
        val host = remember(hikeId) { HikeDetailMapActions(hikeId) }
        Column(modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
            host.actions?.let { actions ->
                SheetContextActionRow(
                    actions = actions,
                    floatsOverMap = true,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                )
            }
            Surface(shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) { content(host) }
        }
        return
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(12.dp)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.mapSheetSurface,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier
                .width(326.dp)
                .fillMaxHeight()
        ) {
            Box(modifier = Modifier.padding(top = 16.dp)) { content(null) }
        }
    }
}

private fun sampleDetailRoute(): List<RouteCoordinate> = listOf(
    RouteCoordinate(47.7176, 12.8257, elevationMeters = 532.0, timestampEpochMillis = 1_767_268_800_000L),
    RouteCoordinate(47.7195, 12.8290, elevationMeters = 568.0, timestampEpochMillis = 1_767_269_700_000L),
    RouteCoordinate(47.7215, 12.8330, elevationMeters = 612.0, timestampEpochMillis = 1_767_270_600_000L),
    RouteCoordinate(47.7200, 12.8365, elevationMeters = 584.0, timestampEpochMillis = 1_767_271_500_000L),
    RouteCoordinate(47.7178, 12.8300, elevationMeters = 534.0, timestampEpochMillis = 1_767_272_400_000L)
)
