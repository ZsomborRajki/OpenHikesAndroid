package app.openhikes.core.testing.recomposition

import app.openhikes.core.testing.recomposition.RecompositionCounts.Total
import kotlin.math.abs

/**
 * How a trace differs from earlier ones of the same tests, which is how a change on the
 * composition path is judged: run the tests on `main` and on the branch, and compare.
 *
 * Counts are compared a composable a test, summed over the test's steps. A step is found by its
 * line, which moves when a test is edited; a sum does not, and a composable that starts running in
 * a step it has no business in still shows as more runs.
 *
 * One baseline is rarely enough. A journey does real work on background threads between the
 * frames of Compose's test clock, so how many frames an animation gets, and whether two updates
 * land in one frame or two, differs from run to run. Measured over every `:app` journey, runs of
 * the same code agreed on which composables recompose in a test for 98.7% of them and on how often
 * for about 78%, and the largest difference for one composable in one test was 12 runs. A machine
 * at load 19 and at load 56 gave the same figures, so it is the tests' own thread scheduling, not
 * how busy the machine is.
 *
 * So several baselines measure the noise as well as the counts: [noise] is the most they differ
 * from each other for any composable of any test, and a count is a change only when it lies
 * farther outside everything the baselines counted than that. What is left is the code's. A real
 * difference smaller than the noise cannot be told from it, and is counted in [withinNoise].
 *
 * @property baselines how many earlier runs the trace was compared against.
 * @property noise the most two baselines differ for one composable of one test; zero with one baseline.
 * @property changes composables whose runs lie outside the baselines' by more than [noise], in
 * tests every run has.
 * @property withinNoise composables outside the baselines' counts by [noise] or less.
 * @property testsOnlyBefore tests a baseline traced and this run did not, and the reverse.
 */
data class RecompositionComparison(
    val baselines: Int,
    val noise: Int,
    val changes: List<Change>,
    val withinNoise: Int,
    val testsOnlyBefore: List<String>,
    val testsOnlyNow: List<String>
) {
    /** The fewest and the most runs the baselines counted. */
    data class Range(val least: Int, val most: Int) {
        val spread: Int get() = most - least

        /** How far [runs] lies outside the range: negative below it, zero within it. */
        fun distanceTo(runs: Int): Int = when {
            runs > most -> runs - most
            runs < least -> runs - least
            else -> 0
        }
    }

    data class Change(
        val test: String,
        val composable: String,
        val composedBefore: Range,
        val recomposedBefore: Range,
        val now: Total
    ) {
        val recomposedDelta: Int get() = recomposedBefore.distanceTo(now.recomposed)
        val composedDelta: Int get() = composedBefore.distanceTo(now.composed)

        /** How far outside the baselines the runs lie, whichever of the two counts is farther. */
        val distance: Int get() = maxOf(abs(recomposedDelta), abs(composedDelta))
    }

    companion object {
        fun between(
            baselines: List<Map<String, Map<String, Total>>>,
            now: Map<String, Map<String, Total>>
        ): RecompositionComparison {
            val inEveryBaseline = baselines.map { it.keys }.reduceOrNull { all, next -> all intersect next }.orEmpty()
            val outside = ArrayList<Change>()
            var noise = 0
            for (test in inEveryBaseline.sorted()) {
                val before = baselines.map { it.getValue(test) }
                val isNow = now[test]
                for (composable in (before.flatMap { it.keys } + isNow?.keys.orEmpty()).toSortedSet()) {
                    val counted = before.map { it[composable] ?: Total.NONE }
                    val composed = Range(counted.minOf { it.composed }, counted.maxOf { it.composed })
                    val recomposed = Range(counted.minOf { it.recomposed }, counted.maxOf { it.recomposed })
                    noise = maxOf(noise, composed.spread, recomposed.spread)
                    if (isNow == null) continue
                    val change = Change(test, composable, composed, recomposed, isNow[composable] ?: Total.NONE)
                    if (change.distance > 0) outside += change
                }
            }
            val changes = outside.filter { it.distance > noise }
            return RecompositionComparison(
                baselines = baselines.size,
                noise = noise,
                changes = changes.sortedWith(
                    compareByDescending<Change> { abs(it.recomposedDelta) }
                        .thenByDescending { abs(it.composedDelta) }
                        .thenBy { it.test }
                        .thenBy { it.composable }
                ),
                withinNoise = outside.size - changes.size,
                testsOnlyBefore = (baselines.flatMap { it.keys }.toSet() - now.keys).sorted(),
                testsOnlyNow = (now.keys - inEveryBaseline).sorted()
            )
        }
    }
}
