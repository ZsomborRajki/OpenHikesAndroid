package app.openhikes.core.model

import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * What the Trail Stats widget reads off the two payloads beyond the Trail widget's chips: the figures
 * of its grid. When a walk arrives and the shape of the route's climb, further down this file, are
 * read by both widgets.
 *
 * The Trail widget is a map with up to three chips on it. Trail Stats turns that round: the figures
 * lead and the map keeps a narrow panel, so it has room for the ones the chips leave out of a
 * glance: the low and the high point, the descent, the climb still ahead and the time spent. As with
 * the chips, a missing figure is left out, never drawn as a dash, and the presentation layer
 * formats each one once.
 */
object TrailStatsFigures {
    /** How many figures the large size's grid has room for. */
    const val GRID_LIMIT = 6

    /** The least time spent worth stating: in a walk's first minute, “0 min” says only that it began. */
    const val SHORTEST_ELAPSED_SECONDS = 60.0

    /**
     * The Trail Stats widget's grid for a trail, most useful first, leaving out what its heading
     * already says.
     *
     * Under way, the heading is the time and the distance left, so the grid is the climb ahead, the
     * height the hiker is at and the one they are going to, then what is behind them. The route's
     * own climb and descent come last, and are drawn only where a figure before them is missing.
     * With nobody on the trail the heading is its length, climb and descent, so the grid is the two
     * heights those run between.
     */
    fun trailGrid(
        snapshot: SharedTrailSnapshot,
        limit: Int = GRID_LIMIT,
        isWalkLive: Boolean = true
    ): List<TrailWidgetMetricCandidate> {
        val candidates = if (snapshot.isUnderWay) {
            listOf(
                ascentLeftCandidate(snapshot.walk?.ascentLeftMeters),
                TrailWidgetPolicy.finiteCandidate(
                    TrailWidgetMetricKind.CURRENT_ELEVATION,
                    snapshot.liveFix?.elevationMeters
                ),
                TrailWidgetPolicy.finiteCandidate(TrailWidgetMetricKind.HIGH_POINT, snapshot.elevationHighMeters),
                // Time spent runs on with the clock: a walk no longer live has none to state.
                elapsedCandidate(snapshot.walk?.activeSeconds?.takeIf { isWalkLive }),
                TrailWidgetPolicy.positiveCandidate(TrailWidgetMetricKind.DISTANCE, snapshot.coveredMeters),
                TrailWidgetPolicy.positiveCandidate(TrailWidgetMetricKind.LENGTH, snapshot.totalDistanceMeters),
                TrailWidgetPolicy.positiveCandidate(TrailWidgetMetricKind.ASCENT, snapshot.elevationGainMeters),
                TrailWidgetPolicy.positiveCandidate(TrailWidgetMetricKind.DESCENT, snapshot.elevationLossMeters)
            )
        } else {
            listOf(
                TrailWidgetPolicy.finiteCandidate(TrailWidgetMetricKind.HIGH_POINT, snapshot.elevationHighMeters),
                TrailWidgetPolicy.finiteCandidate(TrailWidgetMetricKind.LOW_POINT, snapshot.elevationLowMeters)
            )
        }
        return TrailWidgetPolicy.selectBand(candidates, limit)
    }

    /**
     * The Trail Stats widget's grid for a recording: everything it measures but its clock, which is
     * the heading. A recording has no length and no profile, so the large size draws these four in
     * place of the profile.
     */
    fun recordingGrid(snapshot: SharedRecordingSnapshot, limit: Int = GRID_LIMIT): List<TrailWidgetMetricCandidate> =
        TrailWidgetPolicy.selectBand(
            listOf(
                TrailWidgetPolicy.positiveCandidate(TrailWidgetMetricKind.DISTANCE, snapshot.distanceMeters),
                TrailWidgetPolicy.positiveCandidate(TrailWidgetMetricKind.AVERAGE_SPEED, snapshot.averageSpeedMps),
                TrailWidgetPolicy.positiveCandidate(TrailWidgetMetricKind.ASCENT, snapshot.elevationGainMeters),
                TrailWidgetPolicy.positiveCandidate(TrailWidgetMetricKind.POINTS, snapshot.pointCount.toDouble())
            ),
            limit
        )

    /** A trail's climb and descent, the figures under its length while nobody is on it. */
    fun climbAndDescent(snapshot: SharedTrailSnapshot): List<TrailWidgetMetricCandidate> = listOfNotNull(
        TrailWidgetPolicy.positiveCandidate(TrailWidgetMetricKind.ASCENT, snapshot.elevationGainMeters),
        TrailWidgetPolicy.positiveCandidate(TrailWidgetMetricKind.DESCENT, snapshot.elevationLossMeters)
    )

