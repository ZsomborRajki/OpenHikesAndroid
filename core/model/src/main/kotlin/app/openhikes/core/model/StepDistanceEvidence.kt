package app.openhikes.core.model

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Turns one recording's own step counts into the distance [TrailMatcher] may use across a sparse
 * leg, and refuses whenever the count is not credible.
 *
 * Android's step counter counts steps, not metres, and a stride length borrowed from elsewhere
 * would be a guess. So the stride comes from this recording alone: the GPS length of its dense,
 * well-fixed stretches near the leg and at its pace, divided by the steps counted across them
 * (see *The stride, from this recording alone* below). A leg with too little of that has no
 * stride, and no evidence.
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
 *
 * ## The stride, from this recording alone
 *
 * No stride is assumed. Each leg's stride comes from [CalibrationBlock]s of this recording: its
 * dense, on-foot, well-fixed stretches, cut into blocks of at least [MINIMUM_LEG_STEPS] steps, each
 * the GPS length walked over the steps counted across it. A leg uses only the blocks close to it
 * in time ([CALIBRATION_WINDOW_MILLIS] either side: the same stretch of trail, ground and legs) and
 * close to its cadence ([PACE_TOLERANCE]: stride grows with pace, and a climb is stepped slower and
 * shorter than the flat). Too few of those, less than [CALIBRATION_MINIMUM_STEPS] steps over
 * [CALIBRATION_MINIMUM_METERS], and the leg has no stride and no evidence. Nothing is carried from
 * one recording to the next: neither a stride nor a reading.
 *
 * ## The count's own error
 *
 * Even a credible count is not a measured distance. A stride changes with slope (shorter climbing
 * and on steep descents, by up to about a quarter), with ground and with pace, and a counter
 * misses or adds about 5% of steps. A gap is by its nature ground the calibration did not see:
 * under trees, in a gorge, often steeper. So a leg's distance comes as a range
 * ([GapDistanceEvidence]) the walked distance is taken to lie in, and [TrailMatcher] treats every
 * path inside it as equally likely: it settles a fork only when one path alone fits, and draws a
 * walk to a dead end and back only when no path without one fits.
 *
 * The range allows the count to read up to a relative error r too high or too low: a distance d
 * read from the count gives d / (1 + r) to d / (1 − r), so a walked distance w is inside it
 * whenever d is within r of w either way. r comes from the leg's own calibration
 * ([calibrationOf]): the counter's [COUNTER_ERROR], plus how far the stride of any of its blocks
 * strays from their common stride, plus [SCARCITY_ERROR] for a calibration of only the minimum,
 * shrinking with the square root of more. It is never below [MINIMUM_RELATIVE_ERROR]: 30% is the
 * top of the 10–30% error step distance is known to have, and a recording calibrated on one kind
 * of ground cannot show that the gap had the same. Above [MAXIMUM_RELATIVE_ERROR] the range is too
 * wide to tell any two paths apart, so there is no evidence at all. A count that is only bounded
 * between readings widens the range further.
 *
 * At the floor, a count settles a fork only when the paths differ by more than about a factor of
 * 1.3 / 0.7, or by less with a count that happens to be close: for the walk that GPS alone would
 * get wrong, the clearly longer branch, or a long out-and-back to a viewpoint. That is the price
 * of never drawing the wrong branch, or a spur nobody walked, from a count off by up to 30%.
 */
