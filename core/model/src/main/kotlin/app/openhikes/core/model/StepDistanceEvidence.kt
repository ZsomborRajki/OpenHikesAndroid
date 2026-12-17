package app.openhikes.core.model

/**
 * Turns one recording's own step counts into the distance [TrailMatcher] may use across a sparse
 * leg, and refuses whenever the count is not credible.
 *
 * Android's step counter counts steps, not metres, and a stride length borrowed from elsewhere
 * would be a guess. So the stride comes from this recording alone: the GPS length of its dense,
 * well-fixed stretches divided by the steps counted across them ([strideMeters]). A recording
 * with too little of that has no stride, and no evidence.
 *
 * A wrong count must never bend the saved route: a few steps on the spot near a dead end were
 * enough to draw a walk to its end and back. So a leg only gets a distance when every check
 * below holds, and otherwise keeps the ambiguity and the raw trace for the hiker to review:
 *
 * - one uninterrupted run of the counter covers both ends: no pause, counter reset, reboot,
 *   crash, or sensor that only reported after the leg began ([Verdict.NOT_COVERED]);
 * - the readings pin the count down closely enough ([Verdict.UNSURE_COUNT]);
 * - the hiker was walking throughout: enough steps, at a walking cadence on average
 *   ([Verdict.TOO_FEW_STEPS]), and neither faster than a hiker can step or walk
 *   ([Verdict.TOO_FAST]);
 * - the steps reach at least the straight distance the fixes moved, less their accuracy. A car,
 *   a bike, or a phone in a bag counting too few steps fails here ([Verdict.TOO_SHORT_FOR_FIXES]);
 * - neither fix was marked as travel other than on foot ([Verdict.NOT_ON_FOOT]);
 * - neither point was carried over from a trail walk: its time is shared out by length, not
 *   measured, so no count can be read against it ([Verdict.NOT_COVERED]).
 *
 * There is no upper bound from the straight distance: an out-and-back to a viewpoint really is
 * much longer than the line between its fixes, and the time and cadence bounds already cap it.
 */
object StepDistanceEvidence {
    /** Fewest steps over a leg that say anything beyond GPS noise. */
    const val MINIMUM_LEG_STEPS = 100L

    /** Slowest average cadence over a leg that still counts as walking it, in steps per second. */
    const val MINIMUM_WALKING_CADENCE = 1.0

    /** Fastest believable cadence, in steps per second; faster is a shaken phone. */
    const val MAXIMUM_CADENCE = 3.5

    /** Largest share of a count the readings may leave unsure, past a fixed slack of steps. */
    const val MAXIMUM_UNSURE_FRACTION = 0.1
    const val UNSURE_STEP_SLACK = 20L

    /** How far the stride may undershoot before a count is too short for the fixes. */
    const val STRIDE_TOLERANCE = 0.85

    const val CALIBRATION_MAXIMUM_ACCURACY_METERS = 25.0
    const val CALIBRATION_MINIMUM_STEPS = 300.0
    const val CALIBRATION_MINIMUM_METERS = 200.0
    const val CALIBRATION_CHORD_METERS = 30.0
    const val MINIMUM_STRIDE_METERS = 0.35
    const val MAXIMUM_STRIDE_METERS = 1.1

    enum class Verdict {
        CREDIBLE,
        NOT_COVERED,
        UNSURE_COUNT,
        TOO_FEW_STEPS,
        TOO_FAST,
        TOO_SHORT_FOR_FIXES,
        NOT_ON_FOOT,
        NO_STRIDE
    }

    data class Assessment(val verdict: Verdict, val distanceMeters: Double? = null)

    /** Credible distances keyed by the index of each leg's end point, for [TrailMatcher.match]. */
    fun gapDistances(points: List<RecordingPoint>, trace: StepCountTrace, legs: List<Int>): Map<Int, Double> {
        if (legs.isEmpty() || trace.isEmpty) return emptyMap()
        val stride = strideMeters(points, trace)
        return buildMap {
            for (leg in legs) {
                if (leg !in 1 until points.size) continue
                val assessment = assess(points[leg - 1], points[leg], trace, stride)
                assessment.distanceMeters?.let { put(leg, it) }
            }
        }
    }

    fun assess(from: RecordingPoint, to: RecordingPoint, trace: StepCountTrace, strideMeters: Double?): Assessment {
        val seconds = (to.timestampEpochMillis - from.timestampEpochMillis) / TrailMatcher.MILLIS_PER_SECOND
        val span = trace.stepsBetween(from.timestampEpochMillis, to.timestampEpochMillis)
        val distance = if (span != null && strideMeters != null) span.midpoint * strideMeters else 0.0
        val verdict = when {
            from.hasFlag(RecordingPointFlags.NON_PEDESTRIAN) || to.hasFlag(RecordingPointFlags.NON_PEDESTRIAN) ->
                Verdict.NOT_ON_FOOT
            span == null || seconds <= 0.0 || ((from.flags or to.flags) and RecordingPointFlags.CARRIED) != 0 ->
                Verdict.NOT_COVERED
            else -> countVerdict(span, seconds) ?: when {
                strideMeters == null -> Verdict.NO_STRIDE
                distance / seconds > TrailMatcher.SPARSE_MAXIMUM_SPEED_MPS -> Verdict.TOO_FAST
                distance < reachableMinimumMeters(from, to) -> Verdict.TOO_SHORT_FOR_FIXES
                else -> Verdict.CREDIBLE
            }
        }
        return Assessment(verdict = verdict, distanceMeters = distance.takeIf { verdict == Verdict.CREDIBLE })
    }

