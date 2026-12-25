package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Test

class GeoCoordinateTest {
    @Test
    fun acceptsValidCoordinatesIncludingPolarAndAntimeridianBounds() {
        val thumsee = GeoCoordinate(latitude = 47.7176, longitude = 12.8257)
        val southWestCorner = GeoCoordinate(latitude = -90.0, longitude = -180.0)
        val northEastCorner = GeoCoordinate(latitude = 90.0, longitude = 180.0)

        assertThat(thumsee.latitude).isWithin(1e-6).of(47.7176)
        assertThat(thumsee.longitude).isWithin(1e-6).of(12.8257)
        assertThat(southWestCorner.latitude).isEqualTo(-90.0)
        assertThat(northEastCorner.longitude).isEqualTo(180.0)
    }

    @Test
    fun rejectsOutOfBoundsAndNonFiniteCoordinates() {
        assertThrows(IllegalArgumentException::class.java) {
            GeoCoordinate(latitude = 90.001, longitude = 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GeoCoordinate(latitude = 0.0, longitude = -180.001)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GeoCoordinate(latitude = Double.NaN, longitude = 12.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GeoCoordinate(latitude = 47.0, longitude = Double.POSITIVE_INFINITY)
        }
    }

    @Test
    fun whatIsOnTheGlobeIsExactlyWhatACoordinateCanHold() {
        val degrees = listOf(
            0.0,
            -90.0,
            90.0,
            -90.000001,
            90.000001,
            -180.0,
            180.0,
            -180.000001,
            180.000001,
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY
        )

        degrees.forEach { latitude ->
            degrees.forEach { longitude ->
                val isHeld = runCatching { GeoCoordinate(latitude, longitude) }.isSuccess
                assertWithMessage("$latitude, $longitude")
                    .that(GeoCoordinate.isOnGlobe(latitude, longitude)).isEqualTo(isHeld)
                assertWithMessage("$latitude, $longitude")
                    .that(RouteCoordinate(latitude, longitude).isOnGlobe).isEqualTo(isHeld)
            }
        }
        assertThat(GeoCoordinate.isOnGlobe(-90.0, 180.0)).isTrue()
        assertThat(GeoCoordinate.isOnGlobe(90.000001, 0.0)).isFalse()
        assertThat(GeoCoordinate.isOnGlobe(0.0, Double.NaN)).isFalse()
    }

    @Test
    fun hikeIdRejectsBlankValues() {
        val valid = HikeId("thumsee-loop")
        assertThat(valid.value).isEqualTo("thumsee-loop")

        assertThrows(IllegalArgumentException::class.java) {
            HikeId("   ")
        }
    }
}
