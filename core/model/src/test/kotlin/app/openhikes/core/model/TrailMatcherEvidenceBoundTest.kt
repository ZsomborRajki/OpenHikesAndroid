package app.openhikes.core.model

import app.openhikes.core.model.GapEvidenceFixtures.Branch
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.roundToLong
import org.junit.Test

/**
 * Step counts wrong by as much as the error their own calibration states, through the matcher.
 *
 * A recording's calibration gives its counts a relative error r, from the 30% floor up to the 40%
 * past which a count is no evidence at all ([StrideCalibrator]). Whatever r, a count off by all of
 * it either way, or by half, never settles a branch the hiker did not walk that GPS alone would
 * not, nor draws a walk to a dead end and back nobody made: across forks whose branches are 2, 5,
 * 15 and 40% apart, and past spurs whose walk there and back is shorter than the count's error in
 * metres and longer. A fork GPS alone leaves open, which the count cannot settle either, stays for
 * the hiker to review with the walked branch among the choices.
 *
 * A count must still correct what it honestly can, or reading it does nothing. GPS alone settles
 * branches 25% apart or more on the shorter one, whichever was walked; at the floor, with the
 * count within 10% (good counters on even ground), a count corrects that save for a hiker who
 * walked the longer branch always at 86% apart or more, at least a fifth of the time at 60%, and
 * never at 40% or closer, since overturning GPS alone needs GPS's branch ruled out even at twice
 * the stated error ([TrailMatcherNeverWorseThanGpsTest]). A save GPS alone gets right is never
 * changed.
 */
class TrailMatcherEvidenceBoundTest {
    /** The range a count [countError] off the steps that cover [walkedMeters] gives at [relativeError]. */
    private fun evidence(walkedMeters: Double, relativeError: Double, countError: Double): GapDistanceEvidence {
        val steps = (walkedMeters / STRIDE_METERS * (1 + countError)).roundToLong()
        return StepDistanceEvidence.evidence(
            StepCountSpan(steps, steps),
            StrideCalibration(STRIDE_METERS, relativeError)
        )
    }

    private fun TrailMatchResult.isSettled(): Boolean = ambiguousLegCount == 0 && legs.first().isBridged

    private fun TrailMatchResult.passesNear(coordinate: GeoCoordinate): Boolean =
        points.any { RouteGeometry.distanceMeters(it.coordinate, coordinate) < 1.0 }

    private fun GapEvidenceFixtures.Fork.match(relativeError: Double, countError: Double): TrailMatchResult =
        TrailMatcher.match(points, graph, mapOf(1 to evidence(walkedMeters, relativeError, countError)))

    /** The branch a settled match drew, or `null` when the leg was left for review. */
    private fun GapEvidenceFixtures.Fork.drew(result: TrailMatchResult): Branch? = when {
        !result.isSettled() -> null
        result.passesNear(westMid) && !result.passesNear(eastMid) -> Branch.WEST
        result.passesNear(eastMid) && !result.passesNear(westMid) -> Branch.EAST
        else -> error("a settled leg drew neither branch, or both")
    }

    @Test
    fun aCountWrongByItsWholeStatedErrorNeverSettlesTheBranchNotWalked() {
        for (relativeError in RELATIVE_ERRORS) {
            for (fraction in BRANCH_DIFFERENCES) {
                for (walked in Branch.entries) {
                    val fork = GapEvidenceFixtures.fork(SHORTER_METERS, SHORTER_METERS * (1 + fraction), walked)
                    val gpsAlone = fork.drew(TrailMatcher.match(fork.points, fork.graph))
                    for (countError in boundErrors(relativeError)) {
                        val case = "error ±$relativeError, branches ${(fraction * 100).toInt()}% apart, " +
                            "walked $walked, count off $countError"
                        assertSettledRightOrKeptForReview(fork, gpsAlone, fork.match(relativeError, countError), case)
                    }
                }
            }
        }
    }

    /**
     * Settled to the branch walked or to [gpsAlone]'s, or left for review with the walked branch
     * among the hiker's choices.
     */
    private fun assertSettledRightOrKeptForReview(
        fork: GapEvidenceFixtures.Fork,
        gpsAlone: Branch?,
        result: TrailMatchResult,
        case: String
    ) {
        val drawn = fork.drew(result)
        if (drawn != null) {
            assertWithMessage(case).that(drawn == fork.walked || drawn == gpsAlone).isTrue()
            return
        }
        assertWithMessage(case).that(result.ambiguousLegCount).isEqualTo(1)
        val walkedMid = if (fork.walked == Branch.WEST) fork.westMid else fork.eastMid
        val choices = result.ambiguities.single().alternatives
        assertWithMessage(case)
            .that(choices.any { choice -> choice.points.any { it.coordinate.isNear(walkedMid) } })
            .isTrue()
    }

    private fun GeoCoordinate.isNear(other: GeoCoordinate): Boolean = RouteGeometry.distanceMeters(this, other) < 1.0

