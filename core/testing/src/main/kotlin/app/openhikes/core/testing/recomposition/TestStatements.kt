package app.openhikes.core.testing.recomposition

import java.io.File

/** Finds the source text of a test statement, so a step reads as what the test did rather than a line number. */
fun interface TestStatements {
    /**
     * @param sourcePath the file under a source root, as `app/openhikes/RecordingJourneyTest.kt`.
     * @return null when the file is not there to read.
     */
    fun statement(moduleDirectory: String, sourcePath: String, line: Int): String?
}

/** Reads statements from the unit-test sources of the module a test ran in. */
class SourceFileStatements : TestStatements {
    private val files = HashMap<String, List<String>?>()

    override fun statement(moduleDirectory: String, sourcePath: String, line: Int): String? {
        if (sourcePath.isEmpty()) return null
        val lines = files.getOrPut("$moduleDirectory/$sourcePath") {
            sourceRoots.map { File(moduleDirectory, "$it/$sourcePath") }.firstOrNull(File::isFile)?.readLines()
        }
        return lines?.let { statementAt(it, line) }
    }

    companion object {
        private val sourceRoots = listOf("src/test/kotlin", "src/test/java")
        private const val MAX_LINES = 4
        private const val MAX_LENGTH = 110

        /**
         * The statement the [line] (counted from 1) belongs to. A call chain broken over lines
         * reports the line of the call under way, which alone reads `.performClick()`, so the
         * lines above a continuation are joined on.
         */
        fun statementAt(lines: List<String>, line: Int): String? {
            var index = line - 1
            if (index !in lines.indices) return null
            val parts = ArrayDeque(listOf(lines[index].trim()))
            while (index > 0 && parts.size < MAX_LINES && parts.first().isContinuation()) {
                index--
                parts.addFirst(lines[index].trim())
            }
            val statement = parts.joinToString("")
            return if (statement.length <= MAX_LENGTH) statement else statement.take(MAX_LENGTH - 1) + "…"
        }

        private fun String.isContinuation(): Boolean = startsWith(".") || startsWith(")") || startsWith("?.")
    }
}
