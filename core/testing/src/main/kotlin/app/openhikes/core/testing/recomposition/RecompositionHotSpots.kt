package app.openhikes.core.testing.recomposition

/**
 * A composable whose own state changed [RecompositionHotSpots.RUNS] times or more in one step, in
 * one place on screen. Only where a recomposition starts is one: everything such a composable
 * drags along would otherwise be listed with it, dozens of rows for one cause.
 *
 * @property worst the most runs one place had in one step, which was in [test] at [step].
 * @property steps how many steps of the trace it happened in.
 */
data class HotSpot(
    val composable: String,
    val reason: String,
    val worst: Int,
    val steps: Int,
    val test: String,
    val step: TracedStep
)

object RecompositionHotSpots {
    /** One place on screen running this often in a single step is worth a look. */
    const val RUNS = 3

    private class Seen(val test: String, val step: TracedStep, val composable: String, val cause: RunCause)

    /** The hot spots of [trace], each composable and cause once, the worst first. */
    fun of(trace: RecompositionTrace): List<HotSpot> = trace.tests
        .flatMap { test -> test.steps.flatMap { step -> seenIn(test.name, step) } }
        .filter { it.cause.ownState && it.cause.hottest >= RUNS }
        .groupBy { it.composable to it.cause.reason }
        .map { (key, seen) ->
            val worst = seen.maxBy { it.cause.hottest }
            HotSpot(key.first, key.second, worst.cause.hottest, seen.size, worst.test, worst.step)
        }
        .sortedWith(compareByDescending<HotSpot> { it.worst }.thenByDescending { it.steps }.thenBy { it.composable })

    private fun seenIn(test: String, step: TracedStep): List<Seen> = step.composables.flatMap { count ->
        count.causes.map { Seen(test, step, count.composable, it) }
    }
}
