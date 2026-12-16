package app.openhikes.core.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Measured line snapshot computed off the main thread for Edit Route's trimmer and map handles.
 */
class RouteTrimLine private constructor(
    val route: List<RouteCoordinate>,
    val profile: RouteProfile,
    val carriedEnds: RouteCarriedEnds,
    val shape: RouteShape?,
    private val stepState: StepState,
    private val assemblyState: AssemblyState = AssemblyState()
) {
    val steps: List<RouteStep>
        get() = stepState.steps

    val endsMovedBySteps: Set<RouteTrimHandle>
        get() = stepState.endsMovedBySteps

    val lastStepChangedLine: Boolean
        get() = stepState.lastStepChangedLine

    val recordedSeconds: Double
        get() = stepState.recordedSeconds

    val clockedRoute: List<RouteCoordinate>
        get() = stepState.clockedRoute

    val checkRanges: Map<Int, RouteIndexRange>
        get() = assemblyState.checkRanges

    val choices: Map<Int, RouteCheck.Choice>
        get() = assemblyState.choices

    val pieces: List<RouteAssembly.Piece>
        get() = assemblyState.pieces

    val pieceRanges: List<RouteIndexRange?>
        get() = assemblyState.pieceRanges

    private data class StepState(
        val steps: List<RouteStep> = emptyList(),
        val endsMovedBySteps: Set<RouteTrimHandle> = emptySet(),
        val lastStepChangedLine: Boolean = true,
        val recordedSeconds: Double = 0.0,
        val clockedRoute: List<RouteCoordinate> = emptyList()
    )

    private data class AssemblyState(
        val checkRanges: Map<Int, RouteIndexRange> = emptyMap(),
        val choices: Map<Int, RouteCheck.Choice> = emptyMap(),
        val pieces: List<RouteAssembly.Piece> = emptyList(),
        val pieceRanges: List<RouteIndexRange?> = emptyList()
    )

    /**
     * Walked route location matched by a coordinate hit, including its continuous run bounds.
     */
    data class WalkedHit(
        val distanceMeters: Double,
        val runIndexRange: IntRange,
        val runDistanceRange: ClosedFloatingPointRange<Double>
    )

    val distances: List<Double>
        get() = profile.distances

    val totalMeters: Double
        get() = profile.totalDistanceMeters

    fun startSpot(atMeters: Double, takingOffPause: Boolean = false): GeoCoordinate? {
        if (isLeftAlone(RouteTrimHandle.START, atMeters, takingOffPause)) {
            return profile.coordinates.firstOrNull()
        }
        return coordinateAt(bracket(atMeters, RouteTrimHandle.START))
    }

    fun endSpot(atMeters: Double, takingOffPause: Boolean = false): GeoCoordinate? {
        if (isLeftAlone(RouteTrimHandle.END, atMeters, takingOffPause)) {
            return profile.coordinates.lastOrNull()
        }
        return coordinateAt(bracket(atMeters, RouteTrimHandle.END))
    }

    fun timestamp(handle: RouteTrimHandle, atMeters: Double, takingOffPause: Boolean = false): Long? {
        if (isLeftAlone(handle, atMeters, takingOffPause)) {
            return if (handle == RouteTrimHandle.START) {
                route.firstOrNull()?.timestampEpochMillis
            } else {
                route.lastOrNull()?.timestampEpochMillis
            }
        }
        val leg = bracket(atMeters, handle)
        val at = distances[leg.lower] + (distances[leg.upper] - distances[leg.lower]) * leg.fraction
        return RouteTrim.timeAt(at, lower = leg.lower, upper = leg.upper, route = route, distances = distances)
    }

    /**
     * Distance along the route nearest [coordinate], searching locally around [anchorMeters] with a
     * continuity penalty so dragging a handle stays on its own leg of a loop or out-and-back.
     */
    fun distanceNearest(coordinate: GeoCoordinate, aroundAnchorMeters: Double): Double? {
        if (profile.coordinates.size < 2) return null
        val range = candidateSegmentRange(aroundAnchorMeters)
        var bestCost = Double.POSITIVE_INFINITY
        var bestMeters: Double? = null
        for (index in range) {
            val length = distances[index + 1] - distances[index]
            if (length <= 0.0) continue
            val projection = RouteGeometry.project(
                coordinate = coordinate,
                start = profile.coordinates[index],
                end = profile.coordinates[index + 1]
            )
            val meters = distances[index] + projection.fraction * length
            val cost = projection.offRouteMeters + CONTINUITY_WEIGHT * abs(meters - aroundAnchorMeters)
            if (cost < bestCost) {
                bestCost = cost
                bestMeters = meters
            }
        }
        return bestMeters
    }

    /**
     * Distance along the route nearest [coordinate] anywhere on the route if within [withinReachMeters].
     */
    fun distanceAt(coordinate: GeoCoordinate, withinReachMeters: Double): Double? =
        walkedHitAt(coordinate, withinReachMeters)?.distanceMeters

    /**
     * Walked location nearest [coordinate] within [withinReachMeters], breaking ties in favor of [keptRange].
     */
    fun walkedHitAt(
        coordinate: GeoCoordinate,
        withinReachMeters: Double,
        keptRange: ClosedFloatingPointRange<Double>? = null
    ): WalkedHit? = RouteTrimRuns.walkedHitAt(profile, coordinate, withinReachMeters, keptRange)

    fun coordinatesBetween(startMeters: Double, endMeters: Double, withinRun: IntRange? = null): List<GeoCoordinate> =
        when {
            withinRun != null -> RouteTrimRuns.coordinatesInRun(profile, startMeters, endMeters, withinRun)
            endMeters <= startMeters -> emptyList()
            else -> RouteTrimRuns.coordinatesAcrossLine(this, startMeters, endMeters)
        }

    fun metersOfCheck(checkId: Int): ClosedFloatingPointRange<Double>? {
        val range = checkRanges[checkId]?.takeIf { it.isValidFor(distances.size) }
        return range?.let { distances[it.start]..distances[it.endInclusive] }
    }

    fun coordinatesOfCheck(checkId: Int): List<GeoCoordinate> {
        val range = checkRanges[checkId]?.takeIf { it.isValidFor(profile.coordinates.size) }
        return range?.let { profile.coordinates.subList(it.start, it.endInclusive + 1) }.orEmpty()
    }

    /**
     * Maps a cut standing at [distanceMeters] along this line onto [other] built from the same
     * assembly pieces under different check choices, keeping handles anchored to unchanged ground.
     */
    fun metersMatching(distanceMeters: Double, other: RouteTrimLine, handle: RouteTrimHandle): Double =
        RouteTrimPieceMapper.metersMatching(this, other, distanceMeters, handle)

    internal fun metersOfPiece(index: Int): ClosedFloatingPointRange<Double>? {
        val range = pieceRanges.getOrNull(index)?.takeIf { it.isValidFor(distances.size) }
        return range?.let { distances[it.start]..distances[it.endInclusive] }
    }

    private fun candidateSegmentRange(referenceDistance: Double): IntRange {
        val lowDist = (referenceDistance - RouteProfile.CONTINUITY_WINDOW_METERS).coerceAtLeast(0.0)
        val highDist = (referenceDistance + RouteProfile.CONTINUITY_WINDOW_METERS).coerceAtMost(totalMeters)
        val lastSeg = profile.coordinates.lastIndex - 1
        val startIdx = (RouteTrim.lowerBound(distances, lowDist) - 1).coerceIn(0, lastSeg)
        val endIdx = RouteTrim.lowerBound(distances, highDist).coerceIn(startIdx, lastSeg)
        return startIdx..endIdx
    }

    private fun isLeftAlone(handle: RouteTrimHandle, atMeters: Double, takingOffPause: Boolean): Boolean {
        if (takingOffPause) return false
        return when (handle) {
            RouteTrimHandle.START -> atMeters <= 0.0
            RouteTrimHandle.END -> atMeters >= totalMeters
        }
    }

    private fun bracket(meters: Double, handle: RouteTrimHandle): Bracket {
        val past = when (handle) {
            RouteTrimHandle.START -> RouteTrim.upperBound(distances, meters)
            RouteTrimHandle.END -> RouteTrim.lowerBound(distances, meters)
        }
        val upper = min(past, distances.lastIndex)
        val lower = max(upper - 1, 0)
        val length = distances[upper] - distances[lower]
        val fraction = if (length > 0.0) ((meters - distances[lower]) / length).coerceIn(0.0, 1.0) else 0.0
        return Bracket(lower = lower, upper = upper, fraction = fraction)
    }

    private fun coordinateAt(bracket: Bracket): GeoCoordinate? {
        if (profile.coordinates.isEmpty()) return null
        return RouteGeometry.interpolate(
            profile.coordinates[bracket.lower],
            profile.coordinates[bracket.upper],
            bracket.fraction
        )
    }

    private data class Bracket(val lower: Int, val upper: Int, val fraction: Double)

    companion object {
        const val CONTINUITY_WEIGHT = 0.02

        fun choicesOf(checks: List<RouteCheck>): Map<Int, RouteCheck.Choice> = checks.associate { it.id to it.choice }

        fun measure(
            sources: RouteEditSources,
            assembly: RouteAssembly? = sources.edit?.assembly,
            steps: List<RouteStep> = emptyList()
        ): RouteTrimLine {
            val whole = sources.whole(assembly)
            val currentChoices = choicesOf(assembly?.checks.orEmpty())
            if (steps.isEmpty()) {
                val measured = measureRoute(whole.route)
                return RouteTrimLine(
                    route = measured.route,
                    profile = measured.profile,
                    carriedEnds = measured.carriedEnds,
                    shape = measured.shape,
                    stepState = measured.stepState,
                    assemblyState = AssemblyState(
                        checkRanges = whole.checkRanges,
                        choices = currentChoices,
                        pieces = assembly?.pieces.orEmpty(),
                        pieceRanges = whole.pieceRanges
                    )
                )
            }
            val applied = RouteSteps.applying(steps, whole.route)
            val measured = measureRoute(applied.route)
            val moved = buildSet {
                if (applied.movesStart) add(RouteTrimHandle.START)
                if (applied.movesEnd) add(RouteTrimHandle.END)
            }
            return RouteTrimLine(
                route = measured.route,
                profile = measured.profile,
                carriedEnds = measured.carriedEnds,
                shape = measured.shape,
                stepState = StepState(
                    steps = steps,
                    endsMovedBySteps = moved,
                    lastStepChangedLine = applied.lastStepChangedLine,
                    recordedSeconds = applied.recordedSeconds,
                    clockedRoute = applied.clockedRoute
                ),
                assemblyState = AssemblyState(choices = currentChoices)
            )
        }

        fun measureRoute(route: List<RouteCoordinate>): RouteTrimLine {
            val profile = RouteProfile.from(route)
            val carried = RouteCarriedEnds.found(route, profile.distances)
            val shape = RouteShape.of(route)
            return RouteTrimLine(
                route = route,
                profile = profile,
                carriedEnds = carried,
                shape = shape,
                stepState = StepState(recordedSeconds = RouteTrim.recordedSeconds(route))
            )
        }
    }
}

