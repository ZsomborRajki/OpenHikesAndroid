package app.openhikes.core.testing.recomposition

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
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
    val previous = generatedFiles(report, counts, areas, baselines)
    if (rows.isEmpty()) {
        previous.forEach { Files.delete(it.toPath()) }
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
    val byArea = RecompositionAreas.of(trace).associateBy { File(areas, "${it.name}.md") }
    if (Files.isSymbolicLink(areas.toPath())) throw FileAlreadyExistsException(areas.path)
    Files.createDirectories(areas.toPath())
    require(byArea.keys.all { it.parentFile == areas }) { "Expected a single file name per area" }
    val destinations = listOf(report, counts) + byArea.keys
    replaceReports(previous, destinations)
    report.createReport(RecompositionTraceReport.render(trace, comparison))
    counts.createReport(RecompositionCounts.encode(trace))
    for ((file, area) in byArea) file.createReport(RecompositionAreaReport.render(area))
    val hotSpots = RecompositionHotSpots.of(trace).size
    val changed = comparison?.let { ", ${it.changes.size} composables outside the baseline" }.orEmpty()
    println("Recomposition trace: ${trace.tests.size} tests, $hotSpots hot spots$changed.")
    println("  ${report.absolutePath}")
}

/** Refuse collisions before removing any earlier reports. CREATE_NEW also guards the write itself. */
private fun replaceReports(previous: List<File>, destinations: List<File>) {
    for (file in destinations) {
        if (file !in previous && Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw FileAlreadyExistsException(file.path)
        }
    }
    previous.forEach { Files.delete(it.toPath()) }
}

private fun File.createReport(text: String) {
    Files.writeString(toPath(), text, StandardOpenOption.CREATE_NEW)
}

private fun generatedFiles(report: File, counts: File, areas: File, baselines: List<File>): List<File> = buildList {
    if (report.isGenerated(RecompositionTraceReport.HEADER, baselines, RecompositionTraceReport.LEGEND)) add(report)
    if (counts.isGenerated(RecompositionCounts.HEADER, baselines)) add(counts)
    if (Files.isSymbolicLink(areas.toPath())) return@buildList
    areas.listFiles { file -> file.extension == "md" }.orEmpty().forEach { file ->
        val header = RecompositionAreaReport.header(file.nameWithoutExtension)
        if (file.isGenerated(header, baselines, RecompositionAreaReport.LEGEND)) add(file)
    }
}

/** A custom trace folder can hold notes or a baseline alongside the generated files. */
private fun File.isGenerated(header: String, baselines: List<File>, legend: String? = null): Boolean {
    val regular = Files.isRegularFile(toPath(), LinkOption.NOFOLLOW_LINKS)
    if (!regular || baselines.any { it.canonicalFile == canonicalFile }) return false
    return bufferedReader().use { reader ->
        // The summary report has a line of totals before the legend. Area reports go straight to it.
        val heading = reader.readLine()
        val content = reader.lineSequence().filter(String::isNotBlank).take(2)
        heading == header && (legend == null || legend.substringBefore('\n') in content)
    }
}
