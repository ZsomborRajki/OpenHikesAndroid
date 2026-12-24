package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * One day of the sun over a place: from solar midnight to solar midnight, around the noon between them.
 * Worked out on the phone from a time and a position alone, for a walk no forecast is there for
 * ([WalkDusk]).
 *
 * ## Why the sun's day, and not the calendar's
 *
 * A calendar day needs a time zone, and without a forecast nobody has said which one the trail is in:
 * the phone's may be set to another. It also ends at the wrong moment. In summer the light goes after
 * midnight by the clock in much of the north (00:42 in Helsinki at midsummer), so the calendar would
 * put the coming dusk in tomorrow and look a day too far. The sun's own midnight always lies between
 * one dusk and the next dawn, on either side of the date line and whatever the clocks do.
 *
 * ## The equations
 *
 * Those of NOAA's Solar Calculator (https://gml.noaa.gov/grad/solcalc/calcdetails.html), after Jean
 * Meeus, *Astronomical Algorithms*. NOAA gives them as good to a minute up to 72° of latitude, and to
 * ten beyond. The horizon is a level one at sea level: a ridge that hides the sun does not end the
 * light.
 *
 * NOAA's own code turns the sun's place at one time of the day into the hour it sinks, and takes the
 * place again at that hour. Around the first evening that gets dark after the light nights of the far
 * north and south, the sun is still too high for that at noon and low enough by midnight, so the hour
 * is looked for between the two instead: it is there if the sun is above the line at noon and below it
 * at midnight.
 */
class SolarDay private constructor(private val coordinate: GeoCoordinate, private val number: Double) {
    /** Noon by the mean sun, which the equation of time leads to the true one. */
    private val meanNoonEpochMillis = number * DAY_MILLIS + HALF_DAY_MILLIS - eastMillis(coordinate)

    internal val noonEpochMillis: Long = sundialEpochMillis(meanNoonEpochMillis)

    /** The midnight that ends the day. */
    internal val midnightEpochMillis: Long = sundialEpochMillis(meanNoonEpochMillis + HALF_DAY_MILLIS)

    /**
     * When the sun goes down, or `null` on a day it does not: it is up, or down, all day. No screen
     * shows it: it is what a forecast and an almanac can be compared with.
     */
    internal val sunsetEpochMillis: Long?
        get() = sinksToEpochMillis(SUNSET_ZENITH_DEGREES)

    /**
     * When the sun is 6° below the horizon and too little light is left to walk by, or `null` on a day
     * without that moment. There is one on the milder days of the polar night too, when it gets light
     * without a sunrise.
     */
    val civilDuskEpochMillis: Long?
        get() = sinksToEpochMillis(CIVIL_DUSK_ZENITH_DEGREES)

    operator fun contains(epochMillis: Long): Boolean = numberOf(epochMillis, coordinate) == number

    /** Halves the time from noon to midnight, in which the sun only sinks, down to the moment it crosses. */
    private fun sinksToEpochMillis(zenithDegrees: Double): Long? {
        val cosZenith = cos(zenithDegrees * RADIANS)
        var above = noonEpochMillis
        var below = midnightEpochMillis
        if (cosZenithAt(above) <= cosZenith || cosZenithAt(below) > cosZenith) return null
        while (below - above > 1L) {
            val between = (above + below) / 2
            if (cosZenithAt(between) > cosZenith) above = between else below = between
        }
        return above
    }

    /** The cosine of the angle between the sun and the point overhead: the higher the sun, the larger. */
    private fun cosZenithAt(epochMillis: Long): Double {
        val sun = sunAt(epochMillis.toDouble())
        val hourAngle = (epochMillis - meanNoonEpochMillis + sun.aheadOfClockMillis) / DAY_MILLIS * FULL_TURN
        val latitude = coordinate.latitude * RADIANS
        return sin(latitude) * sin(sun.declination) + cos(latitude) * cos(sun.declination) * cos(hourAngle)
    }

    /**
     * The sun at one moment.
     *
     * @property declination how far north of the equator it stands, in radians.
     * @property aheadOfClockMillis the equation of time: how far the sundial is ahead of the mean sun.
     */
    private class Sun(val declination: Double, val aheadOfClockMillis: Double)

