package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.round
import kotlinx.serialization.Serializable

/**
 * Turn instruction at a trail fork or pronounced junction.
 */
@Serializable
enum class JunctionManeuver(val storedId: String) {
    KEEP_LEFT("keepLeft"),
    KEEP_RIGHT("keepRight"),
    SHARP_LEFT("sharpLeft"),
    SHARP_RIGHT("sharpRight"),
    STRAIGHT("straight"),
    TURN_LEFT("turnLeft"),
    TURN_RIGHT("turnRight");

    enum class Side {
        AHEAD,
        LEFT,
        RIGHT
    }

    val side: Side
        get() = when (this) {
            KEEP_LEFT, TURN_LEFT, SHARP_LEFT -> Side.LEFT
            KEEP_RIGHT, TURN_RIGHT, SHARP_RIGHT -> Side.RIGHT
            STRAIGHT -> Side.AHEAD
        }
}

/**
 * Single junction along a trail with maneuvers for both travel directions.
 */
@Serializable
data class TrailJunction(
    val distanceMeters: Double,
    val towardsEnd: JunctionManeuver?,
    val towardsStart: JunctionManeuver?
) {
    fun maneuver(direction: TrailWalkDirection): JunctionManeuver? = when (direction) {
        TrailWalkDirection.TOWARDS_END -> towardsEnd
        TrailWalkDirection.TOWARDS_START -> towardsStart
    }
}

/**
 * Availability of spoken junction guidance for the current engine and app language.
 */
enum class JunctionSpeechStatus {
    IDLE,
    INITIALIZING,
    READY,
    UNSUPPORTED_LANGUAGE,
    FAILED;

    val isUnavailable: Boolean
        get() = this == UNSUPPORTED_LANGUAGE || this == FAILED
}

/**
 * Spoken/haptic cue due for an upcoming trail junction.
 */
data class JunctionCue(val junctionIndex: Int, val maneuver: JunctionManeuver, val metersAhead: Double?) {
    val isImminent: Boolean
        get() = metersAhead == null

    fun roundedAheadValue(unit: DistanceUnit): Double? {
        val raw = metersAhead?.takeIf { it.isFinite() } ?: return null
        return when (unit) {
            DistanceUnit.METRIC -> max(METRIC_STEP_METERS, round(raw / METRIC_STEP_METERS) * METRIC_STEP_METERS)
            DistanceUnit.IMPERIAL -> {
                val feet = raw * FEET_PER_METER
                max(IMPERIAL_STEP_FEET, round(feet / IMPERIAL_STEP_FEET) * IMPERIAL_STEP_FEET)
            }
        }
    }

    companion object {
        const val METRIC_STEP_METERS = 10.0
        const val IMPERIAL_STEP_FEET = 50.0
        private const val FEET_PER_METER = 3.280839895
    }
}

/**
 * Stateful fix-by-fix junction announcer deciding when advance (150 m) and imminent (30 m)
 * turn warnings are due, with direction hysteresis, reversal filtering, and re-arming.
 */
class JunctionAnnouncer(junctions: List<TrailJunction>, initialDirection: TrailWalkDirection? = null) {
    val junctions: List<TrailJunction> = junctions.sortedBy { it.distanceMeters }

    var direction: TrailWalkDirection? = initialDirection
        private set

    private var anchorMeters: Double? = null
    private var reversalRun: Int = 0
    private val spoken: MutableMap<SpokenKey, Stage> = HashMap()

    fun advance(distanceMeters: Double, isOnTrail: Boolean): JunctionCue? {
        if (!isOnTrail || !distanceMeters.isFinite()) return null
        updateDirection(distanceMeters)
        rearm(distanceMeters)
        val currentDirection = direction
        val pending = currentDirection?.let { nextPending(distanceMeters, it) }
        return if (currentDirection == null || pending == null) {
            null
        } else {
            resolveCue(index = pending.first, ahead = pending.second, currentDirection = currentDirection)
        }
    }

    fun forgetPosition() {
        anchorMeters = null
        reversalRun = 0
    }

