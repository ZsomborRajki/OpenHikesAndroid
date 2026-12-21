package app.openhikes.core.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sinh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.BackgroundLayer
import org.maplibre.compose.map.createMapRuntime
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.resource.MapResourceLoadRequest
import org.maplibre.compose.resource.MapResourceProvider
import org.maplibre.compose.resource.MapResourceRequest
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.util.ExperimentalMaplibreComposeApi
import org.maplibre.spatialk.geojson.Position

/** One 512 dp MapLibre tile covers four Carto tiles. Two of them carry a contour figure. */
@RunWith(AndroidJUnit4::class)
class OpenHikesContourRenderInstrumentedTest {
    @Test
    fun aHillsideHasTwoDiagonalFiguresEvenOnAnOddSourceTile() {
        checkFigures(TileAddress(14, 8781, 5714), MapReliefStyle.LIGHT, DistanceUnit.METRIC)
        checkFigures(TileAddress(14, 8780, 5714), MapReliefStyle.DARK, DistanceUnit.IMPERIAL)
    }

    private fun checkFigures(tile: TileAddress, style: MapReliefStyle, unit: DistanceUnit) {
        val slope = Slope(tile, style, unit)
        val image = capture(slope)
        val ink = IntArray(4)
        for (x in 0 until image.width) {
            for (y in 0 until image.height) {
                val color = image[x, y]
                if (abs(color.red - color.blue) > 0.1f) {
                    val quadrant = (2 * x / image.width) + 2 * (2 * y / image.height)
                    ink[quadrant]++
                }
            }
        }
        assertWithMessage("northwest, $style").that(ink[0]).isGreaterThan(20)
        assertWithMessage("northeast, $style").that(ink[1]).isEqualTo(0)
        assertWithMessage("southwest, $style").that(ink[2]).isEqualTo(0)
        assertWithMessage("southeast, $style").that(ink[3]).isGreaterThan(20)
    }

    @OptIn(ExperimentalMaplibreComposeApi::class)
    private fun capture(slope: Slope): PixelMap = runBlocking(Dispatchers.Main) {
        val runtime = createMapRuntime { resourceProvider = slope }
        val empty = BaseStyle.Json("""{"version":8,"sources":{},"layers":[]}""")
        try {
            val snapshotter = runtime.createSnapshotter(empty) {
                val ground = if (slope.style == MapReliefStyle.DARK) Color.Black else Color.White
                BackgroundLayer(id = "ground", color = const(ground))
                OpenHikesReliefContourLabelsLayer(slope.style, slope.unit, "fixture")
            }
            try {
                snapshotter.capture(DpSize(512.dp, 512.dp)) {
                    cameraPosition = CameraPosition(center = slope.center, zoom = slope.tile.z.toDouble())
                    density = Density(2f)
                }.toPixelMap()
            } finally {
                snapshotter.close()
            }
        } finally {
            runtime.close()
        }
    }

    /** Only the requested band, palette and distance unit have a tile. */
    private class Slope(val tile: TileAddress, val style: MapReliefStyle, val unit: DistanceUnit) :
        MapResourceProvider {
        private val world = 1 shl tile.z
        val center = Position(
            longitude = (tile.x + 0.5) / world * 360.0 - 180.0,
            latitude = Math.toDegrees(atan(sinh(PI * (1 - 2 * (tile.y + 0.5) / world))))
        )
        private val expected = OpenHikesReliefResourceProvider.ParsedReliefRequest.ContourLabels(
            tile,
            style,
            ReliefContours.Unit.fromDistanceUnit(unit)
        )
        private val png = OpenHikesReliefTileRenderer().renderContourLabelsPng(tile, heights(), style, expected.unit)

        override fun accepts(request: MapResourceRequest) = true

        override suspend fun load(request: MapResourceLoadRequest): MapResourceLoad =
            if (OpenHikesReliefResourceProvider.parseUrl(request.url) == expected && png != null) {
                MapResourceLoad.Bytes(png)
            } else {
                MapResourceLoad.NoContent()
            }

        private fun heights(): ReliefHeights {
            val side = 64
            val margin = 8
            val width = side + 2 * margin
            val values = FloatArray(width * width) { 1200f - it / width * 12f }
            return ReliefHeights(tile, side, margin, values, values.copyOf(), FloatArray(width) { 10f })
        }
    }
}