    companion object {
        private const val SUNSET_ZENITH_DEGREES = 90.833
        private const val CIVIL_DUSK_ZENITH_DEGREES = 96.0

        private const val DAY_MILLIS = 86_400_000.0
        private const val HALF_DAY_MILLIS = DAY_MILLIS / 2.0
        private const val FULL_TURN = 2.0 * PI
        private const val FULL_TURN_DEGREES = 360.0
        private const val RADIANS = PI / 180.0

        /** January 1, 2000, 12:00 UTC, from which NOAA's equations count Julian centuries. */
        private const val J2000_EPOCH_MILLIS = 946_728_000_000.0
        private const val JULIAN_CENTURY_MILLIS = 36_525.0 * DAY_MILLIS

        /** The day of the sun at [coordinate] that [epochMillis] falls in. */
        fun containing(epochMillis: Long, coordinate: GeoCoordinate): SolarDay =
            SolarDay(coordinate, numberOf(epochMillis, coordinate))

        /** Days since 1970 by a sundial at [coordinate]. */
        private fun numberOf(epochMillis: Long, coordinate: GeoCoordinate): Double {
            val sundialMillis =
                epochMillis + eastMillis(coordinate) + sunAt(epochMillis.toDouble()).aheadOfClockMillis
            return floor(sundialMillis / DAY_MILLIS)
        }

        /** When the sundial shows what the mean sun does at [meanEpochMillis]. */
        private fun sundialEpochMillis(meanEpochMillis: Double): Long =
            (meanEpochMillis - sunAt(meanEpochMillis).aheadOfClockMillis).toLong()

        /** How long before Greenwich the sun reaches [coordinate]. */
        private fun eastMillis(coordinate: GeoCoordinate): Double =
            coordinate.longitude / FULL_TURN_DEGREES * DAY_MILLIS

        /** NOAA's equations, with its names in the comments; `t` is in Julian centuries, angles in radians. */
        @Suppress("MagicNumber") // The coefficients are the equations: names would hide which is which.
        private fun sunAt(epochMillis: Double): Sun {
            val t = (epochMillis - J2000_EPOCH_MILLIS) / JULIAN_CENTURY_MILLIS
            // Geometric mean longitude and anomaly, eccentricity of the earth's orbit, equation of center.
            val meanLongitude = (280.46646 + t * (36_000.76983 + t * 0.0003032)) * RADIANS
            val anomaly = (357.52911 + t * (35_999.05029 - t * 0.0001537)) * RADIANS
            val eccentricity = 0.016708634 - t * (0.000042037 + t * 0.0000001267)
            val center = sin(anomaly) * (1.914602 - t * (0.004817 + t * 0.000014)) +
                sin(2 * anomaly) * (0.019993 - t * 0.000101) +
                sin(3 * anomaly) * 0.000289
            // Apparent longitude, and the obliquity of the ecliptic corrected for nutation.
            val node = (125.04 - 1_934.136 * t) * RADIANS
            val apparentLongitude = meanLongitude + (center - 0.00569 - 0.00478 * sin(node)) * RADIANS
            val obliquitySeconds = 21.448 - t * (46.8150 + t * (0.00059 - t * 0.001813))
            val obliquity = (23.0 + (26.0 + obliquitySeconds / 60.0) / 60.0 + 0.00256 * cos(node)) * RADIANS
            // Equation of time.
            val y = tan(obliquity / 2).let { it * it }
            val aheadRadians = y * sin(2 * meanLongitude) -
                2 * eccentricity * sin(anomaly) +
                4 * eccentricity * y * sin(anomaly) * cos(2 * meanLongitude) -
                y * y * sin(4 * meanLongitude) / 2 -
                1.25 * eccentricity * eccentricity * sin(2 * anomaly)
            return Sun(
                declination = asin(sin(obliquity) * sin(apparentLongitude)),
                aheadOfClockMillis = aheadRadians / FULL_TURN * DAY_MILLIS
            )
        }
    }
}
