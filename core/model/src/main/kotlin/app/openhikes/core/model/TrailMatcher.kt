package app.openhikes.core.model

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * On-device HMM Viterbi map matcher over a cached OSM walking graph ([TrailGraph]).
 *
 * Confident legs snap onto mapped trails; low-confidence legs abstain and retain GPS geometry
 * while surfacing alternatives when the declined trail or sparse runner-up warrants user review.
 */
object TrailMatcher {
    const val MAXIMUM_CANDIDATES_PER_FIX = 8
    const val MINIMUM_COORDINATE_DISTANCE_METERS = 0.05
    const val MINIMUM_SIGMA_METERS = 4.0
    const val CONFIDENCE_RATIO = 1.15
    val CONFIDENCE_LOG_MARGIN = ln(CONFIDENCE_RATIO)
    const val SPARSE_INTERVAL_SECONDS = 90.0
    const val SPARSE_DISPLACEMENT_METERS = 200.0
    const val SPARSE_MAXIMUM_SPEED_MPS = 2.5
    const val DENSE_MAXIMUM_SPEED_MPS = 3.5
    const val MINIMUM_TRANSITION_DISTANCE_METERS = 75.0
    const val EVIDENCE_DISTANCE_MARGIN_FACTOR = 1.2
    const val MINIMUM_DECLINED_DETOUR_METERS = 20.0
    const val WIDGET_SOURCED_ACCURACY_WEIGHT = 1.5
    const val GAP_INTERVAL_SECONDS = 240.0
    const val GAP_DISPLACEMENT_METERS = 400.0
    const val MAXIMUM_BRIDGE_DISTANCE_METERS = 3_000.0
    const val ABSOLUTE_BRIDGE_DISTANCE_METERS = 20_000.0

    internal const val MILLIS_PER_SECOND = 1_000.0
    private const val MIN_BETA_SECONDS = 10.0
    private const val MAX_BETA_SECONDS = 180.0
    private const val BETA_INTERVAL_FACTOR = 0.5

    internal data class ViterbiSelection(
        val selected: List<TrailMatcherCandidate?>,
        val scoreMargins: DoubleArray,
        val blockIds: IntArray
    )

    fun needsDistanceEvidence(from: RecordingPoint, to: RecordingPoint): Boolean {
        if (to.hasFlag(RecordingPointFlags.RESUMED)) return false
        val intervalSeconds = (to.timestampEpochMillis - from.timestampEpochMillis) / MILLIS_PER_SECOND
        return intervalSeconds > SPARSE_INTERVAL_SECONDS ||
            RouteGeometry.distanceMeters(from.coordinate, to.coordinate) > SPARSE_DISPLACEMENT_METERS
    }

    fun isGap(from: RecordingPoint, to: RecordingPoint): Boolean {
        if (to.hasFlag(RecordingPointFlags.RESUMED)) return false
        val intervalSeconds = (to.timestampEpochMillis - from.timestampEpochMillis) / MILLIS_PER_SECOND
        return intervalSeconds > GAP_INTERVAL_SECONDS ||
            RouteGeometry.distanceMeters(from.coordinate, to.coordinate) > GAP_DISPLACEMENT_METERS
    }

    fun match(
        points: List<RecordingPoint>,
        graph: TrailGraph,
        gapDistances: Map<Int, GapDistanceEvidence> = emptyMap()
    ): TrailMatchResult {
        if (points.size <= 1 || graph.isEmpty) return emptyMatchResult(points)
        val index = TrailGraphIndex(graph, TrailGraphIndex.Network.TRAILS)
        val candidates = points.map { point -> TrailMatcherRouting.candidates(index, point) }
        val gpsAlone = TrailMatcherViterbi.viterbiAndBacktrack(points, candidates, emptyMap(), index)
        // Evidence acts only on a leg GPS alone leaves open, or settles on a path the evidence
        // rules out across its wide range; elsewhere GPS alone's save stands untouched.
        val acting = if (gapDistances.isEmpty()) {
            gapDistances
        } else {
            TrailMatcherLegs.evidenceThatActs(points, gpsAlone, gapDistances, index, candidates)
        }
        val selection = if (acting.isEmpty()) {
            gpsAlone
        } else {
            TrailMatcherViterbi.viterbiAndBacktrack(points, candidates, acting, index)
        }
        return TrailMatcherLegs.assemble(
            points = points,
            selection = selection,
            gpsAlone = lazyOf(gpsAlone),
            gapDistances = acting,
            index = index,
            candidates = candidates
        )
    }

