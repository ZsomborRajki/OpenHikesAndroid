package app.openhikes.core.model

import kotlin.math.max

/**
 * Turns a Viterbi selection into matched legs, anchored endpoints, interpolated segments,
 * alternatives, and the live [RecordingTrailContext].
 */
internal object TrailMatcherLegs {
    private const val MOVED_ANCHOR_METERS = 1.0

    private data class MatchLeg(val transition: TrailMatcherTransition?, val isConfident: Boolean, val isGap: Boolean)

    private data class LegStats(
        var matchedCount: Int = 0,
        val trailNameCounts: MutableMap<String, Int> = HashMap(),
        var didMoveRoute: Boolean = false
    )

    private data class OutputSegmentsResult(
        val output: List<RecordingPoint>,
        val matchLegs: List<TrailMatchLeg>,
        val ambiguities: List<TrailMatchAmbiguity>
    )

    private data class InterpolationContext(
        val coordinates: List<GeoCoordinate>,
        val distances: DoubleArray,
        val total: Double,
        val durationMillis: Long,
        val start: RecordingPoint,
        val end: RecordingPoint,
        val carriesNonPedestrianMotion: Boolean,
        val carriesMotionStationary: Boolean,
        val isInferred: Boolean,
        val isCarried: Boolean
    )

