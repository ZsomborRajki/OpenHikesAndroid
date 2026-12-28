package app.openhikes.core.testing.recomposition

import java.io.File
import java.nio.file.Files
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
    val baselines = options[BASELINE_OPTION].orEmpty().split(',').filter(String::isNotBlank).map(::File)
    val report = File(directory, "report.md")
    val counts = File(directory, "recompositions.tsv")
    val areas = File(directory, "areas")
    if (rows.isEmpty()) {
        report.removeGenerated(RecompositionTraceReport.HEADER, baselines, RecompositionTraceReport.LEGEND)
        counts.removeGenerated(RecompositionCounts.HEADER, baselines)
        clearAreas(areas, baselines)
        println("Recomposition trace: no test composed anything under ${File(directory, "raw")}.")
        println("Run unit tests with -Popenhikes.recompositionTrace to record one.")
        return
    }
    val trace = RecompositionTrace.of(rows, SourceFileStatements())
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
    report.writeText(RecompositionTraceReport.render(trace, comparison))
    counts.writeText(RecompositionCounts.encode(trace))
    areas.mkdirs()
    clearAreas(areas, baselines)
    for (area in RecompositionAreas.of(trace)) {
        File(areas, "${area.name}.md").writeText(RecompositionAreaReport.render(area))
    }
    val hotSpots = RecompositionHotSpots.of(trace).size
    val changed = comparison?.let { ", ${it.changes.size} composables outside the baseline" }.orEmpty()
    println("Recomposition trace: ${trace.tests.size} tests, $hotSpots hot spots$changed.")
    println("  ${report.absolutePath}")
}

private fun clearAreas(directory: File, baselines: List<File>) {
    if (Files.isSymbolicLink(directory.toPath())) return
    directory.listFiles { file -> file.extension == "md" }.orEmpty().forEach { file ->
        val header = RecompositionAreaReport.header(file.nameWithoutExtension)
        file.removeGenerated(header, baselines, RecompositionAreaReport.LEGEND)
    }
}

/** A custom trace folder can hold notes or a baseline alongside the generated files. */
private fun File.removeGenerated(header: String, baselines: List<File>, legend: String? = null) {
    if (!isFile || Files.isSymbolicLink(toPath()) || baselines.any { it.canonicalFile == canonicalFile }) return
    val generated = bufferedReader().use { reader ->
        // The summary report has a line of totals before the legend. Area reports go straight to it.
        val heading = reader.readLine()
        val content = reader.lineSequence().filter(String::isNotBlank).take(2)
        heading == header && (legend == null || legend.substringBefore('\n') in content)
    }
    if (generated) Files.delete(toPath())
}