private object RouteTrimPieceMapper {
    fun metersMatching(
        from: RouteTrimLine,
        to: RouteTrimLine,
        distanceMeters: Double,
        handle: RouteTrimHandle
    ): Double {
        val compatible = from.choices != to.choices &&
            from.pieces == to.pieces &&
            from.pieceRanges.size == to.pieceRanges.size
        return when {
            distanceMeters <= 0.0 -> 0.0
            distanceMeters >= from.totalMeters -> to.totalMeters
            !compatible -> min(distanceMeters, to.totalMeters)
            else -> matchAcrossPieces(from, to, distanceMeters, handle)
        }
    }

    private fun matchAcrossPieces(
        from: RouteTrimLine,
        to: RouteTrimLine,
        distanceMeters: Double,
        handle: RouteTrimHandle
    ): Double {
        var behindHere = 0.0
        var behindThere = 0.0
        var matched: Double? = null
        for (index in from.pieces.indices) {
            val here = from.metersOfPiece(index)
            val there = to.metersOfPiece(index)
            if (here != null && there != null) {
                matched = matchPieceRange(
                    from = from,
                    to = to,
                    distanceMeters = distanceMeters,
                    piece = from.pieces[index],
                    here = here,
                    there = there,
                    behindHere = behindHere,
                    behindThere = behindThere,
                    handle = handle
                )
                if (matched != null) break
                behindHere = here.endInclusive
                behindThere = there.endInclusive
            }
        }
        return matched ?: share(distanceMeters, behindHere, from.totalMeters, behindThere..to.totalMeters)
    }

