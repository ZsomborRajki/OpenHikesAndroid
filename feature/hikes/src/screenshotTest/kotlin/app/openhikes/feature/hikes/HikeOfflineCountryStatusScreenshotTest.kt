package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineRouteSaving
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@Preview(name = "Hike Offline Status Light", showBackground = true, widthDp = 411)
@Composable
fun HikeOfflineStatusLightPreview() {
    HikeOfflineStatusPreviewSurface(darkTheme = false)
}

@PreviewTest
@Preview(name = "Hike Offline Status Dark", showBackground = true, widthDp = 411)
@Composable
fun HikeOfflineStatusDarkPreview() {
    HikeOfflineStatusPreviewSurface(darkTheme = true)
}

// 200% text in a narrow split-screen pane: the status wraps beside its icon instead of being cut.
@PreviewTest
@Preview(name = "Hike Offline Status Large Font", showBackground = true, widthDp = 320, fontScale = 2.0f)
@Composable
fun HikeOfflineStatusLargeFontPreview() {
    HikeOfflineStatusPreviewSurface(darkTheme = false)
}

@Composable
private fun HikeOfflineStatusPreviewSurface(darkTheme: Boolean) {
    val countries = listOf("DE", "AT", "IT", "SI").map(::previewCountry)
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(16.dp)
            ) {
                HikeOfflineCountryButton(
                    coverage = HikeOfflineCoverageState(crossed = countries, missing = countries.takeLast(1)),
                    onClick = {},
                    modifier = Modifier.fillMaxWidth()
                )
                HikeOfflineCountryButton(
                    coverage = HikeOfflineCoverageState(crossed = countries, saving = OfflineRouteSaving.WHOLE),
                    onClick = {},
                    modifier = Modifier.fillMaxWidth()
                )
                HikeOfflineCountryButton(
                    coverage = HikeOfflineCoverageState(crossed = countries, saving = OfflineRouteSaving.PART),
                    onClick = {},
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

private fun previewCountry(id: String) = OfflineCountry(
    id = id,
    build = "20261126",
    schema = 4,
    bounds = OfflineBounds(9.0, 46.0, 17.0, 49.0),
    files = listOf(
        OfflineCountryFile(
            role = OfflineFileRole.BASEMAP,
            path = "countries/$id-20261126.pmtiles",
            byteCount = 15_000_000L,
            sha256 = "0".repeat(64),
            minimumZoom = 0,
            maximumZoom = 14
        )
    )
)
