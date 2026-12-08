package app.openhikes.shell

import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The sheet takes vertical scrolling from its content first while it can rise, and settles on a
 * detent with the content's fling.
 */
class SheetNestedScrollConnectionTest {
    private val flings = mutableListOf<Float>()
    private val recordingFling = object : FlingBehavior {
        override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
            flings += initialVelocity
            return initialVelocity
        }
    }
    private val state = AnchoredDraggableState(initialValue = SheetDetent.HALF).apply {
        updateAnchors(
            DraggableAnchors {
                SheetDetent.EXPANDED at EXPANDED_TOP
                SheetDetent.HALF at HALF_TOP
                SheetDetent.PEEK at PEEK_TOP
            }
        )
    }
    private val connection = SheetNestedScrollConnection(state = state, flingBehavior = { recordingFling })

    @Test
    fun anUpwardSwipeRaisesTheSheetBeforeTheContentScrolls() {
        val consumed = connection.onPreScroll(Offset(0f, -STEP_PX), NestedScrollSource.UserInput)

        assertThat(consumed).isEqualTo(Offset(0f, -STEP_PX))
        assertThat(state.requireOffset()).isEqualTo(HALF_TOP - STEP_PX)
    }

    @Test
    fun anUpwardFlingBelowFullHeightSettlesTheSheetInsteadOfFlingingTheContent() = runTest {
        connection.onPreScroll(Offset(0f, -STEP_PX), NestedScrollSource.UserInput)

        val consumed = connection.onPreFling(Velocity(0f, -2_000f))

        assertThat(consumed).isEqualTo(Velocity(0f, -2_000f))
        assertThat(flings).containsExactly(-2_000f)
    }

    @Test
    fun atFullHeightTheContentKeepsItsFlingAndOnlyTheLeftoverMovesTheSheet() = runTest {
        state.snapTo(SheetDetent.EXPANDED)

        val preFlingConsumed = connection.onPreFling(Velocity(0f, -2_500f))
        connection.onPostFling(consumed = Velocity.Zero, available = Velocity(0f, 400f))

        assertThat(preFlingConsumed).isEqualTo(Velocity.Zero)
        assertThat(flings).containsExactly(400f)
    }

    @Test
    fun aDownwardSwipeTheContentCannotUseLowersTheSheet() {
        val consumed = connection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(0f, STEP_PX),
            source = NestedScrollSource.UserInput
        )

        assertThat(consumed).isEqualTo(Offset(0f, STEP_PX))
        assertThat(state.requireOffset()).isEqualTo(HALF_TOP + STEP_PX)
    }

    @Test
    fun contentCoastingOnItsOwnNeverMovesTheSheet() {
        val consumed = connection.onPreScroll(Offset(0f, -STEP_PX), NestedScrollSource.SideEffect)

        assertThat(consumed).isEqualTo(Offset.Zero)
        assertThat(state.requireOffset()).isEqualTo(HALF_TOP)
    }

    private companion object {
        const val EXPANDED_TOP = 40f
        const val HALF_TOP = 1_150f
        const val PEEK_TOP = 2_100f
        const val STEP_PX = 30f
    }
}
