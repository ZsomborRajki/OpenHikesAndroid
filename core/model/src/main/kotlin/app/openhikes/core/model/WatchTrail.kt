package app.openhikes.core.model

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * A trail the phone sent to the watch: a line to follow, where it was paused, and the junctions
 * along it, worked out by the phone from its trail graph, which the watch has no copy of.
 *
 * The line is the hike's route simplified within [toleranceMeters] (see [WatchTrailPackaging]), so
 * it is shorter than the route by the wiggles it lost. The watch measures along this line and
 * reports on the hike's own scale, [lengthMeters], so it never tells a hiker a trail is shorter
 * than the phone says ([WatchTrailFollower]). [junctions] are already measured along this line.
 *
 * [pauseIndices] name the points a recording resumed on, or the first point of a GPX `<trkseg>`
 * after the first: the leg arriving at each is a pause, never trail (the [RouteBoundary.PAUSED]
 * rule), so [route] rebuilds the boundaries and [RouteProfile] gives that leg no length and never
 * matches onto it.
 */
data class WatchTrail(
    val hikeId: String,
    val title: String,
    val points: List<GeoCoordinate>,
    val pauseIndices: List<Int>,
    val junctions: List<TrailJunction>,
    val lengthMeters: Double,
    val toleranceMeters: Double,
    /**
     * What orders two copies of one trail: when the phone packed it, on the phone's clock, or just
     * after the copy before where that clock was put back since. Only ever compared, never shown.
     */
    val sentAtEpochMillis: Long,
    /**
     * The unit the phone showed distances in when it packed this. A watch that has heard the unit from
     * the phone's settings draws the trail in that one instead ([WatchDistanceUnit]).
     */
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC
) {
    /** The line as a route, with its pause boundaries, for [RouteProfile.from]. */
    fun route(): List<RouteCoordinate> {
        val resumes = pauseIndices.toSet()
        return points.mapIndexed { index, point ->
            RouteCoordinate(
                latitude = point.latitude,
                longitude = point.longitude,
                boundary = if (index > 0 && index in resumes) RouteBoundary.PAUSED else null
            )
        }
    }

    /** Whether there is a line to follow. One point is a place, not a trail. */
    val isFollowable: Boolean
        get() = points.size > 1 && TrailRuns(points.size, pauseIndices).walkedRuns.isNotEmpty()

    /**
     * Which version of the trail this is, from its content. [sentAtEpochMillis] is left out: a
     * trail packed twice is the same trail, and the phone answers a watch's check only when this
     * differs from the copy the watch holds.
     */
    val revision: String
        get() {
            var hash = FNV_OFFSET_BASIS
            fun mix(value: Long) {
                for (shift in 0 until Long.SIZE_BITS step Byte.SIZE_BITS) {
                    hash = (hash xor ((value ushr shift) and BYTE_MASK)) * FNV_PRIME
                }
            }
            fun mix(text: String) {
                mix(text.length.toLong())
                text.forEach { mix(it.code.toLong()) }
            }
            mix(hikeId)
            mix(title)
            mix(lengthMeters.toRawBits())
            mix(distanceUnit.ordinal.toLong())
            mix(points.size.toLong())
            points.forEach {
                mix(it.latitude.toRawBits())
                mix(it.longitude.toRawBits())
            }
            mix(pauseIndices.size.toLong())
            pauseIndices.forEach { mix(it.toLong()) }
            mix(junctions.size.toLong())
            junctions.forEach { junction ->
                mix(junction.distanceMeters.toRawBits())
                mix(junction.towardsEnd?.storedId ?: "-")
                mix(junction.towardsStart?.storedId ?: "-")
            }
            return hash.toULong().toString(REVISION_RADIX)
        }

    companion object {
        /** Most junctions that cross: room for a long day through a dense network of paths. */
        const val JUNCTION_BUDGET = 300

        /** Longest title that crosses, in UTF-16 units; the phone's titles are bounded tighter. */
        const val MAX_TITLE_CHARACTERS = 512

        private const val FNV_OFFSET_BASIS = -3750763034362895579L
        private const val FNV_PRIME = 1099511628211L
        private const val BYTE_MASK = 0xFFL
        private const val REVISION_RADIX = 36
    }
}

/** What packing a hike's route for the watch came to. */
sealed interface WatchTrailPacking {
    data class Packed(val trail: WatchTrail) : WatchTrailPacking

    /** The route has fewer than two walked points: nothing to follow. */
    data object NoLine : WatchTrailPacking

    /**
     * Even at [WatchTrailPackaging.MAX_TOLERANCE_METERS] the line keeps more than
     * [WatchTrailPackaging.POINT_BUDGET] points (a very long route, or a file split into very many
     * pieces whose breaks are all kept). The phone says so rather than sending a coarser line.
     */
    data object TooLong : WatchTrailPacking
}

