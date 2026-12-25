package app.openhikes.feature.hikes

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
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
