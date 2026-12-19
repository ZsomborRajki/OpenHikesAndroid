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
 * ## Past the stated error, and GPS alone
 *
 * The stated error is an estimate, not a measured bound: a gap steeper than the stretches its
 * stride came from, or a rest inside it, can push a count past it, and both are ordinary. So a
 * count is given a second, wide range at [OVERTURN_ERROR_FACTOR] times its error, and where GPS
 * alone settles a leg, the count acts on it only when GPS's path falls outside that wide range
 * ([TrailMatcherLegs.evidenceThatActs]). Otherwise the count is dropped and the leg is matched
 * exactly as GPS alone matches it: a count that agrees with GPS, or cannot rule it out, changes
 * nothing, and never turns a save GPS alone settles into one to review. Where GPS alone leaves a
 * leg open, the count settles it only when no other path fits its stated range, nor any rival its
 * wide range ([TrailMatcherRivals.rivalOfSettledLeg]).
 *
 * Two guarantees follow, both asserted by `TrailMatcherNeverWorseThanGpsTest` (a two-way fork and
 * dead-end spurs) and `TrailMatcherNeverWorseThanGpsNetworkTest` (three ways across one gap,
 * forks in a row, a gap beside a pause):
 *
 * - For a count wrong by up to twice its stated error, a leg is never saved on a confident path
 *   nobody walked where GPS alone was right or asked. With more than two ways, a count can trade
 *   GPS alone's wrong path for another wrong one. Past twice its error nothing holds: a count that
 *   high can overturn a path GPS alone got right.
 * - Whatever the count, the saved line is GPS alone's unless the count settled a leg GPS alone left
 *   open or overturned one whose path it ruled out across its wide range.
 *
 * That is why no stated error may reach half: [StrideCalibrator.MAXIMUM_RELATIVE_ERROR] is 40%,
 * whose wide range already runs from d / 1.8 to 5 d.
 *
 * The price is how little a count does. At the 30% floor an exact count overturns GPS only where
 * the walked path is more than 1.6 times GPS's, and settles an open leg only where no other path
 * is within a factor of 1.3 / 0.7: the clearly longer way round a lake, or a long out-and-back to
 * a viewpoint. Closer paths stay as GPS alone draws them.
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
