package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OfflineCountryGeometryTest {
    /**
     * An outline is cut where the map ends, at +180 or at −180. Seen from the Greenwich meridian, a
     * cut at +180 once counted as one at −180, so the country’s south coast ran round the whole world
     * and passed right by the hiker.
     */
    @Test
    fun aCountryCutAtTheEdgeOfTheMapIsAsFarOnEitherSideOfIt() {
        val greenwich = GeoCoordinate(latitude = 0.0, longitude = 0.0)
        val eastEdge = country(west = 170.0, east = 180.0)
        val westEdge = country(west = -180.0, east = -170.0)

        assertThat(OfflineCountryGeometry.distanceKm(eastEdge, greenwich)).isWithin(1.0).of(17_539.0)
        assertThat(OfflineCountryGeometry.distanceKm(westEdge, greenwich)).isWithin(1.0).of(17_539.0)
    }

    @Test
    fun aShortCoastAcrossTheOppositeMeridianStaysInAlaska() {
        val munich = GeoCoordinate(latitude = 48.0, longitude = 11.0)
        val alaska = country(-170.0, -168.0).copy(
            bounds = OfflineBounds(west = -170.0, south = 65.0, east = -168.0, north = 66.0),
            outline = listOf(listOf(listOf(-170.0, 65.0), listOf(-168.0, 65.0)))
        )

        assertThat(OfflineCountryGeometry.distanceKm(alaska, munich)).isWithin(1.0).of(7_450.0)
    }

    @Test
    fun theClosestPointOnACoastCrossingTheDateLineCanBeInTheMiddle() {
        val coast = country(-179.0, 179.0).copy(
            outline = listOf(listOf(listOf(179.0, 10.0), listOf(-179.0, 10.0)))
        )
        val hiker = GeoCoordinate(latitude = 9.0, longitude = 180.0)

        assertThat(OfflineCountryGeometry.distanceKm(coast, hiker)).isWithin(0.1).of(111.2)
    }

    @Test
    fun aCountrySplitAtTheDateLineKeepsBothIslandsAndTheirPadding() {
        val west = country(178.0, 180.0)
        val east = country(-180.0, -179.0)
        val bounds = OfflineCountryGeometry.framingBoundingBox(west.copy(outline = east.outline + west.outline))

        assertThat(bounds.westLon).isWithin(0.001).of(177.7)
        assertThat(bounds.eastLon).isWithin(0.001).of(181.3)
    }

    private fun country(west: Double, east: Double) = OfflineCountry(
        id = "XX",
        build = "1",
        schema = OfflineCountryManifest.READABLE_SCHEMA,
        bounds = OfflineBounds(west = west, south = 10.0, east = east, north = 20.0),
        outline = listOf(
            listOf(listOf(west, 10.0), listOf(east, 10.0), listOf(east, 20.0), listOf(west, 20.0))
        )
    )
}