/**
 * Turns a hike's route into the [WatchTrail] that crosses to the watch in one message.
 *
 * ## Simplify, never split
 *
 * A Data Layer message is capped near 100 KB, and a recorded walk can carry tens of thousands of
 * points. The line is simplified (Douglas–Peucker, run separately on every walked piece, so both
 * ends of every pause are kept and no pause is ever folded into trail) at the smallest of
 * [TOLERANCES_METERS] that leaves at most [POINT_BUDGET] points. Every dropped point lies within
 * that tolerance of the line that crosses, and coordinates are rounded to [COORDINATE_DECIMALS]
 * places (under 0.6 m on each axis), so the stated error of the line is the tolerance plus about
 * a metre: at most [MAX_TOLERANCE_METERS] + 1 m, against the 75 m on-trail threshold and the
 * 20 m tie-break the watch matches with. One message has no order to keep and no piece to lose:
 * a trail arrives whole or not at all.
 *
 * ## Junctions on the line that crosses
 *
 * The phone finds junctions along the full route. Each is carried to the simplified line through
 * the route segment it lies on, whose ends map to the line in order, so a route that comes back
 * along itself keeps every junction on its own leg.
 */
object WatchTrailPackaging {
    const val POINT_BUDGET = 2_000
    const val COORDINATE_DECIMALS = 5
    val TOLERANCES_METERS: List<Double> = listOf(2.0, 4.0, 8.0, 16.0)
    val MAX_TOLERANCE_METERS: Double = TOLERANCES_METERS.last()

    private const val COORDINATE_SCALE = 100_000.0

    /** Junction distances cross to the decimetre: finer is noise, and every digit is bytes. */
    private const val DECIMETERS_PER_METER = 10.0

    /**
     * Packs [route] for the watch.
     *
     * @param junctions the junctions along [route], measured along `RouteProfile.from(route)`.
     * @param lengthMeters the hike's length as the phone shows it.
     */
    fun pack(
        hikeId: String,
        title: String,
        route: List<RouteCoordinate>,
        junctions: List<TrailJunction>,
        lengthMeters: Double,
        sentAtEpochMillis: Long,
        distanceUnit: DistanceUnit = DistanceUnit.METRIC
    ): WatchTrailPacking {
        val runs = route.toTrailRuns()
        val coordinates = route.map { it.coordinate }
        val kept = TOLERANCES_METERS.asSequence()
            .map { tolerance -> tolerance to keptIndices(coordinates, runs, tolerance) }
            .firstOrNull { (_, indices) -> indices.size <= POINT_BUDGET }
        return when {
            runs.walkedRuns.isEmpty() -> WatchTrailPacking.NoLine
            kept == null -> WatchTrailPacking.TooLong
            else -> packed(hikeId, title, route, runs, kept, junctions, lengthMeters, sentAtEpochMillis, distanceUnit)
        }
    }

    @Suppress("LongParameterList")
    private fun packed(
        hikeId: String,
        title: String,
        route: List<RouteCoordinate>,
        runs: TrailRuns,
        kept: Pair<Double, List<Int>>,
        junctions: List<TrailJunction>,
        lengthMeters: Double,
        sentAtEpochMillis: Long,
        distanceUnit: DistanceUnit
    ): WatchTrailPacking {
        val coordinates = route.map { it.coordinate }
        val (tolerance, indices) = kept
        val resumes = runs.pausedLegs.map { it + 1 }.toSet()
        val points = indices.map { rounded(coordinates[it]) }
        val pauseIndices = indices.indices.filter { indices[it] in resumes }
        val line = RouteProfile.from(
            points.mapIndexed { index, point ->
                RouteCoordinate(
                    latitude = point.latitude,
                    longitude = point.longitude,
                    boundary = if (index in pauseIndices) RouteBoundary.PAUSED else null
                )
            }
        )
        val mapped = mappedJunctions(RouteProfile.from(route), line, indices, junctions)
        return WatchTrailPacking.Packed(
            WatchTrail(
                hikeId = hikeId,
                title = title.take(WatchTrail.MAX_TITLE_CHARACTERS),
                points = points,
                pauseIndices = pauseIndices,
                junctions = mapped,
                lengthMeters = if (lengthMeters.isFinite() && lengthMeters > 0.0) {
                    lengthMeters
                } else {
                    line.totalDistanceMeters
                },
                toleranceMeters = tolerance,
                sentAtEpochMillis = sentAtEpochMillis,
                distanceUnit = distanceUnit
            )
        )
    }

    /** The route indices kept at [toleranceMeters]: every piece's ends, and what each piece needs. */
    internal fun keptIndices(coordinates: List<GeoCoordinate>, runs: TrailRuns, toleranceMeters: Double): List<Int> {
        val kept = sortedSetOf<Int>()
        for (piece in runs.pieces) {
            kept.add(piece.first)
            kept.add(piece.last)
            if (piece.last - piece.first > 1) simplify(coordinates, piece.first, piece.last, toleranceMeters, kept)
        }
        return kept.toList()
    }

