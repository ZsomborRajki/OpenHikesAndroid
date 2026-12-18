package app.openhikes.core.model

/**
 * Turns one recording's own step counts into the distance [TrailMatcher] may use across a sparse
 * leg, and refuses whenever the count is not credible.
 *
 * Three steps, each its own type: whether the count is a walk between the leg's fixes at all
 * ([StepCountCredibility]), the stride this recording walked near the leg and at its pace and the
 * error that stride states ([StrideCalibrator]), and the range of walked distances the two allow
 * ([evidence]).
 *
 * ## The range
 *
 * A leg's distance comes as a range ([GapDistanceEvidence]) the walked distance is taken to lie
 * in, and [TrailMatcher] treats every path inside it as equally likely: it settles a fork only
 * when one path alone fits, and draws a walk to a dead end and back only when no path without one
 * fits. The range allows the count to read up to the calibration's relative error r too high or
 * too low: a distance d read from the count gives d / (1 + r) to d / (1 − r), so a walked distance
 * w is inside it whenever d is within r of w either way. A count that is only bounded between
 * readings widens the range further.
 *
 * At the 30% floor, a count settles a fork only when the paths differ by more than about a factor
 * of 1.3 / 0.7, or by less with a count that happens to be close: for the walk that GPS alone
 * would get wrong, the clearly longer branch, or a long out-and-back to a viewpoint. That is the
 * price of never drawing the wrong branch, or a spur nobody walked, from a count off by up to 30%.
 */
object StepDistanceEvidence {
    /** Credible distances keyed by the index of each leg's end point, for [TrailMatcher.match]. */
    fun gapDistances(
        points: List<RecordingPoint>,
        trace: StepCountTrace,
        legs: List<Int>
    ): Map<Int, GapDistanceEvidence> {
        if (legs.isEmpty() || trace.isEmpty) return emptyMap()
        val calibrator = StrideCalibrator(points, trace)
        return buildMap {
            for (leg in legs) {
                if (leg !in 1 until points.size) continue
                val from = points[leg - 1]
                val to = points[leg]
                val calibration = calibrator.forLeg(from, to) ?: continue
                if (StepCountCredibility.verdict(from, to, trace, calibration) !=
                    StepCountCredibility.Verdict.CREDIBLE
                ) {
                    continue
                }
                val span = trace.stepsBetween(from.timestampEpochMillis, to.timestampEpochMillis) ?: continue
                put(leg, evidence(span, calibration))
            }
        }
    }

    /**
     * The range of walked distances [span] steps allow at [calibration]'s stride: the count read at
     * its midpoint, and from its least steps a relative error too high to its most a relative
     * error too low.
     */
    fun evidence(span: StepCountSpan, calibration: StrideCalibration): GapDistanceEvidence {
        val error = calibration.relativeError
        return GapDistanceEvidence(
            distanceMeters = span.midpoint * calibration.meters,
            minimumMeters = span.minimum * calibration.meters / (1.0 + error),
            maximumMeters = span.maximum * calibration.meters / (1.0 - error)
        )
    }
}