    @Suppress("LongParameterList")
    private fun matchPieceRange(
        from: RouteTrimLine,
        to: RouteTrimLine,
        distanceMeters: Double,
        piece: RouteAssembly.Piece,
        here: ClosedFloatingPointRange<Double>,
        there: ClosedFloatingPointRange<Double>,
        behindHere: Double,
        behindThere: Double,
        handle: RouteTrimHandle
    ): Double? = when {
        distanceMeters <= here.start -> share(distanceMeters, behindHere, here.start, behindThere..there.start)
        distanceMeters >= here.endInclusive -> null
        piece is RouteAssembly.Piece.Check && from.choices[piece.id] != to.choices[piece.id] ->
            if (handle == RouteTrimHandle.START) there.start else there.endInclusive
        else -> min(there.start + (distanceMeters - here.start), there.endInclusive)
    }

    private fun share(distance: Double, start: Double, end: Double, target: ClosedFloatingPointRange<Double>): Double {
        if (end <= start) return target.endInclusive
        val fraction = ((distance - start) / (end - start)).coerceIn(0.0, 1.0)
        return target.start + fraction * (target.endInclusive - target.start)
    }
}

private object RouteTrimRuns {
    private const val HIT_TIE_EPSILON_METERS = 1e-6

    fun walkedHitAt(
        profile: RouteProfile,
        coordinate: GeoCoordinate,
        withinReachMeters: Double,
        keptRange: ClosedFloatingPointRange<Double>?
    ): RouteTrimLine.WalkedHit? {
        if (profile.coordinates.size < 2 || !withinReachMeters.isFinite()) return null
        var bestOff = withinReachMeters
        var bestIsKept = false
        var bestHit: RouteTrimLine.WalkedHit? = null
        for (run in profile.trailRuns.walkedRuns) {
            val runRange = profile.distances[run.first]..profile.distances[run.last]
            val runIsKept = keptRange == null ||
                min(keptRange.endInclusive, runRange.endInclusive) > max(keptRange.start, runRange.start)
            for (index in run.first until run.last) {
                val length = profile.distances[index + 1] - profile.distances[index]
                if (length <= 0.0) continue
                val projection = RouteGeometry.project(
                    coordinate = coordinate,
                    start = profile.coordinates[index],
                    end = profile.coordinates[index + 1]
                )
                val segmentIsKept = keptRange == null ||
                    (
                        runIsKept &&
                            profile.distances[index + 1] > keptRange.start &&
                            profile.distances[index] < keptRange.endInclusive
                        )
                val off = projection.offRouteMeters
                if (isBetterHit(off, segmentIsKept, bestHit == null, bestOff, bestIsKept)) {
                    bestOff = off
                    bestIsKept = segmentIsKept
                    bestHit = RouteTrimLine.WalkedHit(
                        distanceMeters = profile.distances[index] + projection.fraction * length,
                        runIndexRange = run,
                        runDistanceRange = runRange
                    )
                }
            }
        }
        return bestHit
    }

