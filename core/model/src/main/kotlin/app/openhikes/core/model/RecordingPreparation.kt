package app.openhikes.core.model

import kotlin.math.abs

/**
 * Finalized geometry and statistics prepared off the main thread before persisting a stopped recording.
 */
data class PreparedRecording(
    val route: List<RouteCoordinate>,
    val rawRoute: List<RouteCoordinate> = emptyList(),
    val distanceMeters: Double,
    val routeLengthMeters: Double,
    val recordedSeconds: Double,
    val elevationGainMeters: Double?,
    val elevationLossMeters: Double?,
    val startedAtEpochMillis: Long,
    val matchedTrailName: String? = null,
    val matchResult: TrailMatchResult? = null,
    val assembly: RouteAssembly? = null,
    val notOnFoot: RouteEdit.NotOnFoot? = null,
    val shape: RouteShape? = null
)

/**
 * Result of normalizing and preparing journalled points for persistence.
 */
sealed interface RecordingPreparationResult {
    data class Success(val prepared: PreparedRecording) : RecordingPreparationResult

    data object TooShort : RecordingPreparationResult
}

/**
 * Normalizes recorded fixes (sorting, deduplicating widget fixes), runs optional HMM trail
 * matching + [RouteAssembly] construction, and replays the resulting geometry through
 * [RecordingDistanceAccumulator] so live figures match saved hikes identically.
 */
object RecordingPreparation {
    const val MINIMUM_POINT_COUNT = 2
    private const val WIDGET_DUPLICATE_TOLERANCE_MILLIS = 5_000L

    fun hasDrawableLeg(points: List<RecordingPoint>): Boolean =
        (1 until points.size).any { index -> !points[index].hasFlag(RecordingPointFlags.RESUMED) }

    fun hasDrawableRouteLeg(route: List<RouteCoordinate>): Boolean =
        (1 until route.size).any { index -> !route[index].isPauseBoundary }

    fun prepare(
        points: List<RecordingPoint>,
        startedAtEpochMillis: Long,
        graph: TrailGraph? = null,
        gapDistances: Map<Int, GapDistanceEvidence> = emptyMap(),
        routeChoices: Map<Int, TrailRouteChoice> = emptyMap()
    ): RecordingPreparationResult {
        val normalized = normalizedForSave(points)
        if (!hasDrawableLeg(normalized)) return RecordingPreparationResult.TooShort
        val match = graph?.let { trailGraph ->
            TrailMatcher.match(points = normalized, graph = trailGraph, gapDistances = gapDistances)
        }
        return RecordingPreparationResult.Success(
            buildPrepared(
                normalized = normalized,
                startedAtEpochMillis = startedAtEpochMillis,
                match = match,
                routeChoices = routeChoices
            )
        )
    }

    /**
     * Full Stop-time preparation: matches against [graph], resolves each reviewable stretch to its
     * default choice, keeps a verified [RouteAssembly] when reversible, and detects non-walked ends.
     */
    fun prepareForSave(
        points: List<RecordingPoint>,
        startedAtEpochMillis: Long,
        graph: TrailGraph? = null,
        gapDistances: Map<Int, GapDistanceEvidence> = emptyMap()
    ): RecordingPreparationResult {
        val normalized = normalizedForSave(points)
        if (!hasDrawableLeg(normalized)) return RecordingPreparationResult.TooShort
        val match = graph?.let { trailGraph ->
            TrailMatcher.match(points = normalized, graph = trailGraph, gapDistances = gapDistances)
        }
        val sections = if (graph != null && match != null) RouteReviewSection.sections(match) else emptyList()
        val choices = if (sections.isNotEmpty()) RouteReviewSection.defaultLegChoices(sections) else emptyMap()
        val base = buildPrepared(
            normalized = normalized,
            startedAtEpochMillis = startedAtEpochMillis,
            match = match,
            routeChoices = choices
        )
        val assembly = if (match != null && sections.isNotEmpty()) {
            verifiedAssembly(match = match, sections = sections, prepared = base)
        } else {
            null
        }
        val distances = RouteTrim.distances(base.route)
        val notOnFoot = RouteEdit.NotOnFoot.from(RouteCarriedEnds.found(base.route, distances))
        return RecordingPreparationResult.Success(base.copy(assembly = assembly, notOnFoot = notOnFoot))
    }

    fun prepareResolved(
        points: List<RecordingPoint>,
        startedAtEpochMillis: Long,
        matchResult: TrailMatchResult,
        choices: Map<Int, TrailRouteChoice>
    ): RecordingPreparationResult {
        val normalized = normalizedPoints(points)
        if (!hasDrawableLeg(normalized)) return RecordingPreparationResult.TooShort
        return RecordingPreparationResult.Success(
            buildPrepared(
                normalized = normalized,
                startedAtEpochMillis = startedAtEpochMillis,
                match = matchResult,
                routeChoices = choices
            )
        )
    }

    private fun verifiedAssembly(
        match: TrailMatchResult,
        sections: List<RouteReviewSection>,
        prepared: PreparedRecording
    ): RouteAssembly? {
        val candidate = RouteAssembly.saved(match = match, sections = sections) ?: return null
        val rebuilt = candidate.line(saved = prepared.route, raw = prepared.rawRoute).route
        return if (rebuilt == prepared.route) candidate else null
    }

