package app.openhikes.core.model

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

internal object RouteStepTransforms {
    private const val MILLIS_PER_SECOND = 1_000.0

    fun replaced(
        line: List<RouteCoordinate>,
        startMeters: Double,
        endMeters: Double,
        path: RoutePath
    ): List<RouteCoordinate> {
        val sides = RouteStepSides.split(line, startMeters, endMeters) ?: return line
        sides.tail[0] = sides.tail[0].copy(provenance = RouteProvenance.INFERRED, boundary = null)
        val way = between(path.points, after = sides.head.lastOrNull(), before = sides.tail.firstOrNull())
        val drawn = ArrayList<RouteCoordinate>(sides.head.size + way.size + sides.tail.size)
        drawn.addAll(sides.head)
        drawn.addAll(way)
        drawn.addAll(sides.tail)
        val pausedSeconds = RouteTrim.recordedSeconds(drawn) - RouteTrim.recordedSeconds(line)
        val stop = if (pausedSeconds > 0.0) pauseAfter(sides.head, pausedSeconds) else null
        return if (stop == null) {
            drawn
        } else {
            ArrayList<RouteCoordinate>(drawn.size + 1).apply {
                addAll(sides.head)
                add(stop)
                addAll(way)
                addAll(sides.tail)
            }
        }
    }

    /**
     * Takes the stretch out, leaving a pause where it was. One that reaches an end of [line] has nothing
     * past it to pause before, so it is a cut, and takes the pause at its other edge with it.
     */
    fun paused(line: List<RouteCoordinate>, startMeters: Double, endMeters: Double): List<RouteCoordinate> {
        val distances = RouteTrim.distances(line)
        val total = distances.last()
        return when {
            startMeters <= 0.0 -> RouteTrim.trimmed(line, endMeters, total, distances)
            endMeters >= total -> RouteTrim.trimmed(line, 0.0, startMeters, distances)
            else -> {
                val sides = RouteStepSides.split(line, startMeters, endMeters, distances) ?: return line
                sides.tail[0] = sides.tail[0].copy(boundary = RouteBoundary.PAUSED, provenance = null)
                sides.head + sides.tail
            }
        }
    }

    fun turned(line: List<RouteCoordinate>): List<RouteCoordinate> {
        val last = line.lastIndex
        return List(line.size) { index ->
            val point = line[last - index]
            val incoming = if (index == 0) null else line[last - index + 1]
            point.copy(boundary = incoming?.boundary, provenance = incoming?.provenance)
        }
    }

    fun withoutTimes(line: List<RouteCoordinate>): List<RouteCoordinate> =
        line.map { it.copy(timestampEpochMillis = null) }

    fun returning(line: List<RouteCoordinate>): List<RouteCoordinate> =
        withoutTimes(turned(line)).mapIndexed { index, point ->
            if (index > 0 && !point.isPauseBoundary) point.copy(provenance = RouteProvenance.INFERRED) else point
        }

    /**
     * Joins the end of [line] to its start along [path]. A path found while an end of the line stood
     * across a pause that an earlier step now takes off is joined across a pause of its own there, or
     * the ride would be walked ground.
     */
    fun closed(line: List<RouteCoordinate>, path: RoutePath): List<RouteCoordinate> {
        val first = line.firstOrNull()
        val last = line.lastOrNull()
        if (first == null || last == null || isSameSpot(first, last)) return line
        val way = path.points.toMutableList()
        val beginsApart = way.isNotEmpty() && !isSameSpot(last, way.first())
        val endsApart = way.isNotEmpty() && !isSameSpot(way.last(), first)
        if (beginsApart) way[0] = way[0].copy(boundary = RouteBoundary.PAUSED, provenance = null)
        val home = RouteCoordinate(
            latitude = first.latitude,
            longitude = first.longitude,
            elevationMeters = first.elevationMeters,
            provenance = if (endsApart) null else RouteProvenance.INFERRED,
            boundary = if (endsApart) RouteBoundary.PAUSED else null
        )
        return line + between(way, after = last, before = home) + home
    }

    fun rotated(line: List<RouteCoordinate>, meters: Double): List<RouteCoordinate> {
        val distances = RouteTrim.distances(line)
        val total = distances.lastOrNull()
        if (total == null || meters <= 0.0 || meters >= total) return line
        val onward = RouteTrim.trimmed(line, meters, total, distances)
        val round = RouteTrim.trimmed(line, 0.0, meters, distances).toMutableList()
        val seam = onward.lastOrNull()
        val begun = round.firstOrNull()
        return if (seam == null || begun == null) {
            line
        } else {
            if (isSameSpot(seam, begun)) {
                round.removeAt(0)
            } else {
                round[0] = round[0].copy(provenance = RouteProvenance.INFERRED, boundary = null)
            }
            withoutTimes(onward + round)
        }
    }

    fun isSameFix(one: RouteCoordinate?, other: RouteCoordinate?): Boolean = one != null &&
        other != null &&
        one.latitude == other.latitude &&
        one.longitude == other.longitude &&
        one.timestampEpochMillis == other.timestampEpochMillis

    private fun pauseAfter(head: List<RouteCoordinate>, seconds: Double): RouteCoordinate? {
        val spot = head.lastOrNull()
        val began = head.lastOrNull { it.timestampEpochMillis != null }?.timestampEpochMillis
        return if (spot != null && began != null) {
            RouteCoordinate(
                latitude = spot.latitude,
                longitude = spot.longitude,
                elevationMeters = spot.elevationMeters,
                timestampEpochMillis = began + (seconds * MILLIS_PER_SECOND).roundToLong(),
                boundary = RouteBoundary.PAUSED
            )
        } else {
            null
        }
    }

