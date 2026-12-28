package app.openhikes.core.testing.recomposition

/**
 * `recompositions.tsv`: the counts of a trace, one line a composable in a step of a test. It is
 * what a later run is compared against, and what to grep when the report is too long to read.
 */
object RecompositionCounts {
    private const val SEPARATOR = "\t"
    internal const val HEADER = "test\tstep\tcomposable\tcomposed\trecomposed\tnot observed\tmost in one place\twhy"
    private const val FIELDS = 8

    /** The columns that hold composed, recomposed and not observed. */
    private val COUNT_FIELDS = 3..5

    /** A composable's runs across every step of one test, which is what a comparison is made on. */
    data class Total(val composed: Int, val recomposed: Int) {
        operator fun plus(other: Total) = Total(composed + other.composed, recomposed + other.recomposed)

        companion object {
            val NONE = Total(0, 0)
        }
    }

    fun encode(trace: RecompositionTrace): String = buildString {
        appendLine(HEADER)
        for (test in trace.tests) {
            for (step in test.steps) {
                for (count in step.composables) {
                    val why = count.causes.joinToString("; ") {
                        "${it.reason}${argumentsText(it.arguments)} ×${it.runs}"
                    }
                    val where = "${step.index} ${step.location}".trim()
                    val fields = listOf(
                        test.name,
                        where,
                        count.composable,
                        count.composed,
                        count.recomposed,
                        count.unobserved,
                        count.hottest,
                        why
                    )
                    appendLine(fields.joinToString(SEPARATOR))
                }
            }
        }
    }

    /** Sums each composable's runs over the steps of each test, keyed by test and then composable. */
    fun totals(trace: RecompositionTrace): Map<String, Map<String, Total>> = trace.tests.associate { test ->
        val composables = HashMap<String, Total>()
        for (step in test.steps) {
            for (count in step.composables) {
                // A run nothing observed still ran, so it counts with the recompositions it most likely was.
                composables.merge(
                    count.composable,
                    Total(count.composed, count.recomposed + count.unobserved),
                    Total::plus
                )
            }
        }
        test.name to composables
    }

    /** The same totals read back from a `recompositions.tsv`. Lines that are not counts are passed over. */
    fun totalsOf(table: String): Map<String, Map<String, Total>> {
        val totals = LinkedHashMap<String, HashMap<String, Total>>()
        for (line in table.lineSequence()) {
            val fields = line.split(SEPARATOR)
            val counts = COUNT_FIELDS.map { fields.getOrNull(it)?.toIntOrNull() }
            if (fields.size != FIELDS || counts.any { it == null }) continue
            val (composed, recomposed, unobserved) = counts.filterNotNull()
            totals.getOrPut(fields[0], ::HashMap)
                .merge(fields[2], Total(composed, recomposed + unobserved), Total::plus)
        }
        return totals
    }
}