    /** Why the count alone is not walking evidence over [seconds], or `null` when it is. */
    private fun countVerdict(span: StepCountSpan, seconds: Double): Verdict? {
        val steps = span.midpoint
        return when {
            !isSure(span) -> Verdict.UNSURE_COUNT
            steps < MINIMUM_LEG_STEPS || steps / seconds < MINIMUM_WALKING_CADENCE -> Verdict.TOO_FEW_STEPS
            steps / seconds > MAXIMUM_CADENCE -> Verdict.TOO_FAST
            else -> null
        }
    }

    /** The least a walk between the fixes can measure: their straight line less both accuracies, with stride slack. */
    private fun reachableMinimumMeters(from: RecordingPoint, to: RecordingPoint): Double {
        val straight = RouteGeometry.distanceMeters(from.coordinate, to.coordinate)
        val accuracy = from.horizontalAccuracyMeters + to.horizontalAccuracyMeters
        return (straight - accuracy) * STRIDE_TOLERANCE
    }

    /**
     * This recording's stride: GPS length over steps across its dense, on-foot, well-fixed
     * stretches, or `null` when they are too short or the result is not a human stride.
     *
     * The length is measured in chords of at least [CALIBRATION_CHORD_METERS], not fix to fix.
     * Kept fixes are about 5 m apart, and GPS scatter of a few metres adds length to every short
     * leg: with independent errors of σ per axis a leg of length L measures about √(L² + 4σ²),
     * so 5 m legs at σ = 2–3 m read 28–56% long (less in practice, as phone errors drift slowly,
     * but standing still still adds a fix every 10 s). A too-long stride overstates every gap and
     * pulls the match toward the longer branch or a turnaround. Over 30 m chords the same scatter
     * adds 2–5%, about what chords cut off a winding trail, so the two roughly cancel.
     */
    fun strideMeters(points: List<RecordingPoint>, trace: StepCountTrace): Double? {
        var meters = 0.0
        var steps = 0.0
        var stretchStart = -1
        var anchor = -1
        var stretchMeters = 0.0
        fun closeStretch(end: Int) {
            if (stretchStart >= 0 && end > stretchStart) {
                stretchMeters += RouteGeometry.distanceMeters(points[anchor].coordinate, points[end].coordinate)
                calibrationSteps(points[stretchStart], points[end], trace)?.let { counted ->
                    meters += stretchMeters
                    steps += counted
                }
            }
            stretchStart = -1
            anchor = -1
            stretchMeters = 0.0
        }
        for (index in 1 until points.size) {
            val from = points[index - 1]
            val to = points[index]
            if (isCalibrationLeg(from, to)) {
                if (stretchStart < 0) {
                    stretchStart = index - 1
                    anchor = index - 1
                }
                val chord = RouteGeometry.distanceMeters(points[anchor].coordinate, to.coordinate)
                if (chord >= CALIBRATION_CHORD_METERS) {
                    stretchMeters += chord
                    anchor = index
                }
            } else {
                closeStretch(index - 1)
            }
        }
        closeStretch(points.size - 1)
        val stride = if (steps >= CALIBRATION_MINIMUM_STEPS && meters >= CALIBRATION_MINIMUM_METERS) {
            meters / steps
        } else {
            null
        }
        return stride?.takeIf { it in MINIMUM_STRIDE_METERS..MAXIMUM_STRIDE_METERS }
    }

    private fun isCalibrationLeg(from: RecordingPoint, to: RecordingPoint): Boolean {
        val seconds = (to.timestampEpochMillis - from.timestampEpochMillis) / TrailMatcher.MILLIS_PER_SECOND
        val meters = RouteGeometry.distanceMeters(from.coordinate, to.coordinate)
        val offFoot = RecordingPointFlags.NON_PEDESTRIAN or RecordingPointFlags.WIDGET_SOURCED or
            RecordingPointFlags.INFERRED or RecordingPointFlags.CARRIED
        return seconds > 0.0 &&
            !TrailMatcher.needsDistanceEvidence(from, to) &&
            !to.hasFlag(RecordingPointFlags.RESUMED) &&
            ((from.flags or to.flags) and offFoot) == 0 &&
            from.horizontalAccuracyMeters <= CALIBRATION_MAXIMUM_ACCURACY_METERS &&
            to.horizontalAccuracyMeters <= CALIBRATION_MAXIMUM_ACCURACY_METERS &&
            meters / seconds <= TrailMatcher.SPARSE_MAXIMUM_SPEED_MPS
    }

    private fun calibrationSteps(from: RecordingPoint, to: RecordingPoint, trace: StepCountTrace): Double? {
        val span = trace.stepsBetween(from.timestampEpochMillis, to.timestampEpochMillis) ?: return null
        val seconds = (to.timestampEpochMillis - from.timestampEpochMillis) / TrailMatcher.MILLIS_PER_SECOND
        val cadence = span.midpoint / seconds
        return span.midpoint.takeIf { isSure(span) && cadence in MINIMUM_WALKING_CADENCE..MAXIMUM_CADENCE }
    }

    private fun isSure(span: StepCountSpan): Boolean =
        span.width <= maxOf(UNSURE_STEP_SLACK.toDouble(), span.midpoint * MAXIMUM_UNSURE_FRACTION)
}
