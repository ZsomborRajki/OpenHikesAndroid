package app.openhikes.core.model

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A stride, [meters] per step, and the [relativeError] a distance read from a count with it is
 * given (see [StrideCalibrator]). [steepestGrade] is the steepest of the stretches it was measured
 * on, rise over length; a gap steeper than that is ground the stride says nothing about
 * ([StepCountCredibility]).
 */
data class StrideCalibration(
    val meters: Double,
    val relativeError: Double = StrideCalibrator.MINIMUM_RELATIVE_ERROR,
    val steepestGrade: Double = StrideCalibrator.UNMEASURED_GRADE
)

/**
 * The stride each sparse leg of one recording is read with, from that recording alone.
 *
 * Android's step counter counts steps, not metres, and a stride length borrowed from elsewhere
 * would be a guess. So no stride is assumed: the recording's dense, on-foot, well-fixed stretches
 * the counter covered are cut into [CalibrationBlock]s of at least
 * [StepCountCredibility.MINIMUM_LEG_STEPS] steps, about as many as the shortest leg with evidence,
 * each the GPS length walked over the steps counted across it. A leg ([forLeg]) uses only the
 * blocks close to it in time ([CALIBRATION_WINDOW_MILLIS] either side: the same stretch of trail,
 * ground and legs) and close to its cadence ([PACE_TOLERANCE]: stride grows with pace, and a climb
 * is stepped slower and shorter than the flat). Too few of those, less than
 * [CALIBRATION_MINIMUM_STEPS] steps over [CALIBRATION_MINIMUM_METERS], and the leg has no stride
 * and no evidence. Nothing is carried from one recording to the next: neither a stride nor a
 * reading.
 *
 * ## The count's own error
 *
 * Even a credible count is not a measured distance. A stride changes with slope (shorter climbing
 * and on steep descents, by up to about a quarter), with ground and with pace, and a counter
 * misses or adds about 5% of steps. A gap is by its nature ground the calibration did not see:
 * under trees, in a gorge, often steeper. So the relative error r a leg's calibration states is
 * the counter's [COUNTER_ERROR], plus how far the stride of any of its blocks strays from their
 * common stride, plus [SCARCITY_ERROR] for a calibration of only the minimum, shrinking with the
 * square root of more. It is never below [MINIMUM_RELATIVE_ERROR]: 30% is the top of the 10–30%
 * error step distance is known to have, and a recording calibrated on one kind of ground cannot
 * show that the gap had the same. Above [MAXIMUM_RELATIVE_ERROR] a count says too little to tell
 * any two paths apart once it may be off by twice its error, so the leg has no stride.
 *
 * ## Pace, slope and rests
 *
 * A leg and a block are compared at the cadence they were walked at, not over their whole time:
 * [StepCountTrace.walkingMillisBetween] leaves out time between readings with too few steps to
 * be walking. A rest inside a gap would otherwise lower its cadence and pick the blocks of a slow,
 * short-strided climb, reading the gap short.
 *
 * Each block also keeps its grade, from the elevations at its ends, and a leg's calibration its
 * steepest. A gap's own grade is known only from its two ends, so a gap steeper than any stretch
 * its stride was measured on is refused ([StepCountCredibility.Verdict.STEEPER_THAN_CALIBRATION]):
 * that is the commonest reason a count is off by more than its stated error. A net grade can hide
 * a climb and a descent inside one gap, and GPS elevation is noisy, so this catches only a steady
 * climb or descent the calibration never saw; what it misses, the wide range evidence must clear
 * to overturn GPS alone still covers ([StepDistanceEvidence]).
 *
 * ## Length in chords
 *
 * A block's length is measured in chords of at least [CALIBRATION_CHORD_METERS], not fix to fix.
 * Kept fixes are about 5 m apart, and GPS scatter of a few metres adds length to every short leg:
 * with independent errors of σ per axis a leg of length L measures about √(L² + 4σ²), so 5 m legs
 * at σ = 2–3 m read 28–56% long (less in practice, as phone errors drift slowly, but standing still
 * still adds a fix every 10 s). A too-long stride overstates every gap and pulls the match toward
 * the longer branch or a turnaround. Over 30 m chords the same scatter adds 2–5%, about what chords
 * cut off a winding trail, so the two roughly cancel. What is left of a stretch past its last whole
 * block calibrates nothing.
 */
