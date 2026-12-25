package app.openhikes.core.model

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Pure-JVM route trimming and active-recording-clock utilities.
 *
 * Cuts fall along [RouteProfile]'s cumulative walked-distance axis (zero length across [RouteBoundary.PAUSED]).
 * Cuts between vertices interpolate coordinates, finite elevation, and timestamps; cuts within [SNAP_METERS]
 * of an existing point snap to it so dragging a handle back restores the exact original vertex.
 */
object RouteTrim {
    /** Snap tolerance in meters for locking a cut to an existing point rather than interpolating beside it. */
    const val SNAP_METERS = 0.5
    private const val MILLIS_PER_SECOND = 1_000.0

    /**
     * Bitmask naming route ends where a cut standing on the end itself also strips the pause at that end.
     */
    @JvmInline
    value class EndPauses(val rawValue: Int) {
        val isEmpty: Boolean
            get() = rawValue == 0

        operator fun contains(other: EndPauses): Boolean = (rawValue and other.rawValue) == other.rawValue

        operator fun plus(other: EndPauses): EndPauses = EndPauses(rawValue or other.rawValue)

        operator fun minus(other: EndPauses): EndPauses = EndPauses(rawValue and other.rawValue.inv())

        companion object {
            val NONE = EndPauses(0)
            val START = EndPauses(1 shl 0)
            val END = EndPauses(1 shl 1)
        }
    }

    /**
     * Cumulative walked distances along [route], ascending, adding zero across [RouteBoundary.PAUSED] legs.
     */
    fun distances(route: List<RouteCoordinate>): List<Double> {
        val result = ArrayList<Double>(route.size)
        var cumulative = 0.0
        var previous: RouteCoordinate? = null
        for (point in route) {
            cumulative += previous?.let { RouteGeometry.legMeters(it, point) } ?: 0.0
            result.add(cumulative)
            previous = point
        }
        return result
    }

    /**
     * Returns the slice of [route] between [startMeters] and [endMeters], or empty when fewer than two points
     * or zero length remain.
     */
    fun trimmed(
        route: List<RouteCoordinate>,
        startMeters: Double,
        endMeters: Double,
        distances: List<Double> = distances(route),
        takingOff: EndPauses = EndPauses.NONE
    ): List<RouteCoordinate> {
        val cuts = if (route.size == distances.size) {
            RouteTrimCuts.between(distances, startMeters, endMeters, takingOff)
        } else {
            null
        }
        if (cuts == null) return emptyList()
        val kept = assembleTrimmedSlice(route, distances, cuts)
        return if (kept.size <= 1) {
            emptyList()
        } else {
            finalizeTrimmedEndpoints(kept, cuts, route, distances)
            kept
        }
    }

    /**
     * What [trimmed] keeps of the route [line] was made from, by index: a cut moved at drag rate then
     * copies none of it, however long. `null` where [trimmed] is empty.
     */
    fun span(
        line: RouteProfile,
        startMeters: Double,
        endMeters: Double,
        takingOff: EndPauses = EndPauses.NONE
    ): RouteTrimSpan? {
        val coordinates = line.coordinates
        val distances = line.distances
        val cuts = RouteTrimCuts.between(distances, startMeters, endMeters, takingOff) ?: return null
        fun spotOnLeg(lower: Int, meters: Double): GeoCoordinate {
            val fraction = legFraction(meters, lower = lower, upper = lower + 1, distances = distances)
            return RouteGeometry.interpolate(coordinates[lower], coordinates[lower + 1], fraction)
        }
        return RouteTrimSpan(
            firstIndex = cuts.head.index,
            lastIndex = cuts.tail.index,
            startSpot = if (cuts.head.splitsLeg) spotOnLeg(cuts.head.index - 1, cuts.startMeters) else null,
            endSpot = if (cuts.tail.splitsLeg) spotOnLeg(cuts.tail.index, cuts.endMeters) else null
        ).takeIf { it.pointCount > 1 }
    }

    private fun assembleTrimmedSlice(
        route: List<RouteCoordinate>,
        distances: List<Double>,
        cuts: RouteTrimCuts
    ): MutableList<RouteCoordinate> {
        val firstWhole = cuts.head.index
        val lastWhole = cuts.tail.index
        val kept = ArrayList<RouteCoordinate>(max(2, lastWhole - firstWhole + 3))
        if (cuts.head.splitsLeg) {
            kept.add(interpolatePoint(cuts.startMeters, firstWhole - 1, firstWhole, route, distances))
        }
        if (firstWhole <= lastWhole) {
            kept.addAll(route.subList(firstWhole, lastWhole + 1))
        }
        if (cuts.tail.splitsLeg) {
            kept.add(interpolatePoint(cuts.endMeters, lastWhole, lastWhole + 1, route, distances))
        }
        return kept
    }

