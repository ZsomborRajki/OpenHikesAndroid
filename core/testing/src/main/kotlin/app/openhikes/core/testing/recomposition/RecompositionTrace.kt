package app.openhikes.core.testing.recomposition

/**
 * One reason a composable was recomposed in a step.
 *
 * @property ownState whether state the composable reads itself changed, which makes it where a
 * recomposition starts rather than something one above it dragged along. A content lambda its
 * parent rebuilt is dragged along too, though the runtime reports it as invalidated.
 * @property hottest the most of these runs any one place on screen had.
 * @property arguments which of its arguments differed, when a composable above it ran it again.
 */
data class RunCause(
    val reason: String,
    val runs: Int,
    val ownState: Boolean,
    val hottest: Int,
    val arguments: String = ""
) {
    /** The composable whose state change led to this run, when it was not this one's own. */
    val startedBy: String?
        get() = reason.substringAfter(RecompositionTrace.UNDER, "").takeIf { !ownState && it.isNotEmpty() }
}

/**
 * What one composable did in one step, summed over the reasons it ran.
 *
 * @property recomposed runs of a composable that was already there, whether its own state changed
 * or one around it ran again.
 * @property hottest the most of those runs any one place on screen had.
 * @property causes why it was recomposed, most frequent first.
 */
data class ComposableCount(
    val composable: String,
    val composed: Int,
    val recomposed: Int,
    val unobserved: Int,
    val hottest: Int,
    val causes: List<RunCause>
)

/**
 * One statement of a test and what it made run.
 *
 * @property location the statement's file and line, empty for composition no test method caused.
 * @property method the method of the test class the statement is in.
 * @property statement the statement's source text, when the file could be read.
 */
data class TracedStep(
    val index: Int,
    val location: String,
    val method: String,
    val statement: String?,
    val composables: List<ComposableCount>
) {
    val composed: Int get() = composables.sumOf { it.composed }
    val recomposed: Int get() = composables.sumOf { it.recomposed }
}

data class TracedTest(val name: String, val steps: List<TracedStep>)

/** The trace of a run, in an order that does not depend on which JVM ran what when. */
data class RecompositionTrace(val tests: List<TracedTest>) {
    companion object {
        /** What stands in for the cause of a run whose parent ran again for no reason the runtime gave. */
        const val PARENT_RAN_AGAIN = "its parent ran again"
        const val NOT_OBSERVED = "not observed"

        /** Comes before the composable whose state change led to a run of another. */
        const val UNDER = "under "

        /** What a row says when the compiler reported no differing argument in the traced words. */
        const val NO_ARGUMENT = "none"

        /**
         * What the recorder writes for a scope invalidated with no state object: a rebuilt content
         * lambda. When nothing else invalidated the scope it is the whole cause, followed by
         * `under` and the composable whose state change led to it.
         */
        const val INVALIDATED_BY_HAND = "invalidate()"

        fun of(rows: List<RecompositionTraceRow>, statements: TestStatements): RecompositionTrace {
            val runs = rows.groupBy { TestRunKey(it.moduleDirectory, it.testClass, it.testMethod, it.testRun) }
                .entries.sortedWith(compareBy({ it.key.displayName }, { it.key.moduleDirectory }, { it.key.testRun }))
            val timesSeen = HashMap<String, Int>()
            val tests = runs.map { (key, testRows) ->
                val seen = timesSeen.merge(key.displayName, 1, Int::plus) ?: 1
                val name = if (seen == 1) key.displayName else "${key.displayName} #$seen"
                TracedTest(name, steps(testRows, statements))
            }
            return RecompositionTrace(tests)
        }

        private fun steps(rows: List<RecompositionTraceRow>, statements: TestStatements): List<TracedStep> =
            rows.groupBy { it.stepIndex }.toSortedMap().map { (index, stepRows) ->
                val first = stepRows.first()
                TracedStep(
                    index = index,
                    location = if (first.fileName.isEmpty()) {
                        ""
                    } else {
                        "${first.fileName.substringAfterLast(
                            '/'
                        )}:${first.line}"
                    },
                    method = first.stepMethod,
                    statement = statements.statement(first.moduleDirectory, first.fileName, first.line),
                    composables = stepRows.groupBy { it.composable }
                        .map { (composable, composableRows) -> count(composable, composableRows) }
                        .sortedWith(compareByDescending<ComposableCount> { it.recomposed }.thenBy { it.composable })
                )
            }

        private fun count(composable: String, rows: List<RecompositionTraceRow>): ComposableCount {
            val again = rows.filter { it.kind == RecompositionKind.INVALIDATED || it.kind == RecompositionKind.PARENT }
            val unobserved = rows.filter { it.kind == RecompositionKind.UNOBSERVED }
            return ComposableCount(
                composable = composable,
                composed = rows.filter { it.kind == RecompositionKind.COMPOSED }.sumOf { it.runs },
                recomposed = again.sumOf { it.runs },
                unobserved = unobserved.sumOf { it.runs },
                hottest = (again + unobserved).maxOfOrNull { it.hottestForComposable } ?: 0,
                causes = (again + unobserved).groupBy { Triple(causeOf(it), it.startsHere(), it.arguments) }
                    .map { (cause, causeRows) ->
                        RunCause(
                            reason = cause.first,
                            runs = causeRows.sumOf { it.runs },
                            ownState = cause.second,
                            hottest = causeRows.maxOf { it.hottest },
                            arguments = cause.third
                        )
                    }
                    .sortedWith(
                        compareByDescending<RunCause> { it.runs }.thenBy { it.reason }.thenBy { it.arguments }
                    )
            )
        }

        private fun causeOf(row: RecompositionTraceRow): String = when {
            row.kind == RecompositionKind.UNOBSERVED -> NOT_OBSERVED
            row.cause.isEmpty() -> PARENT_RAN_AGAIN
            else -> row.cause
        }

        private fun RecompositionTraceRow.startsHere(): Boolean =
            kind == RecompositionKind.INVALIDATED && !cause.startsWith(INVALIDATED_BY_HAND)
    }
}

private data class TestRunKey(
    val moduleDirectory: String,
    val testClass: String,
    val testMethod: String,
    val testRun: Int
) {
    val displayName: String
        get() {
            val owner = testClass.substringAfterLast('.').ifEmpty { "(no test class)" }
            return "$owner.${testMethod.ifEmpty { "(outside a test method)" }}"
        }
}
