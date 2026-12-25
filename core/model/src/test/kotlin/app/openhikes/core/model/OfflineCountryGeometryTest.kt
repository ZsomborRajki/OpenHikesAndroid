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

        assertThat(OfflineCountryGeometry.distanceKm(eastEdge, greenwich)).isWithin(1.0).of(18_957.0)
        assertThat(OfflineCountryGeometry.distanceKm(westEdge, greenwich)).isWithin(1.0).of(18_957.0)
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
