package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.cos
import org.junit.Test

class CommunityTitleSearchAreaTest {
    private val budapest = GeoCoordinate(latitude = 47.497, longitude = 19.040)

    private fun region(metersAcross: Double): CommunityMapRegion {
        val latDelta = metersAcross / RouteGeometry.METERS_PER_DEGREE_LATITUDE
        val cosLat = cos(budapest.latitude * PI / 180.0)
        val lonDelta = metersAcross / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cosLat)
        return CommunityMapRegion(center = budapest, latitudeDelta = latDelta, longitudeDelta = lonDelta)
    }

    @Test
    fun clampsStreetZoomToFloorWithoutVisibleSpan() {
        val area = CommunityQueryPolicy.titleSearchArea(region(metersAcross = 2_000.0))

        assertThat(area.center).isEqualTo(budapest)
        assertThat(area.radiusMeters).isEqualTo(CommunityQueryPolicy.TITLE_SEARCH_MIN_RADIUS_METERS)
        assertThat(area.visibleSpan).isNull()
    }

    @Test
    fun usesVisibleRadiusBetweenFloorAndCeiling() {
        val area = CommunityQueryPolicy.titleSearchArea(region(metersAcross = 70_000.0))

        assertThat(area.radiusMeters).isWithin(1.0).of(35_000.0)
        assertThat(area.visibleSpan).isNull()
    }

    @Test
    fun clampsCountryZoomToCeiling() {
        val area = CommunityQueryPolicy.titleSearchArea(region(metersAcross = 600_000.0))

        assertThat(area.radiusMeters).isEqualTo(CommunityQueryPolicy.TITLE_SEARCH_MAX_RADIUS_METERS)
    }

    @Test
    fun nonFiniteRegionFallsBackToFloorAndEquivalenceDetectsMoves() {
        val invalid = CommunityMapRegion(center = budapest, latitudeDelta = Double.NaN, longitudeDelta = 0.1)
        assertThat(CommunityQueryPolicy.titleSearchArea(invalid).radiusMeters)
            .isEqualTo(CommunityQueryPolicy.TITLE_SEARCH_MIN_RADIUS_METERS)

        val base = region(metersAcross = 10_000.0)
        val drifted = base.copy(
            center = GeoCoordinate(base.center.latitude + 1e-7, base.center.longitude - 1e-7)
        )
        val moved = base.copy(center = GeoCoordinate(47.75, 18.90))
        assertThat(CommunityQueryPolicy.isEquivalentRegion(base, drifted)).isTrue()
        assertThat(CommunityQueryPolicy.isEquivalentRegion(base, moved)).isFalse()
        assertThat(CommunityQueryPolicy.isEquivalentRegion(base, null)).isFalse()
    }
}
