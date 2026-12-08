package app.openhikes.core.model

import kotlin.math.cos
import kotlin.math.pow

/** Unit a map scale bar is labeled in. */
enum class MapScaleUnit {
    METERS,
    KILOMETERS,
    FEET,
    MILES
}

/**
 * A map scale bar: the round ground distance it stands for and how wide to draw it.
 */
data class MapScaleBar(val value: Int, val unit: MapScaleUnit, val widthDp: Double)

/**
 * What the map camera currently says about scale: its [zoom], and how many meters on the ground
 * one density-independent pixel covers at the center of the map.
 */
data class MapScaleReading(val zoom: Double, val metersPerDp: Double)

/**
 * Pure rules for the map's scale bar.
 *
 * The bar always stands for a round distance (1, 2, or 5 times a power of ten) in the hiker's own
 * units, and is as wide as that distance is on the map, never wider than the room it is given.
 * Metric maps switch from meters to kilometers at 1 km; imperial maps from feet to miles at 1 mi.
 */
object MapScaleBarPolicy {
    private const val EARTH_CIRCUMFERENCE_METERS = 40_075_016.686
    private const val TILE_SIZE_DP = 512.0
    private const val MAX_MERCATOR_LATITUDE = 85.051129
    private const val METERS_PER_KILOMETER = 1_000.0
    private const val METERS_PER_FOOT = 0.3048
    private const val METERS_PER_MILE = 1_609.344
    private const val LARGEST_SMALL_UNIT_EXPONENT = 3
    private const val LARGEST_LARGE_UNIT_EXPONENT = 4
    private const val DECIMAL_BASE = 10.0
    private val ROUND_FACTORS = listOf(1, 2, 5)

    /** Last feet value before the bar switches to miles; 5,000 ft would be all but a mile. */
    private const val LARGEST_FEET_VALUE = 2_000

    /**
     * Meters covered by one dp at [latitude] and [zoom] on the Web Mercator map, whose world is
     * 512dp wide at zoom 0 and doubles with every level.
     */
    fun metersPerDp(latitude: Double, zoom: Double): Double {
        val clampedLatitude = latitude.coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE)
        val worldWidthDp = TILE_SIZE_DP * 2.0.pow(zoom)
        return EARTH_CIRCUMFERENCE_METERS * cos(Math.toRadians(clampedLatitude)) / worldWidthDp
    }

    fun reading(latitude: Double, zoom: Double): MapScaleReading =
        MapScaleReading(zoom = zoom, metersPerDp = metersPerDp(latitude, zoom))

    /**
     * The widest round-distance bar that fits in [maxWidthDp], or `null` when the scale is unknown
     * or not even the smallest distance fits.
     */
    fun resolve(metersPerDp: Double, maxWidthDp: Double, unit: DistanceUnit): MapScaleBar? {
        if (!metersPerDp.isFinite() || metersPerDp <= 0.0 || maxWidthDp <= 0.0) return null
        val maxMeters = metersPerDp * maxWidthDp
        return candidates(unit)
            .lastOrNull { it.meters <= maxMeters }
            ?.let { MapScaleBar(value = it.value, unit = it.unit, widthDp = it.meters / metersPerDp) }
    }

    private data class Candidate(val value: Int, val unit: MapScaleUnit, val meters: Double)

    // Built once: resolve runs on every camera frame, which must not allocate.
    private val metricCandidates: List<Candidate> =
        roundValues(LARGEST_SMALL_UNIT_EXPONENT)
            .filter { it < METERS_PER_KILOMETER }
            .map { Candidate(it, MapScaleUnit.METERS, it.toDouble()) } +
            roundValues(LARGEST_LARGE_UNIT_EXPONENT)
                .map { Candidate(it, MapScaleUnit.KILOMETERS, it * METERS_PER_KILOMETER) }

    private val imperialCandidates: List<Candidate> =
        roundValues(LARGEST_SMALL_UNIT_EXPONENT)
            .filter { it <= LARGEST_FEET_VALUE }
            .map { Candidate(it, MapScaleUnit.FEET, it * METERS_PER_FOOT) } +
            roundValues(LARGEST_LARGE_UNIT_EXPONENT)
                .map { Candidate(it, MapScaleUnit.MILES, it * METERS_PER_MILE) }

    /** Round distances in ascending order of ground length. */
    private fun candidates(unit: DistanceUnit): List<Candidate> = when (unit) {
        DistanceUnit.METRIC -> metricCandidates
        DistanceUnit.IMPERIAL -> imperialCandidates
    }

    /** 1, 2, 5, 10, 20, 50, … up to 5 × 10^[largestExponent]. */
    private fun roundValues(largestExponent: Int): List<Int> = (0..largestExponent).flatMap { exponent ->
        val magnitude = DECIMAL_BASE.pow(exponent).toInt()
        ROUND_FACTORS.map { it * magnitude }
    }
}
