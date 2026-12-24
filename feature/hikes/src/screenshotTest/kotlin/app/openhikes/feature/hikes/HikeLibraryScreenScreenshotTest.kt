package app.openhikes.feature.hikes

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RouteTint
import app.openhikes.core.ui.components.HikeLineLookup
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Hike Library Empty Light", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun HikeLibraryEmptyLightPreview() {
    HikeLibraryPreviewSurface(uiState = HikeLibraryUiState(), darkTheme = false)
}

@PreviewTest
@Preview(name = "Hike Library Unavailable Light", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun HikeLibraryUnavailableLightPreview() {
    HikeLibraryPreviewSurface(uiState = HikeLibraryUiState(isLibraryUnavailable = true), darkTheme = false)
}

@PreviewTest
@Preview(name = "Hike Library Populated Light", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun HikeLibraryPopulatedLightPreview() {
    HikeLibraryPreviewSurface(uiState = samplePopulatedLibraryState(), darkTheme = false)
}

@PreviewTest
@Preview(name = "Hike Library Populated Dark", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun HikeLibraryPopulatedDarkPreview() {
    HikeLibraryPreviewSurface(uiState = samplePopulatedLibraryState(), darkTheme = true)
}

@PreviewTest
@Preview(
    name = "Hike Library Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 640,
    fontScale = 2.0f
)
@Composable
fun HikeLibraryPopulatedLargeFontPreview() {
    HikeLibraryPreviewSurface(uiState = samplePopulatedLibraryState(), darkTheme = false)
}

@PreviewTest
@Preview(name = "Hike Library Reordering Light", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun HikeLibraryReorderingLightPreview() {
    HikeLibraryPreviewSurface(
        uiState = samplePopulatedLibraryState().copy(
            isCustomOrder = true,
            isReordering = true
        ),
        darkTheme = false
    )
}

@PreviewTest
@Preview(name = "Hike Library Import Report Light", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun HikeLibraryImportReportLightPreview() {
    HikeLibraryPreviewSurface(
        uiState = samplePopulatedLibraryState().copy(
            importReport = GpxImportReport(
                importedCount = 1,
                offeredTrackCount = 1,
                placesPastLimit = 1,
                photoMarkersPastLimit = 3
            )
        ),
        darkTheme = false
    )
}

@Composable
private fun HikeLibraryPreviewSurface(uiState: HikeLibraryUiState, darkTheme: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            HikeLibraryScreen(
                uiState = uiState,
                searchQuery = "",
                onSearchQueryChange = {},
                onClearSearch = {},
                onSearchFocusChanged = {},
                onOpenSettings = {},
                onOpenHike = {},
                onRequestDelete = {},
                onConfirmDelete = {},
                onCancelDelete = {},
                lines = sampleLines
            )
        }
    }
}

private val recordingId = HikeId("preview-recording")
private val loopId = HikeId("preview-thumsee")
private val outAndBackId = HikeId("preview-ridge")
private val pausedId = HikeId("preview-paused")

/** A loop round a lake, back where it began. */
private val loopOutline = listOf(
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

/** Up a ridge by switchbacks and back down the same way. */
private val outAndBackOutline = run {
    val climb = listOf(
        GeoCoordinate(47.5750, 12.9900),
        GeoCoordinate(47.5770, 12.9935),
        GeoCoordinate(47.5790, 12.9905),
        GeoCoordinate(47.5810, 12.9940),
        GeoCoordinate(47.5830, 12.9910),
        GeoCoordinate(47.5855, 12.9960),
        GeoCoordinate(47.5880, 13.0010)
    )
    listOf(climb + climb.reversed().drop(1))
}

/** Walked in two pieces with a drive between them, which is never drawn. */
private val pausedOutline = listOf(
    listOf(
        GeoCoordinate(47.6010, 12.9800),
        GeoCoordinate(47.6030, 12.9830),
        GeoCoordinate(47.6040, 12.9875),
        GeoCoordinate(47.6062, 12.9900)
    ),
    listOf(
        GeoCoordinate(47.6090, 12.9950),
        GeoCoordinate(47.6105, 12.9990),
        GeoCoordinate(47.6098, 13.0035),
        GeoCoordinate(47.6120, 13.0070)
    )
)

private val sampleLines: HikeLineLookup<HikeId> = run {
    val sketches = mapOf(
        loopId to HikeLineSketch.fit(loopOutline),
        outAndBackId to HikeLineSketch.fit(outAndBackOutline),
        pausedId to HikeLineSketch.fit(pausedOutline)
    )
    HikeLineLookup { hikeId -> sketches[hikeId] }
}

private fun samplePopulatedLibraryState(): HikeLibraryUiState = HikeLibraryUiState(
    hikes = listOf(
        HikeSummary(
            id = recordingId,
            title = "Morning Recording",
            distanceMeters = 1_240.0,
            dateEpochMillis = 1_767_355_200_000L,
            tintHex = RouteTint.palette[2],
            isRecording = true
        ),
        HikeSummary(
            id = loopId,
            title = "Thumsee Loop (fast, simulated)",
            distanceMeters = 5_420.0,
            durationSeconds = 4_200.0,
            dateEpochMillis = 1_767_268_800_000L,
            tintHex = RouteTint.DEFAULT_HEX,
            climbMeters = 142.0
        ),
        HikeSummary(
            id = outAndBackId,
            title = "Evening Alpine Crest",
            distanceMeters = 9_150.0,
            durationSeconds = 8_100.0,
            dateEpochMillis = 1_767_182_400_000L,
            tintHex = RouteTint.palette[1],
            climbMeters = 380.0
        ),
        HikeSummary(
            id = pausedId,
            title = "Two Lakes, Two Pieces",
            distanceMeters = 6_300.0,
            dateEpochMillis = 1_767_096_000_000L,
            tintHex = RouteTint.palette[5]
        )
    ),
    distanceUnit = DistanceUnit.METRIC,
    activeHikeId = recordingId,
    recordingHikeId = recordingId
)
