package app.openhikes.core.testing.recomposition

import java.io.File
import kotlin.system.exitProcess

private const val TRACE_OPTION = "--trace"
private const val BASELINE_OPTION = "--baseline"
private const val BAD_ARGUMENTS = 2

/**
 * Turns the raw traces the test JVMs of a run left in `<trace>/raw` into `<trace>/report.md`,
 * `<trace>/recompositions.tsv` and one `<trace>/areas/<area>.md` for each part of the app. Run by
 * the `recompositionTraceReport` Gradle task:
 *
 * ```
 * --trace <folder> [--baseline <recompositions.tsv of another run>[,<of a second run>…]]
 * ```
 */
fun main(arguments: Array<String>) {
    val options = arguments.toList().chunked(2).associate { it.first() to it.getOrNull(1) }
    val directory = options[TRACE_OPTION]?.let(::File)
    if (directory == null || options.keys.any { it != TRACE_OPTION && it != BASELINE_OPTION }) {
        System.err.println("Usage: $TRACE_OPTION <folder> [$BASELINE_OPTION <recompositions.tsv>[,<another>…]]")
        exitProcess(BAD_ARGUMENTS)
    }
    val rows = File(directory, "raw").listFiles { file -> file.extension == "tsv" }.orEmpty()
        .sortedBy { it.name }
        .flatMap { it.readLines() }
        .mapNotNull(RecompositionTraceRow::decode)
    if (rows.isEmpty()) {
        println("Recomposition trace: no test composed anything under ${File(directory, "raw")}.")
        println("Run unit tests with -Popenhikes.recompositionTrace to record one.")
        return
    }
    val trace = RecompositionTrace.of(rows, SourceFileStatements())
    val baselines = options[BASELINE_OPTION].orEmpty().split(',').filter(String::isNotBlank).map(::File)
    baselines.firstOrNull { !it.isFile }?.let { missing ->
        System.err.println("No baseline at $missing")
        exitProcess(BAD_ARGUMENTS)
    }
    val comparison = baselines.takeIf { it.isNotEmpty() }?.let { files ->
        RecompositionComparison.between(
            files.map { RecompositionCounts.totalsOf(it.readText()) },
            RecompositionCounts.totals(trace)
        )
    }
    val report = File(directory, "report.md").apply { writeText(RecompositionTraceReport.render(trace, comparison)) }
    File(directory, "recompositions.tsv").writeText(RecompositionCounts.encode(trace))
    writeAreas(File(directory, "areas"), RecompositionAreas.of(trace))
    val hotSpots = RecompositionHotSpots.of(trace).size
    val changed = comparison?.let { ", ${it.changes.size} composables outside the baseline" }.orEmpty()
    println("Recomposition trace: ${trace.tests.size} tests, $hotSpots hot spots$changed.")
    println("  ${report.absolutePath}")
}

/** One file an area, without those an earlier run left for areas this one did not reach. */
private fun writeAreas(directory: File, areas: List<RecompositionArea>) {
    directory.mkdirs()
    directory.listFiles { file -> file.extension == "md" }.orEmpty().forEach { it.delete() }
    for (area in areas) File(directory, "${area.name}.md").writeText(RecompositionAreaReport.render(area))
}
