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
 * past which a count is no evidence at all ([StrideCalibrator]). Whatever r, a
 * count off by all of it either way, or by half, never settles the branch the hiker did not walk,
 * nor draws a walk to a dead end and back nobody made: across forks whose branches are 2, 5, 15
 * and 40% apart, and past spurs whose walk there and back is shorter than the count's error in
 * metres and longer. Options the count cannot tell apart stay for the hiker to review.
 *
 * A count must still settle what it honestly can, or reading it does nothing: at the floor, with
 * the count within 10% (good counters on even ground), branches 86% apart or more are always
 * settled to the one walked, 60% apart more than half the time, 40% apart about a tenth of it,
 * and closer pairs never. A count that overturns what GPS alone would draw must rule GPS's branch
 * out even at twice its stated error ([TrailMatcherNeverWorseThanGpsTest]), which is what keeps
 * the middle rows low.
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
                    for (countError in boundErrors(relativeError)) {
                        val case = "error ±$relativeError, branches ${(fraction * 100).toInt()}% apart, " +
                            "walked $walked, count off $countError"
                        assertSettledRightOrKeptForReview(fork, fork.match(relativeError, countError), case)
                    }
                }
            }
        }
    }

    /** Settled to the branch walked, or left for review with that branch among the hiker's choices. */
    private fun assertSettledRightOrKeptForReview(
        fork: GapEvidenceFixtures.Fork,
        result: TrailMatchResult,
        case: String
    ) {
        val drawn = fork.drew(result)
        if (drawn != null) {
            assertWithMessage(case).that(drawn).isEqualTo(fork.walked)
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
    fun atRealisticCountErrorsACountSettlesTheBranchesItCanTellApart() {
        val floor = StrideCalibrator.MINIMUM_RELATIVE_ERROR
        val realistic = (0..20).map { -0.1 + 0.01 * it }
        fun settledShare(fraction: Double): Double {
            var settled = 0
            var cases = 0
            for (walked in Branch.entries) {
                val fork = GapEvidenceFixtures.fork(SHORTER_METERS, SHORTER_METERS * (1 + fraction), walked)
                for (countError in realistic) {
                    val drawn = fork.drew(fork.match(floor, countError))
                    assertWithMessage("branches $fraction apart, walked $walked, count off $countError")
                        .that(drawn == null || drawn == walked)
                        .isTrue()
                    cases += 1
                    if (drawn != null) settled += 1
                }
            }
            return settled.toDouble() / cases
        }

        for (fraction in listOf(0.02, 0.05, 0.15, 0.25)) {
            assertWithMessage("branches $fraction apart").that(settledShare(fraction)).isEqualTo(0.0)
        }
        assertThat(settledShare(0.4)).isAtLeast(0.05)
        assertThat(settledShare(0.6)).isAtLeast(0.5)
        assertThat(settledShare(0.86)).isEqualTo(1.0)
        assertThat(settledShare(1.0)).isEqualTo(1.0)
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
