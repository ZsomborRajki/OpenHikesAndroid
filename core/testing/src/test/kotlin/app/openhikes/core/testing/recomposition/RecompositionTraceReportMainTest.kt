package app.openhikes.core.testing.recomposition

import com.google.common.truth.Truth.assertThat
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecompositionTraceReportMainTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun anEmptyRunRemovesOnlyThePreviousReports() {
        val personalNotes = "# Recomposition trace: notes\n\nKeep these notes"
        val notes = folder.newFolder("areas").resolve("notes.md").apply { writeText(personalNotes) }
        val baseline = folder.newFile("baseline.tsv").apply { writeText("Previous counts") }
        val arguments = arrayOf("--trace", folder.root.path, "--baseline", baseline.path)
        val raw = folder.newFolder("raw").resolve("test.tsv")
        raw.writeText(traceRow(SHELL, RecompositionKind.INVALIDATED, cause = "State<Boolean>").encode())
        val outputs = listOf("report.md", "recompositions.tsv", "areas/shell.md").map(folder.root::resolve)

        main(arguments)
        outputs.forEach { assertThat(it.isFile).isTrue() }

        check(raw.delete())
        main(arguments)

        outputs.forEach { assertThat(it.exists()).isFalse() }
        assertThat(notes.readText()).isEqualTo(personalNotes)
        assertThat(baseline.readText()).isEqualTo("Previous counts")
    }

    @Test
    fun unrelatedFilesWithTheOutputNamesSurviveWhenThereAreNoValidRows() {
        val personalNotes = "# Recomposition trace\n\nNotes"
        val notes = folder.newFile("report.md").apply { writeText(personalNotes) }
        val table = folder.newFile("recompositions.tsv").apply { writeText("Other data") }
        folder.newFolder("raw").resolve("test.tsv").writeText("Truncated row")

        main(arrayOf("--trace", folder.root.path))

        assertThat(notes.readText()).isEqualTo(personalNotes)
        assertThat(table.readText()).isEqualTo("Other data")
    }

    @Test
    fun anEmptyRunKeepsThePreviousCountsWhenNamedAsABaseline() {
        val raw = folder.newFolder("raw").resolve("test.tsv")
        raw.writeText(traceRow(SHELL).encode())
        main(arrayOf("--trace", folder.root.path))
        val baseline = folder.root.resolve("recompositions.tsv")
        val previous = baseline.readText()

        check(raw.delete())
        main(arrayOf("--trace", folder.root.path, "--baseline", baseline.path))

        assertThat(baseline.readText()).isEqualTo(previous)
        assertThat(folder.root.resolve("report.md").exists()).isFalse()
    }

    @Test
    fun aSecondRunRefreshesReportsAndPrunesAreasThatDidNotRecompose() {
        val raw = writeShellTrace()
        val arguments = arrayOf("--trace", folder.root.path)
        main(arguments)
        val shell = folder.root.resolve("areas/shell.md")
        assertThat(shell.exists()).isTrue()
        val previous = shell.readText()
        raw.writeText(traceRow(SHELL, RecompositionKind.INVALIDATED, cause = "State<Int>").encode())
        main(arguments)
        assertThat(shell.readText()).isNotEqualTo(previous)

        raw.writeText(traceRow(STATS, RecompositionKind.INVALIDATED, cause = "State<Boolean>").encode())
        main(arguments)

        assertThat(shell.exists()).isFalse()
        assertThat(folder.root.resolve("areas/feature.recording.md").isFile).isTrue()
        assertThat(folder.root.resolve("report.md").readText()).contains("RecordingStats")
        assertThat(folder.root.resolve("recompositions.tsv").readText()).contains(STATS)
    }

    @Test
    fun aSelectedBaselineBlocksReplacementOfThePreviousCounts() {
        val raw = writeShellTrace()
        main(arrayOf("--trace", folder.root.path))
        val baseline = folder.root.resolve("recompositions.tsv")
        val previous = baseline.readText()
        raw.writeText(traceRow(STATS).encode())

        assertThrows(FileAlreadyExistsException::class.java) {
            main(arrayOf("--trace", folder.root.path, "--baseline", baseline.path))
        }
        assertThat(baseline.readText()).isEqualTo(previous)
        assertThat(folder.root.resolve("areas/shell.md").isFile).isTrue()
    }

    @Test
    fun outputLinksNeverWriteThroughToNotes() {
        val raw = writeShellTrace()
        val notes = folder.newFile("notes.md").apply { writeText("Notes") }
        folder.newFolder("areas")
        for (path in listOf("areas/shell.md", "recompositions.tsv", "report.md")) {
            val link = folder.root.resolve(path).toPath()
            Files.createSymbolicLink(link, notes.toPath())
            val failure = assertThrows(FileAlreadyExistsException::class.java) {
                main(arrayOf("--trace", folder.root.path))
            }
            assertThat(failure.file).isEqualTo(link.toString())
            assertThat(Files.isSymbolicLink(link)).isTrue()
        }
        check(raw.delete())
        main(arrayOf("--trace", folder.root.path))

        assertThat(notes.readText()).isEqualTo("Notes")
    }

    @Test
    fun aLinkedAreaDirectoryIsNeverUsedForOutput() {
        val raw = writeShellTrace()
        val other = folder.newFolder("other")
        val link = folder.root.resolve("areas").toPath()
        Files.createSymbolicLink(link, other.toPath())

        assertThrows(FileAlreadyExistsException::class.java) { main(arrayOf("--trace", folder.root.path)) }
        check(raw.delete())
        main(arrayOf("--trace", folder.root.path))

        assertThat(Files.isSymbolicLink(link)).isTrue()
        assertThat(other.listFiles()).isEmpty()
    }

    @Test
    fun anUnrelatedFileAtAnyDestinationBlocksReplacement() {
        writeShellTrace()
        folder.newFolder("areas")
        for (path in listOf("report.md", "recompositions.tsv", "areas/shell.md")) {
            val notes = folder.root.resolve(path).apply { writeText("My notes") }
            val failure = assertThrows(FileAlreadyExistsException::class.java) {
                main(arrayOf("--trace", folder.root.path))
            }
            assertThat(failure.file).isEqualTo(notes.path)
            assertThat(notes.readText()).isEqualTo("My notes")
            check(notes.delete())
        }
    }

    private fun writeShellTrace() = folder.newFolder("raw").resolve("test.tsv").apply {
        writeText(traceRow(SHELL, RecompositionKind.INVALIDATED, cause = "State<Boolean>").encode())
    }
}
