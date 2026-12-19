package app.openhikes.core.model

import app.openhikes.core.model.GapEvidenceFixtures.Branch
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.roundToLong
import org.junit.Test

/**
 * Step counts off by up to 30% either way across a sparse leg, through the matcher: across a fork
 * whose branches differ by 2 to 50%, and past dead-end spurs from 10 to 200 m.
 *
 * The matcher may leave a leg for the hiker to review, or keep the branch GPS alone draws, but
 * never confidently draws a branch not walked that GPS alone would not, or a walk to a dead end
 * and back nobody made. A count that cannot rule out GPS alone's branch leaves the save exactly
 * as GPS alone makes it. A clearly different pair of branches is still settled, and a recording
 * without evidence, or with an exact distance, matches as it did before evidence carried an
 * error.
 */
class TrailMatcherGapEvidenceTest {
    private val calibration = StrideCalibration(STRIDE_METERS)

    /** The range [StepDistanceEvidence] gives a count [countError] off the steps that cover [walkedMeters]. */
    private fun stepEvidence(walkedMeters: Double, countError: Double): GapDistanceEvidence {
        val steps = (walkedMeters / STRIDE_METERS * (1 + countError)).roundToLong()
        return StepDistanceEvidence.evidence(StepCountSpan(steps, steps), calibration)
    }

    private fun GapEvidenceFixtures.Fork.match(countError: Double?): TrailMatchResult = TrailMatcher.match(
        points = points,
        graph = graph,
        gapDistances = countError?.let { mapOf(1 to stepEvidence(walkedMeters, it)) }.orEmpty()
    )

    private fun GapEvidenceFixtures.Spur.match(countError: Double): TrailMatchResult = TrailMatcher.match(
        points = points,
        graph = graph,
        gapDistances = mapOf(1 to stepEvidence(walkedMeters, countError))
    )

    private fun TrailMatchResult.passesNear(coordinate: GeoCoordinate): Boolean =
        points.any { RouteGeometry.distanceMeters(it.coordinate, coordinate) < 1.0 }

    private fun TrailMatchResult.isSettled(): Boolean = ambiguousLegCount == 0 && legs.first().isBridged

    private fun GapEvidenceFixtures.Fork.drew(result: TrailMatchResult): Branch? = when {
        !result.isSettled() -> null
        result.passesNear(westMid) && !result.passesNear(eastMid) -> Branch.WEST
        result.passesNear(eastMid) && !result.passesNear(westMid) -> Branch.EAST
        else -> error("a settled leg drew neither branch, or both")
    }

    @Test
    fun aCountOffByUpToThirtyPercentNeverSettlesABranchNotWalkedThatGpsAloneWouldNot() {
        var settled = 0
        for (fraction in BRANCH_DIFFERENCES) {
            for (walked in Branch.entries) {
                val fork = GapEvidenceFixtures.fork(
                    SHORTER_BRANCH_METERS,
                    SHORTER_BRANCH_METERS * (1 + fraction),
                    walked
                )
                val gpsAlone = fork.drew(fork.match(countError = null))
                for (countError in COUNT_ERRORS) {
                    val result = fork.match(countError)
                    val case = "branches ${(fraction * 100).toInt()}% apart, walked $walked, count off $countError"

                    if (assertWalkedGpsAlonesOrReviewed(fork, gpsAlone, result, case)) settled += 1
                }
            }
        }
        assertThat(settled).isGreaterThan(0)
    }

    /**
     * That [result] drew the branch walked or [gpsAlone]'s, or left the fork for review with two
     * choices; whether it corrected a branch GPS alone got wrong.
     */
    private fun assertWalkedGpsAlonesOrReviewed(
        fork: GapEvidenceFixtures.Fork,
        gpsAlone: Branch?,
        result: TrailMatchResult,
        case: String
    ): Boolean {
        assertWithMessage(case).that(result.legs).hasSize(1)
        val drawn = fork.drew(result)
        if (drawn == null) {
            assertWithMessage(case).that(result.ambiguousLegCount).isEqualTo(1)
            assertWithMessage(case).that(result.ambiguities.single().alternatives.size).isAtLeast(2)
        } else {
            assertWithMessage(case).that(drawn == fork.walked || drawn == gpsAlone).isTrue()
        }
        return drawn == fork.walked && gpsAlone != fork.walked
    }

