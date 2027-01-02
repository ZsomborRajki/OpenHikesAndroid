package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.random.Random

/** Trails laid out in meters north and east of a trailhead, and a hiker walking them. */
internal object FollowFixtures {
    private const val LATITUDE = 47.0
    private const val LONGITUDE = 12.0
    private const val WALKING_MPS = 1.4
    private const val POINT_SPACING_METERS = 10.0
    private const val START_MILLIS = 1_780_000_000_000L

    /**
     * How far a match may trail the hiker along their own leg: the end of the leg just walked is
     * tied with the place they are at, and nearer the last match ([RouteProfile.TIE_BREAK_TOLERANCE_METERS]).
     */
    const val LAG_METERS = RouteProfile.TIE_BREAK_TOLERANCE_METERS + 1.0

    /** A place, in meters north and east of the trailhead. */
    data class Spot(val north: Double, val east: Double = 0.0)

    fun coordinate(spot: Spot): GeoCoordinate = GeoCoordinate(
        latitude = LATITUDE + spot.north / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
        longitude = LONGITUDE + spot.east / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cos(LATITUDE * PI / 180.0))
    )

    /** A line through [corners], with a point about every [spacingMeters] along each leg. */
    fun line(vararg corners: Spot, spacingMeters: Double = POINT_SPACING_METERS): List<RouteCoordinate> =
        along(corners.toList(), spacingMeters).map { (spot, _) ->
            coordinate(spot).let { RouteCoordinate(it.latitude, it.longitude) }
        }

    /** [turnMeters] north and back, the way back [apartMeters] to the east of the way out. */
    fun outAndBack(turnMeters: Double, apartMeters: Double = 0.0): List<RouteCoordinate> =
        line(*outAndBackCorners(turnMeters, apartMeters).toTypedArray())

    fun outAndBackCorners(turnMeters: Double, apartMeters: Double): List<Spot> = listOfNotNull(
        Spot(0.0),
        Spot(turnMeters),
        Spot(turnMeters, apartMeters).takeIf { apartMeters > 0.0 },
        Spot(0.0, apartMeters)
    )

    /** Eight legs of [legMeters], [apartMeters] from each other, between two straight stretches of 600 m. */
    fun switchbackCorners(legMeters: Double, apartMeters: Double): List<Spot> = buildList {
        add(Spot(0.0))
        repeat(8) { leg ->
            val north = 600.0 + leg * apartMeters
            val sides = listOf(Spot(north), Spot(north, legMeters))
            addAll(if (leg % 2 == 0) sides else sides.reversed())
        }
        add(Spot(1_200.0 + 7 * apartMeters))
    }

    /** One accepted fix, [second] seconds in. A hiker standing still has no [course]. */
    fun fix(spot: Spot, course: Double?, second: Int): LocationFix {
        val place = coordinate(spot)
        return LocationFix(
            latitude = place.latitude,
            longitude = place.longitude,
            timestampEpochMillis = START_MILLIS + second * 1_000L,
            horizontalAccuracyMeters = 5.0,
            courseDegrees = course,
            speedMps = if (course == null) 0.0 else WALKING_MPS
        )
    }

    /**
     * A walk through [corners] with a fix about every [stepMeters], each up to [noiseMeters] off to
     * the north and to the east, with the course the hiker really has.
     */
    fun walk(
        corners: List<Spot>,
        stepMeters: Double = 7.0,
        noiseMeters: Double = 0.0,
        secondsApart: Int = 5
    ): List<LocationFix> {
        val random = Random(seed = 556)
        fun noise() = if (noiseMeters > 0.0) random.nextDouble(-noiseMeters, noiseMeters) else 0.0
        return along(corners, stepMeters).mapIndexed { index, (spot, course) ->
            fix(Spot(spot.north + noise(), spot.east + noise()), course, second = index * secondsApart)
        }
    }

    /** Every place about [spacingMeters] apart from the first corner to the last, and the way to it. */
    private fun along(corners: List<Spot>, spacingMeters: Double): List<Pair<Spot, Double>> = buildList {
        corners.zipWithNext().forEachIndexed { leg, (from, to) ->
            val north = to.north - from.north
            val east = to.east - from.east
            val course = (atan2(east, north) * 180.0 / PI + 360.0) % 360.0
            val steps = ceil(hypot(north, east) / spacingMeters).toInt()
            for (step in (if (leg == 0) 0 else 1)..steps) {
                val fraction = step.toDouble() / steps
                add(Spot(from.north + north * fraction, from.east + east * fraction) to course)
            }
        }
    }
}