    /** What the line still climbs ahead of a walk; absent with nothing left to climb, as a flat route's ascent is. */
    fun ascentLeftCandidate(meters: Double?): TrailWidgetMetricCandidate? =
        if (meters != null && meters.isFinite() && meters.roundToLong() > 0L) {
            TrailWidgetMetricCandidate(kind = TrailWidgetMetricKind.ASCENT_LEFT, rawValue = meters)
        } else {
            null
        }

    private fun elapsedCandidate(seconds: Double?): TrailWidgetMetricCandidate? =
        if (seconds != null && seconds.isFinite() && seconds >= SHORTEST_ELAPSED_SECONDS) {
            TrailWidgetMetricCandidate(kind = TrailWidgetMetricKind.ELAPSED, rawValue = seconds)
        } else {
            null
        }
}

/**
 * Whether somebody is on this trail: a position on it, or a walk along it. It is what turns the
 * Trail Stats widget from describing a trail to describing a walk.
 */
val SharedTrailSnapshot.isUnderWay: Boolean
    get() = liveFix != null || walk != null

/** How much of the route the walk under way has covered, in meters, or `null` with no walk. */
val SharedTrailSnapshot.coveredMeters: Double?
    get() = walk?.let { walk ->
        val fraction = if (walk.coveredFraction.isFinite()) walk.coveredFraction.coerceIn(0.0, 1.0) else 0.0
        fraction * totalDistanceMeters
    }

/**
 * When the walk under way reaches the end it is going for, at its own pace: [SharedTrailSnapshot.Walk.secondsLeft]
 * after this payload was written. `null` with no walk, for one that is paused or finished, and for
 * one with no estimate.
 *
 * A clock time holds between two writes, which a time left does not: the widget is redrawn far less
 * often than the walk moves, and “arrive about 16:40” is as true ten minutes later as it was when
 * written.
 */
val SharedTrailSnapshot.arrivalEpochMillis: Long?
    get() {
        val walk = walk?.takeIf { it.state == SharedTrailSnapshot.Walk.State.ACTIVE } ?: return null
        val seconds = walk.secondsLeft?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        return updatedAtEpochMillis + (seconds * MILLIS_PER_SECOND).roundToLong()
    }

/**
 * Until when this payload's walk may be shown as one going on now: [TrailWidgetPolicy.WALK_LIVE_FOR_MILLIS]
 * after it was written, for a walk that is moving. `null` where nothing in it runs on by itself: no
 * walk, or one that is paused or finished, whose figures stay as true as when they were written.
 *
 * A moving walk writes again whenever it gets somewhere. One that has gone longer without a write
 * has stopped moving, or stopped being followed: the system ended the app, or it crashed. Either
 * way its time left, its arrival and its time spent would read as live and are not, while where it
 * got to on the route stays true.
 */
val SharedTrailSnapshot.walkLiveUntilEpochMillis: Long?
    get() = walk
        ?.takeIf { it.state == SharedTrailSnapshot.Walk.State.ACTIVE }
        ?.let { updatedAtEpochMillis + TrailWidgetPolicy.WALK_LIVE_FOR_MILLIS }

/** Whether this payload's figures that run on with the clock are still the walk's own at [nowEpochMillis]. */
fun SharedTrailSnapshot.isWalkLiveAt(nowEpochMillis: Long): Boolean =
    walkLiveUntilEpochMillis?.let { nowEpochMillis < it } ?: true

/** [arrivalEpochMillis] while a widget drawn at [nowEpochMillis] may still name it: ahead, and of a walk still live. */
fun SharedTrailSnapshot.arrivalStatedAt(nowEpochMillis: Long): Long? =
    arrivalEpochMillis?.takeIf { it > nowEpochMillis && isWalkLiveAt(nowEpochMillis) }

/**
 * The walk's time left as a widget drawn at [nowEpochMillis] may still state it, or `null`.
 *
 * Nothing counts the estimate down between two writes, so a walk under way gives it up with the
 * arrival it gives ([arrivalStatedAt]). A paused walk has no arrival to pass, and keeps its own.
 */
fun SharedTrailSnapshot.secondsLeftStatedAt(nowEpochMillis: Long): Double? {
    val walk = walk ?: return null
    val isMoving = walk.state == SharedTrailSnapshot.Walk.State.ACTIVE
    return walk.secondsLeft
        ?.takeIf { it.isFinite() && it > 0.0 }
        ?.takeIf { !isMoving || arrivalStatedAt(nowEpochMillis) != null }
}

