package app.openhikes.core.model

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * The points a recording begins with when it takes over from a trail walk under way (*Record
 * Instead*), and when the hike they belong to began.
 *
 * A walk keeps no fixes: it keeps which stretches of its trail it covered and which way, when it
 * began, how long it was active, and when it last matched the route. So what a recording is handed
 * is the trail's own line along those stretches, clocked from those figures. [carrying] builds it:
 *
 * - **The ground covered, and nothing between.** Each stretch becomes its own run, and a run the
 *   walk did not reach from the one before opens with [RecordingPointFlags.RESUMED], the flag a
 *   recording writes at its own pauses, so no distance or trail bridges it ([RouteBoundary]). A
 *   trail's own pause boundary cuts a run the same way.
 * - **The walk's clock, never a new one.** The first point is stamped with the walk's start and the
 *   last with its last match on the route, to the millisecond. Its active time is shared over the
 *   runs by length (no slower than [SLOWEST_WALKING_SPEED_MPS], so carried ground never reads as
 *   standing still), and the rest sits in the breaks between runs, or as a wait at the first point
 *   when there is no break. That is what lets [LibraryTotals] leave the ended walk out while a saved
 *   recording's clock covers it, so the same afternoon is never counted twice.
 * - **Only what the trail knows.** Heights come from the trail's plotted profile where it has
 *   them; speed and course are left empty. Every point is marked [RecordingPointFlags.CARRIED], so
 *   live and saved distance count the line in full however tightly it bends.
 *
 * The stretches say which way each was walked but not when, so those walked the way the walk is
 * going now are taken to come last. Nothing is carried for the ground between the trail and where
 * the hiker stands when the recording starts: the recording's first fix opens a new segment.
 *
 * @property clockMark the walk's clock as it was handed over, for the recording to carry on, so its
 * own points follow the carried ones whatever the device's wall clock did meanwhile.
 */
data class RecordingSeed(
    val startedAtEpochMillis: Long,
    val points: List<RecordingPoint>,
    val clockMark: HikeClockMark? = null
) {
    companion object {
        /** How good a fix a carried point claims: on the trail's line, not a match's slack. */
        const val CARRIED_ACCURACY_METERS = 10.0
        private const val SPARSE_LEG_SHARE = 0.5

        /**
         * The longest leg and time between two carried points: half of what the save's matcher calls
         * sparse, so a long straight drawn leg is never routed as one the recording lacks evidence for.
         */
        const val MAXIMUM_LEG_METERS = TrailMatcher.SPARSE_DISPLACEMENT_METERS * SPARSE_LEG_SHARE
        const val MAXIMUM_LEG_SECONDS = TrailMatcher.SPARSE_INTERVAL_SECONDS * SPARSE_LEG_SHARE
        private const val CLEAR_OF_STILLNESS = 1.5

        /**
         * The slowest pace carried ground is clocked at, clear of the rate below which moving time
         * calls a hiker stopped. Walk time past it was spent somewhere the coverage does not show.
         */
        val SLOWEST_WALKING_SPEED_MPS: Double = MovingTimeAccumulator.STILLNESS_RATE_MPS * CLEAR_OF_STILLNESS

        /** The least time a break takes, so the point after it is always later than the one before. */
        const val MINIMUM_BREAK_SECONDS = 1.0

        /**
         * What [walk] covered of [along], as the points a recording begins with, or `null` for a walk
         * that covered nothing or has no time between its start and its last match. [along] must be
         * the line the walk was measured on ([TrailWalkRecord.routeRevision]).
         */
        fun carrying(walk: TrailWalkRecord, along: RouteProfile): RecordingSeed? =
            WalkRecordingSeedBuilder.build(walk, along)
    }
}

private object WalkRecordingSeedBuilder {
    private const val JOIN_TOLERANCE_METERS = 1.0
    private const val MILLIS_PER_SECOND = 1_000.0
    private const val HALF = 0.5

