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
import app.openhikes.core.model.LibraryHistoryRowFigures
import app.openhikes.core.model.RouteTint
import app.openhikes.core.ui.components.HikeLineLookup
import com.android.tools.screenshot.PreviewTest
import java.time.LocalDate
import java.time.YearMonth

@PreviewTest
@Preview(name = "Library History Light", showBackground = true, widthDp = 411, heightDp = 720)
@Composable
fun LibraryHistoryLightPreview() {
    LibraryHistoryPreviewSurface(content = historyContent(), darkTheme = false)
}

@PreviewTest
@Preview(name = "Library History Dark", showBackground = true, widthDp = 411, heightDp = 720)
@Composable
fun LibraryHistoryDarkPreview() {
    LibraryHistoryPreviewSurface(content = historyContent(), darkTheme = true)
}

@PreviewTest
@Preview(
    name = "Library History Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 720,
    fontScale = 2.0f
)
@Composable
fun LibraryHistoryLargeFontPreview() {
    LibraryHistoryPreviewSurface(content = historyContent(), darkTheme = false)
}

@PreviewTest
@Preview(name = "Library History Empty Light", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun LibraryHistoryEmptyLightPreview() {
    LibraryHistoryPreviewSurface(
        content = LibraryHistoryContent.Read(emptyList()),
        darkTheme = false,
        hikes = listOf(ridgeTrail)
    )
}

@Composable
private fun LibraryHistoryPreviewSurface(
    content: LibraryHistoryContent,
    darkTheme: Boolean,
    hikes: List<HikeSummary> = listOf(ridgeTrail, lakeLoop)
) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            HikeLibraryScreen(
                uiState = HikeLibraryUiState(hikes = hikes, distanceUnit = DistanceUnit.METRIC),
                searchQuery = "",
                onSearchQueryChange = {},
                onClearSearch = {},
                onSearchFocusChanged = {},
                onOpenSettings = {},
                onImportGpxClick = {},
                onOpenHike = {},
                onRequestDelete = {},
                onConfirmDelete = {},
                onCancelDelete = {},
                history = LibraryHistoryUiState(isShown = true, content = content),
                lines = historyLines
            )
        }
    }
}

private val ridgeId = HikeId("preview-history-ridge")
private val lakeId = HikeId("preview-history-lake")

private val ridgeTrail = HikeSummary(
    id = ridgeId,
    title = "Evening Alpine Crest",
    distanceMeters = 9_150.0,
    dateEpochMillis = 1_767_182_400_000L,
    tintHex = RouteTint.palette[1],
    walkCount = 3
)

private val lakeLoop = HikeSummary(
    id = lakeId,
    title = "Thumsee Loop",
    distanceMeters = 5_420.0,
    durationSeconds = 4_200.0,
    dateEpochMillis = 1_767_268_800_000L,
    tintHex = RouteTint.DEFAULT_HEX
)

private val historyLines: HikeLineLookup<HikeId> = run {
    val ridge = listOf(
        GeoCoordinate(47.5750, 12.9900),
        GeoCoordinate(47.5770, 12.9935),
        GeoCoordinate(47.5790, 12.9905),
        GeoCoordinate(47.5810, 12.9940),
        GeoCoordinate(47.5830, 12.9910),
        GeoCoordinate(47.5855, 12.9960),
        GeoCoordinate(47.5880, 13.0010)
    )
    val lake = listOf(
        GeoCoordinate(47.7170, 12.8280),
        GeoCoordinate(47.7230, 12.8235),
        GeoCoordinate(47.7270, 12.8320),
        GeoCoordinate(47.7212, 12.8390),
        GeoCoordinate(47.7165, 12.8322),
        GeoCoordinate(47.7170, 12.8280)
    )
    val sketches = mapOf(
        ridgeId to HikeLineSketch.fit(listOf(ridge)),
        lakeId to HikeLineSketch.fit(listOf(lake))
    )
    HikeLineLookup { hikeId -> sketches[hikeId] }
}

private fun historyContent(): LibraryHistoryContent = LibraryHistoryContent.Read(
    listOf(
        LibraryHistoryMonthSection(
            key = "month:2026-12",
            yearMonth = YearMonth.of(2026, 12),
            rows = listOf(
                walkRow("walk:w-3", LocalDate.of(2026, 12, 12), meters = 4_210.0, seconds = 5_400.0, percent = 46),
                LibraryHistoryRowState(
                    key = "hike:${lakeId.value}",
                    hike = lakeLoop,
                    walkId = null,
                    figures = LibraryHistoryRowFigures(LocalDate.of(2026, 12, 6), 5_420.0, 4_200.0, null)
                )
            )
        ),
        LibraryHistoryMonthSection(
            key = "month:2026-11",
            yearMonth = YearMonth.of(2026, 11),
            rows = listOf(
                walkRow("walk:w-2", LocalDate.of(2026, 11, 28), meters = 9_150.0, seconds = 10_800.0, percent = 100),
                walkRow("walk:w-1", LocalDate.of(2026, 11, 3), meters = 1_830.0, seconds = 2_700.0, percent = 20)
            )
        )
    )
)

private fun walkRow(key: String, day: LocalDate, meters: Double, seconds: Double, percent: Int) =
    LibraryHistoryRowState(
        key = key,
        hike = ridgeTrail,
        walkId = key.removePrefix("walk:"),
        figures = LibraryHistoryRowFigures(day, meters, seconds, percent)
    )
