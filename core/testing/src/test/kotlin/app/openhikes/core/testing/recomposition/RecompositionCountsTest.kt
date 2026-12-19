package app.openhikes.core.testing.recomposition

import app.openhikes.core.testing.recomposition.RecompositionCounts.Total
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecompositionCountsTest {
    private val trace = RecompositionTrace.of(
        listOf(
            traceRow(SHELL, RecompositionKind.COMPOSED, step = 1),
            traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 2, cause = "State<MapChromeUiState>", step = 2),
            traceRow(SHELL, RecompositionKind.PARENT, runs = 1, step = 3),
            traceRow(STATS, RecompositionKind.INVALIDATED, runs = 4, cause = "State<RecordingStats>", step = 2),
            traceRow(ROW, RecompositionKind.COMPOSED, runs = 3, testMethod = "listShowsHikes")
        ),
        TestStatements { _, _, _ -> null }
    )

    @Test
    fun totalsSumAComposableOverTheStepsOfEachTest() {
        assertThat(RecompositionCounts.totals(trace)).containsExactly(
            "WalkJourneyTest.fixesMoveTheFigure",
            mapOf(SHELL to Total(composed = 1, recomposed = 3), STATS to Total(composed = 0, recomposed = 4)),
            "WalkJourneyTest.listShowsHikes",
            mapOf(ROW to Total(composed = 3, recomposed = 0))
        )
    }

    @Test
    fun theTableReadsBackAsTheSameTotals() {
        val table = RecompositionCounts.encode(trace)

        assertThat(RecompositionCounts.totalsOf(table)).isEqualTo(RecompositionCounts.totals(trace))
    }

    @Test
    fun theTableHasAHeadingAndALineForEachComposableInEachStep() {
        val lines = RecompositionCounts.encode(trace).trim().lines()

        assertThat(lines.first()).startsWith("test\tstep\tcomposable\t")
        assertThat(lines).hasSize(6)
        assertThat(lines).contains(
            "WalkJourneyTest.fixesMoveTheFigure\t2 WalkJourneyTest.kt:42\t$STATS\t0\t4\t0\t4\tState<RecordingStats> ×4"
        )
    }

    @Test
    fun aRunNothingObservedCountsAsARecomposition() {
        val unobserved = RecompositionTrace.of(
            listOf(traceRow(SHELL, RecompositionKind.UNOBSERVED, runs = 2)),
            TestStatements { _, _, _ -> null }
        )

        val expected =
            mapOf("WalkJourneyTest.fixesMoveTheFigure" to mapOf(SHELL to Total(composed = 0, recomposed = 2)))
        assertThat(RecompositionCounts.totals(unobserved)).isEqualTo(expected)
        assertThat(RecompositionCounts.totalsOf(RecompositionCounts.encode(unobserved))).isEqualTo(expected)
    }

    @Test
    fun linesThatAreNotCountsArePassedOver() {
        assertThat(RecompositionCounts.totalsOf("test\tstep\n\nnot a table\n")).isEmpty()
    }
}
