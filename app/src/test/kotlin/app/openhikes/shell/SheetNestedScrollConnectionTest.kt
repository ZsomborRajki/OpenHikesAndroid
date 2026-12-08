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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The sheet takes vertical scrolling from its content first while it can rise, and settles on a
 * detent with the content's fling.
 */
@OptIn(ExperimentalCoroutinesApi::class)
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
    private val testScope = TestScope()
    private val connection = SheetNestedScrollConnection(
        state = state,
        flingBehavior = { recordingFling },
        settleScope = testScope
    )

    @Test
    fun anUpwardSwipeRaisesTheSheetBeforeTheContentScrolls() {
        val consumed = connection.onPreScroll(Offset(0f, -STEP_PX), NestedScrollSource.UserInput)

        assertThat(consumed).isEqualTo(Offset(0f, -STEP_PX))
        assertThat(state.requireOffset()).isEqualTo(HALF_TOP - STEP_PX)
    }

    @Test
    fun anUpwardFlingBelowFullHeightSettlesTheSheetInsteadOfFlingingTheContent() = testScope.runTest {
        connection.onPreScroll(Offset(0f, -STEP_PX), NestedScrollSource.UserInput)

        val consumed = connection.onPreFling(Velocity(0f, -2_000f))

        assertThat(consumed).isEqualTo(Velocity(0f, -2_000f))
        assertThat(flings).containsExactly(-2_000f)
    }

    @Test
    fun atFullHeightTheContentKeepsItsFlingAndOnlyTheLeftoverMovesTheSheet() = testScope.runTest {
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
    fun aWheelThatMovedTheSheetSettlesItOnTheNextDetentOnceTheScrollingPauses() = testScope.runTest {
        connection.isPointerDown = false
        connection.onPreScroll(Offset(0f, -STEP_PX), NestedScrollSource.UserInput)
        advanceTimeBy(50L)
        connection.onPreScroll(Offset(0f, -STEP_PX), NestedScrollSource.UserInput)
        advanceTimeBy(50L)
        runCurrent()
        assertThat(flings).isEmpty()

        advanceTimeBy(500L)
        runCurrent()

        assertThat(flings).hasSize(1)
        assertThat(flings.single()).isLessThan(0f)
    }

    @Test
    fun aFingerHoldingStillMidDragIsNeverSettledFromUnderIt() = testScope.runTest {
        connection.isPointerDown = true
        connection.onPreScroll(Offset(0f, -STEP_PX), NestedScrollSource.UserInput)

        advanceTimeBy(2_000L)
        runCurrent()

        assertThat(flings).isEmpty()
        assertThat(state.requireOffset()).isEqualTo(HALF_TOP - STEP_PX)
    }

    @Test
    fun contentCoastingOnItsOwnNeverMovesTheSheet() {
        val consumed = connection.onPreScroll(Offset(0f, -STEP_PX), NestedScrollSource.SideEffect)

        assertThat(consumed).isEqualTo(Offset.Zero)
        assertThat(state.requireOffset()).isEqualTo(HALF_TOP)
    }

    @Test
    fun flingsConsumeOnlyVerticalVelocity() = testScope.runTest {
        val preConsumed = connection.onPreFling(Velocity(x = 600f, y = -2_000f))
        val postConsumed = connection.onPostFling(consumed = Velocity.Zero, available = Velocity(x = 300f, y = 400f))

        assertThat(preConsumed).isEqualTo(Velocity(x = 0f, y = -2_000f))
        assertThat(postConsumed).isEqualTo(Velocity(x = 0f, y = 400f))
    }

    @Test
    fun postFlingBeforeAnchorsAreReadyIsIgnoredSafely() = testScope.runTest {
        val unanchored = SheetNestedScrollConnection(
            state = AnchoredDraggableState(initialValue = SheetDetent.HALF),
            flingBehavior = { recordingFling },
            settleScope = this
        )

        val consumed = unanchored.onPostFling(consumed = Velocity.Zero, available = Velocity(0f, 400f))

        assertThat(consumed).isEqualTo(Velocity.Zero)
        assertThat(flings).isEmpty()
    }

    private companion object {
        const val EXPANDED_TOP = 40f
        const val HALF_TOP = 1_150f
        const val PEEK_TOP = 2_100f
        const val STEP_PX = 30f
    }
}
