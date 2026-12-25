package app.openhikes.core.model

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
 * Normalizes recorded fixes (sorting and merging fixes at the same time), runs optional HMM trail
 * matching + [RouteAssembly] construction, and replays the resulting geometry through
 * [RecordingDistanceAccumulator] so live figures match saved hikes identically.
 */
object RecordingPreparation {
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
                .thenBy { it.horizontalAccuracyMeters }
        )
        // Keep the most accurate fix at each timestamp and any pause break carried by a duplicate.
        val deduplicated = ArrayList<RecordingPoint>(ordered.size)
        for (point in ordered) {
            val previous = deduplicated.lastOrNull()
            if (previous == null || previous.timestampEpochMillis != point.timestampEpochMillis) {
                deduplicated.add(point)
            } else if (point.hasFlag(RecordingPointFlags.RESUMED)) {
                deduplicated[deduplicated.lastIndex] = previous.resumed()
            }
        }
        return deduplicated
    }

    private fun RecordingPoint.resumed(): RecordingPoint = if (hasFlag(RecordingPointFlags.RESUMED)) {
        this
    } else {
        copy(flags = flags or RecordingPointFlags.RESUMED)
    }
}