    private fun between(
        points: List<RouteCoordinate>,
        after: RouteCoordinate?,
        before: RouteCoordinate?
    ): List<RouteCoordinate> {
        var start = 0
        var end = points.size
        if (start < end && after != null && isSameSpot(after, points[start])) start += 1
        if (start < end && before != null && isSameSpot(before, points[end - 1])) end -= 1
        return if (start < end) points.subList(start, end) else emptyList()
    }

    private fun isSameSpot(one: RouteCoordinate, other: RouteCoordinate): Boolean =
        RouteGeometry.distanceMeters(one.coordinate, other.coordinate) <= RouteSteps.JOIN_METERS
}

/**
 * Route between the same vertices that [RouteStep.Replace] will join when replayed. A snapped cut
 * can retain a pause on either side, putting its join far from the unsnapped handle on the map.
 */
fun RouteTrimLine.replacementEndpoints(startMeters: Double, endMeters: Double): Pair<GeoCoordinate, GeoCoordinate>? {
    val sides = RouteStepSides.split(route, startMeters, endMeters, distances) ?: return null
    return sides.head.last().coordinate to sides.tail.first().coordinate
}

private object RouteStepSides {
    data class Sides(val head: MutableList<RouteCoordinate>, val tail: MutableList<RouteCoordinate>)

    fun split(
        line: List<RouteCoordinate>,
        startMeters: Double,
        endMeters: Double,
        distances: List<Double> = RouteTrim.distances(line)
    ): Sides? {
        val total = distances.lastOrNull()
        val lower = max(startMeters, 0.0)
        val upper = if (total != null) min(endMeters, total) else 0.0
        if (total == null || line.isEmpty() || upper <= lower) return null

        val head = sliceHead(line, distances, lower)
        val tail = sliceTail(line, distances, upper, total)
        val headEnd = absorbHeadPauses(head, line, distances)
        val tailBegin = absorbTailPauses(tail, line, distances)
        val indicesDisjoint = headEnd == null || tailBegin == null || headEnd < tailBegin
        val valid = head.isNotEmpty() && tail.isNotEmpty() && indicesDisjoint
        return if (valid) Sides(head = head, tail = tail) else null
    }

    private fun sliceHead(
        line: List<RouteCoordinate>,
        distances: List<Double>,
        lower: Double
    ): MutableList<RouteCoordinate> = if (lower > 0.0) {
        RouteTrim.trimmed(line, 0.0, lower, distances).toMutableList()
    } else {
        mutableListOf(line.first())
    }

    private fun sliceTail(
        line: List<RouteCoordinate>,
        distances: List<Double>,
        upper: Double,
        total: Double
    ): MutableList<RouteCoordinate> = if (upper < total) {
        RouteTrim.trimmed(line, upper, total, distances).toMutableList()
    } else {
        mutableListOf(line.last())
    }

    private fun absorbHeadPauses(
        head: MutableList<RouteCoordinate>,
        line: List<RouteCoordinate>,
        distances: List<Double>
    ): Int? {
        val headEnd = wholeIndex(head.lastOrNull(), index = head.lastIndex, line = line) ?: return null
        var next = headEnd + 1
        while (next < line.size && line[next].isPauseBoundary) {
            head.add(line[next])
            next += 1
        }
        if (next == headEnd + 1) {
            var scan = next
            while (scan < line.size && distances[scan] == distances[headEnd] && !line[scan].isPauseBoundary) {
                scan += 1
            }
            if (scan < line.size && distances[scan] == distances[headEnd] && line[scan].isPauseBoundary) {
                while (scan < line.size && line[scan].isPauseBoundary) {
                    scan += 1
                }
                head.addAll(line.subList(next, scan))
                next = scan
            }
        }
        return next - 1
    }

    private fun absorbTailPauses(
        tail: MutableList<RouteCoordinate>,
        line: List<RouteCoordinate>,
        distances: List<Double>
    ): Int? {
        val tailBegin = wholeIndex(tail.firstOrNull(), index = line.size - tail.size, line = line) ?: return null
        var anchor = tailBegin
        if (anchor > 0 && !line[anchor].isPauseBoundary) {
            var scan = anchor - 1
            while (scan > 0 && distances[scan] == distances[anchor] && !line[scan].isPauseBoundary) {
                scan -= 1
            }
            if (scan > 0 && distances[scan] == distances[anchor] && line[scan].isPauseBoundary) {
                anchor = scan
            }
        }
        return if (anchor > 0 && line[anchor].isPauseBoundary) {
            var stopped = anchor - 1
            while (stopped > 0 && line[stopped].isPauseBoundary) {
                stopped -= 1
            }
            tail.removeAt(0)
            tail.addAll(0, line.subList(stopped, tailBegin + 1))
            stopped
        } else {
            tailBegin
        }
    }

    /**
     * Index in [line] of the whole fix at the cut edge of a side. The head is always a prefix of [line] and
     * the tail always a suffix, so the edge's index follows from the side's length. Searching for the fix
     * instead picks the wrong copy where a segment repeats its neighbor's last fix without timestamps,
     * which leaves a stray one-point segment. Returns `null` when the edge is an interpolated point.
     */
    private fun wholeIndex(point: RouteCoordinate?, index: Int, line: List<RouteCoordinate>): Int? =
        index.takeIf { point != null && it in line.indices && RouteStepTransforms.isSameFix(line[it], point) }
}
