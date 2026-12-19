package app.openhikes.core.testing.recomposition

import app.openhikes.core.testing.recomposition.RecompositionComparison.Range
import app.openhikes.core.testing.recomposition.RecompositionCounts.Total
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecompositionComparisonTest {
    @Test
    fun onlyComposablesWhoseRunsDifferAreChanges() {
        val before = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 6), STATS to Total(1, 4)))
        val now = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 0), STATS to Total(1, 4)))

        val comparison = RecompositionComparison.between(listOf(before), now)

        val change = comparison.changes.single()
        assertThat(change.composable).isEqualTo(SHELL)
        assertThat(change.recomposedBefore).isEqualTo(Range(6, 6))
        assertThat(change.recomposedDelta).isEqualTo(-6)
        assertThat(change.composedDelta).isEqualTo(0)
        assertThat(comparison.baselines).isEqualTo(1)
    }

    @Test
    fun aCountWithinWhatTwoBaselinesCountedIsNotAChange() {
        val first = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 8), STATS to Total(1, 4)))
        val second = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 13), STATS to Total(1, 4)))
        val now = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 10), STATS to Total(1, 12)))

        val comparison = RecompositionComparison.between(listOf(first, second), now)

        assertThat(comparison.changes.map { it.composable }).containsExactly(STATS)
        assertThat(comparison.baselines).isEqualTo(2)
    }

    @Test
    fun theNoiseIsTheMostTheBaselinesDifferFromEachOtherAnywhere() {
        val first = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 8)), "Walk.ends" to mapOf(STATS to Total(2, 4)))
        val second = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 11)), "Walk.ends" to mapOf(STATS to Total(7, 4)))

        val comparison = RecompositionComparison.between(listOf(first, second), first)

        assertThat(comparison.noise).isEqualTo(5)
        assertThat(RecompositionComparison.between(listOf(first), second).noise).isEqualTo(0)
    }

    @Test
    fun aCountOutsideTheBaselinesByNoMoreThanTheirNoiseIsNotAChange() {
        val first = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 8), STATS to Total(1, 4), ROW to Total(1, 2)))
        val second = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 11), STATS to Total(1, 4), ROW to Total(1, 2)))
        val now = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 9), STATS to Total(1, 7), ROW to Total(1, 6)))

        val comparison = RecompositionComparison.between(listOf(first, second), now)

        assertThat(comparison.noise).isEqualTo(3)
        assertThat(comparison.changes.map { it.composable }).containsExactly(ROW)
        assertThat(comparison.withinNoise).isEqualTo(1)
    }

    @Test
    fun aChangeIsMeasuredFromTheNearestCountABaselineHad() {
        val first = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 8)))
        val second = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 13)))

        val more = RecompositionComparison.between(
            listOf(first, second),
            mapOf(
                "Walk.fixes" to mapOf(SHELL to Total(1, 20))
            )
        )
        val fewer = RecompositionComparison.between(
            listOf(first, second),
            mapOf(
                "Walk.fixes" to mapOf(SHELL to Total(1, 2))
            )
        )

        assertThat(more.changes.single().recomposedBefore).isEqualTo(Range(8, 13))
        assertThat(more.changes.single().recomposedDelta).isEqualTo(7)
        assertThat(fewer.changes.single().recomposedDelta).isEqualTo(-6)
    }

    @Test
    fun aComposableOneRunNeverRanIsAChangeFromOrToNothing() {
        val before = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 2)))
        val now = mapOf("Walk.fixes" to mapOf(ROW to Total(3, 0)))

        val changes = RecompositionComparison.between(listOf(before), now).changes

        assertThat(changes.map { it.composable }).containsExactly(SHELL, ROW)
        assertThat(changes.first { it.composable == SHELL }.now).isEqualTo(Total.NONE)
        assertThat(changes.first { it.composable == ROW }.composedBefore).isEqualTo(Range(0, 0))
    }

    @Test
    fun theLargestChangeInRecompositionsComesFirst() {
        val before = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 1), STATS to Total(1, 10), ROW to Total(1, 0)))
        val now = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 3), STATS to Total(1, 2), ROW to Total(4, 0)))

        val changes = RecompositionComparison.between(listOf(before), now).changes

        assertThat(changes.map { it.composable }).containsExactly(STATS, SHELL, ROW).inOrder()
    }

    @Test
    fun aTestNotEveryRunTracedIsNamedAndNotCompared() {
        val first = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 1)), "Walk.ends" to mapOf(SHELL to Total(1, 1)))
        val second = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 1)), "Walk.pauses" to mapOf(SHELL to Total(1, 1)))
        val now = mapOf("Walk.fixes" to mapOf(SHELL to Total(1, 1)), "Walk.pauses" to mapOf(SHELL to Total(1, 9)))

        val comparison = RecompositionComparison.between(listOf(first, second), now)

        assertThat(comparison.changes).isEmpty()
        assertThat(comparison.testsOnlyBefore).containsExactly("Walk.ends")
        assertThat(comparison.testsOnlyNow).containsExactly("Walk.pauses")
    }
}
