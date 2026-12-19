package app.openhikes.core.map

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.graphics.createBitmap
import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.android.tools.screenshot.PreviewTest

/*
 * A sheet of the hiking-routes signs hikers meet most: painted waymarks from their `osmc:symbol`,
 * every ground and most shapes, a waymark with a number in its own color, right-to-left text, and
 * plain numbered signs, each framed in its network's color, on the OpenHikes light and dark grounds.
 */

@PreviewTest
@Preview(name = "Hiking Route Signs Light", showBackground = true, device = SHEET_DEVICE)
@Composable
fun HikingRouteSignsLightPreview() {
    HikingRouteSignSheet(paletteId = OpenHikesVectorPaletteId.CARTO_LIGHT)
}

@PreviewTest
@Preview(name = "Hiking Route Signs Dark", showBackground = true, device = SHEET_DEVICE)
@Composable
fun HikingRouteSignsDarkPreview() {
    HikingRouteSignSheet(paletteId = OpenHikesVectorPaletteId.DARK)
}

@Composable
private fun HikingRouteSignSheet(paletteId: OpenHikesVectorPaletteId) {
    val ground = openHikesVectorPaletteFor(paletteId).earth
    val images = remember(ground) {
        val renderer = HikingRouteSignRenderer(SIGN_DENSITY)
        typicalSigns.map { renderer.render(it).flattenedOn(ground.toArgb()).asImageBitmap() }
    }
    Canvas(modifier = Modifier.fillMaxSize()) {
        drawRect(ground)
        val columns = (size.width / CELL_PIXELS).toInt().coerceAtLeast(1)
        images.forEachIndexed { index, image ->
            val left = index % columns * CELL_PIXELS + (CELL_PIXELS - image.width) / 2
            val top = index / columns * CELL_PIXELS + (CELL_PIXELS - image.height) / 2
            drawImage(image, topLeft = Offset(left.toFloat(), top.toFloat()))
        }
    }
}

/**
 * The sign on [ground] with no see-through pixel left. A Mac and a Linux CI machine round the rim's
 * see-through white one step apart, which the comparison counts; whole numbers round alike.
 */
private fun Bitmap.flattenedOn(ground: Int): Bitmap {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    for (index in pixels.indices) {
        val pixel = pixels[index]
        val alpha = AndroidColor.alpha(pixel)
        fun blend(over: Int, under: Int): Int = (over * alpha + under * (OPAQUE - alpha) + OPAQUE / 2) / OPAQUE
        pixels[index] = AndroidColor.rgb(
            blend(AndroidColor.red(pixel), AndroidColor.red(ground)),
            blend(AndroidColor.green(pixel), AndroidColor.green(ground)),
            blend(AndroidColor.blue(pixel), AndroidColor.blue(ground))
        )
    }
    return createBitmap(width, height).also { it.setPixels(pixels, 0, width, 0, 0, width, height) }
}

private const val OPAQUE = 255

/** Pixels a dp at which a sign's rim and frame end on whole pixels and need no smoothing. */
private const val SIGN_DENSITY = 5f
private const val CELL_PIXELS = 280

private const val SHEET_DEVICE = "spec:width=360dp,height=360dp,dpi=640"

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
).map { (network, tag) -> sign("network" to network, "osmc:symbol" to tag) } + listOf(
    sign("network" to "iwn", "ref" to "E4"),
    sign("network" to "rwn", "ref" to "SL-LP 101"),
    sign("network" to "lwn", "ref" to "412"),
    sign("network" to "nwn", "name" to "Maximiliansweg")
)

/** The sign a route with these tags carries; every sample on the sheet has one. */
private fun sign(vararg tags: Pair<String, String>): WaymarkSign =
    checkNotNull(WaymarkSign.from(tags.toMap())) { "No sign for ${tags.toList()}" }
