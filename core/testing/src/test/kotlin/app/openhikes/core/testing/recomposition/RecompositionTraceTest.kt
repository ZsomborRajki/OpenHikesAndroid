package app.openhikes.core.testing.recomposition

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecompositionTraceTest {
    private val noSources = TestStatements { _, _, _ -> null }

    @Test
    fun aComposableIsSummedOverTheReasonsItRanInAStep() {
        val trace = RecompositionTrace.of(
            listOf(
                traceRow(SHELL, RecompositionKind.COMPOSED),
                traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 3, cause = "State<TrailWalkSessionState>"),
                traceRow(SHELL, RecompositionKind.PARENT, runs = 1, cause = "under app.openhikes.MainActivity"),
                traceRow(SHELL, RecompositionKind.PARENT, runs = 2, cause = "", hottest = 5)
            ),
            noSources
        )

        val count = trace.tests.single().steps.single().composables.single()
        assertThat(count.composed).isEqualTo(1)
        assertThat(count.recomposed).isEqualTo(6)
        assertThat(count.hottest).isEqualTo(5)
        assertThat(count.causes).containsExactly(
            RunCause("State<TrailWalkSessionState>", runs = 3, ownState = true, hottest = 3),
            RunCause(RecompositionTrace.PARENT_RAN_AGAIN, runs = 2, ownState = false, hottest = 5),
            RunCause("under app.openhikes.MainActivity", runs = 1, ownState = false, hottest = 1)
        ).inOrder()
    }

    @Test
    fun aContentLambdaItsParentRebuiltDoesNotCountAsItsOwnState() {
        val trace = RecompositionTrace.of(
            listOf(
                traceRow(
                    SHELL,
                    RecompositionKind.INVALIDATED,
                    runs = 4,
                    cause = RecompositionTrace.INVALIDATED_BY_HAND
                ),
                traceRow(STATS, RecompositionKind.INVALIDATED, runs = 4, cause = "State<lambda>, invalidate()")
            ),
            noSources
        )

        val causes = trace.tests.single().steps.single().composables.associate { it.composable to it.causes.single() }
        assertThat(causes.getValue(SHELL).ownState).isFalse()
        assertThat(causes.getValue(STATS).ownState).isTrue()
    }

    @Test
    fun runsWithDifferentArgumentsAreToldApartAndNameWhatStartedThem() {
        val trace = RecompositionTrace.of(
            listOf(
                traceRow(ROW, RecompositionKind.PARENT, runs = 5, cause = "under $SHELL", arguments = "2"),
                traceRow(ROW, RecompositionKind.PARENT, runs = 1, cause = "under $SHELL", arguments = "none"),
                traceRow(SHELL, RecompositionKind.INVALIDATED, cause = "State<Int>")
            ),
            noSources
        )

        val causes = trace.tests.single().steps.single().composables.associate { it.composable to it.causes }
        assertThat(causes.getValue(ROW).map { it.arguments to it.runs }).containsExactly("2" to 5, "none" to 1)
        assertThat(causes.getValue(ROW).map { it.startedBy }.toSet()).containsExactly(SHELL)
        assertThat(causes.getValue(SHELL).single().startedBy).isNull()
    }

    @Test
    fun theMostRunsInOnePlaceLeaveOutTheFirstComposition() {
        val trace = RecompositionTrace.of(listOf(traceRow(ROW, RecompositionKind.COMPOSED, runs = 12)), noSources)

        assertThat(trace.tests.single().steps.single().composables.single().hottest).isEqualTo(0)
    }

    @Test
    fun stepsKeepTheirOrderAndNameTheirStatement() {
        val statements = TestStatements { module, path, line -> "$module $path $line" }
        val trace = RecompositionTrace.of(
            listOf(traceRow(STATS, step = 2, line = 143), traceRow(SHELL, step = 1, line = 120)),
            statements
        )

        val steps = trace.tests.single().steps
        assertThat(
            steps.map {
                it.location
            }
        ).containsExactly("WalkJourneyTest.kt:120", "WalkJourneyTest.kt:143").inOrder()
        assertThat(steps.first().statement).isEqualTo("/repo/app app/openhikes/WalkJourneyTest.kt 120")
        assertThat(steps.first().method).isEqualTo("fixesMoveTheFigure")
    }

    @Test
    fun aStepRanksWhatWasRecomposedMostFirst() {
        val trace = RecompositionTrace.of(
            listOf(
                traceRow(SHELL, RecompositionKind.COMPOSED, runs = 9),
                traceRow(STATS, RecompositionKind.INVALIDATED, runs = 2, cause = "State<RecordingStats>"),
                traceRow(ROW, RecompositionKind.PARENT, runs = 5)
            ),
            noSources
        )

        assertThat(trace.tests.single().steps.single().composables.map { it.composable })
            .containsExactly(ROW, STATS, SHELL).inOrder()
    }

    @Test
    fun testsAreNamedByClassAndMethodAndSortedWhateverOrderTheyRanIn() {
        val trace = RecompositionTrace.of(
            listOf(
                traceRow(SHELL, testMethod = "walkEnds", testRun = 1),
                traceRow(SHELL, testMethod = "aFixMovesTheDot", testRun = 2),
                traceRow(
                    SHELL,
                    testClass = "app.openhikes.HikeLibraryJourneyTest",
                    testMethod = "opensAHike",
                    testRun = 3
                )
            ),
            noSources
        )

        assertThat(trace.tests.map { it.name }).containsExactly(
            "HikeLibraryJourneyTest.opensAHike",
            "WalkJourneyTest.aFixMovesTheDot",
            "WalkJourneyTest.walkEnds"
        ).inOrder()
    }

    @Test
    fun aTestThatRanTwiceIsTwoTests() {
        val trace = RecompositionTrace.of(listOf(traceRow(SHELL, testRun = 4), traceRow(SHELL, testRun = 7)), noSources)

        assertThat(trace.tests.map { it.name })
            .containsExactly("WalkJourneyTest.fixesMoveTheFigure", "WalkJourneyTest.fixesMoveTheFigure #2").inOrder()
    }

    @Test
    fun compositionNoTestMethodCausedIsStillShown() {
        val trace = RecompositionTrace.of(
            listOf(traceRow(SHELL, testMethod = "", stepMethod = "", fileName = "", line = 0)),
            noSources
        )

        assertThat(trace.tests.single().name).isEqualTo("WalkJourneyTest.(outside a test method)")
        assertThat(trace.tests.single().steps.single().location).isEmpty()
    }

    @Test
    fun aRunNothingObservedIsCountedApart() {
        val trace = RecompositionTrace.of(listOf(traceRow(SHELL, RecompositionKind.UNOBSERVED, runs = 2)), noSources)

        val count = trace.tests.single().steps.single().composables.single()
        assertThat(count.unobserved).isEqualTo(2)
        assertThat(count.recomposed).isEqualTo(0)
        assertThat(count.causes.single().reason).isEqualTo(RecompositionTrace.NOT_OBSERVED)
        assertThat(count.causes.single().ownState).isFalse()
    }
}
