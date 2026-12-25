package app.openhikes.core.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingTraceBuilder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteLinePattern
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.BackgroundLayer
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position

@RunWith(AndroidJUnit4::class)
class LiveRouteArrowsInstrumentedTest {
    @Test
    fun tenKilometersAtFiveMeterIntervalsKeepArrowheadsAtEveryZoom() {
        val points = List(2001) { index ->
            RouteCoordinate(latitude = 0.01, longitude = 0.01 + (index - 1000) * 5.0 / 111_320.0)
        }
        val trace = RecordingTraceBuilder().apply { rebuild(points) }.snapshot(HikeId("trail"))
        val live = MapRouteOverlay.fromLiveTrace(trace).copy(
            linePattern = RouteLinePattern.ARROWHEADS,
            tintHex = "#FF0000"
        )
        val saved = live.copy(liveGeometry = null, walkedSegments = listOf(points.map { it.coordinate }))
        val counts = (11..14).map { zoom -> paintedColumns(live, zoom) to paintedColumns(saved, zoom) }
        counts.forEach { (recording, stored) ->
            assertWithMessage("live and saved at zooms 11–14: $counts").that(stored).isGreaterThan(0)
            assertWithMessage("live and saved at zooms 11–14: $counts").that(recording).isAtLeast(stored / 2)
        }
    }

    private fun paintedColumns(route: MapRouteOverlay, zoom: Int) = runBlocking(Dispatchers.Main) {
        val snapshotter = DefaultMapRuntime.instance.createSnapshotter(BaseStyle.Empty) {
            BackgroundLayer(id = "ground", color = const(Color.White))
            val geometry = route.liveGeometry
            if (geometry == null) {
                RouteOverlayLayers(listOf(route), MapLineOutline.OverLightMap)
            } else {
                ChunkedLiveRecordingLayers(route, geometry, MapLineOutline.OverLightMap)
            }
        }
        try {
            val image = snapshotter.capture(DpSize(512.dp, 96.dp)) {
                cameraPosition = CameraPosition(center = Position(0.01, 0.01), zoom = zoom.toDouble())
                density = Density(1f)
            }.toPixelMap()
            (0 until image.width).count { x -> (0 until image.height).any { y -> image[x, y].green < 0.5f } }
        } finally {
            snapshotter.close()
        }
    }
}