    /**
     * Branches within an accurate count's error: GPS alone leaves those up to 15% apart for review,
     * and so does the count; those 20% apart GPS alone settles on the shorter, and the count, unable
     * to rule it out, leaves that save exactly as it is rather than turning it into a review.
     */
    @Test
    fun branchesWithinTheCountsErrorKeepWhatGpsAloneDoesEvenWithAnAccurateCount() {
        for (fraction in listOf(0.02, 0.05, 0.1, 0.2)) {
            for (walked in Branch.entries) {
                val fork = GapEvidenceFixtures.fork(
                    SHORTER_BRANCH_METERS,
                    SHORTER_BRANCH_METERS * (1 + fraction),
                    walked
                )
                val gpsAlone = fork.match(countError = null)
                val result = fork.match(countError = 0.0)
                val case = "branches $fraction apart, walked $walked"

                if (fork.drew(gpsAlone) == null) {
                    assertWithMessage(case).that(result.ambiguousLegCount).isEqualTo(1)
                } else {
                    assertWithMessage(case).that(GapEvidenceFixtures.fingerprint(result))
                        .isEqualTo(GapEvidenceFixtures.fingerprint(gpsAlone))
                }
            }
        }
    }

    /**
     * Branches of 230 and 460 m: the count settles either, within 10%. GPS alone draws the shorter
     * whichever was walked, so the count is what draws the longer one.
     */
    @Test
    fun aClearlyDifferentPairOfBranchesIsStillSettled() {
        for (walked in Branch.entries) {
            val fork = GapEvidenceFixtures.fork(SHORTER_BRANCH_METERS, 2 * SHORTER_BRANCH_METERS, walked)
            assertThat(fork.drew(fork.match(countError = null))).isEqualTo(Branch.WEST)

            for (countError in listOf(-0.1, -0.05, 0.0, 0.05, 0.1)) {
                assertWithMessage("walked $walked, count off $countError").that(fork.drew(fork.match(countError)))
                    .isEqualTo(walked)
            }
        }
    }

    /**
     * An accurate count over branches half again as long leaves GPS alone's save of the shorter
     * one exactly as it is, whichever was walked: a count that overturns GPS must rule GPS's
     * branch out even were it off by twice its stated error, and 1.5 is inside 1.6. Branches 75%
     * apart are far enough.
     */
    @Test
    fun anAccurateCountOverturnsGpsOnlyWhereTwiceItsErrorWouldStillRuleGpsOut() {
        val halfAgain = { walked: Branch ->
            GapEvidenceFixtures.fork(SHORTER_BRANCH_METERS, 1.5 * SHORTER_BRANCH_METERS, walked)
        }
        for (walked in Branch.entries) {
            val fork = halfAgain(walked)
            val result = fork.match(countError = 0.0)
            assertWithMessage("walked $walked").that(fork.drew(result)).isEqualTo(Branch.WEST)
            assertWithMessage("walked $walked").that(GapEvidenceFixtures.fingerprint(result))
                .isEqualTo(GapEvidenceFixtures.fingerprint(fork.match(countError = null)))
        }

        for (walked in Branch.entries) {
            val fork = GapEvidenceFixtures.fork(SHORTER_BRANCH_METERS, 1.75 * SHORTER_BRANCH_METERS, walked)

            assertWithMessage("walked $walked").that(fork.drew(fork.match(countError = 0.0))).isEqualTo(walked)
        }
    }

    @Test
    fun aCountOffByUpToThirtyPercentNeverDrawsAWalkToADeadEndAndBack() {
        for (spurMeters in SPURS) {
            val spur = GapEvidenceFixtures.spur(spurMeters, walkedTheSpur = false)
            for (countError in COUNT_ERRORS) {
                val result = spur.match(countError)
                val case = "spur $spurMeters m, count off $countError"

                assertWithMessage(case).that(result.points.maxOf { GapEvidenceFixtures.eastOfTrail(it.coordinate) })
                    .isLessThan(DRAWN_TOLERANCE_METERS)
                assertWithMessage(case).that(result.points.minOf { it.latitude })
                    .isAtLeast(spur.start.latitude - GapEvidenceFixtures.north(DRAWN_TOLERANCE_METERS))
                assertWithMessage(case).that(result.points.maxOf { it.latitude })
                    .isAtMost(spur.points.last().latitude + GapEvidenceFixtures.north(DRAWN_TOLERANCE_METERS))
            }
        }
    }

