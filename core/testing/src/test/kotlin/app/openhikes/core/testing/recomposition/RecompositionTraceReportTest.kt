package app.openhikes.core.testing.recomposition

import app.openhikes.core.testing.recomposition.RecompositionCounts.Total
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecompositionTraceReportTest {
    private val statements = TestStatements { _, _, line -> if (line == 42) "locationFeed.emit(fix)" else null }

    private val trace = RecompositionTrace.of(
        listOf(
            traceRow(SHELL, RecompositionKind.COMPOSED, step = 1),
            traceRow(ROW, RecompositionKind.COMPOSED, runs = 8, step = 1),
            traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 3, cause = "State<TrailWalkSessionState>", step = 2),
            traceRow(ROW, RecompositionKind.PARENT, runs = 8, hottest = 1, cause = "under $SHELL", step = 2),
            traceRow(STATS, RecompositionKind.INVALIDATED, runs = 2, cause = "State<RecordingStats>", step = 2)
        ),
        statements
    )

    @Test
    fun aStepThatOnlyComposedNewContentIsOneLine() {
        val report = RecompositionTraceReport.render(trace, comparison = null)

        assertThat(report).contains("1. `WalkJourneyTest.kt:41`: composed 9 bodies of 2 composables.")
    }

    @Test
    fun aStepThatRecomposedListsEachComposableWithItsReason() {
        val report = RecompositionTraceReport.render(trace, comparison = null)

        assertThat(report).contains(
            "2. `WalkJourneyTest.kt:42` `locationFeed.emit(fix)`: recomposed 13 bodies of 3 composables."
        )
        assertThat(report).contains(
            "   | `core.ui.components.HikeRow (HikeRow.kt:60)` | 8 | 1 | " +
                "under `shell.OpenHikesApp (OpenHikesApp.kt:185)` |"
        )
        assertThat(report).contains(
            "   | `shell.OpenHikesApp (OpenHikesApp.kt:185)` | 3 | 3 | `State<TrailWalkSessionState>` |"
        )
    }

    @Test
    fun theReportLeadsWithItsTotalsAndTheHotSpots() {
        val report = RecompositionTraceReport.render(trace, comparison = null)

        assertThat(report).contains("1 tests · 2 steps that composed something · 1 hot spots")
        assertThat(report).contains(
            "| `shell.OpenHikesApp (OpenHikesApp.kt:185)` | `State<TrailWalkSessionState>` | 3 | 1 | " +
                "`WalkJourneyTest.fixesMoveTheFigure` at `WalkJourneyTest.kt:42` |"
        )
        assertThat(report).doesNotContain("## Against the baseline")
        assertThat(report.indexOf("## Hot spots")).isLessThan(report.indexOf("## Tests"))
    }

    @Test
    fun whereARecompositionStartsIsListedBeforeWhatItDraggedAlong() {
        val report = RecompositionTraceReport.render(trace, comparison = null)

        val shell = report.indexOf("   | `shell.OpenHikesApp (OpenHikesApp.kt:185)` | 3 |")
        val stats = report.indexOf("   | `feature.recording.RecordingStats (RecordingStats.kt:40)` | 2 |")
        val row = report.indexOf("   | `core.ui.components.HikeRow (HikeRow.kt:60)` | 8 |")
        assertThat(shell).isAtLeast(0)
        assertThat(shell).isLessThan(row)
        assertThat(stats).isLessThan(row)
    }

    @Test
    fun aComposableThatCouldNotBeSkippedSaysWhichArgumentsDiffer() {
        val dragged = RecompositionTrace.of(
            listOf(
                traceRow(ROW, RecompositionKind.PARENT, cause = "under $SHELL", arguments = "2, 4"),
                traceRow(STATS, RecompositionKind.PARENT, cause = "under $SHELL", arguments = "none")
            ),
            statements
        )

        val report = RecompositionTraceReport.render(dragged, comparison = null)

        assertThat(report).contains("| under `shell.OpenHikesApp (OpenHikesApp.kt:185)`, arguments 2, 4 differ |")
        assertThat(report).contains("| under `shell.OpenHikesApp (OpenHikesApp.kt:185)`, no argument change reported |")
        assertThat(RecompositionCounts.encode(dragged)).contains("under $SHELL, arguments 2, 4 differ ×1")
    }

    @Test
    fun theOverviewCountsRunsAtOnePlaceAcrossArgumentChanges() {
        val traced = RecompositionTrace.of(
            listOf(
                traceRow(ROW, RecompositionKind.PARENT, runs = 2, hottest = 2, cause = "under $SHELL", arguments = "1")
                    .copy(hottestForComposable = 3),
                traceRow(ROW, RecompositionKind.PARENT, cause = "under $SHELL", arguments = "2")
                    .copy(hottestForComposable = 3)
            ),
            statements
        )

        val report = RecompositionTraceReport.render(traced, comparison = null)
        val area = RecompositionAreaReport.render(RecompositionAreas.of(traced).single { it.name == "core.ui" })

        assertThat(report).contains("| `core.ui.components.HikeRow (HikeRow.kt:60)` | 3 | 3 |")
        assertThat(area).contains("| 1 | `shell.OpenHikesApp (OpenHikesApp.kt:185)` | 2 | 1 | 2 |")
        assertThat(area).contains("| 2 | `shell.OpenHikesApp (OpenHikesApp.kt:185)` | 1 | 1 | 1 |")
    }

    @Test
    fun theReportNamesTheReportOfEachArea() {
        val report = RecompositionTraceReport.render(trace, comparison = null)

        assertThat(report).contains("| `areas/shell.md` | 1 | 3 | 8 |")
        assertThat(report).contains("| `areas/feature.recording.md` | 1 | 2 | 0 |")
        assertThat(report.indexOf("## Areas")).isLessThan(report.indexOf("## Tests"))
    }

    @Test
    fun aStepInASetUpMethodSaysSo() {
        val setUp = RecompositionTrace.of(
            listOf(
                traceRow(SHELL, step = 1, stepMethod = "setUp"),
                traceRow(SHELL, RecompositionKind.INVALIDATED, cause = "State<Boolean>", step = 2)
            ),
            statements
        )

        val report = RecompositionTraceReport.render(setUp, comparison = null)

        assertThat(report).contains("1. `WalkJourneyTest.kt:41` in `setUp`: composed 1 bodies of 1 composables.")
        assertThat(report).contains("No composable's own state changed 3 or more times in a single step.")
    }

    @Test
    fun aBaselineIsComparedBeforeAnythingElse() {
        val before = mapOf(
            "WalkJourneyTest.fixesMoveTheFigure" to
                mapOf(SHELL to Total(1, 9), ROW to Total(8, 8), STATS to Total(0, 2)),
            "WalkJourneyTest.walkEnds" to mapOf(SHELL to Total(1, 0))
        )
        val comparison = RecompositionComparison.between(listOf(before), RecompositionCounts.totals(trace))

        val report = RecompositionTraceReport.render(trace, comparison)

        assertThat(report).contains("1 composables ran more or fewer times than in the baseline, in the tests both")
        assertThat(report).contains("give two baselines")
        assertThat(report).contains(
            "| `WalkJourneyTest.fixesMoveTheFigure` | `shell.OpenHikesApp (OpenHikesApp.kt:185)` | 9 → 3 (−6) | 1 |"
        )
        assertThat(report).contains("Only in a baseline, so not compared: `WalkJourneyTest.walkEnds`.")
        assertThat(report.indexOf("## Against the baseline")).isLessThan(report.indexOf("## Hot spots"))
    }

    @Test
    fun severalBaselinesShowTheRangeTheyCountedAndTheNoiseBetweenThem() {
        val name = "WalkJourneyTest.fixesMoveTheFigure"
        val first = mapOf(name to mapOf(SHELL to Total(1, 9), ROW to Total(8, 8), STATS to Total(0, 3)))
        val second = mapOf(name to mapOf(SHELL to Total(1, 12), ROW to Total(8, 6), STATS to Total(0, 4)))
        val comparison = RecompositionComparison.between(listOf(first, second), RecompositionCounts.totals(trace))

        val report = RecompositionTraceReport.render(trace, comparison)

        assertThat(report).contains(
            "1 composables ran more or fewer times than in any of the 2 baselines by more than 3, the most the " +
                "baselines differ from each other. 1 more differ by that much or less, as runs of the same code do."
        )
        assertThat(report).contains("| `shell.OpenHikesApp (OpenHikesApp.kt:185)` | 9–12 → 3 (−6) | 1 |")
        assertThat(report).doesNotContain("give two baselines")
    }

    @Test
    fun aBaselineWithTheSameCountsSaysNothingChanged() {
        val totals = RecompositionCounts.totals(trace)

        val report = RecompositionTraceReport.render(trace, RecompositionComparison.between(listOf(totals), totals))

        assertThat(report).contains("No composable ran more or fewer times than in the baseline")
    }

    @Test
    fun aContentLambdaItsParentRebuiltNamesWhatStartedIt() {
        val rebuilt = RecompositionTrace.of(
            listOf(traceRow(STATS, RecompositionKind.INVALIDATED, cause = "invalidate() under $SHELL")),
            statements
        )

        val report = RecompositionTraceReport.render(rebuilt, comparison = null)

        assertThat(report).contains("| `invalidate()` under `shell.OpenHikesApp (OpenHikesApp.kt:185)` |")
        assertThat(report).contains("No composable's own state changed 3 or more times in a single step.")
    }
}
