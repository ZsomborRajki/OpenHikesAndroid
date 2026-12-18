package app.openhikes.core.model

import app.openhikes.core.model.StepDistanceEvidence.Verdict
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StepDistanceEvidenceTest {
    private val t0 = 1_780_000_000_000L
    private val legSeconds = 10L
    private val legDegrees = 0.00012
    private val denseLegs = 25
    private val stepsPerDenseLeg = 18L

    /** 25 dense 10 s legs north (about 333 m), then one sparse 130 s leg 178 m further north. */
    private fun walk(sparseSeconds: Long = 130L, sparseDegrees: Double = 0.0016, lastFlags: Int = 0) = buildList {
        for (index in 0..denseLegs) {
            add(point(lat = 47.715 + index * legDegrees, millis = t0 + index * legSeconds * 1_000))
        }
        val last = last()
        add(
            point(
                lat = last.latitude + sparseDegrees,
                millis = last.timestampEpochMillis + sparseSeconds * 1_000,
                flags = lastFlags
            )
        )
    }

    private fun point(lat: Double, millis: Long, flags: Int = 0) = RecordingPoint(
        latitude = lat,
        longitude = 12.8317,
        timestampEpochMillis = millis,
        horizontalAccuracyMeters = 5.0,
        flags = flags
    )

    /** Readings every 10 s through the dense walk, then [sparseSteps] spread over the sparse leg. */
    private fun trace(points: List<RecordingPoint>, sparseSteps: Long, readingMillis: Long = 10_000L): StepCountTrace {
        val log = StepCountLog()
        val run = log.begin(t0)
        var count = 5_000L
        for (index in 0..denseLegs) {
            log.add(run, StepCountSample(t0 + index * legSeconds * 1_000, count))
            if (index < denseLegs) count += stepsPerDenseLeg
        }
        val sparseStart = points[denseLegs].timestampEpochMillis
        val sparseEnd = points.last().timestampEpochMillis
        var t = sparseStart + readingMillis
        while (t < sparseEnd) {
            log.add(run, StepCountSample(t, count + sparseSteps * (t - sparseStart) / (sparseEnd - sparseStart)))
            t += readingMillis
        }
        log.add(run, StepCountSample(sparseEnd, count + sparseSteps))
        return log.snapshot(sparseEnd)
    }

    private val sparseLeg get() = denseLegs + 1

    @Test
    fun strideComesFromThisRecordingsDenseLegs() {
        val points = walk()
        val stride = StepDistanceEvidence.strideMeters(points, trace(points, sparseSteps = 300))!!

        val denseMeters = RouteGeometry.distanceMeters(points.first().coordinate, points[denseLegs].coordinate)
        assertThat(stride).isWithin(0.01).of(denseMeters / (denseLegs * stepsPerDenseLeg))
    }

    @Test
    fun gpsScatterBetweenCloseFixesDoesNotStretchTheStride() {
        // 120 fixes 5 m apart due north, each thrown 3 m east or west of the path: fix to fix the
        // walk measures 56% too long. 7 steps per 4 s leg: a true stride of 5 / 7 m.
        val eastDegrees = 3.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(47.715)))
        val points = (0..120).map { index ->
            RecordingPoint(
                latitude = 47.715 + index * 5.0 / 111_195.0,
                longitude = 12.8317 + if (index % 2 == 0) eastDegrees else -eastDegrees,
                timestampEpochMillis = t0 + index * 4_000L,
                horizontalAccuracyMeters = 5.0
            )
        }
        val log = StepCountLog()
        val run = log.begin(t0)
        points.forEachIndexed { index, point -> log.add(run, StepCountSample(point.timestampEpochMillis, 7L * index)) }

        val stride = StepDistanceEvidence.strideMeters(points, log.snapshot(points.last().timestampEpochMillis))!!

        assertThat(stride).isWithin(0.03 * 5.0 / 7.0).of(5.0 / 7.0)
    }

    /** A trace of the dense walk taking [stepsPerLeg] steps over each of its legs in turn. */
    private fun unevenTrace(points: List<RecordingPoint>, stepsPerLeg: (Int) -> Long): StepCountTrace {
        val log = StepCountLog()
        val run = log.begin(t0)
        var count = 5_000L
        for (index in 0..denseLegs) {
            if (index > 0) count += stepsPerLeg(index - 1)
            log.add(run, StepCountSample(points[index].timestampEpochMillis, count))
        }
        return log.snapshot(points[denseLegs].timestampEpochMillis)
    }

    @Test
    fun aSteadyStrideGetsTheFloorOfThirtyPercent() {
        val points = walk()

        val calibration = StepDistanceEvidence.calibration(points, trace(points, sparseSteps = 300))!!

        assertThat(calibration.relativeError).isEqualTo(StepDistanceEvidence.MINIMUM_RELATIVE_ERROR)
    }

    @Test
    fun aStrideThatStraysAlongTheWalkWidensTheError() {
        // Long strides on the flat first half, short ones climbing the second: 0.95 m, then 0.51 m.
        val points = walk()
        val calibration = StepDistanceEvidence.calibration(points, unevenTrace(points) { if (it < 13) 14L else 26L })!!

        assertThat(calibration.relativeError).isGreaterThan(StepDistanceEvidence.MINIMUM_RELATIVE_ERROR)
        assertThat(calibration.relativeError).isAtMost(StepDistanceEvidence.MAXIMUM_RELATIVE_ERROR)
        val evidence = StepDistanceEvidence.evidence(StepCountSpan(300, 300), calibration)
        assertThat(evidence.maximumMeters / evidence.minimumMeters)
            .isGreaterThan(
                (1 + StepDistanceEvidence.MINIMUM_RELATIVE_ERROR) / (1 - StepDistanceEvidence.MINIMUM_RELATIVE_ERROR)
            )
    }

    @Test
    fun aStrideTooErraticToSayAnythingGivesNoEvidence() {
        // 1.1 m strides, then 0.44 m ones: no single stride describes this walk.
        val points = walk()
        val trace = unevenTrace(points) { if (it < 13) 12L else 30L }

        assertThat(StepDistanceEvidence.calibration(points, trace)).isNull()
    }

    @Test
    fun aCountOnlyBoundedBetweenReadingsWidensTheRange() {
        val calibration = StepDistanceEvidence.StrideCalibration(0.74)

        val evidence = StepDistanceEvidence.evidence(StepCountSpan(290, 310), calibration)

        assertThat(evidence.distanceMeters).isWithin(1e-9).of(300 * 0.74)
        assertThat(evidence.minimumMeters).isWithin(1e-9).of(290 * 0.74 / 1.3)
        assertThat(evidence.maximumMeters).isWithin(1e-9).of(310 * 0.74 / 0.7)
    }

    @Test
    fun aPointCarriedFromATrailWalkNeverGetsACount() {
        val points = walk(lastFlags = RecordingPointFlags.CARRIED)
        val trace = trace(points, sparseSteps = 340)

        val assessment = StepDistanceEvidence.assess(
            points[denseLegs],
            points.last(),
            trace,
            StepDistanceEvidence.calibration(points, trace)
        )

        assertThat(assessment.verdict).isEqualTo(Verdict.NOT_COVERED)
        assertThat(StepDistanceEvidence.gapDistances(points, trace, listOf(sparseLeg))).isEmpty()
    }

    @Test
    fun aCredibleCountBecomesTheLegDistance() {
        // 260 steps over 130 s: two a second, near the dense walk's 1.8.
        val points = walk()
        val trace = trace(points, sparseSteps = 260)
        val stride = StepDistanceEvidence.strideMeters(points, trace)!!

        val distances = StepDistanceEvidence.gapDistances(points, trace, listOf(sparseLeg))

        assertThat(distances.keys).containsExactly(sparseLeg)
        val evidence = distances.getValue(sparseLeg)
        assertThat(evidence.distanceMeters).isWithin(0.5).of(260 * stride)
        // A steady calibration walk is given the floor: the count may read 30% high or low.
        assertThat(evidence.minimumMeters).isWithin(0.5).of(260 * stride / 1.3)
        assertThat(evidence.maximumMeters).isWithin(0.5).of(260 * stride / 0.7)
    }

    /**
     * A climb stepped at 1.2 a second with 0.55 m strides, then the flat at 1.8 with 0.74 m ones,
     * then a gap: the leg takes the stride walked at its own pace, never the two mixed.
     */
    @Test
    fun aLegTakesTheStrideWalkedAtItsOwnPace() {
        val climb = (0..40).map { point(lat = 47.700 + it * 6.6 / METERS_PER_DEGREE, millis = t0 + it * 10_000L) }
        val walked = climb + (1..40).map {
            point(lat = climb.last().latitude + it * 13.3 / METERS_PER_DEGREE, millis = t0 + (40 + it) * 10_000L)
        }
        val readings = walked.mapIndexed { index, point ->
            point.timestampEpochMillis to 5_000L + 12L * minOf(index, 40) + 18L * maxOf(0, index - 40)
        }
        val end = walked.last()

        fun strideForGap(seconds: Long, steps: Long): Double? {
            val to = point(lat = end.latitude + 0.0015, millis = end.timestampEpochMillis + seconds * 1_000)
            val trace = stepTrace(readings + (to.timestampEpochMillis to readings.last().second + steps))
            val blocks = StepDistanceEvidence.calibrationBlocks(walked + to, trace)
            return StepDistanceEvidence.calibrationFor(blocks, end, to, trace)?.meters
        }

        assertThat(strideForGap(seconds = 130, steps = 234)).isWithin(0.02).of(13.3 / 18)
        assertThat(strideForGap(seconds = 200, steps = 240)).isWithin(0.02).of(6.6 / 12)
        assertThat(StepDistanceEvidence.strideMeters(walked, stepTrace(readings)))
            .isWithin(0.03)
            .of((40 * 13.3 + 40 * 6.6) / (40 * 18 + 40 * 12))
    }

    @Test
    fun aLegAtAPaceNoCalibrationWalkedHasNoStride() {
        // The dense walk was stepped at 1.8 a second; 390 steps in 130 s is 3 a second.
        val points = walk()

        assertThat(assess(points, trace(points, sparseSteps = 390)).verdict).isEqualTo(Verdict.NO_STRIDE)
    }

    @Test
    fun calibrationHoursAwayFromTheLegIsNotUsed() {
        // The dense walk, two hours without a fix, then a 130 s leg stepped at the walk's pace.
        val dense = walk().take(denseLegs + 1)
        val gapStart = point(lat = dense.last().latitude + 0.002, millis = dense.last().timestampEpochMillis + HOURS_2)
        val gapEnd = point(lat = gapStart.latitude + 0.0016, millis = gapStart.timestampEpochMillis + 130_000)
        val points = dense + gapStart + gapEnd
        val readings = dense.mapIndexed { index, point ->
            point.timestampEpochMillis to 5_000L + index * stepsPerDenseLeg
        }
        val last = readings.last().second
        val trace = stepTrace(
            readings + (gapStart.timestampEpochMillis to last + 10) + (gapEnd.timestampEpochMillis to last + 250)
        )
        val blocks = StepDistanceEvidence.calibrationBlocks(points, trace)

        assertThat(blocks).isNotEmpty()
        assertThat(StepDistanceEvidence.calibrationFor(blocks, gapStart, gapEnd, trace)).isNull()
        assertThat(StepDistanceEvidence.gapDistances(points, trace, listOf(points.lastIndex))).isEmpty()
    }

    @Test
    fun littleCalibrationWidensTheErrorMoreThanMuch() {
        // Blocks of 100 steps alternating 0.55 m and 0.95 m strides: 0.75 m on average.
        fun blocks(count: Int) = (0 until count).map { index ->
            StepDistanceEvidence.CalibrationBlock(
                startEpochMillis = t0 + index * 60_000L,
                endEpochMillis = t0 + (index + 1) * 60_000L,
                meters = if (index % 2 == 0) 55.0 else 95.0,
                steps = 100.0
            )
        }

        val scarce = StepDistanceEvidence.calibrationOf(blocks(4))!!
        val ample = StepDistanceEvidence.calibrationOf(blocks(16))!!

        assertThat(scarce.meters).isWithin(1e-9).of(0.75)
        assertThat(ample.meters).isWithin(1e-9).of(0.75)
        assertThat(ample.relativeError).isGreaterThan(StepDistanceEvidence.MINIMUM_RELATIVE_ERROR)
        assertThat(scarce.relativeError).isGreaterThan(ample.relativeError)
        assertThat(StepDistanceEvidence.calibrationOf(blocks(2))).isNull()
    }

    /** One run of the counter through [readings], each a time and the cumulative count then. */
    private fun stepTrace(readings: List<Pair<Long, Long>>): StepCountTrace {
        val log = StepCountLog()
        val run = log.begin(readings.first().first)
        readings.forEach { (millis, count) -> log.add(run, StepCountSample(millis, count)) }
        return log.snapshot(readings.last().first)
    }

    @Test
    fun aFewStepsOnTheSpotNearADeadEndAreNoEvidence() {
        // Two fixes 200 s apart a few metres from each other, 20 steps between them.
        val points = walk(sparseSeconds = 200, sparseDegrees = 0.00004)
        val trace = trace(points, sparseSteps = 20)

        assertThat(assess(points, trace).verdict).isEqualTo(Verdict.TOO_FEW_STEPS)
        assertThat(StepDistanceEvidence.gapDistances(points, trace, listOf(sparseLeg))).isEmpty()
    }

    @Test
    fun pacingAroundBelowAWalkingCadenceIsNoEvidence() {
        val points = walk(sparseSeconds = 200, sparseDegrees = 0.00004)

        assertThat(assess(points, trace(points, sparseSteps = 150)).verdict).isEqualTo(Verdict.TOO_FEW_STEPS)
    }

    @Test
    fun tooFewStepsForHowFarTheFixesMovedIsACarOrAPhoneInABag() {
        // 1.2 km in 130 s with a walking count: the steps cannot have covered it.
        val points = walk(sparseDegrees = 0.0108)

        assertThat(assess(points, trace(points, sparseSteps = 200)).verdict)
            .isEqualTo(Verdict.TOO_SHORT_FOR_FIXES)
    }

    @Test
    fun aCadenceNoHikerCanStepIsNoEvidence() {
        val points = walk()

        assertThat(assess(points, trace(points, sparseSteps = 600)).verdict).isEqualTo(Verdict.TOO_FAST)
    }

    @Test
    fun aDistanceFasterThanAHikerWalksIsNoEvidence() {
        // 440 steps in 130 s is a brisk cadence, but at this recording's long stride it is a run.
        val points = walk()
        val trace = trace(points, sparseSteps = 440)
        val longStride = StepDistanceEvidence.StrideCalibration(StepDistanceEvidence.MAXIMUM_STRIDE_METERS)

        val assessment = StepDistanceEvidence.assess(points[denseLegs], points[sparseLeg], trace, longStride)

        assertThat(assessment.verdict).isEqualTo(Verdict.TOO_FAST)
    }

    @Test
    fun countsBetweenSparseReadingsAreTooUnsure() {
        // Readings lost around the leg's end: only one reading 120 s before it and one after.
        val points = walk()
        val log = StepCountLog()
        val run = log.begin(t0)
        log.add(run, StepCountSample(t0, 5_000))
        log.add(run, StepCountSample(points[denseLegs].timestampEpochMillis, 5_450))
        log.add(run, StepCountSample(points[denseLegs].timestampEpochMillis + 10_000, 5_468))
        log.add(run, StepCountSample(points.last().timestampEpochMillis + 120_000, 6_000))
        val trace = log.snapshot(points.last().timestampEpochMillis + 120_000)

        val assessment = StepDistanceEvidence.assess(
            points[denseLegs],
            points[sparseLeg],
            trace,
            StepDistanceEvidence.StrideCalibration(0.74)
        )

        assertThat(assessment.verdict).isEqualTo(Verdict.UNSURE_COUNT)
    }

    @Test
    fun aCounterResetOrRebootInsideTheLegIsNotCovered() {
        val points = walk()
        val log = StepCountLog()
        val run = log.begin(t0)
        for (index in 0..denseLegs) log.add(run, StepCountSample(t0 + index * 10_000L, 5_000L + index * 18))
        log.add(run, StepCountSample(points[denseLegs].timestampEpochMillis + 60_000, 12))
        log.add(run, StepCountSample(points.last().timestampEpochMillis, 140))
        val trace = log.snapshot(points.last().timestampEpochMillis)

        assertThat(assess(points, trace).verdict).isEqualTo(Verdict.NOT_COVERED)
    }

    @Test
    fun withoutDenseLegsToCalibrateThereIsNoStrideAndNoEvidence() {
        val points = listOf(point(47.715, t0), point(47.7166, t0 + 130_000))
        val log = StepCountLog()
        val run = log.begin(t0)
        log.add(run, StepCountSample(t0, 0))
        log.add(run, StepCountSample(t0 + 130_000, 300))
        val trace = log.snapshot(t0 + 130_000)

        assertThat(StepDistanceEvidence.strideMeters(points, trace)).isNull()
        assertThat(StepDistanceEvidence.assess(points[0], points[1], trace, null).verdict).isEqualTo(Verdict.NO_STRIDE)
        assertThat(StepDistanceEvidence.gapDistances(points, trace, listOf(1))).isEmpty()
    }

    @Test
    fun aStrideNoHumanTakesIsRejected() {
        // The dense walk moved 333 m on 300 steps: 1.11 m a step is longer than any hiking stride.
        val points = walk()
        val log = StepCountLog()
        val run = log.begin(t0)
        for (index in 0..denseLegs) log.add(run, StepCountSample(t0 + index * 10_000L, 5_000L + index * 12))

        assertThat(StepDistanceEvidence.strideMeters(points, log.snapshot(points.last().timestampEpochMillis)))
            .isNull()
    }

    @Test
    fun aLegMarkedNotOnFootIsNoEvidence() {
        val points = walk(lastFlags = RecordingPointFlags.NON_PEDESTRIAN)

        assertThat(assess(points, trace(points, sparseSteps = 340)).verdict).isEqualTo(Verdict.NOT_ON_FOOT)
    }

    @Test
    fun anEmptyTraceGivesNothing() {
        val points = walk()

        assertThat(StepDistanceEvidence.gapDistances(points, StepCountLog().snapshot(t0), listOf(sparseLeg)))
            .isEmpty()
    }

    private fun assess(points: List<RecordingPoint>, trace: StepCountTrace): StepDistanceEvidence.Assessment {
        val from = points[denseLegs]
        val to = points[sparseLeg]
        val blocks = StepDistanceEvidence.calibrationBlocks(points, trace)
        val calibration = StepDistanceEvidence.calibrationFor(blocks, from, to, trace)
        return StepDistanceEvidence.assess(from, to, trace, calibration)
    }

    private companion object {
        const val METERS_PER_DEGREE = 111_195.0
        const val HOURS_2 = 7_200_000L
    }
}
