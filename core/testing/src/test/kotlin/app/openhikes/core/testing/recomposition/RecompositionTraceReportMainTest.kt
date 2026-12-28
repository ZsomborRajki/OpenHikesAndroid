package app.openhikes.core.testing.recomposition

import com.google.common.truth.Truth.assertThat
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
}
