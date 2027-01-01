package app.openhikes.feature.hikes

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import com.android.tools.screenshot.PreviewTest
import java.time.LocalDate

@PreviewTest
@Preview(name = "Shared Hike Light", showBackground = true, widthDp = 411, heightDp = 720)
@Composable
fun SharedHikeLightPreview() {
    SharedHikePreviewSurface(darkTheme = false, uiState = loadedState())
}

@PreviewTest
@Preview(name = "Shared Hike Dark", showBackground = true, widthDp = 411, heightDp = 720)
@Composable
fun SharedHikeDarkPreview() {
    SharedHikePreviewSurface(darkTheme = true, uiState = loadedState())
}

@PreviewTest
@Preview(
    name = "Shared Hike Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 720,
    fontScale = 2.0f
)
@Composable
fun SharedHikeLargeFontPreview() {
    SharedHikePreviewSurface(darkTheme = false, uiState = loadedState())
}

@PreviewTest
@Preview(name = "Shared Hike Added Before", showBackground = true, widthDp = 411, heightDp = 720)
@Composable
fun SharedHikeAddedBeforePreview() {
    SharedHikePreviewSurface(
        darkTheme = false,
        uiState = loadedState().copy(savedCopyId = HikeId("preview-copy"))
    )
}

@PreviewTest
@Preview(name = "Shared Hike No Signal", showBackground = true, widthDp = 411, heightDp = 720)
@Composable
fun SharedHikeNoSignalPreview() {
    SharedHikePreviewSurface(
        darkTheme = false,
        uiState = SharedHikeUiState(phase = SharedHikePhase.Failed(SharedHikeProblem.OFFLINE))
    )
}

@PreviewTest
@Preview(name = "Shared Hike Places", showBackground = true, widthDp = 411, heightDp = 960)
@Composable
fun SharedHikePlacesPreview() {
    SharedHikePreviewSurface(darkTheme = false, uiState = stateWithPlaces())
}

@PreviewTest
@Preview(
    name = "Shared Hike Places Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 1800,
    fontScale = 2.0f
)
@Composable
fun SharedHikePlacesLargeFontPreview() {
    SharedHikePreviewSurface(darkTheme = false, uiState = stateWithPlaces())
}

private fun stateWithPlaces(): SharedHikeUiState {
    val state = loadedState()
    val summary = checkNotNull(state.summary)
    return state.copy(
        phase = SharedHikePhase.Loaded(
            summary.copy(
                durationSeconds = 7_800.0,
                places = listOf(
                    place(0, "Bench", TrailPlaceSymbol.VIEWPOINT),
                    place(
                        1,
                        "Parking by the Lake",
                        TrailPlaceSymbol.PARKING,
                        "Free before nine. After that the lot by the church is cheaper, ten minutes on foot."
                    ),
                    place(2, "", TrailPlaceSymbol.WATER, "Runs all summer."),
                    place(3, "Old Border Stone", null)
                )
            )
        )
    )
}

private fun place(index: Int, name: String, symbol: TrailPlaceSymbol?, note: String = "") = TrailPlaceRow(
    TrailPoint(
        id = "$index",
        hikeId = HikeId("preview"),
        coordinate = GeoCoordinate(47.7165, 12.8411),
        name = name,
        symbol = symbol?.rawValue,
        note = note
    )
)

private fun loadedState(): SharedHikeUiState = SharedHikeUiState(
    phase = SharedHikePhase.Loaded(
        SharedHikeSummary(
            title = "Thumsee Loop",
            day = LocalDate.of(2026, 6, 12),
            distanceMeters = 5_257.0,
            ascentMeters = 202.0,
            sharedBy = "Anna",
            notes = "Clear water, and the bench at the far end is in the sun all afternoon."
        )
    ),
    library = LibraryStorageState.DURABLE
)

@Composable
private fun SharedHikePreviewSurface(darkTheme: Boolean, uiState: SharedHikeUiState) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            SharedHikeScreen(
                uiState = uiState,
                onClose = {},
                onTryAgain = {},
                onAddOrOpen = {}
            )
        }
    }
}