    fun build(walk: TrailWalkRecord, along: RouteProfile): RecordingSeed? {
        val covered = buildRuns(walk.coverage, along)
        val totalMeters = covered.sumOf { it.meters }
        val pacing = if (totalMeters > 0.0) {
            computePacing(walk, overMeters = totalMeters, breaks = covered.size - 1)
        } else {
            null
        }
        return pacing?.let { assembleSeed(walk, covered, totalMeters, it) }
    }

    private fun assembleSeed(
        walk: TrailWalkRecord,
        covered: List<Run>,
        totalMeters: Double,
        pacing: Pacing
    ): RecordingSeed? {
        val carried = ArrayList<RecordingPoint>()
        var elapsedSeconds = 0.0
        if (pacing.waitSeconds > 0.0) {
            val firstVertex = covered.first().vertices.first()
            carried.add(pointFor(firstVertex, timestampMillis = walk.startedAtEpochMillis, opensRun = false))
            elapsedSeconds += pacing.waitSeconds
        }
        for ((index, run) in covered.withIndex()) {
            if (index > 0) elapsedSeconds += pacing.perBreakSeconds
            val runSeconds = pacing.movingSeconds * run.meters / totalMeters
            appendRunPoints(
                target = carried,
                run = run,
                schedule = RunSchedule(
                    startedAtMillis = walk.startedAtEpochMillis,
                    startOffsetSeconds = elapsedSeconds,
                    takingSeconds = runSeconds,
                    opensRun = carried.isNotEmpty()
                )
            )
            elapsedSeconds += runSeconds
        }
        if (carried.isEmpty()) return null
        enforceMonotonicEndpoints(
            points = carried,
            startedAtMillis = walk.startedAtEpochMillis,
            endedAtMillis = walk.lastActivityAtEpochMillis
        )
        return RecordingSeed(startedAtEpochMillis = walk.startedAtEpochMillis, points = carried)
    }

    private fun enforceMonotonicEndpoints(
        points: MutableList<RecordingPoint>,
        startedAtMillis: Long,
        endedAtMillis: Long
    ) {
        points[0] = points[0].copy(timestampEpochMillis = startedAtMillis)
        val lastIdx = points.lastIndex
        points[lastIdx] = points[lastIdx].copy(timestampEpochMillis = endedAtMillis)
        if (lastIdx >= 2 && endedAtMillis - startedAtMillis >= lastIdx) {
            for (i in 1 until lastIdx) {
                val minAllowed = points[i - 1].timestampEpochMillis + 1L
                if (points[i].timestampEpochMillis < minAllowed) {
                    points[i] = points[i].copy(timestampEpochMillis = minAllowed)
                }
            }
            for (i in (lastIdx - 1) downTo 1) {
                val maxAllowed = points[i + 1].timestampEpochMillis - 1L
                if (points[i].timestampEpochMillis > maxAllowed) {
                    points[i] = points[i].copy(timestampEpochMillis = maxAllowed)
                }
            }
        }
    }

    private fun computePacing(walk: TrailWalkRecord, overMeters: Double, breaks: Int): Pacing? {
        val endedAtMillis = walk.lastActivityAtEpochMillis
        val elapsedSeconds = (endedAtMillis - walk.startedAtEpochMillis) / MILLIS_PER_SECOND
        if (elapsedSeconds <= 0.0) return null
        val active = min(walk.activeSeconds(endedAtMillis), elapsedSeconds)
        val walking = min(
            if (active > 0.0) active else elapsedSeconds,
            overMeters / RecordingSeed.SLOWEST_WALKING_SPEED_MPS
        )
        val idle = elapsedSeconds - walking
        return when {
            breaks <= 0 -> {
                val wait = if (idle >= RecordingSeed.MINIMUM_BREAK_SECONDS) idle else 0.0
                Pacing(movingSeconds = elapsedSeconds - wait, perBreakSeconds = 0.0, waitSeconds = wait)
            }
            else -> {
                val eachBreak = max(idle / breaks, RecordingSeed.MINIMUM_BREAK_SECONDS)
                if (elapsedSeconds > eachBreak * breaks) {
                    Pacing(
                        movingSeconds = elapsedSeconds - eachBreak * breaks,
                        perBreakSeconds = eachBreak,
                        waitSeconds = 0.0
                    )
                } else {
                    Pacing(
                        movingSeconds = elapsedSeconds * HALF,
                        perBreakSeconds = elapsedSeconds * HALF / breaks,
                        waitSeconds = 0.0
                    )
                }
            }
        }
    }

