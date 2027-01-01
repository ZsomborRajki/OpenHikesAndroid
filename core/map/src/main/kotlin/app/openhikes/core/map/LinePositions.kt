package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteGeometry
import kotlin.math.abs
import org.maplibre.spatialk.geojson.Position

/** The positions MapLibre draws one line through [coordinates] from, the short way at every step. */
internal fun toLinePositions(coordinates: List<GeoCoordinate>): List<Position> =
    coordinates.map { it.toPosition() }.takingTheShortWay()

internal fun GeoCoordinate.toPosition(): Position = Position(longitude = longitude, latitude = latitude)

/**
 * This line with every step taken the short way. MapLibre joins two points by their numbers, so a step
 * over the 180° meridian would be drawn around the whole world. The line runs on past ±180 instead, and
 * MapLibre draws the part beyond at the other edge of the world too (`wrap` in geojson-vt). A line that
 * never crosses is returned as it is.
 */
internal fun List<Position>.takingTheShortWay(): List<Position> {
    if ((1..lastIndex).none { abs(this[it].longitude - this[it - 1].longitude) > HALF_TURN_DEGREES }) return this
    var previous = first().longitude
    return map { position ->
        previous = RouteGeometry.longitudeNear(position.longitude, previous)
        if (previous == position.longitude) position else Position(previous, position.latitude)
    }
}

private const val HALF_TURN_DEGREES = 180.0