    private fun finalizeTrimmedEndpoints(
        kept: MutableList<RouteCoordinate>,
        cuts: RouteTrimCuts,
        route: List<RouteCoordinate>,
        distances: List<Double>
    ) {
        val (head, tail) = cuts
        if (!head.splitsLeg && kept[0].timestampEpochMillis == null) {
            val index = head.index
            val inferred = timeAt(distances[index], lower = index, upper = index, route = route, distances = distances)
            kept[0] = kept[0].copy(timestampEpochMillis = inferred)
        }
        if (!tail.splitsLeg && kept[kept.lastIndex].timestampEpochMillis == null) {
            val index = tail.index
            val inferred = timeAt(distances[index], lower = index, upper = index, route = route, distances = distances)
            kept[kept.lastIndex] = kept[kept.lastIndex].copy(timestampEpochMillis = inferred)
        }
        if (head.splitsLeg || head.index > 0) {
            kept[0] = kept[0].copy(boundary = null, provenance = null)
        }
    }

    /**
     * Sum of active recording intervals between stamped points in [route], excluding paused gaps
     * while preserving elapsed time across untimed inferred stretches.
     */
    fun recordedSeconds(route: List<RouteCoordinate>): Double {
        var totalSeconds = 0.0
        var beganMillis: Long? = null
        var isPaused = false
        for (point in route) {
            if (point.isPauseBoundary) isPaused = true
            val arrived = point.timestampEpochMillis ?: continue
            val start = beganMillis
            if (start != null && !isPaused && arrived > start) {
                totalSeconds += (arrived - start) / MILLIS_PER_SECOND
            }
            beganMillis = arrived
            isPaused = false
        }
        return totalSeconds
    }

    /**
     * Interpolates the clock at [targetMeters] on the leg between [lower] and [upper] from the nearest
     * enclosing stamped points, returning `null` if either side is untimed or a pause separates them.
     */
    fun timeAt(
        targetMeters: Double,
        lower: Int,
        upper: Int,
        route: List<RouteCoordinate>,
        distances: List<Double>
    ): Long? {
        val before = (lower downTo 0).firstOrNull { route[it].timestampEpochMillis != null }
        val after = (upper..route.lastIndex).firstOrNull { route[it].timestampEpochMillis != null }
        return if (before == null || after == null) {
            null
        } else {
            val isPaused = ((before + 1)..after).any { route[it].isPauseBoundary }
            timeBetween(targetMeters, before, after, isPaused, route, distances)
        }
    }

    /**
     * The clock at [targetMeters] between the stamped points at [before] and [after], the nearest on
     * either side. `null` where a pause lies between them ([isPaused]).
     */
    @Suppress("LongParameterList")
    internal fun timeBetween(
        targetMeters: Double,
        before: Int,
        after: Int,
        isPaused: Boolean,
        route: List<RouteCoordinate>,
        distances: List<Double>
    ): Long? {
        val began = route[before].timestampEpochMillis
        val arrived = route[after].timestampEpochMillis
        return when {
            began == null || arrived == null -> null
            after <= before -> began
            isPaused -> null
            else -> {
                val span = distances[after] - distances[before]
                val fraction = if (span > 0.0) (targetMeters - distances[before]) / span else 0.0
                began + ((arrived - began).toDouble() * fraction).roundToLong()
            }
        }
    }

    private fun legFraction(targetMeters: Double, lower: Int, upper: Int, distances: List<Double>): Double {
        val length = distances[upper] - distances[lower]
        return if (length > 0.0) (targetMeters - distances[lower]) / length else 0.0
    }

