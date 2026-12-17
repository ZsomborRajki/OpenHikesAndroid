package app.openhikes.core.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import com.android.tools.screenshot.PreviewTest

/*
 * The walk's time left as it stands on the walked line: the capsule centered on a stretch of trail
 * over the map's land, for a short walk, a long one and a very long one, on the light and the dark
 * OpenHikes map, at the largest font size and right to left. MapLibre itself does not draw in a
 * screenshot test, so the line is laid down on a canvas under the capsule.
 */

@PreviewTest
@Preview(name = "Walk Time Left Light Map", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun WalkTimeLeftLightMapPreview() {
    WalkTimeLeftLook(style = MapStyleCatalog.openHikes, phoneIsDark = false)
}

@PreviewTest
@Preview(name = "Walk Time Left Dark Map", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun WalkTimeLeftDarkMapPreview() {
    WalkTimeLeftLook(style = MapStyleCatalog.openHikesDark, phoneIsDark = true)
}

@PreviewTest
@Preview(name = "Walk Time Left 200% Font", showBackground = true, widthDp = 360, heightDp = 240, fontScale = 2f)
@Composable
fun WalkTimeLeftLargeFontPreview() {
    WalkTimeLeftLook(style = MapStyleCatalog.openHikes, phoneIsDark = false)
}

@PreviewTest
@Preview(name = "Walk Time Left Right To Left", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun WalkTimeLeftRightToLeftPreview() {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        WalkTimeLeftLook(style = MapStyleCatalog.openHikesDark, phoneIsDark = false)
    }
}

@Composable
private fun WalkTimeLeftLook(style: MapStyle, phoneIsDark: Boolean) {
    OpenHikesTheme(darkTheme = phoneIsDark, dynamicColor = false) {
        val palette = style.vectorPalette?.let(::openHikesVectorPaletteFor) ?: OpenHikesCartoLightPalette
        Box(modifier = Modifier.fillMaxSize()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(palette.earth)
                drawLine(
                    color = TrailLineColor,
                    start = Offset(0f, size.height * TRAIL_START_FRACTION),
                    end = Offset(size.width, size.height * TRAIL_END_FRACTION),
                    strokeWidth = TrailLineWidth.toPx(),
                    cap = StrokeCap.Round
                )
            }
            Column(
                verticalArrangement = Arrangement.SpaceEvenly,
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxSize()
            ) {
                WalkTimeLeftBubble(minutesLeft = 7)
                WalkTimeLeftBubble(minutesLeft = 85)
                WalkTimeLeftBubble(minutesLeft = 1_590)
            }
        }
    }
}

private val TrailLineColor = Color(0xFFD32F2F)
private val TrailLineWidth = 5.dp
private const val TRAIL_START_FRACTION = 0.2f
private const val TRAIL_END_FRACTION = 0.8f
