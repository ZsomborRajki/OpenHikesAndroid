package app.openhikes.core.testing.recomposition

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecompositionHotSpotsTest {
    private val statements = TestStatements { _, _, _ -> null }

    private val trace = RecompositionTrace.of(
        listOf(
            traceRow(SHELL, RecompositionKind.COMPOSED, step = 1),
            traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 3, cause = "State<TrailWalkSessionState>", step = 2),
            traceRow(ROW, RecompositionKind.PARENT, runs = 8, hottest = 1, cause = "under $SHELL", step = 2),
            traceRow(STATS, RecompositionKind.INVALIDATED, runs = 2, cause = "State<RecordingStats>", step = 2)
        ),
        statements
    )

    @Test
    fun aComposableWhoseOwnStateChangedThreeTimesInOneStepIsAHotSpot() {
        val spot = RecompositionHotSpots.of(trace).single()

        assertThat(spot.composable).isEqualTo(SHELL)
        assertThat(spot.reason).isEqualTo("State<TrailWalkSessionState>")
        assertThat(spot.worst).isEqualTo(3)
        assertThat(spot.step.index).isEqualTo(2)
    }

    @Test
    fun whatAHotSpotDragsAlongIsNotOneItself() {
        val dragged = RecompositionTrace.of(
            listOf(
                traceRow(ROW, RecompositionKind.PARENT, runs = 9, cause = "under $SHELL"),
                traceRow(STATS, RecompositionKind.INVALIDATED, runs = 9, cause = RecompositionTrace.INVALIDATED_BY_HAND)
            ),
            statements
        )

        assertThat(RecompositionHotSpots.of(dragged)).isEmpty()
    }

    @Test
    fun aHotSpotSeenInSeveralStepsIsListedOnceWithItsWorst() {
        val repeated = RecompositionTrace.of(
            listOf(
                traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 4, cause = "State<MapChromeUiState>", step = 1),
                traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 7, cause = "State<MapChromeUiState>", step = 2),
                traceRow(SHELL, RecompositionKind.INVALIDATED, runs = 2, cause = "State<MapChromeUiState>", step = 3),
                traceRow(
                    SHELL,
                    RecompositionKind.INVALIDATED,
                    runs = 5,
                    cause = "State<MapChromeUiState>",
                    testMethod = "walkEnds"
                )
            ),
            statements
        )

        val spot = RecompositionHotSpots.of(repeated).single()

        assertThat(spot.worst).isEqualTo(7)
        assertThat(spot.steps).isEqualTo(3)
        assertThat(spot.test).isEqualTo("WalkJourneyTest.fixesMoveTheFigure")
        assertThat(spot.step.location).isEqualTo("WalkJourneyTest.kt:42")
    }

    @Test
    fun aContentLambdaItsParentRebuiltIsNotOneEither() {
        val rebuilt = RecompositionTrace.of(
            listOf(traceRow(STATS, RecompositionKind.INVALIDATED, runs = 9, cause = "invalidate() under $SHELL")),
            statements
        )

        assertThat(RecompositionHotSpots.of(rebuilt)).isEmpty()
    }
}
