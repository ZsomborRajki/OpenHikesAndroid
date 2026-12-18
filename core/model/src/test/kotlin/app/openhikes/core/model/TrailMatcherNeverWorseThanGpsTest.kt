package app.openhikes.core.model

import app.openhikes.core.model.GapEvidenceFixtures.Branch
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.roundToLong
import org.junit.Test

/**
 * A step count wrong by more than the error it states never leaves a save worse off than GPS
 * alone, and a count that cannot rule GPS alone out leaves its save exactly as GPS alone makes it.
 *
 * The stated error is an estimate, and the errors that push a count past it are the ordinary ones:
 * a gap steeper than the stretches its stride was measured on, or a rest inside it. So for every
 * count wrong by up to twice its stated error, either way, the saved leg is the branch GPS alone
 * would have saved, or the branch walked, or left for review; never a confident branch nobody
 * walked where GPS alone would have drawn the right one or asked. And whatever the count, where
 * GPS alone settles the leg on a path inside the count's wide range, the save is GPS alone's to
 * the last point: evidence may settle a leg GPS alone leaves open, or overturn a path it rules
 * out, and nothing else. Across forks 2% to 150% apart and past dead-end spurs, at every stated
 * error a calibration can give. Three ways across one gap, forks in a row and a gap beside a pause
 * are in [TrailMatcherNeverWorseThanGpsNetworkTest].
 */
class TrailMatcherNeverWorseThanGpsTest {
    private fun evidence(walkedMeters: Double, relativeError: Double, countError: Double): GapDistanceEvidence {
        val steps = (walkedMeters / STRIDE_METERS * (1 + countError)).roundToLong()
        return StepDistanceEvidence.evidence(
            StepCountSpan(steps, steps),
            StrideCalibration(STRIDE_METERS, relativeError)
        )
    }

    /** Counts off by up to twice [relativeError] either way, in eighths of it. */
    private fun errorsUpToTwice(relativeError: Double): List<Double> = (-16..16).map { it * relativeError / 8 }

    private fun TrailMatchResult.isSettled(): Boolean = ambiguousLegCount == 0 && legs.first().isBridged

    /**
     * That [result] is [gpsAlone] to the last point wherever GPS alone settled the gap on a path
     * inside [evidence]'s wide range: the count could not rule GPS out, so it changes nothing.
     */
    private fun assertKeepsGpsAlonesSave(
        gpsAlone: TrailMatchResult,
        evidence: GapDistanceEvidence,
        result: TrailMatchResult,
        case: String
    ) {
        if (!gpsAlone.isSettled()) return
        val gpsMeters = RouteGeometry.lengthMeters(gpsAlone.legs.first().defaultPoints.map { it.coordinate })
        if (gpsMeters in evidence.wideMinimumMeters..evidence.wideMaximumMeters) {
            assertWithMessage("$case: GPS alone's path of $gpsMeters m is inside the wide range")
                .that(GapEvidenceFixtures.fingerprint(result))
                .isEqualTo(GapEvidenceFixtures.fingerprint(gpsAlone))
        }
    }

    private fun TrailMatchResult.passesNear(coordinate: GeoCoordinate): Boolean =
        points.any { RouteGeometry.distanceMeters(it.coordinate, coordinate) < 1.0 }

    private fun GapEvidenceFixtures.Fork.drew(result: TrailMatchResult): Branch? = when {
        !result.isSettled() -> null
        result.passesNear(westMid) && !result.passesNear(eastMid) -> Branch.WEST
        result.passesNear(eastMid) && !result.passesNear(westMid) -> Branch.EAST
        else -> error("a settled leg drew neither branch, or both")
    }