    /**
     * An announcer for [junctions] read again over more (or less) of the graph that keeps the
     * travel direction, the position it was tracking, and every cue already said for a junction
     * found again within [SAME_JUNCTION_METERS], so a late download never repeats a warning and a
     * turn already said still holds the next junction back.
     */
    fun replacingJunctions(junctions: List<TrailJunction>): JunctionAnnouncer {
        val replaced = JunctionAnnouncer(junctions, direction)
        replaced.anchorMeters = anchorMeters
        replaced.reversalRun = reversalRun
        for ((key, stage) in spoken) {
            val index = replaced.indexOfJunctionAt(this.junctions[key.index].distanceMeters) ?: continue
            val replacedKey = SpokenKey(index = index, direction = key.direction)
            replaced.spoken[replacedKey] = maxOf(replaced.spoken[replacedKey] ?: stage, stage)
        }
        return replaced
    }

    /** The junction nearest [distanceMeters] along the line, if one is within [SAME_JUNCTION_METERS]. */
    fun indexOfJunctionAt(distanceMeters: Double): Int? = junctions.indices
        .filter { abs(junctions[it].distanceMeters - distanceMeters) <= SAME_JUNCTION_METERS }
        .minByOrNull { abs(junctions[it].distanceMeters - distanceMeters) }

    /**
     * Returns whether a cue previously emitted for [junctionIndex] along [queuedDirection] is now
     * behind the hiker or obsolete due to a direction reversal.
     */
    fun hasPassed(junctionIndex: Int, queuedDirection: TrailWalkDirection, distanceMeters: Double): Boolean {
        val currentDirection = direction
        val junction = junctions.getOrNull(junctionIndex)
        return when {
            !distanceMeters.isFinite() -> false
            currentDirection != null && currentDirection != queuedDirection -> true
            junction == null -> true
            queuedDirection == TrailWalkDirection.TOWARDS_END -> junction.distanceMeters - distanceMeters < 0.0
            else -> distanceMeters - junction.distanceMeters < 0.0
        }
    }

    private fun resolveCue(index: Int, ahead: Double, currentDirection: TrailWalkDirection): JunctionCue? {
        val maneuver = junctions[index].maneuver(currentDirection) ?: return null
        val key = SpokenKey(index = index, direction = currentDirection)
        return when {
            ahead <= IMMINENT_METERS -> {
                spoken[key] = Stage.IMMINENT
                JunctionCue(junctionIndex = index, maneuver = maneuver, metersAhead = null)
            }
            ahead > AHEAD_FLOOR_METERS && !spoken.containsKey(key) -> {
                spoken[key] = Stage.AHEAD
                JunctionCue(junctionIndex = index, maneuver = maneuver, metersAhead = ahead)
            }
            else -> null
        }
    }

    private fun updateDirection(distance: Double) {
        val anchor = anchorMeters
        val currentDirection = direction
        when {
            anchor == null -> anchorMeters = distance
            currentDirection == null -> detectInitialDirection(anchor, distance)
            else -> trackReversal(currentDirection, anchor, distance)
        }
    }

    private fun detectInitialDirection(anchor: Double, distance: Double) {
        val step = distance - anchor
        if (step >= DIRECTION_STEP_METERS) {
            direction = TrailWalkDirection.TOWARDS_END
            anchorMeters = distance
        } else if (step <= -DIRECTION_STEP_METERS) {
            direction = TrailWalkDirection.TOWARDS_START
            anchorMeters = distance
        }
    }

    private fun trackReversal(currentDirection: TrailWalkDirection, anchor: Double, distance: Double) {
        val back = if (currentDirection == TrailWalkDirection.TOWARDS_END) anchor - distance else distance - anchor
        if (back <= 0.0) {
            anchorMeters = distance
            reversalRun = 0
        } else {
            reversalRun = if (back >= REVERSAL_METERS) reversalRun + 1 else 0
            if (reversalRun >= REVERSAL_FIXES) {
                direction = if (currentDirection == TrailWalkDirection.TOWARDS_END) {
                    TrailWalkDirection.TOWARDS_START
                } else {
                    TrailWalkDirection.TOWARDS_END
                }
                anchorMeters = distance
                reversalRun = 0
            }
        }
    }