    @Suppress("LongParameterList")
    fun assemble(
        points: List<RecordingPoint>,
        selection: TrailMatcher.ViterbiSelection,
        gpsAlone: Lazy<TrailMatcher.ViterbiSelection>,
        gapDistances: Map<Int, GapDistanceEvidence>,
        index: TrailGraphIndex,
        candidates: List<List<TrailMatcherCandidate>>
    ): TrailMatchResult {
        val stats = LegStats()
        val context = LegContext(points, index, candidates, gpsAlone)
        val legs = List(points.size - 1) { legIndex ->
            matchLeg(context, legIndex + 1, selection, gapDistances[legIndex + 1], stats)
        }
        val anchors = buildAnchoredPoints(points, legs, selection.selected)
        val segments = buildOutputSegments(points, legs, anchors)
        val matchedTrailName = stats.trailNameCounts.entries.maxWithOrNull(
            compareBy<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key }
        )?.key
        return TrailMatchResult(
            points = segments.output,
            matchedLegCount = stats.matchedCount,
            ambiguousLegCount = segments.ambiguities.size,
            matchedTrailName = matchedTrailName,
            currentTrail = currentTrail(legs, selection.selected, index),
            didMoveRoute = stats.didMoveRoute,
            ambiguities = segments.ambiguities,
            legs = segments.matchLegs
        )
    }

    fun recordingPoints(
        along: List<GeoCoordinate>,
        start: RecordingPoint,
        end: RecordingPoint,
        inferred: Boolean = false
    ): List<RecordingPoint> {
        val combined = ArrayList<GeoCoordinate>(along.size + 2)
        combined.add(start.coordinate)
        combined.addAll(along)
        combined.add(end.coordinate)
        var coordinates = TrailMatcher.deduplicated(combined)
        if (coordinates.size < 2) {
            coordinates = listOf(start.coordinate, end.coordinate)
        }
        val distances = DoubleArray(coordinates.size)
        for (i in 1 until coordinates.size) {
            distances[i] = distances[i - 1] + RouteGeometry.distanceMeters(coordinates[i - 1], coordinates[i])
        }
        val context = InterpolationContext(
            coordinates = coordinates,
            distances = distances,
            total = distances.lastOrNull() ?: 0.0,
            durationMillis = end.timestampEpochMillis - start.timestampEpochMillis,
            start = start,
            end = end,
            carriesNonPedestrianMotion = start.hasFlag(RecordingPointFlags.NON_PEDESTRIAN) ||
                end.hasFlag(RecordingPointFlags.NON_PEDESTRIAN),
            carriesMotionStationary = !inferred &&
                start.hasFlag(RecordingPointFlags.MOTION_STATIONARY) &&
                end.hasFlag(RecordingPointFlags.MOTION_STATIONARY),
            isInferred = inferred,
            isCarried = start.hasFlag(RecordingPointFlags.CARRIED) && end.hasFlag(RecordingPointFlags.CARRIED)
        )
        return List(coordinates.size) { idx -> TrailMatcherInterpolation.pointAt(idx, context) }
    }

    /** What every leg of one match is matched against. */
    private class LegContext(
        val points: List<RecordingPoint>,
        val index: TrailGraphIndex,
        val candidates: List<List<TrailMatcherCandidate>>,
        val gpsAlone: Lazy<TrailMatcher.ViterbiSelection>
    )

    private fun matchLeg(
        context: LegContext,
        pointIndex: Int,
        selection: TrailMatcher.ViterbiSelection,
        evidence: GapDistanceEvidence?,
        stats: LegStats
    ): MatchLeg {
        val points = context.points
        val previousIndex = pointIndex - 1
        val gap = TrailMatcher.isGap(points[previousIndex], points[pointIndex])
        val pair = connectablePair(points, previousIndex, pointIndex, selection)
        val parameters = pair?.let {
            TrailMatcher.transitionParameters(points[previousIndex], points[pointIndex], evidence)
        }
        val transition = if (pair != null && parameters != null) {
            TrailMatcherRouting.transition(context.index, pair.first, pair.second, parameters)
        } else {
            null
        }
        return if (pair != null && parameters != null && transition != null) {
            val settled = isConfidentLeg(selection, previousIndex, pointIndex, parameters, transition) &&
                parameters.fitsUncertainEvidence(transition.distanceMeters)
            val rival = if (settled && parameters.hasUncertainEvidence && evidence != null) {
                rivalOf(context, pointIndex, pair, parameters, evidence, transition)
            } else {
                null
            }
            val confident = settled && rival == null
            if (confident) recordConfidentLegStats(pair.first, pair.second, transition, stats)
            val reviewed = rival?.let { TrailMatcherRivals.reviewedBeside(transition, it) } ?: transition
            MatchLeg(transition = reviewed, isConfident = confident, isGap = gap)
        } else {
            MatchLeg(transition = null, isConfident = false, isGap = gap)
        }
    }

    /**
     * Another way across a leg settled from ranged [evidence] that leaves it for review, or `null`.
     *
     * First, any path that fits the evidence as well ([TrailMatcherRivals]). Then, since a count
     * can be wrong by more than it states (a gap steeper than its calibration, a rest inside it),
     * evidence is asked for more when it overturns GPS than when it agrees with it. A leg settled
     * where GPS alone would settle it too stands. One settled elsewhere must rule GPS's way out
     * across the evidence's wide range, or both stay for review: so a count off by up to twice its
     * stated error can turn a save GPS alone gets right into a review, but never into a confident
     * branch nobody walked. Where GPS alone would have asked, or drawn nothing, every rival is
     * checked across the wide range. GPS alone is only matched for a leg that reaches this point.
     */
    @Suppress("LongParameterList")
    private fun rivalOf(
        context: LegContext,
        pointIndex: Int,
        pair: Pair<TrailMatcherCandidate, TrailMatcherCandidate>,
        parameters: TrailMatcherTransitionParameters,
        evidence: GapDistanceEvidence,
        chosen: TrailMatcherTransition
    ): TrailMatcherTransitionAlternative? {
        val leg = TrailMatcherRivals.Leg(
            from = context.points[pointIndex - 1],
            to = context.points[pointIndex],
            starts = context.candidates[pointIndex - 1],
            ends = context.candidates[pointIndex],
            chosenStart = pair.first,
            chosenEnd = pair.second
        )
        TrailMatcherRivals.rivalWithinEvidence(context.index, leg, parameters, chosen)?.let { return it }
        val gpsAlone = matchLeg(context, pointIndex, context.gpsAlone.value, null, LegStats())
        val gpsWay = gpsAlone.transition?.takeIf { gpsAlone.isConfident }
        val wide = TrailMatcher.transitionParameters(leg.from, leg.to, evidence.widened())
        return when {
            gpsWay == null -> TrailMatcherRivals.rivalWithinEvidence(context.index, leg, wide, chosen)
            !TrailMatcherRivals.differ(gpsWay.coordinates, chosen.coordinates) -> null
            else -> TrailMatcherRivals.asRival(gpsWay).takeIf { TrailMatcherRivals.fits(gpsWay.distanceMeters, wide) }
        }
    }

    private fun connectablePair(
        points: List<RecordingPoint>,
        previousIndex: Int,
        pointIndex: Int,
        selection: TrailMatcher.ViterbiSelection
    ): Pair<TrailMatcherCandidate, TrailMatcherCandidate>? {
        val previous = selection.selected[previousIndex]
        val current = selection.selected[pointIndex]
        val sameBlock = selection.blockIds[previousIndex] >= 0 &&
            selection.blockIds[previousIndex] == selection.blockIds[pointIndex]
        val valid = sameBlock && !points[pointIndex].hasFlag(RecordingPointFlags.RESUMED)
        return if (valid && previous != null && current != null) previous to current else null
    }

    private fun isConfidentLeg(
        selection: TrailMatcher.ViterbiSelection,
        previousIndex: Int,
        pointIndex: Int,
        parameters: TrailMatcherTransitionParameters,
        transition: TrailMatcherTransition
    ): Boolean = selection.scoreMargins[previousIndex] >= TrailMatcher.CONFIDENCE_LOG_MARGIN &&
        selection.scoreMargins[pointIndex] >= TrailMatcher.CONFIDENCE_LOG_MARGIN &&
        (!parameters.isSparse || transition.likelihoodMargin >= TrailMatcher.CONFIDENCE_LOG_MARGIN)

    private fun recordConfidentLegStats(
        previous: TrailMatcherCandidate,
        current: TrailMatcherCandidate,
        transition: TrailMatcherTransition,
        stats: LegStats
    ) {
        stats.matchedCount += 1
        val moved = previous.offRouteMeters > MOVED_ANCHOR_METERS ||
            current.offRouteMeters > MOVED_ANCHOR_METERS ||
            transition.coordinates.size > 2
        if (moved) stats.didMoveRoute = true
        for (name in transition.trailNames) {
            stats.trailNameCounts[name] = (stats.trailNameCounts[name] ?: 0) + 1
        }
    }

    private fun buildAnchoredPoints(
        points: List<RecordingPoint>,
        legs: List<MatchLeg>,
        selected: List<TrailMatcherCandidate?>
    ): List<RecordingPoint> {
        val usesMatchedAnchor = BooleanArray(points.size)
        for (i in legs.indices) {
            if (legs[i].isConfident) {
                usesMatchedAnchor[i] = true
                usesMatchedAnchor[i + 1] = true
            }
        }
        return points.mapIndexed { idx, rawPoint ->
            val candidate = selected[idx]
            if (usesMatchedAnchor[idx] && candidate != null) {
                rawPoint.copy(
                    latitude = candidate.projectedCoordinate.latitude,
                    longitude = candidate.projectedCoordinate.longitude
                )
            } else {
                rawPoint
            }
        }
    }

    private fun buildOutputSegments(
        points: List<RecordingPoint>,
        legs: List<MatchLeg>,
        anchors: List<RecordingPoint>
    ): OutputSegmentsResult {
        val output = ArrayList<RecordingPoint>(points.size)
        val matchLegs = ArrayList<TrailMatchLeg>(legs.size)
        val ambiguities = ArrayList<TrailMatchAmbiguity>()
        for (pointIndex in 1 until points.size) {
            val prevIndex = pointIndex - 1
            val leg = legs[prevIndex]
            val transition = leg.transition
            val coordinates = if (leg.isConfident && transition != null) {
                transition.coordinates
            } else {
                listOf(anchors[prevIndex].coordinate, anchors[pointIndex].coordinate)
            }
            val trailNames = if (leg.isConfident && transition != null) transition.trailNames else emptyList()
            val segment = recordingPoints(
                along = coordinates,
                start = anchors[prevIndex],
                end = anchors[pointIndex],
                inferred = leg.isGap
            )
            val alternatives = buildAlternatives(leg, anchors[prevIndex], anchors[pointIndex])
            matchLegs.add(
                TrailMatchLeg(
                    index = prevIndex,
                    defaultPoints = segment,
                    rawPoints = rawLegPoints(points[prevIndex], points[pointIndex], leg.isGap),
                    alternatives = alternatives,
                    trailNames = trailNames,
                    isInferred = leg.isGap,
                    unobservedDurationSeconds = if (leg.isGap) {
                        (points[pointIndex].timestampEpochMillis - points[prevIndex].timestampEpochMillis) /
                            TrailMatcher.MILLIS_PER_SECOND
                    } else {
                        null
                    },
                    isBridged = leg.isConfident && transition != null
                )
            )
            if (alternatives.isNotEmpty()) {
                ambiguities.add(TrailMatchAmbiguity(prevIndex, segment, alternatives))
            }
            output.appendJoiningRoute(segment)
        }
        return OutputSegmentsResult(output, matchLegs, ambiguities)
    }

    private fun rawLegPoints(start: RecordingPoint, end: RecordingPoint, inferred: Boolean): List<RecordingPoint> =
        if (!inferred) {
            listOf(start, end)
        } else {
            listOf(start, end.copy(flags = end.flags or RecordingPointFlags.INFERRED))
        }

    private fun buildAlternatives(
        leg: MatchLeg,
        fromAnchor: RecordingPoint,
        toAnchor: RecordingPoint
    ): List<TrailMatchAlternative> {
        val transition = leg.transition
        if (leg.isConfident || transition == null) return emptyList()
        val drawn = RouteGeometry.distanceMeters(fromAnchor.coordinate, toAnchor.coordinate)
        val candidates = when {
            transition.alternatives.isNotEmpty() -> transition.alternatives
            transition.distanceMeters - drawn < TrailMatcher.MINIMUM_DECLINED_DETOUR_METERS -> emptyList()
            else -> listOf(
                TrailMatcherTransitionAlternative(
                    distanceMeters = transition.distanceMeters,
                    coordinates = transition.coordinates,
                    trailNames = transition.trailNames.sorted()
                )
            )
        }
        return candidates.mapIndexed { altIndex, alternative ->
            TrailMatchAlternative(
                id = altIndex,
                points = recordingPoints(
                    along = alternative.coordinates,
                    start = fromAnchor,
                    end = toAnchor,
                    inferred = leg.isGap
                ),
                distanceMeters = alternative.distanceMeters,
                trailNames = alternative.trailNames
            )
        }
    }

    private fun currentTrail(
        legs: List<MatchLeg>,
        selected: List<TrailMatcherCandidate?>,
        index: TrailGraphIndex
    ): RecordingTrailContext? {
        val last = legs.lastOrNull()
        val transition = last?.transition
        val candidate = selected.lastOrNull()
        val edge = candidate?.edgeIndex?.takeIf { it in index.edges.indices }?.let { index.edges[it] }
        return if (last?.isConfident == true && transition != null && edge != null) {
            RecordingTrailContext.fromEdge(name = transition.trailNames.minOrNull(), edge = edge)
        } else {
            null
        }
    }

    private object TrailMatcherInterpolation {
        fun pointAt(index: Int, context: InterpolationContext): RecordingPoint {
            val lastIndex = context.coordinates.lastIndex
            val fraction = if (context.total > 0.0) {
                context.distances[index] / context.total
            } else {
                index.toDouble() / max(1, lastIndex).toDouble()
            }
            val accuracy = context.start.horizontalAccuracyMeters +
                (context.end.horizontalAccuracyMeters - context.start.horizontalAccuracyMeters) * fraction
            val timestamp = context.start.timestampEpochMillis + (context.durationMillis * fraction).toLong()
            return RecordingPoint(
                latitude = context.coordinates[index].latitude,
                longitude = context.coordinates[index].longitude,
                timestampEpochMillis = timestamp,
                horizontalAccuracyMeters = accuracy,
                elevationMeters = elevationAt(index, lastIndex, fraction, context),
                courseDegrees = endpointValue(index, lastIndex, context.start.courseDegrees, context.end.courseDegrees),
                speedMps = endpointValue(index, lastIndex, context.start.speedMps, context.end.speedMps),
                flags = flagsAt(index, lastIndex, context)
            )
        }

        private fun elevationAt(index: Int, lastIndex: Int, fraction: Double, context: InterpolationContext): Double? {
            val startEle = context.start.elevationMeters
            val endEle = context.end.elevationMeters
            return when {
                startEle != null && endEle != null -> startEle + (endEle - startEle) * fraction
                index == 0 -> startEle
                index == lastIndex -> endEle
                else -> null
            }
        }

        private fun flagsAt(index: Int, lastIndex: Int, context: InterpolationContext): Int {
            var flags = if (context.carriesNonPedestrianMotion) RecordingPointFlags.NON_PEDESTRIAN else 0
            if (context.carriesMotionStationary) flags = flags or RecordingPointFlags.MOTION_STATIONARY
            if (context.isInferred && index > 0) flags = flags or RecordingPointFlags.INFERRED
            if (context.isCarried && index > 0) flags = flags or RecordingPointFlags.CARRIED
            return when (index) {
                0 -> flags or context.start.flags
                lastIndex -> flags or context.end.flags
                else -> flags
            }
        }

        private fun endpointValue(index: Int, lastIndex: Int, startValue: Double?, endValue: Double?): Double? =
            when (index) {
                0 -> startValue
                lastIndex -> endValue
                else -> null
            }
    }
}
