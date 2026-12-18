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
 * ## Past the stated error
 *
 * The stated error is an estimate, not a measured bound: a gap steeper than the stretches its
 * stride came from, or a rest inside it, can push a count past it, and both are ordinary. So the
 * design fails toward review, not toward a confident answer. A count is given a second, wide range
 * at [OVERTURN_ERROR_FACTOR] times its error, and a leg the count settles on a path other than the
 * one GPS alone would draw must rule GPS's path out across that range too; inside it, the leg is
 * left for review with both offered. A count that agrees with GPS alone is held only to its stated
 * range, and can only turn GPS's save into a review. So for a count wrong by up to twice its
 * stated error, a leg is never saved on a confident path nobody walked where GPS alone would have
 * been right or asked (tested in `TrailMatcherNeverWorseThanGpsTest` and
 * `TrailMatcherNeverWorseThanGpsNetworkTest`). At a two-way fork that leaves GPS alone's path, the
 * one walked, or a review; with more ways, a count can trade GPS alone's wrong path for another
 * wrong one. Past twice its error a count can overturn a path GPS alone got right. That is why no stated error may reach
 * half: [StrideCalibrator.MAXIMUM_RELATIVE_ERROR] is 40%, whose wide range already runs from d / 1.8
 * to 5 d.
 *
 * The price is how little a count settles. At the 30% floor an exact count overturns GPS only
 * where the walked path is more than 1.6 times GPS's, and agreeing with GPS it settles only where
 * no other path is within a factor of 1.3 / 0.7: the clearly longer way round a lake, or a long
 * out-and-back to a viewpoint. Closer paths stay for the hiker's review.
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
                if (leg in
                    1 until points.size
                ) {
                    legEvidence(points[leg - 1], points[leg], trace, calibrator)?.let { put(leg, it) }
                }
            }
        }
    }

    private fun legEvidence(
        from: RecordingPoint,
        to: RecordingPoint,
        trace: StepCountTrace,
        calibrator: StrideCalibrator
    ): GapDistanceEvidence? {
        val calibration = calibrator.forLeg(from, to) ?: return null
        val span = trace.stepsBetween(from.timestampEpochMillis, to.timestampEpochMillis)
        val credible =
            StepCountCredibility.verdict(from, to, trace, calibration) == StepCountCredibility.Verdict.CREDIBLE
        return span?.takeIf { credible }?.let { evidence(it, calibration) }
    }

    /**
     * How many times its stated error a count's wide range allows: what evidence that overturns
     * GPS alone must rule GPS's path out across (see the class header).
     */
    const val OVERTURN_ERROR_FACTOR = 2.0

    /**
     * The range of walked distances [span] steps allow at [calibration]'s stride: the count read at
     * its midpoint, and from its least steps a relative error too high to its most a relative
     * error too low; and its wide range, the same at [OVERTURN_ERROR_FACTOR] times the error.
     */
    fun evidence(span: StepCountSpan, calibration: StrideCalibration): GapDistanceEvidence {
        val error = calibration.relativeError
        val wideError = error * OVERTURN_ERROR_FACTOR
        require(wideError < 1.0) { "a relative error of $error leaves no wide range" }
        return GapDistanceEvidence(
            distanceMeters = span.midpoint * calibration.meters,
            minimumMeters = span.minimum * calibration.meters / (1.0 + error),
            maximumMeters = span.maximum * calibration.meters / (1.0 - error),
            wideMinimumMeters = span.minimum * calibration.meters / (1.0 + wideError),
            wideMaximumMeters = span.maximum * calibration.meters / (1.0 - wideError)
        )
    }
}