    private fun rearm(distance: Double) {
        val iterator = spoken.entries.iterator()
        while (iterator.hasNext()) {
            val key = iterator.next().key
            if (abs(junctions[key.index].distanceMeters - distance) > REARM_METERS) {
                iterator.remove()
            }
        }
    }

    private fun nextPending(distance: Double, currentDirection: TrailWalkDirection): Pair<Int, Double>? {
        val indices = if (currentDirection == TrailWalkDirection.TOWARDS_END) {
            junctions.indices
        } else {
            junctions.indices.reversed()
        }
        var found: Pair<Int, Double>? = null
        var blocked = false
        for (index in indices) {
            if (found != null || blocked) break
            val evaluation = evaluateJunction(index, distance, currentDirection)
            when (evaluation) {
                JunctionEvaluation.Skip -> Unit
                JunctionEvaluation.Stop -> blocked = true
                is JunctionEvaluation.Ready -> found = evaluation.index to evaluation.ahead
            }
        }
        return found
    }

    private fun evaluateJunction(
        index: Int,
        distance: Double,
        currentDirection: TrailWalkDirection
    ): JunctionEvaluation {
        val junction = junctions[index]
        val ahead = if (currentDirection == TrailWalkDirection.TOWARDS_END) {
            junction.distanceMeters - distance
        } else {
            distance - junction.distanceMeters
        }
        val alreadyImminent = spoken[SpokenKey(index, currentDirection)] == Stage.IMMINENT
        return when {
            ahead <= -PASSED_METERS -> JunctionEvaluation.Skip
            ahead > AHEAD_METERS -> JunctionEvaluation.Stop
            junction.maneuver(currentDirection) == null -> JunctionEvaluation.Skip
            alreadyImminent && ahead > 0.0 -> JunctionEvaluation.Stop
            alreadyImminent -> JunctionEvaluation.Skip
            else -> JunctionEvaluation.Ready(index, ahead)
        }
    }

    private sealed interface JunctionEvaluation {
        data object Skip : JunctionEvaluation
        data object Stop : JunctionEvaluation
        data class Ready(val index: Int, val ahead: Double) : JunctionEvaluation
    }

    private data class SpokenKey(val index: Int, val direction: TrailWalkDirection)

    private enum class Stage {
        AHEAD,
        IMMINENT
    }

    companion object {
        const val AHEAD_METERS = 150.0
        const val AHEAD_FLOOR_METERS = 70.0
        const val IMMINENT_METERS = 30.0
        const val PASSED_METERS = 10.0
        const val DIRECTION_STEP_METERS = 10.0
        const val REVERSAL_METERS = 30.0
        const val REVERSAL_FIXES = 2
        const val REARM_METERS = 250.0

        /**
         * Two reads of one junction stand this close along the line: a node's coordinates differ
         * by centimeters between sources.
         */
        const val SAME_JUNCTION_METERS = 1.0
    }
}

/**
 * Geometry-only detector finding clear bends along a [RouteProfile]. It knows nothing of other
 * paths, so walk junction warnings never use it (see [TrailJunctionFinder]); route editing still
 * uses its bends as stretch bounds.
 */
object RouteTurnJunctionDetector {
    private const val MIN_COORDINATES_FOR_TURN = 3
    private const val LOOK_DISTANCE_METERS = 25.0
    private const val MIN_JUNCTION_SPACING_METERS = 40.0
    private const val TURN_ANGLE_MIN_DEGREES = 50.0
    private const val SHARP_TURN_ANGLE_DEGREES = 115.0
    private const val RAD_TO_DEG = 180.0 / PI

    fun detect(profile: RouteProfile): List<TrailJunction> {
        val total = profile.totalDistanceMeters
        if (profile.coordinates.size < MIN_COORDINATES_FOR_TURN || total < LOOK_DISTANCE_METERS * 2) {
            return emptyList()
        }
        val found = ArrayList<TrailJunction>()
        var lastJunctionDistance = -MIN_JUNCTION_SPACING_METERS
        for (run in continuousRuns(profile)) {
            val runStartDist = profile.distances[run.first]
            val runEndDist = profile.distances[run.last]
            if (run.last - run.first + 1 < MIN_COORDINATES_FOR_TURN ||
                runEndDist - runStartDist < LOOK_DISTANCE_METERS * 2
            ) {
                continue
            }
            for (index in (run.first + 1) until run.last) {
                val junction = detectAtVertex(profile, run, index, lastJunctionDistance)
                if (junction != null) {
                    found.add(junction)
                    lastJunctionDistance = junction.distanceMeters
                }
            }
        }
        return found
    }

