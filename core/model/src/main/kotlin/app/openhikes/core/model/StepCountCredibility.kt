package app.openhikes.core.model

import kotlin.math.abs

/**
 * Whether the steps counted across one sparse leg are a walk between its fixes at all, before any
 * distance is read from them.
 *
 * A wrong count must never bend the saved route: a few steps on the spot near a dead end were
 * enough to draw a walk to its end and back. So a leg's count is only [Verdict.CREDIBLE] when
 * every check below holds, and otherwise the leg keeps its ambiguity and the raw trace for the
 * hiker to review:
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
 *   measured, so no count can be read against it ([Verdict.NOT_COVERED]);
 * - this recording has a stride for the leg ([StrideCalibrator]; [Verdict.NO_STRIDE]);
 * - the leg is no steeper than the stretches that stride was measured on, give or take
 *   [GRADE_ALLOWANCE], judged from the elevations at its ends over the count's distance; a leg
 *   missing either elevation cannot show it is not ([Verdict.STEEPER_THAN_CALIBRATION]).
 *
 * There is no upper bound from the straight distance: an out-and-back to a viewpoint really is
 * much longer than the line between its fixes, and the time and cadence bounds already cap it.
 */
object StepCountCredibility {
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

    /**
     * How much steeper than its calibration's steepest stretch a leg may be, rise over length:
     * about what GPS elevation's scatter puts on a gap of a few hundred metres.
     */
    const val GRADE_ALLOWANCE = 0.05

    enum class Verdict {
        CREDIBLE,
        NOT_COVERED,
        UNSURE_COUNT,
        TOO_FEW_STEPS,
        TOO_FAST,
        TOO_SHORT_FOR_FIXES,
        NOT_ON_FOOT,
        NO_STRIDE,
        STEEPER_THAN_CALIBRATION
    }

    /** Whether the steps [trace] counted from [from] to [to] are a walk between them at [calibration]'s stride. */
    fun verdict(
        from: RecordingPoint,
        to: RecordingPoint,
        trace: StepCountTrace,
        calibration: StrideCalibration?
    ): Verdict {
        val seconds = (to.timestampEpochMillis - from.timestampEpochMillis) / TrailMatcher.MILLIS_PER_SECOND
        val span = trace.stepsBetween(from.timestampEpochMillis, to.timestampEpochMillis)
        return when {
            from.hasFlag(RecordingPointFlags.NON_PEDESTRIAN) || to.hasFlag(RecordingPointFlags.NON_PEDESTRIAN) ->
                Verdict.NOT_ON_FOOT
            span == null || seconds <= 0.0 || ((from.flags or to.flags) and RecordingPointFlags.CARRIED) != 0 ->
                Verdict.NOT_COVERED
            else -> countVerdict(span, seconds) ?: distanceVerdict(from, to, seconds, span, calibration)
        }
    }

    /** Whether the readings around a span's ends pin its count down closely enough to use. */
    internal fun isSure(span: StepCountSpan): Boolean =
        span.width <= maxOf(UNSURE_STEP_SLACK.toDouble(), span.midpoint * MAXIMUM_UNSURE_FRACTION)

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

    /** Why [span] at [calibration]'s stride over [seconds] is not a walk between the fixes, or [Verdict.CREDIBLE]. */
    private fun distanceVerdict(
        from: RecordingPoint,
        to: RecordingPoint,
        seconds: Double,
        span: StepCountSpan,
        calibration: StrideCalibration?
    ): Verdict {
        val distance = calibration?.let { span.midpoint * it.meters } ?: return Verdict.NO_STRIDE
        return when {
            distance / seconds > TrailMatcher.SPARSE_MAXIMUM_SPEED_MPS -> Verdict.TOO_FAST
            distance < reachableMinimumMeters(from, to) -> Verdict.TOO_SHORT_FOR_FIXES
            !isWithinCalibratedGrade(from, to, distance, calibration) -> Verdict.STEEPER_THAN_CALIBRATION
            else -> Verdict.CREDIBLE
        }
    }

    private fun isWithinCalibratedGrade(
        from: RecordingPoint,
        to: RecordingPoint,
        distance: Double,
        calibration: StrideCalibration
    ): Boolean {
        val start = from.elevationMeters?.takeIf { it.isFinite() }
        val end = to.elevationMeters?.takeIf { it.isFinite() }
        return start != null &&
            end != null &&
            abs(end - start) / distance <= calibration.steepestGrade + GRADE_ALLOWANCE
    }

    /** The least a walk between the fixes can measure: their straight line less both accuracies, with stride slack. */
    private fun reachableMinimumMeters(from: RecordingPoint, to: RecordingPoint): Double {
        val straight = RouteGeometry.distanceMeters(from.coordinate, to.coordinate)
        val accuracy = from.horizontalAccuracyMeters + to.horizontalAccuracyMeters
        return (straight - accuracy) * STRIDE_TOLERANCE
    }
}
