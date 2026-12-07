package app.openhikes.core.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapCameraStateTest {
    @Test
    fun zoomClampsToValidBoundsAndResetNorthZerosBearingAndPitch() {
        val tilted = MapCameraState(zoom = 19.5, bearing = 42.0, pitch = 30.0)
        assertThat(tilted.zoomedIn().zoom).isEqualTo(MapCameraState.MAX_ZOOM)

        val zoomedOut = MapCameraState(zoom = 1.5).zoomedOut()
        assertThat(zoomedOut.zoom).isEqualTo(MapCameraState.MIN_ZOOM)

        val north = tilted.resetNorth()
        assertThat(north.bearing).isEqualTo(0.0)
        assertThat(north.pitch).isEqualTo(0.0)
    }

    @Test
    fun compassIsWorthShowingOnlyWhenTurnedOrTiltedPastTolerance() {
        assertThat(MapCameraState().isRotatedOrTilted).isFalse()
        assertThat(MapCameraState(bearing = 0.4).isRotatedOrTilted).isFalse()
        assertThat(MapCameraState(bearing = 359.6).isRotatedOrTilted).isFalse()
        assertThat(MapCameraState(bearing = -0.4).isRotatedOrTilted).isFalse()

        assertThat(MapCameraState(bearing = 45.0).isRotatedOrTilted).isTrue()
        assertThat(MapCameraState(bearing = -90.0).isRotatedOrTilted).isTrue()
        assertThat(MapCameraState(bearing = 358.0).isRotatedOrTilted).isTrue()
        assertThat(MapCameraState(pitch = 30.0).isRotatedOrTilted).isTrue()
        assertThat(MapCameraState(bearing = 42.0, pitch = 30.0).resetNorth().isRotatedOrTilted).isFalse()
    }
}