    private fun interpolatePoint(
        targetMeters: Double,
        lower: Int,
        upper: Int,
        route: List<RouteCoordinate>,
        distances: List<Double>
    ): RouteCoordinate {
        val from = route[lower]
        val to = route[upper]
        val fraction = legFraction(targetMeters, lower = lower, upper = upper, distances = distances)
        val coordinate = RouteGeometry.interpolate(from.coordinate, to.coordinate, fraction)
        val lowElev = from.elevationMeters?.takeIf { it.isFinite() }
        val highElev = to.elevationMeters?.takeIf { it.isFinite() }
        val elevation = if (lowElev != null && highElev != null) {
            lowElev + (highElev - lowElev) * fraction
        } else {
            null
        }
        val timestamp = timeAt(targetMeters, lower = lower, upper = upper, route = route, distances = distances)
        return RouteCoordinate(
            latitude = coordinate.latitude,
            longitude = coordinate.longitude,
            elevationMeters = elevation,
            timestampEpochMillis = timestamp,
            motion = to.motion,
            provenance = to.provenance
        )
    }
}

/**
 * Part of a line said by the indices of its points, so that a cut can move at drag rate and leave the
 * line itself alone.
 *
 * [startSpot] and [endSpot] are where a cut falls between two points: on the leg that arrives at
 * [firstIndex], and on the one that leaves [lastIndex]. Where both fall on one leg, [firstIndex] is
 * the point after [lastIndex] and no whole point is kept.
 */
data class RouteTrimSpan(
    val firstIndex: Int,
    val lastIndex: Int,
    val startSpot: GeoCoordinate? = null,
    val endSpot: GeoCoordinate? = null
) {
    val pointCount: Int
        get() = max(lastIndex - firstIndex + 1, 0) + (if (startSpot != null) 1 else 0) + (if (endSpot != null) 1 else 0)

    /**
     * The part of this span on the legs between the points of [points], a run of neighbors on the
     * line, or `null` where it holds no leg or part of one.
     */
    fun within(points: IntRange): RouteTrimSpan? = RouteTrimSpan(
        firstIndex = max(firstIndex, points.first),
        lastIndex = min(lastIndex, points.last),
        startSpot = startSpot?.takeIf { firstIndex > points.first && firstIndex <= points.last },
        endSpot = endSpot?.takeIf { lastIndex >= points.first && lastIndex < points.last }
    ).takeIf { it.pointCount > 1 }

    companion object {
        /** All of [line], with nothing cut. */
        fun whole(line: RouteProfile): RouteTrimSpan =
            RouteTrimSpan(firstIndex = 0, lastIndex = line.coordinates.lastIndex)
    }
}

/** Where a trim's two cuts fall on a line, by the distance walked to each of its points. */
private data class RouteTrimCuts(val head: Cut, val tail: Cut, val startMeters: Double, val endMeters: Double) {
    /**
     * The outermost point a cut keeps, by [index]. A cut that [splitsLeg] falls on the leg past it and
     * keeps the piece of that leg too.
     */
    data class Cut(val index: Int, val splitsLeg: Boolean = false)

    companion object {
        fun between(
            distances: List<Double>,
            startMeters: Double,
            endMeters: Double,
            takingOff: RouteTrim.EndPauses
        ): RouteTrimCuts? {
            val total = distances.lastOrNull() ?: 0.0
            val start = min(max(startMeters, 0.0), total)
            val end = min(max(endMeters, 0.0), total)
            return if (distances.size <= 1 || end <= start) {
                null
            } else {
                RouteTrimCuts(
                    startMeters = start,
                    endMeters = end,
                    head = startCut(distances, start, isCut = start > 0.0 || RouteTrim.EndPauses.START in takingOff),
                    tail = endCut(distances, end, isCut = end < total || RouteTrim.EndPauses.END in takingOff)
                )
            }
        }

        private fun startCut(distances: List<Double>, start: Double, isCut: Boolean): Cut {
            if (!isCut) return Cut(index = 0)
            val upper = min(distances.partitionPoint { it <= start }, distances.lastIndex)
            val lower = max(upper - 1, 0)
            return when {
                start - distances[lower] <= RouteTrim.SNAP_METERS -> Cut(index = lower)
                distances[upper] - start <= RouteTrim.SNAP_METERS -> Cut(index = upper)
                else -> Cut(index = upper, splitsLeg = true)
            }
        }

        private fun endCut(distances: List<Double>, end: Double, isCut: Boolean): Cut {
            if (!isCut) return Cut(index = distances.lastIndex)
            val upper = min(distances.partitionPoint { it < end }, distances.lastIndex)
            val lower = max(upper - 1, 0)
            return when {
                distances[upper] - end <= RouteTrim.SNAP_METERS -> Cut(index = upper)
                end - distances[lower] <= RouteTrim.SNAP_METERS -> Cut(index = lower)
                else -> Cut(index = lower, splitsLeg = true)
            }
        }
    }
}
