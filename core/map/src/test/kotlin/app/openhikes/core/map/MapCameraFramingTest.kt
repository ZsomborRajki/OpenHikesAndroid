package app.openhikes.core.map

import androidx.compose.ui.unit.dp
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.Position

class MapCameraFramingTest {
    private val current = CameraPosition(
        center = Position(longitude = 12.8, latitude = 47.7),
        zoom = 12.0,
        bearing = 30.0,
        pitch = 10.0,
        padding = DpPadding(bottom = 80.dp)
    )
    private val focus = DpPadding(bottom = 350.dp)

    @Test
    fun movesThatFrameSomethingKeepTheFocusPaddingClear() {
        val moveTo = MapCameraCommand.MoveTo(id = 1L, center = THUMSEE, zoom = 15.0)
            .toCameraUpdate(current, focus)
        assertThat(moveTo.padding).isEqualTo(focus)
        assertThat(moveTo.center).isEqualTo(Position(longitude = THUMSEE.longitude, latitude = THUMSEE.latitude))
        assertThat(moveTo.zoom).isEqualTo(15.0)
        assertThat(moveTo.bearing).isEqualTo(30.0)

        val singlePoint = MapCameraCommand.FitBounds(
            id = 2L,
            bounds = GeoBoundingBox(
                southLat = THUMSEE.latitude,
                westLon = THUMSEE.longitude,
                northLat = THUMSEE.latitude,
                eastLon = THUMSEE.longitude
            )
        ).toCameraUpdate(current, focus)
        assertThat(singlePoint.padding).isEqualTo(focus)
        assertThat(singlePoint.zoom).isEqualTo(FIT_SINGLE_POINT_ZOOM)
    }

    @Test
    fun zoomAndNorthUpKeepWhateverPaddingTheCameraAlreadyHas() {
        listOf(
            MapCameraCommand.ZoomIn(id = 3L),
            MapCameraCommand.ZoomOut(id = 4L),
            MapCameraCommand.ResetNorth(id = 5L)
        ).forEach { command ->
            assertThat(command.toCameraUpdate(current, focus).padding).isNull()
        }
    }

    @Test
    fun boundsFitInsideTheFocusPaddingWithBreathingRoomOnTop() {
        val fit = fitInsideFocus(focus)

        assertThat(fit.cameraPadding).isEqualTo(focus)
        assertThat(fit.fitPadding).isEqualTo(DpPadding(left = 32.dp, top = 32.dp, right = 32.dp, bottom = 32.dp))
    }

    private companion object {
        val THUMSEE = GeoCoordinate(latitude = 47.71842, longitude = 12.83177)
    }
}
