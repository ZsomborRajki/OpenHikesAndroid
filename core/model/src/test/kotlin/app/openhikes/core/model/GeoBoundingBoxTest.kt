package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GeoBoundingBoxTest {
    @Test
    fun aTrailAcrossTheDateLineFitsInEitherDirectionWithItsCenterOnTheGlobe() {
        val trail = listOf(GeoCoordinate(-17.0, 179.75), GeoCoordinate(-16.0, -179.25))
        val bounds = requireNotNull(GeoBoundingBox.from(trail))

        assertThat(bounds).isEqualTo(GeoBoundingBox(-17.0, 179.75, -16.0, 180.75))
        assertThat(bounds.center).isEqualTo(GeoCoordinate(-16.5, -179.75))
        assertThat(GeoBoundingBox.from(trail.reversed())).isEqualTo(bounds)
    }

    @Test
    fun bothNamesForTheDateLineDescribeTheSamePoint() {
        val bounds = requireNotNull(GeoBoundingBox.from(listOf(GeoCoordinate(0.0, -180.0), GeoCoordinate(0.0, 180.0))))
        assertThat(bounds.isSinglePoint).isTrue()
    }

    @Test
    fun aWideOutlineThatStraddlesGreenwichKeepsItsLargestGapOutside() {
        val points = listOf(-110.0, 110.0, 0.0, 70.0, -70.0).map { GeoCoordinate(0.0, it) }
        assertThat(GeoBoundingBox.from(points)).isEqualTo(GeoBoundingBox(0.0, -110.0, 0.0, 110.0))
    }
}
