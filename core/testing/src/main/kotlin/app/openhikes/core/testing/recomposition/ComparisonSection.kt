package app.openhikes.core.testing.recomposition

private const val MAX_CHANGES = 100
private const val ONE_BASELINE =
    "Two runs of the same code differ a little too: give two baselines and only what lies beyond their " +
        "own difference is listed."

/** The part of `report.md` that says what changed against the baselines. */
internal fun StringBuilder.appendComparison(comparison: RecompositionComparison) {
    appendLine()
    appendLine("## Against the baseline")
    appendLine()
    appendLine(summary(comparison))
    if (comparison.changes.isNotEmpty()) {
        appendLine()
        appendLine("| Test | Composable | Recomposed | Composed |")
        appendLine("|---|---|---|---|")
        for (row in comparison.changes.take(MAX_CHANGES)) {
            val recomposed = change(row.recomposedBefore, row.now.recomposed)
            val composed = change(row.composedBefore, row.now.composed)
            appendLine("| ${code(row.test)} | ${code(shortName(row.composable))} | $recomposed | $composed |")
        }
        appendMore(comparison.changes.size - MAX_CHANGES)
    }
    appendTestsOnlyIn("a baseline", comparison.testsOnlyBefore)
    appendTestsOnlyIn("this run", comparison.testsOnlyNow)
}

private fun summary(comparison: RecompositionComparison): String {
    val count = if (comparison.changes.isEmpty()) "No composable" else "${comparison.changes.size} composables"
    if (comparison.baselines == 1) {
        return "$count ran more or fewer times than in the baseline, in the tests both runs traced. $ONE_BASELINE"
    }
    val within = when (comparison.withinNoise) {
        0 -> ""
        else -> " ${comparison.withinNoise} more differ by that much or less, as runs of the same code do."
    }
    return "$count ran more or fewer times than in any of the ${comparison.baselines} baselines by more than " +
        "${comparison.noise}, the most the baselines differ from each other.$within"
}

private fun StringBuilder.appendTestsOnlyIn(where: String, tests: List<String>) {
    if (tests.isEmpty()) return
    appendLine()
    appendLine("Only in $where, so not compared: ${tests.joinToString(", ", transform = ::code)}.")
}

private fun change(before: RecompositionComparison.Range, now: Int): String {
    val was = if (before.least == before.most) "${before.most}" else "${before.least}–${before.most}"
    val delta = before.distanceTo(now)
    if (delta == 0) return was
    return "$was → $now (${if (delta > 0) "+" else "−"}${kotlin.math.abs(delta)})"
}
