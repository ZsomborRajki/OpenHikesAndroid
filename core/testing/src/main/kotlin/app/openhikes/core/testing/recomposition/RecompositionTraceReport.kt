package app.openhikes.core.testing.recomposition

/**
 * `report.md`: a trace laid out for reading. It leads with what changed against the baselines,
 * when any were given, and with hot spots, then names the report of each area
 * ([RecompositionAreaReport]) and lists every test step by step.
 *
 * A step that only composed new content (a launch, a pushed screen) gets one line, because that is
 * what it should do. A step that recomposed something lists each composable and why, because that
 * is where a state read too high up shows: first the composables whose own state changed, then
 * what they dragged along.
 */
object RecompositionTraceReport {
    internal const val HEADER = "# Recomposition trace"
    private const val MAX_STEP_ROWS = 30
    private const val MAX_HOT_SPOTS = 100

    fun render(trace: RecompositionTrace, comparison: RecompositionComparison?): String = buildString {
        val hotSpots = RecompositionHotSpots.of(trace)
        appendLine(HEADER)
        appendLine()
        appendLine(
            "${trace.tests.size} tests · ${trace.tests.sumOf { it.steps.size }} steps that composed something · " +
                "${hotSpots.size} hot spots"
        )
        appendLine()
        append(LEGEND)
        if (comparison != null) appendComparison(comparison)
        appendHotSpots(hotSpots)
        appendAreas(RecompositionAreas.of(trace))
        appendLine()
        appendLine("## Tests")
        trace.tests.forEach { appendTest(it) }
    }

    private fun StringBuilder.appendHotSpots(hotSpots: List<HotSpot>) {
        val runs = RecompositionHotSpots.RUNS
        appendLine()
        appendLine("## Hot spots")
        appendLine()
        if (hotSpots.isEmpty()) {
            appendLine("No composable's own state changed $runs or more times in a single step.")
            return
        }
        appendLine(
            "A composable whose own state changed $runs or more times in a single step, in one place on " +
                "screen. This is where a recomposition starts; what it drags along is under each test below."
        )
        appendLine()
        appendLine("| Composable | State that changed | Most in one step | Steps | Worst in |")
        appendLine("|---|---|---|---|---|")
        for (spot in hotSpots.take(MAX_HOT_SPOTS)) {
            val where = "${code(spot.test)} at ${code(spot.step.location.ifEmpty { "no test statement" })}"
            val composable = code(shortName(spot.composable))
            appendLine("| $composable | ${reasonText(spot.reason)} | ${spot.worst} | ${spot.steps} | $where |")
        }
        appendMore(hotSpots.size - MAX_HOT_SPOTS)
    }

    private fun StringBuilder.appendAreas(areas: List<RecompositionArea>) {
        if (areas.isEmpty()) return
        appendLine()
        appendLine("## Areas")
        appendLine()
        appendLine("The same counts by the part of the app they are in, each with a report of its own.")
        appendLine()
        appendLine("| Report | Composables whose own state changed | Their runs | Dragged along |")
        appendLine("|---|---|---|---|")
        for (area in areas) {
            val dragged = area.starts.sumOf { it.dragged }
            appendLine(
                "| `areas/${area.name}.md` | ${area.starts.size} | ${area.starts.sumOf {
                    it.runs
                }} | $dragged |"
            )
        }
    }

    private fun StringBuilder.appendTest(test: TracedTest) {
        appendLine()
        appendLine("### ${test.name}")
        appendLine()
        val testMethod = test.name.substringAfter('.').substringBefore(" #")
        for (step in test.steps) {
            val again = step.composables.filter { it.recomposed + it.unobserved > 0 }
            val composed = "composed ${step.composed} bodies of ${step.composables.count {
                it.composed > 0
            }} composables"
            if (again.isEmpty()) {
                appendLine("${step.index}. ${heading(step, testMethod)}: $composed.")
            } else {
                val ran = again.sumOf { it.recomposed + it.unobserved }
                val also = if (step.composed > 0) ", and $composed" else ""
                val what = "recomposed $ran bodies of ${again.size} composables$also"
                appendLine("${step.index}. ${heading(step, testMethod)}: $what.")
                appendRecomposed(again)
            }
        }
    }

    /** Where a recomposition starts comes first: the rows it dragged along may run past the cut. */
    private fun StringBuilder.appendRecomposed(recomposed: List<ComposableCount>) {
        val again = recomposed.sortedByDescending { count -> count.causes.any { it.ownState } }
        appendLine()
        appendLine("   | Composable | Recomposed | Most in one place | Why |")
        appendLine("   |---|---|---|---|")
        for (count in again.take(MAX_STEP_ROWS)) {
            val runs = count.recomposed + count.unobserved
            appendLine("   | ${code(shortName(count.composable))} | $runs | ${count.hottest} | ${why(count)} |")
        }
        if (again.size > MAX_STEP_ROWS) {
            appendLine()
            appendLine("   …and ${again.size - MAX_STEP_ROWS} more, in `recompositions.tsv`.")
        }
        appendLine()
    }

    private fun heading(step: TracedStep, testMethod: String): String {
        if (step.location.isEmpty()) return "Outside a test method (a rule, or the launch before the first statement)"
        val where = if (step.method == testMethod) "" else " in ${code(step.method)}"
        val statement = step.statement?.let { " ${code(it)}" }.orEmpty()
        return "${code(step.location)}$where$statement"
    }

    private fun why(count: ComposableCount): String = count.causes.joinToString("; ") { cause ->
        if (count.causes.size == 1) causeText(cause) else "${causeText(cause)} ×${cause.runs}"
    }

    internal val LEGEND = """
        |Which of the app's composables each statement of each test made run, and why. A composable is
        |listed when its body ran; one that Compose skipped is not.
        |
        |- **Composed**: it was not on screen before. A launch, a pushed screen, a row scrolled in.
        |- **Recomposed**: it was there and ran again. *Why* names the state it reads that changed, by
        |  the type the state holds, or `under` the composable around it whose state changed and which
        |  could not skip it.
        |- `invalidate()` is a scope invalidated by hand, nearly always a content lambda that its parent
        |  built anew with different captures. It did not start anything: `under` names what did.
        |
        |A count is a question, not a verdict. A leaf that shows a ticking value should run once a tick;
        |the root of a screen should not run because a GPS fix arrived. Look for a composable that runs
        |in a step that has nothing to do with it, or once per fix, frame or keystroke.
        |
    """.trimMargin()
}
