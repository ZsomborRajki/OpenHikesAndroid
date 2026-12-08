package app.openhikes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.shell.MapCameraChromeState
import app.openhikes.shell.MapMyLocationChromeState
import app.openhikes.shell.MapSecondaryToolbar
import app.openhikes.shell.MyLocationButton
import com.android.tools.screenshot.PreviewTest
import kotlinx.coroutines.flow.MutableStateFlow

@PreviewTest
@Preview(name = "Map Compass Turned East Light", showBackground = true, widthDp = 96, heightDp = 160)
@Composable
fun MapCompassTurnedEastLightPreview() {
    HeadingChromePreviewHost(darkTheme = false, bearing = 90.0, showMyLocation = false)
}

@PreviewTest
@Preview(name = "Map Compass Turned South West Dark", showBackground = true, widthDp = 96, heightDp = 160)
@Composable
fun MapCompassTurnedSouthWestDarkPreview() {
    HeadingChromePreviewHost(darkTheme = true, bearing = 225.0, showMyLocation = false)
}

@PreviewTest
@Preview(name = "Heading Up Compass And My Location Light", showBackground = true, widthDp = 180, heightDp = 160)
@Composable
fun HeadingUpCompassAndMyLocationLightPreview() {
    HeadingChromePreviewHost(darkTheme = false, bearing = 120.0, showMyLocation = true)
}

/**
 * The toolbar compass turned to [bearing], and in heading-up the My Location button beside it, so a
 * golden shows the two never look alike.
 */
@Composable
private fun HeadingChromePreviewHost(darkTheme: Boolean, bearing: Double, showMyLocation: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Box(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(16.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                MapSecondaryToolbar(
                    isMapModesOpen = false,
                    showZoomButtons = false,
                    cameraChrome = MapCameraChromeState(
                        isRotatedFlow = MutableStateFlow(true),
                        bearingFlow = MutableStateFlow(bearing)
                    ),
                    onOpenMapModes = {}
                )
                if (showMyLocation) {
                    MyLocationButton(
                        chrome = MapMyLocationChromeState(
                            trackingModeFlow = MutableStateFlow(HikerTrackingMode.FOLLOW_HEADING)
                        )
                    )
                }
            }
        }
    }
}