/**
 * The part of the route behind the hiker, as shares of its length, or `null` with no position on it.
 *
 * By where they are and not by how much they have covered, which says how much was walked and not
 * where. A walk back to the stored start has the rest of the route behind it, and a trail followed
 * with no walk reads as going for the stored end. A walk whose direction is not decided yet has an
 * empty part behind it: what is left of it may already be told as the way back ([WalkTimeLeft]).
 */
val SharedTrailSnapshot.shareBehind: ClosedFloatingPointRange<Double>?
    get() = fractionComplete?.let { position ->
        val walk = walk ?: return@let 0.0..position
        when (walk.direction) {
            TrailWalkDirection.TOWARDS_END -> 0.0..position
            TrailWalkDirection.TOWARDS_START -> position..1.0
            null -> position..position
        }
    }

/**
 * The shape of the route's climb, with the hiker on it while there is a live fix, or `null` for a
 * route with no heights.
 */
val SharedTrailSnapshot.statsProfile: TrailStatsProfile?
    get() = elevationProfileMeters?.let { heights ->
        TrailStatsProfile.of(
            heights = heights,
            pauseIndices = elevationProfilePauseIndices.orEmpty(),
            position = fractionComplete
        )
    }

/**
 * A route's heights, ready to draw: each one a level between the lowest and the highest, at even
 * steps along the route. The arithmetic lives here so it is tested without a widget around it, and
 * the bitmap that draws it holds none.
 *
 * @property levels the heights, each `0` at the route's lowest point and `1` at [MINIMUM_RELIEF_METERS]
 * above it or at its highest, whichever is further, so a route that rises and falls ten meters
 * draws as nearly level rather than as a mountain.
 * @property runs the walked pieces of the route, each a run of [levels] in order: one run for a route
 * nothing breaks. A pause, a lift or the jump between two GPX segments is no climb, so the line is
 * drawn a piece at a time and nothing joins two of them.
 * @property position where the hiker is along the route, `0..1`, or `null` with no fix.
 */
class TrailStatsProfile private constructor(val levels: List<Double>, val runs: List<IntRange>, val position: Double?) {
    /**
     * The level [fraction] of the way along the route, read between the two heights either side of
     * it: where the hiker's mark stands on the line. Between two pieces there is no line to stand
     * on, so a place there takes the height of the nearer piece's end.
     */
    fun levelAt(fraction: Double): Double {
        if (!fraction.isFinite() || levels.isEmpty()) return 0.0
        val last = levels.lastIndex
        val place = fraction.coerceIn(0.0, 1.0) * last
        val lower = floor(place).toInt()
        val upper = min(lower + 1, last)
        val share = place - lower
        return if (upper != lower && runs.any { it.first == upper }) {
            levels[if (share < MIDWAY) lower else upper]
        } else {
            levels[lower] + (levels[upper] - levels[lower]) * share
        }
    }

    override fun equals(other: Any?): Boolean = other is TrailStatsProfile &&
        levels == other.levels &&
        runs == other.runs &&
        position == other.position

    override fun hashCode(): Int = (levels.hashCode() * HASH_PRIME + runs.hashCode()) * HASH_PRIME + position.hashCode()

    override fun toString(): String = "TrailStatsProfile(levels=$levels, runs=$runs, position=$position)"

    companion object {
        /** The least relief the drawing is scaled to. */
        const val MINIMUM_RELIEF_METERS = 100.0
        private const val MIDWAY = 0.5
        private const val HASH_PRIME = 31

        /**
         * `null` for fewer than two heights, or for one that is not a number: there is no shape to
         * draw. A pause index that names no height, or the first, breaks nothing and is passed over.
         */
        fun of(
            heights: List<Double>,
            pauseIndices: List<Int> = emptyList(),
            position: Double? = null
        ): TrailStatsProfile? {
            if (heights.size < 2 || !heights.all { it.isFinite() }) return null
            val low = heights.min()
            val high = heights.max()
            val relief = maxOf(high - low, MINIMUM_RELIEF_METERS)
            val pieces = ArrayList<IntRange>()
            var start = 0
            for (index in pauseIndices.sorted()) {
                if (index > start && index < heights.size) {
                    pieces.add(start until index)
                    start = index
                }
            }
            pieces.add(start until heights.size)
            return TrailStatsProfile(
                levels = heights.map { (it - low) / relief },
                runs = pieces,
                position = position?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
            )
        }
    }
}

private const val MILLIS_PER_SECOND = 1_000.0