    /**
     * A walk to a viewpoint and back, with the trail going on 100 m to dead ends past both fixes:
     * out to both of those and back is about as long as the walk up a 200 m spur, so a count can
     * leave the two for review, but never settles another dead end. A count too low for the spur
     * may leave it out, as GPS alone does.
     */
    @Test
    fun aWalkToTheEndOfASpurAndBackIsNeverSettledAtAnotherDeadEnd() {
        var reviewed = 0
        for (spurMeters in SPURS) {
            val spur = GapEvidenceFixtures.spur(spurMeters, walkedTheSpur = true)
            for (countError in COUNT_ERRORS) {
                val result = spur.match(countError)
                if (!result.isSettled()) {
                    reviewed += 1
                    continue
                }
                val case = "spur $spurMeters m, count off $countError"

                // Up the spur and back, or straight on as GPS alone would draw it: nowhere else.
                val straightOn = result.points.maxOf { GapEvidenceFixtures.eastOfTrail(it.coordinate) } <
                    DRAWN_TOLERANCE_METERS
                assertWithMessage(case).that(result.passesNear(spur.spurEnd) || straightOn).isTrue()
                assertWithMessage(case).that(result.points.minOf { it.latitude })
                    .isAtLeast(spur.start.latitude - GapEvidenceFixtures.north(DRAWN_TOLERANCE_METERS))
                assertWithMessage(case).that(result.points.maxOf { it.latitude })
                    .isAtMost(spur.points.last().latitude + GapEvidenceFixtures.north(DRAWN_TOLERANCE_METERS))
            }
        }
        assertThat(reviewed).isGreaterThan(0)
    }

    /**
     * Up a 200 m spur and back on a trail with nowhere else to go: a count that no other walk fits
     * draws the viewpoint. (With dead ends past either fix, walks out to them fit a count too.)
     */
    @Test
    fun aCountWellPastTheTrailDrawsTheWalkToTheViewpointAndBack() {
        val spur = GapEvidenceFixtures.spur(spurMeters = 200.0, walkedTheSpur = true, deadEndsBeyond = false)
        for (countError in listOf(-0.1, 0.0, 0.1, 0.2)) {
            val result = spur.match(countError)

            assertWithMessage("count off $countError").that(result.isSettled()).isTrue()
            assertWithMessage("count off $countError").that(result.passesNear(spur.spurEnd)).isTrue()
            assertWithMessage("count off $countError")
                .that(RouteGeometry.lengthMeters(result.points.map { it.coordinate }))
                .isWithin(2.0)
                .of(spur.walkedMeters + 13.0)
        }
    }

    /**
     * Up a viewpoint spur halfway along the shorter branch and back, in the middle of the gap. The
     * matcher cannot draw that walk, and it is as long as the longer branch, which a count fits
     * too. The leg may leave the spur out, as GPS alone does, or go to review, but never draws the
     * branch not walked.
     */
    @Test
    fun aViewpointInTheMiddleOfTheGapNeverSettlesTheBranchNotWalked() {
        for (eastMeters in listOf(300.0, 400.0, 460.0)) {
            for (spurMeters in listOf(40.0, 85.0, 115.0)) {
                val fork = GapEvidenceFixtures.forkWithViewpoint(SHORTER_BRANCH_METERS, eastMeters, spurMeters)
                for (countError in COUNT_ERRORS) {
                    val result = fork.match(countError)

                    assertWithMessage("east $eastMeters m, spur $spurMeters m, count off $countError")
                        .that(result.isSettled() && result.passesNear(fork.eastMid))
                        .isFalse()
                }
            }
        }
    }