    private fun continuousRuns(profile: RouteProfile): List<IntRange> {
        val lastIndex = profile.coordinates.lastIndex
        if (lastIndex < 0) return emptyList()
        val runs = ArrayList<IntRange>()
        var start = 0
        for (index in 0 until lastIndex) {
            if (profile.pausedSegments.contains(index)) {
                runs.add(start..index)
                start = index + 1
            }
        }
        runs.add(start..lastIndex)
        return runs
    }

    private fun detectAtVertex(
        profile: RouteProfile,
        run: IntRange,
        index: Int,
        lastJunctionDistance: Double
    ): TrailJunction? {
        val dist = profile.distances[index]
        val runStartDist = profile.distances[run.first]
        val runEndDist = profile.distances[run.last]
        val withinRun = dist - runStartDist >= LOOK_DISTANCE_METERS &&
            runEndDist - dist >= LOOK_DISTANCE_METERS
        val spacedOut = dist - lastJunctionDistance >= MIN_JUNCTION_SPACING_METERS
        if (!withinRun || !spacedOut) return null
        val before = coordinateInRun(profile, run, dist - LOOK_DISTANCE_METERS)
        val after = coordinateInRun(profile, run, dist + LOOK_DISTANCE_METERS)
        val signedTurn = signedTurnDegrees(before, profile.coordinates[index], after)
        return if (abs(signedTurn) < TURN_ANGLE_MIN_DEGREES) {
            null
        } else {
            TrailJunction(
                distanceMeters = dist,
                towardsEnd = maneuverForSignedAngle(signedTurn),
                towardsStart = maneuverForSignedAngle(-signedTurn)
            )
        }
    }

    private fun coordinateInRun(profile: RouteProfile, run: IntRange, targetDistance: Double): GeoCoordinate {
        val startDist = profile.distances[run.first]
        val endDist = profile.distances[run.last]
        return when {
            targetDistance <= startDist -> profile.coordinates[run.first]
            targetDistance >= endDist -> profile.coordinates[run.last]
            else -> interpolateInRun(profile, run, targetDistance)
        }
    }

    private fun interpolateInRun(profile: RouteProfile, run: IntRange, targetDistance: Double): GeoCoordinate {
        var low = run.first
        var high = run.last
        while (low < high) {
            val mid = (low + high) ushr 1
            if (profile.distances[mid] < targetDistance) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        val upper = low.coerceIn(run.first + 1, run.last)
        val lower = upper - 1
        val span = profile.distances[upper] - profile.distances[lower]
        return if (span <= 0.0) {
            profile.coordinates[upper]
        } else {
            val fraction = (targetDistance - profile.distances[lower]) / span
            RouteGeometry.interpolate(profile.coordinates[lower], profile.coordinates[upper], fraction)
        }
    }

    private fun maneuverForSignedAngle(signedDegrees: Double): JunctionManeuver {
        val isSharp = abs(signedDegrees) >= SHARP_TURN_ANGLE_DEGREES
        return if (signedDegrees > 0.0) {
            if (isSharp) JunctionManeuver.SHARP_LEFT else JunctionManeuver.TURN_LEFT
        } else {
            if (isSharp) JunctionManeuver.SHARP_RIGHT else JunctionManeuver.TURN_RIGHT
        }
    }

    private fun signedTurnDegrees(before: GeoCoordinate, at: GeoCoordinate, after: GeoCoordinate): Double {
        val (inX, inY) = RouteGeometry.localOffset(before, at)
        val (outX, outY) = RouteGeometry.localOffset(at, after)
        val cross = inX * outY - inY * outX
        val dot = inX * outX + inY * outY
        return atan2(cross, dot) * RAD_TO_DEG
    }
}
