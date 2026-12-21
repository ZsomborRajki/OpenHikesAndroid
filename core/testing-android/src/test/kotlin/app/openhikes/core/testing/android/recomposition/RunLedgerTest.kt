package app.openhikes.core.testing.android.recomposition

import app.openhikes.core.testing.recomposition.RecompositionKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RunLedgerTest {
    private var passes = 0
    private val ledger = RunLedger("app.openhikes.") { passes++ }

    @Test
    fun aBodyInAScopeNotSeenBeforeIsComposed() {
        compose(SCREEN, Any())

        assertThat(ledger.drain()).containsExactly(tally(SCREEN, RecompositionKind.COMPOSED))
    }

    @Test
    fun aBodyWhoseScopeWasInvalidatedCarriesTheCause() {
        val scope = Any()
        compose(SCREEN, scope)
        ledger.drain()

        compose(SCREEN, scope, cause = "State<Int>")

        assertThat(ledger.drain()).containsExactly(tally(SCREEN, RecompositionKind.INVALIDATED, "State<Int>"))
    }

    @Test
    fun aBodyThatRanAgainUnderAnInvalidatedOneNamesIt() {
        val screen = Any()
        val row = Any()
        compose(SCREEN, screen) { compose(ROW, row) }
        ledger.drain()

        compose(SCREEN, screen, cause = "State<Int>") { compose(ROW, row) }

        assertThat(ledger.drain()).containsExactly(
            tally(SCREEN, RecompositionKind.INVALIDATED, "State<Int>"),
            tally(ROW, RecompositionKind.PARENT, "under $SCREEN")
        )
    }

    @Test
    fun aNewBodyUnderAnInvalidatedOneIsComposed() {
        val screen = Any()
        compose(SCREEN, screen)
        ledger.drain()

        compose(SCREEN, screen, cause = "State<Boolean>") { compose(ROW, Any()) }

        assertThat(ledger.drain()).contains(tally(ROW, RecompositionKind.COMPOSED))
    }

    @Test
    fun aContentLambdaItsParentRebuiltNamesTheComposableWhoseStateChanged() {
        val screen = Any()
        val row = Any()
        val content = Any()
        compose(SCREEN, screen) { compose(ROW, row) { compose(CONTENT, content) } }
        ledger.drain()

        compose(SCREEN, screen, cause = "State<Int>") {
            compose(ROW, row, cause = "invalidate()") { compose(CONTENT, content, cause = "invalidate()") }
        }

        assertThat(ledger.drain()).containsExactly(
            tally(SCREEN, RecompositionKind.INVALIDATED, "State<Int>"),
            tally(ROW, RecompositionKind.INVALIDATED, "invalidate() under $SCREEN"),
            tally(CONTENT, RecompositionKind.INVALIDATED, "invalidate() under $SCREEN")
        )
    }

    @Test
    fun aRebuiltLambdaRecomposedInsideASkippedComposableKeepsItsOwnReason() {
        val screen = Any()
        val skipped = Any()
        val content = Any()
        compose(SCREEN, screen) { compose(ROW, skipped) { compose(CONTENT, content) } }
        ledger.drain()

        compose(SCREEN, screen, cause = "State<Int>") {
            // The row skips; the runtime recomposes its invalidated content before it leaves the row.
            ledger.scopeEntered(skipped, null)
            compose(CONTENT, content, cause = "invalidate()")
            ledger.scopeExited(skipped)
        }

        assertThat(ledger.drain()).containsExactly(
            tally(SCREEN, RecompositionKind.INVALIDATED, "State<Int>"),
            tally(CONTENT, RecompositionKind.INVALIDATED, "invalidate() under $SCREEN")
        )
    }

    @Test
    fun aBodyUnderARebuiltLambdaWithNoStateChangeAroundItNamesTheLambda() {
        val content = Any()
        val row = Any()
        compose(CONTENT, content) { compose(ROW, row) }
        ledger.drain()

        compose(CONTENT, content, cause = "invalidate()") { compose(ROW, row) }

        assertThat(ledger.drain()).containsExactly(
            tally(CONTENT, RecompositionKind.INVALIDATED, "invalidate()"),
            tally(ROW, RecompositionKind.PARENT, "under $CONTENT")
        )
    }

    @Test
    fun aScopeInvalidatedByHandWithNothingAroundItSaysOnlyThat() {
        val content = Any()
        compose(CONTENT, content)
        ledger.drain()

        compose(CONTENT, content, cause = "invalidate()")

        assertThat(ledger.drain()).containsExactly(tally(CONTENT, RecompositionKind.INVALIDATED, "invalidate()"))
    }

    @Test
    fun aScopeTheRuntimeEntersTwiceKeepsItsCause() {
        val scope = Any()
        compose(SCREEN, scope)
        ledger.drain()

        // The recompose loop enters an invalidated scope, then the composable's own restart group does.
        ledger.scopeEntered(scope, "State<Int>")
        compose(SCREEN, scope)
        ledger.scopeExited(scope)

        assertThat(ledger.drain()).containsExactly(tally(SCREEN, RecompositionKind.INVALIDATED, "State<Int>"))
    }

    @Test
    fun aSkippedScopeDoesNotTakeTheBodyBeforeIt() {
        val row = Any()
        val skipped = Any()
        compose(SCREEN, Any()) {
            compose(ROW, row)
            ledger.scopeEntered(skipped, null)
            ledger.scopeExited(skipped)
        }
        ledger.drain()

        compose(SCREEN, Any()) {
            compose(ROW, row, cause = "State<Int>")
            ledger.scopeEntered(skipped, "State<String>")
            ledger.scopeExited(skipped)
        }

        assertThat(ledger.drain()).contains(tally(ROW, RecompositionKind.INVALIDATED, "State<Int>"))
    }

    @Test
    fun aDefaultArgumentRunsForTheBodyItComesBefore() {
        val screen = Any()
        compose(SCREEN, screen)
        ledger.drain()

        compose(SCREEN, screen, cause = "State<Boolean>") {
            val row = Any()
            ledger.scopeEntered(row, null)
            body(COLORS)
            body(ROW)
            ledger.scopeExited(row)
        }

        // Without the pairing, the default argument would count as dragged along by the screen.
        assertThat(ledger.drain()).containsExactly(
            tally(SCREEN, RecompositionKind.INVALIDATED, "State<Boolean>"),
            tally(COLORS, RecompositionKind.COMPOSED),
            tally(ROW, RecompositionKind.COMPOSED)
        )
    }

    @Test
    fun aBodyWithItsOwnScopeIsNotADefaultArgumentOfTheNextOne() {
        val unmarked = Any()
        val row = Any()
        ledger.scopeEntered(unmarked, null)
        compose(ROW, row)
        body(COLORS)
        ledger.scopeExited(unmarked)
        ledger.drain()

        ledger.scopeEntered(unmarked, "State<Int>")
        compose(ROW, row)
        body(COLORS)
        ledger.scopeExited(unmarked)

        assertThat(ledger.drain()).containsExactly(
            tally(ROW, RecompositionKind.PARENT),
            tally(COLORS, RecompositionKind.INVALIDATED, "State<Int>")
        )
    }

    @Test
    fun aBodyWithNoScopeOfItsOwnRanBecauseTheOneAroundItDid() {
        val screen = Any()
        compose(SCREEN, screen) { body(COLORS) }
        val first = ledger.drain()

        compose(SCREEN, screen, cause = "State<Int>") { body(COLORS) }

        assertThat(first).contains(tally(COLORS, RecompositionKind.COMPOSED))
        assertThat(ledger.drain()).contains(tally(COLORS, RecompositionKind.PARENT, "under $SCREEN"))
    }

    @Test
    fun aLibraryBodyIsFollowedButNotKept() {
        val surface = Any()
        val row = Any()
        compose(SURFACE, surface) { compose(ROW, row) }
        ledger.drain()

        compose(SURFACE, surface, cause = "State<Color>") { compose(ROW, row) }

        assertThat(ledger.drain()).containsExactly(tally(ROW, RecompositionKind.PARENT, "under $SURFACE"))
    }

    @Test
    fun aScopeWhoseOwnBodyHasNoMarkerDoesNotRenameItsChild() {
        val unmarked = Any()
        val row = Any()
        ledger.scopeEntered(unmarked, null)
        compose(ROW, row)
        ledger.scopeExited(unmarked)
        ledger.drain()

        ledger.scopeEntered(unmarked, "State<Int>")
        compose(ROW, row)
        ledger.scopeExited(unmarked)

        assertThat(ledger.drain()).containsExactly(tally(ROW, RecompositionKind.PARENT))
    }

    @Test
    fun runsAreCountedByPlaceOnScreen() {
        val rows = List(3) { Any() }
        rows.forEach { compose(ROW, it) }
        ledger.drain()

        rows.forEach { compose(ROW, it, cause = "State<Int>") }
        repeat(2) { compose(ROW, rows.first(), cause = "State<Int>") }

        assertThat(ledger.drain()).containsExactly(
            RunTally(ROW, RecompositionKind.INVALIDATED, "State<Int>", runs = 5, instances = 3, hottest = 3)
        )
    }

    @Test
    fun argumentsSplitTheReasonsButDoNotSplitTheRunsAtOnePlace() {
        val screen = Any()
        val row = Any()
        val otherRow = Any()
        compose(SCREEN, screen) {
            compose(ROW, row)
            compose(ROW, otherRow)
        }
        ledger.drain()

        repeat(2) {
            compose(SCREEN, screen, cause = "State<Int>") { compose(ROW, row, dirty1 = FIRST_ARGUMENT_DIFFERS) }
        }
        compose(SCREEN, screen, cause = "State<Int>") { compose(ROW, row, dirty1 = SECOND_ARGUMENT_DIFFERS) }
        compose(SCREEN, screen, cause = "State<Int>") { compose(ROW, otherRow, dirty1 = SECOND_ARGUMENT_DIFFERS) }
        compose(ROW, row, cause = "State<Boolean>")

        val tallies = ledger.drain().filter { it.composable == ROW }

        assertThat(tallies.associate { it.arguments to it.hottest }).containsExactly("1", 2, "2", 1, "", 1)
        assertThat(tallies.map { it.hottestForComposable }).containsExactly(4, 4, 4)
    }

    @Test
    fun aDisposedScopeIsNewTheNextTimeItIsSeen() {
        val scope = Any()
        compose(SCREEN, scope)
        ledger.scopeDisposed(scope)
        ledger.drain()

        compose(SCREEN, scope)

        assertThat(ledger.drain()).containsExactly(tally(SCREEN, RecompositionKind.COMPOSED))
    }

    @Test
    fun resetForgetsTheScopesOfTheTestBefore() {
        val scope = Any()
        compose(SCREEN, scope)

        ledger.reset()
        compose(SCREEN, scope)

        assertThat(ledger.drain()).containsExactly(tally(SCREEN, RecompositionKind.COMPOSED))
    }

    @Test
    fun aPassStartsWithEachBodyThatHasNoneAroundIt() {
        compose(SCREEN, Any()) { compose(ROW, Any()) }
        compose(SCREEN, Any())

        assertThat(passes).isEqualTo(2)
    }

    @Test
    fun onlyABodyItsParentRanAgainSaysWhichOfItsArgumentsDiffer() {
        val screen = Any()
        val row = Any()
        compose(SCREEN, screen, dirty1 = FIRST_ARGUMENT_DIFFERS) {
            compose(ROW, row, dirty1 = FIRST_ARGUMENT_DIFFERS) { body(COLORS, FIRST_ARGUMENT_DIFFERS) }
        }
        ledger.drain()

        compose(SCREEN, screen, cause = "State<Int>", dirty1 = FIRST_ARGUMENT_DIFFERS) {
            compose(ROW, row, dirty1 = SECOND_ARGUMENT_DIFFERS) { body(COLORS, FIRST_ARGUMENT_DIFFERS) }
        }

        assertThat(ledger.drain()).containsExactly(
            tally(SCREEN, RecompositionKind.INVALIDATED, "State<Int>"),
            tally(ROW, RecompositionKind.PARENT, "under $SCREEN").copy(arguments = "2"),
            tally(COLORS, RecompositionKind.PARENT, "under $SCREEN")
        )
    }

    /** A restartable composable: its scope is entered, its body runs unless skipped, its scope is left. */
    private fun compose(name: String, scope: Any, cause: String? = null, dirty1: Int = -1, content: () -> Unit = {}) {
        ledger.scopeEntered(scope, cause)
        body(name, dirty1, content)
        ledger.scopeExited(scope)
    }

    private fun body(name: String, dirty1: Int = -1, content: () -> Unit = {}) {
        ledger.composableStarted(name, dirty1, -1)
        content()
        ledger.composableEnded()
    }

    private fun tally(composable: String, kind: RecompositionKind, cause: String = "") =
        RunTally(composable, kind, cause, runs = 1, instances = 1, hottest = 1)

    private companion object {
        const val FIRST_ARGUMENT_DIFFERS = 0b100
        const val SECOND_ARGUMENT_DIFFERS = 0b100000
        const val SCREEN = "app.openhikes.feature.hikes.HikeDetailScreen (HikeDetailScreen.kt:267)"
        const val ROW = "app.openhikes.core.ui.components.HikeRow (HikeRow.kt:60)"
        const val CONTENT = "app.openhikes.core.ui.components.HikeRow.<anonymous> (HikeRow.kt:72)"
        const val COLORS = "app.openhikes.core.ui.components.hikeRowColors (HikeRow.kt:140)"
        const val SURFACE = "androidx.compose.material3.Surface (Surface.kt:100)"
    }
}
