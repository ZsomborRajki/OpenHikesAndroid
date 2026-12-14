package app.openhikes.feature.hikes

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GpxTrackChoiceQuestion
import app.openhikes.core.model.GpxTrackOption
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Track Choice Light", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun GpxTrackChoiceLightPreview() {
    GpxTrackChoicePreviewSurface(chosen = setOf(0, 1, 2), darkTheme = false)
}

@PreviewTest
@Preview(name = "Track Choice Dark One Left Out", showBackground = true, widthDp = 411, heightDp = 640)
@Composable
fun GpxTrackChoiceDarkPreview() {
    GpxTrackChoicePreviewSurface(chosen = setOf(0, 2), darkTheme = true)
}

@PreviewTest
@Preview(
    name = "Track Choice Large Font 200%",
    showBackground = true,
    widthDp = 411,
    heightDp = 640,
    fontScale = 2.0f
)
@Composable
fun GpxTrackChoiceLargeFontPreview() {
    GpxTrackChoicePreviewSurface(chosen = setOf(0, 1, 2), darkTheme = false)
}

@Composable
private fun GpxTrackChoicePreviewSurface(chosen: Set<Int>, darkTheme: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        // The modal sheet's own container, which a preview cannot open as a window.
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            GpxTrackChoiceContent(
                state = GpxTrackChoiceState(question = sampleQuestion(), chosen = chosen),
                distanceUnit = DistanceUnit.METRIC,
                onToggleTrack = {},
                onConfirm = {},
                onCancel = {}
            )
        }
    }
}

private fun sampleQuestion(): GpxTrackChoiceQuestion = GpxTrackChoiceQuestion(
    fileName = "thumsee-three-days.gpx",
    tracks = listOf(
        GpxTrackOption(
            index = 0,
            title = "Thumsee Day 1",
            distanceMeters = 4_450.0,
            pointCount = 1_204,
            startTimeEpochMillis = 1_782_889_200_000L,
            placeCount = 1
        ),
        GpxTrackOption(
            index = 1,
            title = "thumsee-three-days, Track 2",
            distanceMeters = 3_180.0,
            pointCount = 866,
            startTimeEpochMillis = 1_782_975_600_000L
        ),
        GpxTrackOption(
            index = 2,
            title = "Thumsee Day 3",
            distanceMeters = 5_020.0,
            pointCount = 1_391,
            startTimeEpochMillis = 1_783_062_000_000L,
            placeCount = 1
        )
    ),
    waypointsOffTrack = 1
)