@Suppress("TooManyFunctions")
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

    /** Share of steps a phone's counter misses or adds. */
    const val COUNTER_ERROR = 0.05

    /** Least relative error a count's distance is ever given; see the class header. */
    const val MINIMUM_RELATIVE_ERROR = 0.3

    /** Largest relative error that still says anything; a calibration above it gives no evidence. */
    const val MAXIMUM_RELATIVE_ERROR = 0.5

    /** How far before a leg's start, or after its end, a block may lie and still calibrate it. */
    const val CALIBRATION_WINDOW_MILLIS = 30 * 60_000L

    /** How far a block's cadence may differ from the leg's, as a share of the leg's, to calibrate it. */
    const val PACE_TOLERANCE = 0.25

    /**
     * Error added for a calibration of only [CALIBRATION_MINIMUM_STEPS] steps, shrinking with the
     * square root of more: a few blocks say less about a stride than many, however alike they are.
     */
    const val SCARCITY_ERROR = 0.05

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

    data class Assessment(val verdict: Verdict, val evidence: GapDistanceEvidence? = null) {
        val distanceMeters: Double? get() = evidence?.distanceMeters
    }

    /**
     * This recording's stride, [meters] per step, and the [relativeError] a distance read from a
     * count with it is given (see the class header).
     */
    data class StrideCalibration(val meters: Double, val relativeError: Double = MINIMUM_RELATIVE_ERROR)

    /**
     * One block of a recording's calibration: [meters] walked on good fixes from
     * [startEpochMillis] to [endEpochMillis] while the counter counted [steps].
     */
    data class CalibrationBlock(
        val startEpochMillis: Long,
        val endEpochMillis: Long,
        val meters: Double,
        val steps: Double
    ) {
        val strideMeters: Double get() = meters / steps

        /** Steps per second across the block. */
        val cadence: Double get() = steps * TrailMatcher.MILLIS_PER_SECOND / (endEpochMillis - startEpochMillis)
    }

    /** Credible distances keyed by the index of each leg's end point, for [TrailMatcher.match]. */
    fun gapDistances(
        points: List<RecordingPoint>,
        trace: StepCountTrace,
        legs: List<Int>
    ): Map<Int, GapDistanceEvidence> {
        if (legs.isEmpty() || trace.isEmpty) return emptyMap()
        val blocks = calibrationBlocks(points, trace)
        return buildMap {
            for (leg in legs) {
                if (leg !in 1 until points.size) continue
                val from = points[leg - 1]
                val to = points[leg]
                val assessment = assess(from, to, trace, calibrationFor(blocks, from, to, trace))
                assessment.evidence?.let { put(leg, it) }
            }
        }
    }

    /**
     * The stride for the leg from [from] to [to]: from the [blocks] within
     * [CALIBRATION_WINDOW_MILLIS] of it whose cadence is within [PACE_TOLERANCE] of the leg's own,
     * or `null` when those are too few ([calibrationOf]) or the counter does not cover the leg.
     */
    fun calibrationFor(
        blocks: List<CalibrationBlock>,
        from: RecordingPoint,
        to: RecordingPoint,
        trace: StepCountTrace
    ): StrideCalibration? {
        val millis = to.timestampEpochMillis - from.timestampEpochMillis
        val span = trace.stepsBetween(from.timestampEpochMillis, to.timestampEpochMillis)
        if (span == null || millis <= 0L) return null
        val cadence = span.midpoint * TrailMatcher.MILLIS_PER_SECOND / millis
        val earliest = from.timestampEpochMillis - CALIBRATION_WINDOW_MILLIS
        val latest = to.timestampEpochMillis + CALIBRATION_WINDOW_MILLIS
        return calibrationOf(
            blocks.filter { block ->
                block.endEpochMillis >= earliest &&
                    block.startEpochMillis <= latest &&
                    abs(block.cadence - cadence) <= cadence * PACE_TOLERANCE
            }
        )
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

    fun assess(
        from: RecordingPoint,
        to: RecordingPoint,
        trace: StepCountTrace,
        calibration: StrideCalibration?
    ): Assessment {
        val seconds = (to.timestampEpochMillis - from.timestampEpochMillis) / TrailMatcher.MILLIS_PER_SECOND
        val span = trace.stepsBetween(from.timestampEpochMillis, to.timestampEpochMillis)
        val strideMeters = calibration?.meters
        val distance = if (span != null && strideMeters != null) span.midpoint * strideMeters else 0.0
        val verdict = when {
            from.hasFlag(RecordingPointFlags.NON_PEDESTRIAN) || to.hasFlag(RecordingPointFlags.NON_PEDESTRIAN) ->
                Verdict.NOT_ON_FOOT
            span == null || seconds <= 0.0 || ((from.flags or to.flags) and RecordingPointFlags.CARRIED) != 0 ->
                Verdict.NOT_COVERED
            else -> countVerdict(span, seconds) ?: distanceVerdict(from, to, seconds, strideMeters, distance)
        }
        val credible = span?.takeIf { verdict == Verdict.CREDIBLE }
        val evidence = calibration?.let { stride -> credible?.let { evidence(it, stride) } }
        return Assessment(verdict = verdict, evidence = evidence)
    }

    /** Why [distance] over [seconds] is not a walk between the fixes, or [Verdict.CREDIBLE]. */
    private fun distanceVerdict(
        from: RecordingPoint,
        to: RecordingPoint,
        seconds: Double,
        strideMeters: Double?,
        distance: Double
    ): Verdict = when {
        strideMeters == null -> Verdict.NO_STRIDE
        distance / seconds > TrailMatcher.SPARSE_MAXIMUM_SPEED_MPS -> Verdict.TOO_FAST
        distance < reachableMinimumMeters(from, to) -> Verdict.TOO_SHORT_FOR_FIXES
        else -> Verdict.CREDIBLE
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

    /** This recording's stride in meters per step over all its blocks, or `null` without a [calibration]. */
    fun strideMeters(points: List<RecordingPoint>, trace: StepCountTrace): Double? = calibration(points, trace)?.meters

    /** This recording's stride over all its [calibrationBlocks], wherever and however fast they were walked. */
    fun calibration(points: List<RecordingPoint>, trace: StepCountTrace): StrideCalibration? =
        calibrationOf(calibrationBlocks(points, trace))

    /**
     * The stride [blocks] give together, with the relative error its distances get: their GPS
     * length over their steps; `null` when they are too few, the result is not a human stride,
     * or their strides stray too much from it to say anything. The error is the counter's
     * [COUNTER_ERROR], plus the share by which the block that strays furthest misses the common
     * stride (how far a leg's stride can, on ground like theirs), plus [SCARCITY_ERROR] scaled by
     * how little calibration there is, and never below [MINIMUM_RELATIVE_ERROR].
     */
    fun calibrationOf(blocks: List<CalibrationBlock>): StrideCalibration? {
        val steps = blocks.sumOf { it.steps }
        val meters = blocks.sumOf { it.meters }
        if (steps < CALIBRATION_MINIMUM_STEPS || meters < CALIBRATION_MINIMUM_METERS) return null
        val stride = meters / steps
        val stray = blocks.maxOf { abs(it.strideMeters - stride) } / stride
        val scarcity = SCARCITY_ERROR * sqrt(CALIBRATION_MINIMUM_STEPS / steps)
        val error = maxOf(MINIMUM_RELATIVE_ERROR, COUNTER_ERROR + stray + scarcity)
        return StrideCalibration(stride, error).takeIf {
            stride in MINIMUM_STRIDE_METERS..MAXIMUM_STRIDE_METERS && error <= MAXIMUM_RELATIVE_ERROR
        }
    }

    /**
     * This recording's calibration: its dense, on-foot, well-fixed stretches the counter covered,
     * cut into blocks of at least [MINIMUM_LEG_STEPS] steps, about as many as the shortest leg with
     * evidence, each walked at a walking cadence with a count the readings pin down.
     *
     * The length is measured in chords of at least [CALIBRATION_CHORD_METERS], not fix to fix.
     * Kept fixes are about 5 m apart, and GPS scatter of a few metres adds length to every short
     * leg: with independent errors of σ per axis a leg of length L measures about √(L² + 4σ²),
     * so 5 m legs at σ = 2–3 m read 28–56% long (less in practice, as phone errors drift slowly,
     * but standing still still adds a fix every 10 s). A too-long stride overstates every gap and
     * pulls the match toward the longer branch or a turnaround. Over 30 m chords the same scatter
     * adds 2–5%, about what chords cut off a winding trail, so the two roughly cancel. What is left
     * of a stretch past its last whole block calibrates nothing.
     */
    fun calibrationBlocks(points: List<RecordingPoint>, trace: StepCountTrace): List<CalibrationBlock> {
        val calibrator = Calibrator(points, trace)
        for (index in 1 until points.size) {
            if (isCalibrationLeg(points[index - 1], points[index])) {
                calibrator.extend(index)
            } else {
                calibrator.close()
            }
        }
        return calibrator.blocks
    }

    private class Calibrator(private val points: List<RecordingPoint>, private val trace: StepCountTrace) {
        val blocks = ArrayList<CalibrationBlock>()
        private var anchor = -1
        private var blockStart = -1
        private var blockMeters = 0.0

        fun extend(index: Int) {
            if (anchor < 0) {
                anchor = index - 1
                blockStart = index - 1
            }
            val chord = RouteGeometry.distanceMeters(points[anchor].coordinate, points[index].coordinate)
            if (chord >= CALIBRATION_CHORD_METERS) {
                blockMeters += chord
                anchor = index
                closeBlockIfFull(index)
            }
        }

        fun close() {
            anchor = -1
            blockStart = -1
            blockMeters = 0.0
        }

        private fun closeBlockIfFull(index: Int) {
            val from = points[blockStart]
            val to = points[index]
            val counted = calibrationSteps(from, to, trace) ?: return
            if (counted >= MINIMUM_LEG_STEPS) {
                blocks.add(CalibrationBlock(from.timestampEpochMillis, to.timestampEpochMillis, blockMeters, counted))
                blockStart = index
                blockMeters = 0.0
            }
        }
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