    /**
     * Removes consecutive coordinates within [MINIMUM_COORDINATE_DISTANCE_METERS] so snapped
     * endpoints landing on a graph node never create zero-length legs.
     */
    fun deduplicated(coordinates: List<GeoCoordinate>): List<GeoCoordinate> {
        val kept = ArrayList<GeoCoordinate>(coordinates.size)
        for (coordinate in coordinates) {
            val previous = kept.lastOrNull()
            if (previous != null &&
                RouteGeometry.distanceMeters(previous, coordinate) <= MINIMUM_COORDINATE_DISTANCE_METERS
            ) {
                continue
            }
            kept.add(coordinate)
        }
        return kept
    }

    /**
     * Interpolates timestamps, elevations, accuracy, and point flags along [along] between
     * [start] and [end].
     */
    fun recordingPoints(
        along: List<GeoCoordinate>,
        start: RecordingPoint,
        end: RecordingPoint,
        inferred: Boolean = false
    ): List<RecordingPoint> = TrailMatcherLegs.recordingPoints(
        along = along,
        start = start,
        end = end,
        inferred = inferred
    )

    internal fun transitionParameters(
        from: RecordingPoint,
        to: RecordingPoint,
        evidence: GapDistanceEvidence?
    ): TrailMatcherTransitionParameters {
        val evidenceDistance = evidence?.distanceMeters
        val interval = max(1.0, (to.timestampEpochMillis - from.timestampEpochMillis) / MILLIS_PER_SECOND)
        val direct = RouteGeometry.distanceMeters(from.coordinate, to.coordinate)
        val sparse = interval > SPARSE_INTERVAL_SECONDS || direct > SPARSE_DISPLACEMENT_METERS
        val expected = max(0.0, evidenceDistance ?: direct)
        val maximumSpeed = if (sparse) SPARSE_MAXIMUM_SPEED_MPS else DENSE_MAXIMUM_SPEED_MPS
        val accuracyAllowance = from.horizontalAccuracyMeters + to.horizontalAccuracyMeters
        val evidenceBound = evidence?.let {
            max(it.distanceMeters * EVIDENCE_DISTANCE_MARGIN_FACTOR, it.maximumMeters) + accuracyAllowance
        } ?: 0.0
        val ceiling = min(ABSOLUTE_BRIDGE_DISTANCE_METERS, max(MAXIMUM_BRIDGE_DISTANCE_METERS, evidenceBound))
        val maximumDistance = min(
            ceiling,
            max(
                MINIMUM_TRANSITION_DISTANCE_METERS,
                max(interval * maximumSpeed + accuracyAllowance, evidenceBound)
            )
        )
        return TrailMatcherTransitionParameters(
            expectedDistance = expected,
            maximumDistance = maximumDistance,
            beta = max(MIN_BETA_SECONDS, min(MAX_BETA_SECONDS, interval * BETA_INTERVAL_FACTOR)),
            isSparse = sparse,
            hasDistanceEvidence = evidenceDistance != null,
            startEndpointTolerance = max(MINIMUM_SIGMA_METERS, from.horizontalAccuracyMeters),
            endEndpointTolerance = max(MINIMUM_SIGMA_METERS, to.horizontalAccuracyMeters),
            expectedMinimum = evidence?.minimumMeters ?: expected,
            expectedMaximum = evidence?.maximumMeters ?: expected
        )
    }