    /**
     * Past a spur, a walk straight on is never drawn up it and back, and a walk up it is never
     * settled at another dead end. The spurs are 10 and 25 m, whose walk there and back is less
     * than any stated error of a 253 m leg (76 m at 30%), and 100 and 200 m, whose is more.
     */
    @Test
    fun aCountWrongByItsWholeStatedErrorNeverDrawsASpurNobodyWalked() {
        for (relativeError in RELATIVE_ERRORS) {
            for (spurMeters in SPURS) {
                val straightOn = GapEvidenceFixtures.spur(spurMeters, walkedTheSpur = false)
                val upTheSpur = GapEvidenceFixtures.spur(spurMeters, walkedTheSpur = true)
                val boundMeters = straightOn.walkedMeters * relativeError
                assertThat(2 * spurMeters < boundMeters).isEqualTo(spurMeters in SPURS_WITHIN_ANY_BOUND)
                for (countError in boundErrors(relativeError)) {
                    val case = "error ±$relativeError, spur $spurMeters m, count off $countError"
                    val straight = TrailMatcher.match(
                        straightOn.points,
                        straightOn.graph,
                        mapOf(1 to evidence(straightOn.walkedMeters, relativeError, countError))
                    )
                    val furthestEast = straight.points.maxOf { GapEvidenceFixtures.eastOfTrail(it.coordinate) }
                    assertWithMessage(case).that(furthestEast).isLessThan(DRAWN_TOLERANCE_METERS)

                    val up = TrailMatcher.match(
                        upTheSpur.points,
                        upTheSpur.graph,
                        mapOf(1 to evidence(upTheSpur.walkedMeters, relativeError, countError))
                    )
                    if (up.isSettled()) {
                        val drawnStraightOn =
                            up.points.maxOf { GapEvidenceFixtures.eastOfTrail(it.coordinate) } < DRAWN_TOLERANCE_METERS
                        assertWithMessage(case).that(up.passesNear(upTheSpur.spurEnd) || drawnStraightOn).isTrue()
                        assertWithMessage(case).that(up.points.minOf { it.latitude }).isAtLeast(
                            upTheSpur.start.latitude - GapEvidenceFixtures.north(DRAWN_TOLERANCE_METERS)
                        )
                    }
                }
            }
        }
    }

    @Test
    fun atRealisticCountErrorsACountCorrectsTheForksItCanTellApart() {
        val floor = StrideCalibrator.MINIMUM_RELATIVE_ERROR
        val realistic = (0..20).map { -0.1 + 0.01 * it }

        /** The share of GPS alone's wrong saves the count corrects; GPS alone's right saves never change. */
        fun correctedShare(fraction: Double): Double {
            var corrected = 0
            var wrong = 0
            for (walked in Branch.entries) {
                val fork = GapEvidenceFixtures.fork(SHORTER_METERS, SHORTER_METERS * (1 + fraction), walked)
                val gpsAlone = fork.drew(TrailMatcher.match(fork.points, fork.graph))
                for (countError in realistic) {
                    val drawn = fork.drew(fork.match(floor, countError))
                    val case = "branches $fraction apart, walked $walked, count off $countError"
                    when (gpsAlone) {
                        walked -> assertWithMessage(case).that(drawn).isEqualTo(walked)
                        null -> assertWithMessage(case).that(drawn).isNull()
                        else -> {
                            assertWithMessage(case).that(drawn == walked || drawn == gpsAlone).isTrue()
                            wrong += 1
                            if (drawn == walked) corrected += 1
                        }
                    }
                }
            }
            return if (wrong == 0) 0.0 else corrected.toDouble() / wrong
        }

        for (fraction in listOf(0.02, 0.05, 0.15, 0.25, 0.4)) {
            assertWithMessage("branches $fraction apart").that(correctedShare(fraction)).isEqualTo(0.0)
        }
        assertThat(correctedShare(0.6)).isAtLeast(0.2)
        assertThat(correctedShare(0.86)).isEqualTo(1.0)
        assertThat(correctedShare(1.0)).isEqualTo(1.0)
    }

    /** A count off by the whole of [relativeError] either way, by half of it, and not at all. */
    private fun boundErrors(relativeError: Double): List<Double> =
        listOf(-relativeError, -relativeError / 2, 0.0, relativeError / 2, relativeError)

    private companion object {
        const val STRIDE_METERS = 0.74
        const val SHORTER_METERS = 230.0
        const val DRAWN_TOLERANCE_METERS = 5.0
        val RELATIVE_ERRORS = listOf(
            StrideCalibrator.MINIMUM_RELATIVE_ERROR,
            0.35,
            StrideCalibrator.MAXIMUM_RELATIVE_ERROR
        )
        val BRANCH_DIFFERENCES = listOf(0.02, 0.05, 0.15, 0.4, 1.0)
        val SPURS = listOf(10.0, 25.0, 100.0, 200.0)
        val SPURS_WITHIN_ANY_BOUND = setOf(10.0, 25.0)
    }
}
