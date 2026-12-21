package app.openhikes.core.testing.recomposition

/**
 * A composable whose own state changed, and what that cost over a whole trace.
 *
 * @property states the states that changed, by the type each holds, most frequent first.
 * @property runs how often it ran because of them.
 * @property steps how many steps of the trace that happened in.
 * @property dragged how many bodies of other composables ran because it did.
 * @property test the test with the step that cost most, which is [step].
 */
data class RecompositionStart(
    val composable: String,
    val states: List<String>,
    val runs: Int,
    val steps: Int,
    val dragged: Int,
    val test: String,
    val step: TracedStep
)

/**
 * A composable that ran again because of a state change above it, and could not be skipped.
 *
 * @property startedBy the composable whose state changed, null when the runtime did not say.
 * @property arguments which of its arguments differed from its last run ([RunCause.arguments]).
 * @property hottest the most runs one place on screen had in one step, which is [step] of [test].
 */
data class DraggedAlong(
    val composable: String,
    val startedBy: String?,
    val arguments: String,
    val runs: Int,
    val steps: Int,
    val hottest: Int,
    val test: String,
    val step: TracedStep
)

/** One part of the app over a whole trace: a feature, the shell, or a shared module. */
data class RecompositionArea(val name: String, val starts: List<RecompositionStart>, val dragged: List<DraggedAlong>)

/**
 * Sorts a trace by the part of the app its composables are in, so that work on one screen reads
 * that screen's figures from every test that showed it and nothing else.
 *
 * A start belongs to the area of its composable. What is dragged along belongs to the area of the
 * composable and also to that of the one that started it: a screen that rebuilds shared rows finds
 * them in its own report, which is where they are fixed.
 *
 * What a test composes itself is left out, with what it drags along: the lambda a test hands
 * `setContent` reads the state it is about to change, and says nothing of the app.
 */
object RecompositionAreas {
    private const val APP = "app"
    private const val TEST_SUPPORT = "core.testing."

    /** The packages that hold one module each, where the area is the module and not the package. */
    private val moduleGroups = setOf("feature", "core")

    private class Seen(val test: String, val step: TracedStep, val composable: String, val cause: RunCause) {
        /** Names the step in the whole trace; a [TracedStep] is a large value to group by. */
        val at: Pair<String, Int> = test to step.index
    }

    /** Every area something was recomposed in, by name. */
    fun of(trace: RecompositionTrace): List<RecompositionArea> {
        val seen = trace.tests.flatMap { test -> test.steps.flatMap { step -> seenIn(test.name, step) } }
            .filterNot { isOfATest(it.composable) || it.cause.startedBy?.let(::isOfATest) == true }
        val starts = starts(seen).groupBy { areaOf(it.composable) }
        val dragged = dragged(seen).flatMap { row ->
            areasOf(row).map { it to row }
        }.groupBy({ it.first }, { it.second })
        return (starts.keys + dragged.keys).sorted().map { name ->
            RecompositionArea(name, starts[name].orEmpty(), dragged[name].orEmpty())
        }
    }

    /** `feature.hikes`, `core.ui` or `shell`; `app` for what is in the app's own root package. */
    fun areaOf(composable: String): String {
        val path = shortName(composable).substringBefore(" (").split('.')
        return when {
            path.size > 2 && path.first() in moduleGroups -> "${path[0]}.${path[1]}"
            path.size > 1 && path.first().first().isLowerCase() && !path[1].startsWith("<") -> path.first()
            else -> APP
        }
    }

    private fun isOfATest(composable: String): Boolean {
        val name = shortName(composable)
        return name.startsWith(TEST_SUPPORT) || name.substringBefore(" (").split('.').any { it.endsWith("Test") }
    }

    private fun areasOf(row: DraggedAlong): Set<String> =
        setOfNotNull(areaOf(row.composable), row.startedBy?.takeIf(::isOfTheApp)?.let(::areaOf))

    private fun starts(seen: List<Seen>): List<RecompositionStart> {
        val draggedInStep = seen.filter { it.cause.startedBy != null }
            .groupBy { it.at to it.cause.startedBy }
            .mapValues { (_, rows) -> rows.sumOf { it.cause.runs } }
        return seen.filter { it.cause.ownState }.groupBy { it.composable }.map { (composable, rows) ->
            val steps = rows.groupBy { it.at }
            fun draggedAt(step: Pair<String, Int>): Int = draggedInStep[step to composable] ?: 0
            val costliest = steps.maxBy { (step, own) -> own.sumOf { it.cause.runs } + draggedAt(step) }.value.first()
            RecompositionStart(
                composable = composable,
                states = rows.groupBy { it.cause.reason }.entries
                    .sortedByDescending { (_, changed) -> changed.sumOf { it.cause.runs } }.map { it.key },
                runs = rows.sumOf { it.cause.runs },
                steps = steps.size,
                dragged = steps.keys.sumOf(::draggedAt),
                test = costliest.test,
                step = costliest.step
            )
        }.sortedWith(
            compareByDescending<RecompositionStart> { it.dragged }.thenByDescending { it.runs }.thenBy { it.composable }
        )
    }

    private fun dragged(seen: List<Seen>): List<DraggedAlong> = seen
        .filter { !it.cause.ownState && it.cause.reason != RecompositionTrace.NOT_OBSERVED }
        .groupBy { Triple(it.composable, it.cause.startedBy, it.cause.arguments) }
        .map { (key, rows) ->
            val worst = rows.maxBy { it.cause.hottest }
            DraggedAlong(
                composable = key.first,
                startedBy = key.second,
                arguments = key.third,
                runs = rows.sumOf { it.cause.runs },
                steps = rows.distinctBy { it.at }.size,
                hottest = worst.cause.hottest,
                test = worst.test,
                step = worst.step
            )
        }
        .sortedWith(
            compareByDescending<DraggedAlong> { it.runs }.thenByDescending { it.hottest }.thenBy { it.composable }
        )

    private fun seenIn(test: String, step: TracedStep): List<Seen> = step.composables.flatMap { count ->
        count.causes.map { Seen(test, step, count.composable, it) }
    }
}