    private fun buildPrepared(
        normalized: List<RecordingPoint>,
        startedAtEpochMillis: Long,
        match: TrailMatchResult?,
        routeChoices: Map<Int, TrailRouteChoice>
    ): PreparedRecording {
        val rawRoute = normalized.map { it.toRouteCoordinate() }
        val preparedPoints = when {
            match != null && routeChoices.isNotEmpty() -> match.points(resolving = routeChoices)
            match != null -> match.points
            else -> normalized
        }
        val usesMatchedRoute = RouteReviewSection.pointsMoved(preparedPoints, from = normalized)

        val accumulator = RecordingDistanceAccumulator()
        var routeLengthMeters = 0.0
        var previousCoordinate: GeoCoordinate? = null
        for (point in preparedPoints) {
            accumulator.append(point)
            val prev = previousCoordinate
            if (prev != null && !point.hasFlag(RecordingPointFlags.RESUMED)) {
                routeLengthMeters += RouteGeometry.distanceMeters(prev, point.coordinate)
            }
            previousCoordinate = point.coordinate
        }
        val route = preparedPoints.map { it.toRouteCoordinate() }
        return PreparedRecording(
            route = route,
            rawRoute = if (usesMatchedRoute) rawRoute else emptyList(),
            distanceMeters = accumulator.distanceMeters,
            routeLengthMeters = routeLengthMeters,
            recordedSeconds = accumulator.recordedDurationSeconds,
            elevationGainMeters = accumulator.elevationGainMeters,
            elevationLossMeters = accumulator.elevationLossMeters,
            startedAtEpochMillis = startedAtEpochMillis,
            matchedTrailName = if (usesMatchedRoute) match?.matchedTrailName else null,
            matchResult = match,
            shape = RouteShape.of(route)
        )
    }

    private fun normalizedForSave(points: List<RecordingPoint>): List<RecordingPoint> =
        PlausibleElevation.clearingPlaceholderZeros(
            points = normalizedPoints(points),
            elevationOf = { point -> if (point.hasFlag(RecordingPointFlags.CARRIED)) null else point.elevationMeters },
            clearElevation = { it.copy(elevationMeters = null) }
        )

    fun normalizedPoints(points: List<RecordingPoint>): List<RecordingPoint> {
        if (points.isEmpty()) return emptyList()
        val ordered = points.sortedWith(
            compareBy<RecordingPoint> { it.timestampEpochMillis }
                .thenBy { it.hasFlag(RecordingPointFlags.WIDGET_SOURCED) }
                .thenBy { it.horizontalAccuracyMeters }
        )
        val foregroundTimes = ordered
            .filterNot { it.hasFlag(RecordingPointFlags.WIDGET_SOURCED) }
            .map { it.timestampEpochMillis }

        // A dropped duplicate may be the only fix carrying a pause break; the break moves to the
        // fix kept in its place (the last kept one when it is that close) or else to the next kept fix.
        val deduplicated = ArrayList<RecordingPoint>(ordered.size)
        var carriedBreak = false
        for (point in ordered) {
            val duplicateWidget = point.hasFlag(RecordingPointFlags.WIDGET_SOURCED) &&
                hasNearbyTimestamp(foregroundTimes, point.timestampEpochMillis)
            val duplicateTimestamp = point.timestampEpochMillis == deduplicated.lastOrNull()?.timestampEpochMillis
            val lastKept = deduplicated.lastOrNull()
            when {
                !duplicateWidget && !duplicateTimestamp -> {
                    deduplicated.add(if (carriedBreak) point.resumed() else point)
                    carriedBreak = false
                }
                !point.hasFlag(RecordingPointFlags.RESUMED) -> Unit
                lastKept != null &&
                    point.timestampEpochMillis - lastKept.timestampEpochMillis <= WIDGET_DUPLICATE_TOLERANCE_MILLIS ->
                    deduplicated[deduplicated.lastIndex] = lastKept.resumed()
                else -> carriedBreak = true
            }
        }
        return deduplicated
    }

    private fun RecordingPoint.resumed(): RecordingPoint = if (hasFlag(RecordingPointFlags.RESUMED)) {
        this
    } else {
        copy(flags = flags or RecordingPointFlags.RESUMED)
    }

    private fun hasNearbyTimestamp(sortedTimestamps: List<Long>, targetMillis: Long): Boolean {
        if (sortedTimestamps.isEmpty()) return false
        var low = 0
        var high = sortedTimestamps.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sortedTimestamps[mid] < targetMillis) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        val atOrAfter = sortedTimestamps.getOrNull(low)
        val before = sortedTimestamps.getOrNull(low - 1)
        val closeAfter = atOrAfter != null && abs(atOrAfter - targetMillis) <= WIDGET_DUPLICATE_TOLERANCE_MILLIS
        val closeBefore = before != null && abs(before - targetMillis) <= WIDGET_DUPLICATE_TOLERANCE_MILLIS
        return closeAfter || closeBefore
    }
}
