package app.openhikes.core.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.android.tools.screenshot.PreviewTest

/*
 * A sheet of the hiking-routes signs hikers meet most: painted waymarks from their `osmc:symbol`,
 * every ground and most shapes, a waymark with a number in its own color, right-to-left text, and
 * plain numbered signs, each framed in its network's color, on the OpenHikes light and dark grounds.
 */

@PreviewTest
@Preview(name = "Hiking Route Signs Light", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun HikingRouteSignsLightPreview() {
    HikingRouteSignSheet(paletteId = OpenHikesVectorPaletteId.CARTO_LIGHT)
}

@PreviewTest
@Preview(name = "Hiking Route Signs Dark", showBackground = true, widthDp = 360, heightDp = 240)
@Composable
fun HikingRouteSignsDarkPreview() {
    HikingRouteSignSheet(paletteId = OpenHikesVectorPaletteId.DARK)
}

@Composable
private fun HikingRouteSignSheet(paletteId: OpenHikesVectorPaletteId) {
    val ground = openHikesVectorPaletteFor(paletteId).earth
    val density = LocalDensity.current.density
    val images = remember(density) {
        val renderer = HikingRouteSignRenderer(density)
        typicalSigns.map { renderer.render(it).asImageBitmap() }
    }
    Canvas(modifier = Modifier.fillMaxWidth().height(240.dp)) {
        drawRect(ground)
        val cell = CELL_DP.dp.toPx()
        val columns = (size.width / cell).toInt().coerceAtLeast(1)
        images.forEachIndexed { index, image ->
            val centerX = (index % columns + 0.5f) * cell
            val centerY = (index / columns + 0.5f) * cell
            drawImage(image, topLeft = Offset(centerX - image.width / 2f, centerY - image.height / 2f))
        }
    }
}

private const val CELL_DP = 56

private val typicalSigns: List<WaymarkSign> = listOf(
    "iwn" to "red:white:red_bar",
    "nwn" to "blue:white:blue_bar:E4:black",
    "rwn" to "red:red:white_bar:493:black",
    "lwn" to "yellow:yellow_round:green_triangle_line",
    "lwn" to "red:white:red_dot",
    "rwn" to "green:green_frame",
    "lwn" to "red:yellow:blue_red_diamond",
    "lwn" to "black:yellow:black_triangle",
    "rwn" to "red:white:red_stripe",
    "lwn" to "white:white_circle",
    "nwn" to "blue:blue:white_cross",
    "lwn" to "red:white:red_L",
    "lwn" to "black:white:black_fork",
    "lwn" to "green:white:green_arch",
    "lwn" to "red:white:red_x",
    "lwn" to "yellow:white:yellow_lower",
    "lwn" to "blue:white:blue_pointer",
    "lwn" to "black:black::7:yellow",
    "rwn" to "blue:white:blue_bar:שביל:black",
    "lwn" to "purple:white:purple_rectangle_line"
).map { (network, tag) -> WaymarkSign.from(mapOf("network" to network, "osmc:symbol" to tag))!! } + listOf(
    WaymarkSign.from(mapOf("network" to "iwn", "ref" to "E4"))!!,
    WaymarkSign.from(mapOf("network" to "rwn", "ref" to "SL-LP 101"))!!,
    WaymarkSign.from(mapOf("network" to "lwn", "ref" to "412"))!!,
    WaymarkSign.from(mapOf("network" to "nwn", "name" to "Maximiliansweg"))!!
)
