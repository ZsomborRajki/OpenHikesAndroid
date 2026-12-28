package app.openhikes.core.testing.recomposition

/** `areas/<area>.md`: what one part of the app recomposed over a whole trace, the costliest first. */
object RecompositionAreaReport {
    private const val MAX_STARTS = 60
    private const val MAX_DRAGGED = 100
    private const val MAX_STATES = 4

    internal fun header(name: String): String = "# Recomposition trace: $name"

    fun render(area: RecompositionArea): String = buildString {
        appendLine(header(area.name))
        appendLine()
        append(LEGEND)
        appendStarts(area.starts)
        appendDragged(area.dragged)
    }

    private fun StringBuilder.appendStarts(starts: List<RecompositionStart>) {
        appendLine()
        appendLine("## Where recompositions start")
        appendLine()
        if (starts.isEmpty()) {
            appendLine("No composable here had state of its own change.")
            return
        }
        appendLine("| Composable | State that changed | Runs | Steps | Dragged along | Costliest at |")
        appendLine("|---|---|---|---|---|---|")
        for (start in starts.take(MAX_STARTS)) {
            val more = if (start.states.size > MAX_STATES) " and ${start.states.size - MAX_STATES} more" else ""
            val states = start.states.take(MAX_STATES).joinToString("; ", transform = ::reasonText) + more
            appendLine(
                "| ${code(shortName(start.composable))} | $states | ${start.runs} | ${start.steps} | " +
                    "${start.dragged} | ${place(start.test, start.step)} |"
            )
        }
        appendMore(starts.size - MAX_STARTS)
    }

    private fun StringBuilder.appendDragged(dragged: List<DraggedAlong>) {
        appendLine()
        appendLine("## What could not be skipped")
        appendLine()
        if (dragged.isEmpty()) {
            appendLine("Nothing here ran again because of a composable above it.")
            return
        }
        appendLine("| Composable | Arguments that differ | Started by | Runs | Steps | Most in one place | Worst at |")
        appendLine("|---|---|---|---|---|---|---|")
        for (row in dragged.take(MAX_DRAGGED)) {
            appendLine(
                "| ${code(shortName(row.composable))} | ${row.arguments.ifEmpty { "not known" }} | " +
                    "${row.startedBy?.let { code(shortName(it)) } ?: "not known"} | ${row.runs} | ${row.steps} | " +
                    "${row.hottest} | ${place(row.test, row.step)} |"
            )
        }
        appendMore(dragged.size - MAX_DRAGGED)
    }

    private fun place(test: String, step: TracedStep): String =
        "${code(test)} at ${code(step.location.ifEmpty { "no test statement" })}"

    internal val LEGEND = """
        |Every test of the run that showed this part of the app, summed.
        |
        |- **Where recompositions start** lists composables that read a state that changed. *Dragged
        |  along* counts the other bodies that ran because of it: a high figure is a state read too
        |  far up, or one that changes more often than what is drawn from it.
        |- **What could not be skipped** lists composables that ran only because one above them did.
        |  *Arguments that differ* counts from 1 in the order they are declared, an extension receiver
        |  first; one of an unstable type differs when it is a new object, however equal. The trace
        |  covers up to 20 positions. `none` means the compiler reported no differing argument in
        |  those positions. A composition local change can cause such a run.
        |  *Not known* is a body with no scope of its own (it returns a value or is inline), or a
        |  content lambda its parent built anew.
        |
        |A count is a question, not a verdict: a leaf that shows a ticking value should run once a tick.
        |
    """.trimMargin()
}