    @Test
    fun aCountWrongByUpToTwiceItsStatedErrorNeverSettlesAForkWorseThanGpsAlone() {
        for (fraction in BRANCH_DIFFERENCES) {
            for (walked in Branch.entries) {
                val fork = GapEvidenceFixtures.fork(SHORTER_METERS, SHORTER_METERS * (1 + fraction), walked)
                val gpsAloneResult = TrailMatcher.match(fork.points, fork.graph)
                val gpsAlone = fork.drew(gpsAloneResult)
                for (relativeError in RELATIVE_ERRORS) {
                    for (countError in errorsUpToTwice(relativeError)) {
                        val evidence = evidence(fork.walkedMeters, relativeError, countError)
                        val result = TrailMatcher.match(fork.points, fork.graph, mapOf(1 to evidence))
                        val drawn = fork.drew(result)
                        val case = "branches ${(fraction * 100).toInt()}% apart, walked $walked, " +
                            "GPS alone drew $gpsAlone, stated error $relativeError, count off $countError"
                        assertWithMessage(case).that(drawn == null || drawn == walked || drawn == gpsAlone).isTrue()
                        assertKeepsGpsAlonesSave(gpsAloneResult, evidence, result, case)
                    }
                }
            }
        }
    }

    private enum class SpurWalk { UP_THE_SPUR, STRAIGHT_ON, ELSEWHERE }

    private fun GapEvidenceFixtures.Spur.drew(result: TrailMatchResult): SpurWalk? = when {
        !result.isSettled() -> null
        result.passesNear(spurEnd) -> SpurWalk.UP_THE_SPUR
        result.points.maxOf { GapEvidenceFixtures.eastOfTrail(it.coordinate) } < DRAWN_TOLERANCE_METERS &&
            result.points.minOf { it.latitude } >= start.latitude - GapEvidenceFixtures.north(DRAWN_TOLERANCE_METERS) &&
            result.points.maxOf {
                it.latitude
            } <= junction.latitude + GapEvidenceFixtures.north(SPUR_LEG_PAST_JUNCTION) ->
            SpurWalk.STRAIGHT_ON
        else -> SpurWalk.ELSEWHERE
    }

    @Test
    fun aCountWrongByUpToTwiceItsStatedErrorNeverDrawsASpurWalkWorseThanGpsAlone() {
        for (spurMeters in SPURS) {
            for (walkedTheSpur in listOf(false, true)) {
                val spur = GapEvidenceFixtures.spur(spurMeters, walkedTheSpur)
                val walked = if (walkedTheSpur) SpurWalk.UP_THE_SPUR else SpurWalk.STRAIGHT_ON
                val gpsAloneResult = TrailMatcher.match(spur.points, spur.graph)
                val gpsAlone = spur.drew(gpsAloneResult)
                for (relativeError in RELATIVE_ERRORS) {
                    for (countError in errorsUpToTwice(relativeError)) {
                        val evidence = evidence(spur.walkedMeters, relativeError, countError)
                        val result = TrailMatcher.match(spur.points, spur.graph, mapOf(1 to evidence))
                        val drawn = spur.drew(result)
                        val case = "spur $spurMeters m, walked $walked, GPS alone drew $gpsAlone, " +
                            "stated error $relativeError, count off $countError"
                        assertWithMessage(case).that(drawn == null || drawn == walked || drawn == gpsAlone).isTrue()
                        assertKeepsGpsAlonesSave(gpsAloneResult, evidence, result, case)
                    }
                }
            }
        }
    }

    private companion object {
        const val STRIDE_METERS = 0.74
        const val SHORTER_METERS = 230.0
        const val DRAWN_TOLERANCE_METERS = 5.0

        /** The spur fixture's first leg ends 3 m past the junction, the next fix 16 m past it. */
        const val SPUR_LEG_PAST_JUNCTION = 20.0
        val RELATIVE_ERRORS =
            listOf(StrideCalibrator.MINIMUM_RELATIVE_ERROR, 0.35, StrideCalibrator.MAXIMUM_RELATIVE_ERROR)
        val BRANCH_DIFFERENCES = listOf(0.02, 0.05, 0.15, 0.25, 0.4, 0.6, 1.0, 1.5)
        val SPURS = listOf(10.0, 25.0, 100.0, 200.0)
    }
}
