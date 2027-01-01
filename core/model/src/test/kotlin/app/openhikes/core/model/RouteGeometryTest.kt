package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class RouteGeometryTest {
    @Test
    fun distanceBetweenSamePointIsZeroAndLegSkipsPauseBoundary() {
        val start = GeoCoordinate(47.718420, 12.831774)
        val next = GeoCoordinate(47.719219, 12.830877)
        val distant = GeoCoordinate(47.730000, 12.850000)

        assertThat(RouteGeometry.distanceMeters(start, start)).isEqualTo(0.0)
        val leg = RouteGeometry.distanceMeters(start, next)
        assertThat(leg).isWithin(5.0).of(111.0)

        val pausedRoute = listOf(
            RouteCoordinate(start.latitude, start.longitude),
            RouteCoordinate(next.latitude, next.longitude),
            RouteCoordinate(distant.latitude, distant.longitude, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(47.730800, 12.850900)
        )
        val expectedLength = RouteGeometry.distanceMeters(start, next) +
            RouteGeometry.distanceMeters(distant, GeoCoordinate(47.730800, 12.850900))
        assertThat(RouteGeometry.routeLengthMeters(pausedRoute)).isWithin(1e-6).of(expectedLength)
    }

    @Test
    fun projectAndInterpolateClampToSegmentAndNormalizeAntimeridian() {
        val start = GeoCoordinate(0.0, 179.9)
        val end = GeoCoordinate(0.0, -179.9)
        val midpoint = RouteGeometry.interpolate(start, end, 0.5)
        assertThat(midpoint.longitude).isWithin(1e-6).of(180.0)

        val projection = RouteGeometry.project(
            coordinate = GeoCoordinate(0.001, 180.0),
            start = start,
            end = end
        )
        assertThat(projection.fraction).isWithin(1e-2).of(0.5)
        assertThat(projection.offRouteMeters).isWithin(5.0).of(111.2)
    }

    @Test
    fun aLongitudeOffTheMapWrapsRoundHoweverManyTurnsItIs() {
        val wrapped = mapOf(
            181.0 to -179.0,
            -181.0 to 179.0,
            359.5 to -0.5,
            -359.5 to 0.5,
            540.0 to 180.0,
            -540.0 to -180.0,
            730.0 to 10.0,
            -730.0 to -10.0
        )

        wrapped.forEach { (longitude, expected) ->
            assertWithMessage("$longitude").that(RouteGeometry.normalizedLongitude(longitude)).isEqualTo(expected)
            assertWithMessage("$longitude").that(RouteGeometry.normalizedLongitudeDelta(longitude)).isEqualTo(expected)
        }
    }

    @Test
    fun aLongitudeNearAnotherIsMovedByWholeTurnsAndOnlyWhereItMust() {
        assertThat(RouteGeometry.longitudeNear(-179.5, reference = 179.5)).isEqualTo(180.5)
        assertThat(RouteGeometry.longitudeNear(179.5, reference = -179.5)).isEqualTo(-180.5)
        assertThat(RouteGeometry.longitudeNear(-179.5, reference = 540.0)).isEqualTo(540.5)
        assertThat(RouteGeometry.longitudeNear(12.8257, reference = -100.1)).isEqualTo(12.8257)
        assertThat(RouteGeometry.longitudeNear(-180.0, reference = 0.0)).isEqualTo(-180.0)
    }

    @Test
    fun aLongitudeOnTheMapComesBackDigitForDigit() {
        listOf(0.0, 12.8257, -0.1, 1e-9, 179.99999999999997, -180.0, 180.0).forEach { longitude ->
            assertWithMessage("$longitude").that(RouteGeometry.normalizedLongitude(longitude)).isEqualTo(longitude)
        }
    }

    @Test
    fun bearingDifferenceWrapsCircularAnglesCorrectly() {
        assertThat(RouteGeometry.bearingDifference(350.0, 10.0)).isWithin(1e-6).of(20.0)
        assertThat(RouteGeometry.bearingDifference(180.0, 0.0)).isWithin(1e-6).of(180.0)
    }
}
