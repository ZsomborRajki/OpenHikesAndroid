package app.openhikes.buildlogic

/**
 * The files one lint tool's tasks read from a module's screenshot-test sources.
 *
 * @property tool the tool's name, as the failure names it (`ktlint`, `detekt`).
 * @property tasks the tasks of the tool that read those sources; empty when the module has none.
 * @property files the files those tasks read, relative to the module directory.
 */
internal data class LintToolReads(
    val tool: String,
    val tasks: Set<String>,
    val files: Set<String>,
)

/**
 * What [ScreenshotTestLintCoverageTask] decides: the Kotlin files under a module's screenshot-test
 * folders that a lint tool does not read, one message per gap, or none when every file is read.
 *
 * @param suiteFolders `src/<suite>` of each screenshot suite the module declares.
 * @param kotlinFiles every `.kt` file under `src/screenshotTest` and under each suite folder,
 *   relative to the module directory.
 * @param reads what each tool's tasks read.
 */
internal fun screenshotTestLintGaps(
    suiteFolders: Set<String>,
    kotlinFiles: Set<String>,
    reads: List<LintToolReads>,
): List<String> {
    val gaps = mutableListOf<String>()
    val outsideSuites = kotlinFiles.filterNot { file -> suiteFolders.any { file.startsWith("$it/") } }
    if (outsideSuites.isNotEmpty()) {
        gaps += "no screenshot suite is registered for:${outsideSuites.fileList()}"
    }
    for (tool in reads) {
        val unread = kotlinFiles - tool.files
        when {
            unread.isEmpty() -> Unit
            tool.tasks.isEmpty() -> gaps += "${tool.tool} has no task for these sources, so it reads none of:${unread.fileList()}"
            else -> gaps += "${tool.tool} (${tool.tasks.sorted().joinToString()}) does not read:${unread.fileList()}"
        }
    }
    return gaps
}

private fun Collection<String>.fileList(): String = sorted().joinToString(prefix = "\n    ", separator = "\n    ")