    private fun buildRuns(coverage: TrailWalkCoverage, profile: RouteProfile): List<Run> {
        val samples = profile.samples
        val covered = ArrayList<Run>()
        var previousStretch: DirectedStretch? = null
        for (stretch in orderedStretches(coverage)) {
            var pieces = linesCovering(stretch.range, profile, samples)
            if (stretch.back) {
                pieces = pieces.reversed().map { it.reversed() }
            }
            if (pieces.isEmpty()) continue
            if (previousStretch != null && stretch.joins(previousStretch, profile.pauseDistances)) {
                val previous = covered.removeAt(covered.lastIndex)
                covered.add(Run(previous.vertices + pieces.first().drop(1)))
                pieces = pieces.drop(1)
            }
            for (piece in pieces) {
                covered.add(Run(piece))
            }
            previousStretch = stretch
        }
        return covered.filter { it.meters > 0.0 }
    }

    private fun orderedStretches(coverage: TrailWalkCoverage): List<DirectedStretch> {
        val out = coverage.walkedTowardsEnd.map { DirectedStretch(it, back = false) }
        val back = coverage.walkedTowardsStart.reversed().map { DirectedStretch(it, back = true) }
        return if (coverage.direction == TrailWalkDirection.TOWARDS_END) back + out else out + back
    }

    private fun linesCovering(
        range: ClosedFloatingPointRange<Double>,
        profile: RouteProfile,
        samples: List<ElevationSample>
    ): List<List<Vertex>> {
        var reached = max(0.0, range.start)
        return profile.stretches(range).map { coords ->
            val vertices = ArrayList<Vertex>(coords.size)
            var traveled = reached
            for (index in coords.indices) {
                if (index > 0) {
                    traveled += RouteGeometry.distanceMeters(coords[index - 1], coords[index])
                }
                vertices.add(Vertex(coords[index], CarriedHeights.at(samples, traveled)))
            }
            reached = traveled
            vertices
        }
    }

    private fun appendRunPoints(target: MutableList<RecordingPoint>, run: Run, schedule: RunSchedule) {
        val first = run.vertices.firstOrNull() ?: return
        val meters = run.meters
        target.add(
            pointFor(
                vertex = first,
                timestampMillis = schedule.startedAtMillis +
                    (schedule.startOffsetSeconds * MILLIS_PER_SECOND).roundToLong(),
                opensRun = schedule.opensRun
            )
        )
        var currentOffsetSeconds = schedule.startOffsetSeconds
        for (index in 1 until run.vertices.size) {
            val from = run.vertices[index - 1]
            val to = run.vertices[index]
            val legMeters = RouteGeometry.distanceMeters(from.coordinate, to.coordinate)
            if (legMeters <= 0.0 || meters <= 0.0) continue
            val legSeconds = schedule.takingSeconds * legMeters / meters
            val steps = max(
                1,
                ceil(
                    max(
                        legMeters / RecordingSeed.MAXIMUM_LEG_METERS,
                        legSeconds / RecordingSeed.MAXIMUM_LEG_SECONDS
                    )
                ).toInt()
            )
            for (step in 1..steps) {
                val fraction = step.toDouble() / steps.toDouble()
                val stepTimestamp = schedule.startedAtMillis +
                    ((currentOffsetSeconds + legSeconds * fraction) * MILLIS_PER_SECOND).roundToLong()
                target.add(
                    interpolatedPoint(from = from, to = to, fraction = fraction, timestampMillis = stepTimestamp)
                )
            }
            currentOffsetSeconds += legSeconds
        }
    }