    private fun emptyMatchResult(points: List<RecordingPoint>): TrailMatchResult = TrailMatchResult(
        points = points,
        matchedLegCount = 0,
        ambiguousLegCount = 0,
        matchedTrailName = null,
        currentTrail = null,
        didMoveRoute = false,
        ambiguities = emptyList(),
        legs = emptyList()
    )
}

private object TrailMatcherViterbi {
    private const val MIN_MARGIN_SEPARATION_METERS = 1.0
    private const val GAUSSIAN_DENOMINATOR_FACTOR = 2.0

    private data class ForwardResult(val scoreHistory: List<DoubleArray>, val backHistory: List<IntArray>, val end: Int)

    fun viterbiAndBacktrack(
        points: List<RecordingPoint>,
        candidates: List<List<TrailMatcherCandidate>>,
        gapDistances: Map<Int, GapDistanceEvidence>,
        index: TrailGraphIndex
    ): TrailMatcher.ViterbiSelection {
        val selected = arrayOfNulls<TrailMatcherCandidate>(points.size)
        val scoreMargins = DoubleArray(points.size) { Double.NEGATIVE_INFINITY }
        val blockIds = IntArray(points.size) { -1 }
        var blockId = 0
        var start = 0
        while (start < points.size) {
            while (start < points.size && candidates[start].isEmpty()) start += 1
            if (start < points.size) {
                val forward = forwardViterbiPass(start, points, candidates, gapDistances, index)
                val bestFinal = bestIndex(forward.scoreHistory.last())
                if (bestFinal == null) {
                    start += 1
                } else {
                    backtrackViterbi(
                        start = start,
                        bestFinal = bestFinal,
                        blockId = blockId,
                        forward = forward,
                        candidates = candidates,
                        selected = selected,
                        scoreMargins = scoreMargins,
                        blockIds = blockIds
                    )
                    blockId += 1
                    start = forward.end + 1
                }
            }
        }
        return TrailMatcher.ViterbiSelection(selected.toList(), scoreMargins, blockIds)
    }

    private fun forwardViterbiPass(
        start: Int,
        points: List<RecordingPoint>,
        candidates: List<List<TrailMatcherCandidate>>,
        gapDistances: Map<Int, GapDistanceEvidence>,
        index: TrailGraphIndex
    ): ForwardResult {
        val scoreHistory = ArrayList<DoubleArray>()
        val backHistory = ArrayList<IntArray>()
        scoreHistory.add(
            DoubleArray(candidates[start].size) { idx ->
                emissionLogProbability(candidates[start][idx], points[start])
            }
        )
        var end = start
        var keepAdvancing = true
        while (end + 1 < points.size && keepAdvancing) {
            val next = end + 1
            val canAdvance = !points[next].hasFlag(RecordingPointFlags.RESUMED) && candidates[next].isNotEmpty()
            if (!canAdvance) {
                keepAdvancing = false
            } else {
                val previousScores = scoreHistory.last()
                val nextScores = DoubleArray(candidates[next].size) { Double.NEGATIVE_INFINITY }
                val nextBack = IntArray(candidates[next].size) { -1 }
                val parameters = TrailMatcher.transitionParameters(points[end], points[next], gapDistances[next])
                evaluateTransitionStep(
                    previousCandidates = candidates[end],
                    nextCandidates = candidates[next],
                    nextPoint = points[next],
                    previousScores = previousScores,
                    parameters = parameters,
                    index = index,
                    nextScores = nextScores,
                    nextBack = nextBack
                )
                if (nextScores.any { it.isFinite() }) {
                    scoreHistory.add(nextScores)
                    backHistory.add(nextBack)
                    end = next
                } else {
                    keepAdvancing = false
                }
            }
        }
        return ForwardResult(scoreHistory, backHistory, end)
    }