    private fun simplify(points: List<GeoCoordinate>, first: Int, last: Int, tolerance: Double, kept: MutableSet<Int>) {
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(first to last)
        while (stack.isNotEmpty()) {
            val (start, end) = stack.removeLast()
            var farthest = -1
            var farthestMeters = tolerance
            for (index in start + 1 until end) {
                val off = RouteGeometry.project(points[index], points[start], points[end]).offRouteMeters
                if (off > farthestMeters) {
                    farthest = index
                    farthestMeters = off
                }
            }
            if (farthest >= 0) {
                kept.add(farthest)
                stack.addLast(start to farthest)
                stack.addLast(farthest to end)
            }
        }
    }

    private fun rounded(point: GeoCoordinate): GeoCoordinate = GeoCoordinate(
        latitude = (point.latitude * COORDINATE_SCALE).roundToLong() / COORDINATE_SCALE,
        longitude = (point.longitude * COORDINATE_SCALE).roundToLong() / COORDINATE_SCALE
    )

    /**
     * Each junction at the same place on [line] as on [full]: interpolated between the line's
     * distances of the two route points either side of it. Kept points map exactly; a dropped one
     * maps to where it projects onto the kept segment that replaced it.
     */
    private fun mappedJunctions(
        full: RouteProfile,
        line: RouteProfile,
        indices: List<Int>,
        junctions: List<TrailJunction>
    ): List<TrailJunction> {
        if (junctions.isEmpty()) return emptyList()
        val lineDistanceOfRoutePoint = DoubleArray(full.coordinates.size)
        var keptPosition = 0
        for (routeIndex in full.coordinates.indices) {
            while (keptPosition < indices.lastIndex && indices[keptPosition + 1] <= routeIndex) keptPosition++
            val from = indices[keptPosition]
            lineDistanceOfRoutePoint[routeIndex] = if (from == routeIndex || keptPosition == indices.lastIndex) {
                line.distances[keptPosition]
            } else {
                val projection = RouteGeometry.project(
                    full.coordinates[routeIndex],
                    line.coordinates[keptPosition],
                    line.coordinates[keptPosition + 1]
                )
                val legStart = line.distances[keptPosition]
                legStart + projection.fraction * (line.distances[keptPosition + 1] - legStart)
            }
        }
        return junctions
            .filter { it.distanceMeters.isFinite() }
            .sortedBy { it.distanceMeters }
            .take(WatchTrail.JUNCTION_BUDGET)
            .map { junction ->
                val meters = lineDistance(full, lineDistanceOfRoutePoint, junction.distanceMeters)
                junction.copy(distanceMeters = (meters * DECIMETERS_PER_METER).roundToLong() / DECIMETERS_PER_METER)
            }
    }

    private fun lineDistance(full: RouteProfile, mapped: DoubleArray, routeMeters: Double): Double {
        val distances = full.distances
        val clamped = min(max(routeMeters, 0.0), full.totalDistanceMeters)
        val found = distances.binarySearch(clamped)
        // The first point at or past the junction; equal distances (a pause) resolve to any of
        // them, and the zero-length leg below handles that.
        val after = if (found >= 0) found else min(-found - 1, distances.lastIndex)
        val before = after - 1
        val legLength = if (after <= 0) 0.0 else distances[after] - distances[before]
        // A pause gives the leg arriving at a point no length: the junction is at that point.
        return if (legLength <= 0.0) {
            mapped[max(after, 0)]
        } else {
            val fraction = (clamped - distances[before]) / legLength
            mapped[before] + fraction * (mapped[after] - mapped[before])
        }
    }
}

/**
 * One trail named by the revision of a copy: what the watch says it received, and what it says
 * it keeps when it asks the phone whether its copies are current.
 */
data class WatchTrailReceipt(val hikeId: String, val revision: String) {
    companion object {
        fun of(trail: WatchTrail): WatchTrailReceipt = WatchTrailReceipt(trail.hikeId, trail.revision)
    }
}

/**
 * A trail as it crosses. [isRefresh] marks the phone's answer to a watch's check: it may update
 * a copy the watch still keeps, and never adds one, so an answer that crosses the hiker removing
 * the trail cannot bring it back.
 */
data class WatchTrailMessage(val trail: WatchTrail, val isRefresh: Boolean)

/** What *Send to watch* on the phone came to. */
enum class WatchTrailSendOutcome {
    /** The watch said it keeps this trail. */
    SENT,

    /** No nearby watch took it, or none said so in time. */
    UNREACHABLE,

    /** Too long to cross in one message even simplified ([WatchTrailPacking.TooLong]). */
    TOO_LONG,

    /** The hike is gone, or has no line to follow. */
    NO_TRAIL
}