    /** A loop walked in the gap: no path the matcher can draw fits the count, so none is settled. */
    @Test
    fun aLoopWalkedInTheGapIsNeverSettled() {
        for (fixOffsetMeters in listOf(-6.0, 0.0, 6.0)) {
            val loop = GapEvidenceFixtures.loop(fixOffsetMeters)
            for (countError in COUNT_ERRORS) {
                val result = TrailMatcher.match(
                    points = loop.points,
                    graph = loop.graph,
                    gapDistances = mapOf(1 to stepEvidence(loop.walkedMeters, countError))
                )

                assertWithMessage("fixes $fixOffsetMeters m east, count off $countError").that(result.isSettled())
                    .isFalse()
            }
        }
    }

    /** Every fixture matched without evidence, and with exact distances, as on the matcher before ranges. */
    @Test
    fun withoutEvidenceOrWithAnExactDistanceEveryFixtureMatchesAsBefore() {
        val withoutEvidence = mutableListOf<String>()
        val exact = mutableListOf<String>()
        for (fraction in DIGEST_BRANCH_DIFFERENCES) {
            for (walked in Branch.entries) {
                val fork = GapEvidenceFixtures.fork(
                    SHORTER_BRANCH_METERS,
                    SHORTER_BRANCH_METERS * (1 + fraction),
                    walked
                )
                withoutEvidence += GapEvidenceFixtures.fingerprint(TrailMatcher.match(fork.points, fork.graph))
                for (countError in DIGEST_COUNT_ERRORS) {
                    val evidence = GapDistanceEvidence.exact(fork.walkedMeters * (1 + countError))
                    exact +=
                        GapEvidenceFixtures.fingerprint(
                            TrailMatcher.match(fork.points, fork.graph, mapOf(1 to evidence))
                        )
                }
            }
        }
        for (spurMeters in SPURS) {
            for (walkedTheSpur in listOf(false, true)) {
                val spur = GapEvidenceFixtures.spur(spurMeters, walkedTheSpur)
                withoutEvidence += GapEvidenceFixtures.fingerprint(TrailMatcher.match(spur.points, spur.graph))
                for (countError in DIGEST_COUNT_ERRORS) {
                    val evidence = GapDistanceEvidence.exact(spur.walkedMeters * (1 + countError))
                    exact +=
                        GapEvidenceFixtures.fingerprint(
                            TrailMatcher.match(spur.points, spur.graph, mapOf(1 to evidence))
                        )
                }
            }
        }

        assertThat(sha256(withoutEvidence)).isEqualTo(WITHOUT_EVIDENCE_DIGEST)
        assertThat(sha256(exact)).isEqualTo(EXACT_EVIDENCE_DIGEST)
    }

    private fun sha256(lines: List<String>): String = MessageDigest.getInstance("SHA-256")
        .digest(lines.joinToString("\n").toByteArray())
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private companion object {
        const val STRIDE_METERS = 0.74
        const val SHORTER_BRANCH_METERS = 230.0
        const val DRAWN_TOLERANCE_METERS = 5.0
        val COUNT_ERRORS =
            listOf(-0.3, -0.25, -0.2, -0.15, -0.1, -0.07, -0.05, 0.0, 0.05, 0.07, 0.1, 0.15, 0.2, 0.25, 0.3)
        val BRANCH_DIFFERENCES = listOf(0.02, 0.04, 0.05, 0.1, 0.15, 0.2, 0.3, 0.4, 0.5)
        val SPURS = listOf(10.0, 15.0, 25.0, 50.0, 100.0, 200.0)
        val DIGEST_BRANCH_DIFFERENCES = listOf(0.02, 0.05, 0.1, 0.2, 0.3, 0.5, 1.0)
        val DIGEST_COUNT_ERRORS = listOf(-0.3, -0.1, 0.0, 0.07, 0.1, 0.3)

        /** Computed by this test's fixtures on the matcher as it was before evidence carried an error. */
        const val WITHOUT_EVIDENCE_DIGEST = "b69040a8af265756a35240be5660665c19b5b6d55b359b3ae01460acc4ca0383"
        const val EXACT_EVIDENCE_DIGEST = "7b3d5c2220b0b9a38c9324b858784fc2fd1e6bc7b116624695d7411433e4d275"
    }
}