    @Suppress("LongParameterList")
    private fun evaluateTransitionStep(
        previousCandidates: List<TrailMatcherCandidate>,
        nextCandidates: List<TrailMatcherCandidate>,
        nextPoint: RecordingPoint,
        previousScores: DoubleArray,
        parameters: TrailMatcherTransitionParameters,
        index: TrailGraphIndex,
        nextScores: DoubleArray,
        nextBack: IntArray
    ) {
        for (currentIndex in nextCandidates.indices) {
            val emission = emissionLogProbability(nextCandidates[currentIndex], nextPoint)
            for (previousIndex in previousCandidates.indices) {
                val prevScore = previousScores[previousIndex]
                val transition = if (prevScore.isFinite()) {
                    TrailMatcherRouting.transition(
                        index = index,
                        start = previousCandidates[previousIndex],
                        end = nextCandidates[currentIndex],
                        parameters = parameters
                    )
                } else {
                    null
                }
                if (transition != null) {
                    val score = prevScore + transitionLogProbability(transition.distanceMeters, parameters) + emission
                    if (score > nextScores[currentIndex]) {
                        nextScores[currentIndex] = score
                        nextBack[currentIndex] = previousIndex
                    }
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private fun backtrackViterbi(
        start: Int,
        bestFinal: Int,
        blockId: Int,
        forward: ForwardResult,
        candidates: List<List<TrailMatcherCandidate>>,
        selected: Array<TrailMatcherCandidate?>,
        scoreMargins: DoubleArray,
        blockIds: IntArray
    ) {
        var chosen = bestFinal
        for (localIndex in forward.scoreHistory.lastIndex downTo 0) {
            val pointIndex = start + localIndex
            selected[pointIndex] = candidates[pointIndex][chosen]
            scoreMargins[pointIndex] = scoreMargin(chosen, forward.scoreHistory[localIndex], candidates[pointIndex])
            blockIds[pointIndex] = blockId
            if (localIndex > 0) {
                chosen = forward.backHistory[localIndex - 1][chosen]
            }
        }
    }

    private fun emissionLogProbability(candidate: TrailMatcherCandidate, point: RecordingPoint): Double {
        val sourceWeight = if (point.hasFlag(RecordingPointFlags.WIDGET_SOURCED)) {
            TrailMatcher.WIDGET_SOURCED_ACCURACY_WEIGHT
        } else {
            1.0
        }
        val sigma = max(TrailMatcher.MINIMUM_SIGMA_METERS, point.horizontalAccuracyMeters * sourceWeight)
        return -(candidate.offRouteMeters * candidate.offRouteMeters) /
            (GAUSSIAN_DENOMINATOR_FACTOR * sigma * sigma)
    }

    private fun transitionLogProbability(routeDistance: Double, parameters: TrailMatcherTransitionParameters): Double =
        -parameters.distanceError(routeDistance) / parameters.beta

    private fun bestIndex(scores: DoubleArray): Int? {
        var bestIdx: Int? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (i in scores.indices) {
            if (scores[i].isFinite() && (bestIdx == null || scores[i] > bestScore)) {
                bestIdx = i
                bestScore = scores[i]
            }
        }
        return bestIdx
    }

    private fun scoreMargin(selectedIndex: Int, scores: DoubleArray, candidates: List<TrailMatcherCandidate>): Double {
        val selected = scores[selectedIndex]
        val selectedCoord = candidates[selectedIndex].projectedCoordinate
        var runnerUp: Double? = null
        for (i in scores.indices) {
            if (i != selectedIndex && scores[i].isFinite()) {
                val dist = RouteGeometry.distanceMeters(candidates[i].projectedCoordinate, selectedCoord)
                if (dist > MIN_MARGIN_SEPARATION_METERS && (runnerUp == null || scores[i] > runnerUp)) {
                    runnerUp = scores[i]
                }
            }
        }
        return runnerUp?.let { selected - it } ?: Double.POSITIVE_INFINITY
    }
}
