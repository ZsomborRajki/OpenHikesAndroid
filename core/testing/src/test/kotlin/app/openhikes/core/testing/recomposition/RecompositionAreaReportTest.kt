package app.openhikes.core.testing.recomposition

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecompositionAreaReportTest {
    private fun reportOf(area: String, vararg rows: RecompositionTraceRow): String {
        val trace = RecompositionTrace.of(rows.toList(), TestStatements { _, _, _ -> null })
        return RecompositionAreaReport.render(RecompositionAreas.of(trace).single { it.name == area })
    }

    @Test
    fun aStartNamesItsStatesAndWhatItCost() {
        val report = reportOf(
            "shell",
            traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 3, cause = "State<TrailWalkSessionState>"),
            traceRow(ROW, RecompositionKind.PARENT, runs = 8, hottest = 2, cause = "under $SHELL", arguments = "2, 4")
        )

        assertThat(report).startsWith("# Recomposition trace: shell\n")
        assertThat(report).contains(
            "| `shell.OpenHikesApp (OpenHikesApp.kt:185)` | `State<TrailWalkSessionState>` | 3 | 1 | 8 | " +
                "`WalkJourneyTest.fixesMoveTheFigure` at `WalkJourneyTest.kt:41` |"
        )
        assertThat(report).contains(
            "| `core.ui.components.HikeRow (HikeRow.kt:60)` | 2, 4 | `shell.OpenHikesApp (OpenHikesApp.kt:185)` | " +
                "8 | 1 | 2 | `WalkJourneyTest.fixesMoveTheFigure` at `WalkJourneyTest.kt:41` |"
        )
    }

    @Test
    fun whatIsNotKnownIsSaidToBe() {
        val report = reportOf("core.ui", traceRow(ROW, RecompositionKind.PARENT))

        assertThat(report).contains("No composable here had state of its own change.")
        assertThat(report).contains("| `core.ui.components.HikeRow (HikeRow.kt:60)` | not known | not known | 1 |")
    }

    @Test
    fun anAreaWhereEverythingCouldBeSkippedSaysSo() {
        val report =
            reportOf("feature.recording", traceRow(STATS, RecompositionKind.INVALIDATED, cause = "State<Int>"))

        assertThat(report).contains("Nothing here ran again because of a composable above it.")
    }

    @Test
    fun onlyTheFirstStatesAreSpelledOut() {
        val rows = listOf("Int", "Long", "Float", "Boolean", "Color").map {
            traceRow(STATS, RecompositionKind.INVALIDATED, cause = "State<$it>")
        }

        assertThat(reportOf("feature.recording", *rows.toTypedArray())).contains("`State<Int>` and 1 more |")
    }
}