    private fun isBetterHit(
        off: Double,
        isKept: Boolean,
        hasNoBest: Boolean,
        bestOff: Double,
        bestIsKept: Boolean
    ): Boolean = when {
        hasNoBest -> off < bestOff
        isKept != bestIsKept ->
            if (isKept) off <= bestOff + HIT_TIE_EPSILON_METERS else off < bestOff - HIT_TIE_EPSILON_METERS
        else -> off < bestOff
    }

    fun coordinatesAcrossLine(line: RouteTrimLine, startMeters: Double, endMeters: Double): List<GeoCoordinate> {
        val from = line.startSpot(startMeters, takingOffPause = startMeters > 0.0)
        val to = line.endSpot(endMeters, takingOffPause = endMeters < line.totalMeters)
        return if (from == null || to == null) {
            emptyList()
        } else {
            ArrayList<GeoCoordinate>().apply {
                add(from)
                for (index in line.profile.coordinates.indices) {
                    val dist = line.distances[index]
                    if (dist > startMeters && dist < endMeters) {
                        add(line.profile.coordinates[index])
                    }
                }
                add(to)
            }
        }
    }

    fun coordinatesInRun(
        profile: RouteProfile,
        startMeters: Double,
        endMeters: Double,
        run: IntRange
    ): List<GeoCoordinate> {
        val validRun = run.first >= 0 && run.last <= profile.coordinates.lastIndex && run.first < run.last
        if (!validRun) return emptyList()
        val runStart = profile.distances[run.first]
        val runEnd = profile.distances[run.last]
        val start = startMeters.coerceIn(runStart, runEnd)
        val end = endMeters.coerceIn(runStart, runEnd)
        return if (end <= start) {
            emptyList()
        } else {
            ArrayList<GeoCoordinate>().apply {
                add(coordinateInRun(profile, run, start))
                for (index in run) {
                    val dist = profile.distances[index]
                    if (dist > start && dist < end) {
                        add(profile.coordinates[index])
                    }
                }
                add(coordinateInRun(profile, run, end))
            }
        }
    }

    private fun coordinateInRun(profile: RouteProfile, run: IntRange, distanceMeters: Double): GeoCoordinate = when {
        distanceMeters <= profile.distances[run.first] -> profile.coordinates[run.first]
        distanceMeters >= profile.distances[run.last] -> profile.coordinates[run.last]
        else -> {
            var low = run.first + 1
            var high = run.last
            while (low < high) {
                val mid = (low + high) ushr 1
                if (profile.distances[mid] < distanceMeters) low = mid + 1 else high = mid
            }
            val upper = low
            val lower = upper - 1
            val span = profile.distances[upper] - profile.distances[lower]
            if (span <= 0.0) {
                profile.coordinates[upper]
            } else {
                val fraction = (distanceMeters - profile.distances[lower]) / span
                RouteGeometry.interpolate(profile.coordinates[lower], profile.coordinates[upper], fraction)
            }
        }
    }
}