class StrideCalibrator(points: List<RecordingPoint>, private val trace: StepCountTrace) {
    /**
     * One block of a recording's calibration: [meters] walked on good fixes from
     * [startEpochMillis] to [endEpochMillis] while the counter counted [steps].
     */
    internal data class CalibrationBlock(
        val startEpochMillis: Long,
        val endEpochMillis: Long,
        val meters: Double,
        val steps: Double,
        val walkingMillis: Long = endEpochMillis - startEpochMillis,
        val grade: Double? = null
    ) {
        val strideMeters: Double get() = meters / steps

        /** Steps per second of walking across the block. */
        val cadence: Double get() = steps * TrailMatcher.MILLIS_PER_SECOND / walkingMillis
    }

    internal val blocks: List<CalibrationBlock> = BlockCutter(points, trace).cut()

    /**
     * The stride for the leg from [from] to [to]: from the blocks within
     * [CALIBRATION_WINDOW_MILLIS] of it whose walking cadence is within [PACE_TOLERANCE] of the
     * leg's own, or `null` when those are too few, their stride is not a human one, they stray too
     * much to say anything, or the counter does not cover the leg.
     */
    fun forLeg(from: RecordingPoint, to: RecordingPoint): StrideCalibration? {
        val millis = trace.walkingMillisBetween(from.timestampEpochMillis, to.timestampEpochMillis)
        val span = trace.stepsBetween(from.timestampEpochMillis, to.timestampEpochMillis)
        if (span == null || millis == null || millis <= 0L) return null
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

    /** Cuts a recording's calibration stretches into blocks; see the class header. */
    private class BlockCutter(private val points: List<RecordingPoint>, private val trace: StepCountTrace) {
        private val blocks = ArrayList<CalibrationBlock>()
        private var anchor = -1
        private var blockStart = -1
        private var blockMeters = 0.0

        fun cut(): List<CalibrationBlock> {
            for (index in 1 until points.size) {
                if (isCalibrationLeg(points[index - 1], points[index])) extend(index) else close()
            }
            return blocks
        }

        /**
         * Adds the leg ending at [index] to the block under way. A block only starts on a leg one
         * run of the counter covers, and starts over when its run ends: a first reading a moment
         * after the stretch's first fix, a counter reset or a recovery mid-stretch costs a leg of
         * calibration, not the rest of the stretch.
         */
        private fun extend(index: Int) {
            if (anchor >= 0 && !isCounted(blockStart, index)) close()
            if (anchor < 0) {
                if (!isCounted(index - 1, index)) return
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

        private fun close() {
            anchor = -1
            blockStart = -1
            blockMeters = 0.0
        }

        private fun closeBlockIfFull(index: Int) {
            val from = points[blockStart]
            val to = points[index]
            val counted = calibrationSteps(from, to) ?: return
            if (counted >= StepCountCredibility.MINIMUM_LEG_STEPS) {
                val rise = from.elevationMeters?.let { start -> to.elevationMeters?.let { abs(it - start) } }
                blocks += CalibrationBlock(
                    startEpochMillis = from.timestampEpochMillis,
                    endEpochMillis = to.timestampEpochMillis,
                    meters = blockMeters,
                    steps = counted,
                    walkingMillis = trace.walkingMillisBetween(from.timestampEpochMillis, to.timestampEpochMillis)
                        ?: (to.timestampEpochMillis - from.timestampEpochMillis),
                    grade = rise?.let { it / blockMeters }
                )
                blockStart = index
                blockMeters = 0.0
            }
        }

        /** Whether one run of the counter covers the points at [from] and [to]. */
        private fun isCounted(from: Int, to: Int): Boolean =
            trace.stepsBetween(points[from].timestampEpochMillis, points[to].timestampEpochMillis) != null

        private fun calibrationSteps(from: RecordingPoint, to: RecordingPoint): Double? {
            val span = trace.stepsBetween(from.timestampEpochMillis, to.timestampEpochMillis) ?: return null
            val seconds = (to.timestampEpochMillis - from.timestampEpochMillis) / TrailMatcher.MILLIS_PER_SECOND
            val cadence = span.midpoint / seconds
            val walking = StepCountCredibility.MINIMUM_WALKING_CADENCE..StepCountCredibility.MAXIMUM_CADENCE
            return span.midpoint.takeIf { StepCountCredibility.isSure(span) && cadence in walking }
        }
    }

    companion object {
        const val CALIBRATION_MAXIMUM_ACCURACY_METERS = 25.0
        const val CALIBRATION_MINIMUM_STEPS = 300.0
        const val CALIBRATION_MINIMUM_METERS = 200.0
        const val CALIBRATION_CHORD_METERS = 30.0
        const val MINIMUM_STRIDE_METERS = 0.35
        const val MAXIMUM_STRIDE_METERS = 1.1

        /** The steepest grade of a calibration none of whose blocks has elevations: flat ground. */
        const val UNMEASURED_GRADE = 0.0

        /** Share of steps a phone's counter misses or adds. */
        const val COUNTER_ERROR = 0.05

        /** Least relative error a count's distance is ever given; see the class header. */
        const val MINIMUM_RELATIVE_ERROR = 0.3

        /**
         * Largest relative error that still says anything; a calibration above it gives no stride.
         * At twice it, the wide range evidence that overturns GPS must clear
         * ([StepDistanceEvidence.OVERTURN_ERROR_FACTOR]) already runs from d / 1.8 to 5 d.
         */
        const val MAXIMUM_RELATIVE_ERROR = 0.4

        /** How far before a leg's start, or after its end, a block may lie and still calibrate it. */
        const val CALIBRATION_WINDOW_MILLIS = 30 * 60_000L

        /** How far a block's cadence may differ from the leg's, as a share of the leg's, to calibrate it. */
        const val PACE_TOLERANCE = 0.25

        /**
         * Error added for a calibration of only [CALIBRATION_MINIMUM_STEPS] steps, shrinking with the
         * square root of more: a few blocks say less about a stride than many, however alike they are.
         */
        const val SCARCITY_ERROR = 0.05

        /**
         * The stride [blocks] give together, with the relative error its distances get: their GPS
         * length over their steps; `null` when they are too few, the result is not a human stride,
         * or their strides stray too much from it to say anything. See the class header.
         */
        internal fun calibrationOf(blocks: List<CalibrationBlock>): StrideCalibration? {
            val steps = blocks.sumOf { it.steps }
            val meters = blocks.sumOf { it.meters }
            if (steps < CALIBRATION_MINIMUM_STEPS || meters < CALIBRATION_MINIMUM_METERS) return null
            val stride = meters / steps
            val stray = blocks.maxOf { abs(it.strideMeters - stride) } / stride
            val scarcity = SCARCITY_ERROR * sqrt(CALIBRATION_MINIMUM_STEPS / steps)
            val error = maxOf(MINIMUM_RELATIVE_ERROR, COUNTER_ERROR + stray + scarcity)
            val steepest = blocks.mapNotNull { it.grade }.maxOrNull() ?: UNMEASURED_GRADE
            return StrideCalibration(stride, error, steepest).takeIf {
                stride in MINIMUM_STRIDE_METERS..MAXIMUM_STRIDE_METERS && error <= MAXIMUM_RELATIVE_ERROR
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
    }
}