    private fun interpolatedPoint(from: Vertex, to: Vertex, fraction: Double, timestampMillis: Long): RecordingPoint {
        if (fraction >= 1.0) return pointFor(to, timestampMillis, opensRun = false)
        val lowElev = from.elevationMeters
        val highElev = to.elevationMeters
        val elevation = if (lowElev != null && highElev != null) {
            lowElev + (highElev - lowElev) * fraction
        } else {
            null
        }
        return pointFor(
            vertex = Vertex(
                coordinate = RouteGeometry.interpolate(from.coordinate, to.coordinate, fraction),
                elevationMeters = elevation
            ),
            timestampMillis = timestampMillis,
            opensRun = false
        )
    }

    private fun pointFor(vertex: Vertex, timestampMillis: Long, opensRun: Boolean): RecordingPoint = RecordingPoint(
        latitude = vertex.coordinate.latitude,
        longitude = vertex.coordinate.longitude,
        timestampEpochMillis = timestampMillis,
        horizontalAccuracyMeters = RecordingSeed.CARRIED_ACCURACY_METERS,
        elevationMeters = vertex.elevationMeters,
        flags = if (opensRun) {
            RecordingPointFlags.CARRIED or RecordingPointFlags.RESUMED
        } else {
            RecordingPointFlags.CARRIED
        }
    )

    private data class DirectedStretch(val range: ClosedFloatingPointRange<Double>, val back: Boolean) {
        fun joins(previous: DirectedStretch, pauses: List<Double>): Boolean {
            val reached = if (previous.back) previous.range.start else previous.range.endInclusive
            val start = if (back) range.endInclusive else range.start
            if (abs(reached - start) > JOIN_TOLERANCE_METERS) return false

            // A pause has one distance but two places. As in RouteProfile.stretches, a lower
            // bound on the pause belongs to the segment after it, an upper bound to the one before.
            val arrivalSegment = pauses.partitionPoint { it < reached || (it == reached && previous.back) }
            val departureSegment = pauses.partitionPoint { it < start || (it == start && !back) }
            return arrivalSegment == departureSegment
        }
    }

    private data class Pacing(val movingSeconds: Double, val perBreakSeconds: Double, val waitSeconds: Double)

    private data class Vertex(val coordinate: GeoCoordinate, val elevationMeters: Double?)

    private data class RunSchedule(
        val startedAtMillis: Long,
        val startOffsetSeconds: Double,
        val takingSeconds: Double,
        val opensRun: Boolean
    )

    private class Run(val vertices: List<Vertex>) {
        val meters: Double = RouteGeometry.lengthMeters(vertices.map { it.coordinate })
    }
}

/** The trail's plotted heights, read between the profile's samples. */
private object CarriedHeights {
    fun at(samples: List<ElevationSample>, distanceMeters: Double): Double? {
        val first = samples.firstOrNull() ?: return null
        val last = samples.last()
        return when {
            distanceMeters <= first.distanceMeters -> first.elevationMeters
            distanceMeters >= last.distanceMeters -> last.elevationMeters
            else -> interpolated(samples, distanceMeters)
        }
    }

    private fun interpolated(samples: List<ElevationSample>, distanceMeters: Double): Double {
        val upper = samples.partitionPoint { it.distanceMeters < distanceMeters }.coerceIn(1, samples.lastIndex)
        val below = samples[upper - 1]
        val above = samples[upper]
        val span = above.distanceMeters - below.distanceMeters
        return if (span <= 0.0) {
            above.elevationMeters
        } else {
            below.elevationMeters + (above.elevationMeters - below.elevationMeters) *
                (distanceMeters - below.distanceMeters) / span
        }
    }
}
