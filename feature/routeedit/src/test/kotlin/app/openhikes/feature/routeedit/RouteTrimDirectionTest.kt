package app.openhikes.feature.routeedit

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class RouteTrimDirectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val profile = RouteProfile.from(listOf(RouteCoordinate(47.0, 12.0), RouteCoordinate(47.5, 12.0)))
    private val total = profile.totalDistanceMeters
    private val range = MutableStateFlow(
        RouteTrimRangeState(startMeters = total / 4, endMeters = total * 3 / 4, totalMeters = total)
    )
    private val start get() = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_START)
    private val end get() = composeRule.onNodeWithTag(OpenHikesTestTags.ROUTE_TRIM_END)

    @Test
    fun gripsTrackTheBandInLeftToRightLayout() = checkDirection(LayoutDirection.Ltr)

    @Test
    fun gripsTrackTheBandInRightToLeftLayout() = checkDirection(LayoutDirection.Rtl)

    private fun checkDirection(direction: LayoutDirection) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    RouteTrimChart(
                        profile = profile,
                        tintHex = "#008080",
                        distanceUnit = DistanceUnit.METRIC,
                        isSelectingStretch = false,
                        rangeStateFlow = range,
                        enabled = true,
                        onMoveHandle = ::move,
                        onAdjustHandle = { first, step ->
                            val current = if (first) range.value.startMeters else range.value.endMeters
                            move(first, current + step * total / 50)
                        }
                    )
                }
            }
        }
        assertAligned()
        start.performTouchInput {
            down(center)
            moveBy(Offset(60.dp.toPx(), 0f))
            up()
        }
        assertAligned()
        val draggedStart = range.value.startMeters
        assertThat(draggedStart).isGreaterThan(total / 4)
        end.performTouchInput {
            down(center)
            moveBy(Offset(-60.dp.toPx(), 0f))
            up()
        }
        assertAligned()
        val draggedEnd = range.value.endMeters
        assertThat(draggedEnd).isLessThan(total * 3 / 4)
        start.requestFocus().performKeyInput { pressKey(Key.DirectionLeft) }
        end.requestFocus().performKeyInput { pressKey(Key.DirectionRight) }
        assertAligned()
        assertThat(range.value.startMeters).isLessThan(draggedStart)
        assertThat(range.value.endMeters).isGreaterThan(draggedEnd)

        // The card clips its children. The entire target must remain inside even at the ends.
        range.value = range.value.copy(startMeters = 0.0, endMeters = total)
        composeRule.waitForIdle()
        val target = with(composeRule.density) { 48.dp.toPx() }
        assertThat(start.fetchSemanticsNode().boundsInRoot.width).isWithin(1f).of(target)
        assertThat(end.fetchSemanticsNode().boundsInRoot.width).isWithin(1f).of(target)
        dragInsideEdges()
    }

    private fun dragInsideEdges() {
        // Start on the inner part of each target, beyond the clipped 33 dp of the old hit area.
        composeRule.onRoot().performTouchInput {
            down(Offset(43.dp.toPx(), center.y))
            moveBy(Offset(60.dp.toPx(), 0f))
            up()
            down(Offset(width - 43.dp.toPx(), center.y))
            moveBy(Offset(-60.dp.toPx(), 0f))
            up()
        }
        composeRule.waitForIdle()
        assertThat(range.value.startMeters).isGreaterThan(0.0)
        assertThat(range.value.endMeters).isLessThan(total)
        assertAligned()
    }

    private fun move(first: Boolean, meters: Double) {
        val old = range.value
        range.value = if (first) old.copy(startMeters = meters) else old.copy(endMeters = meters)
    }

    private fun assertAligned() {
        val chart = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val grip = with(composeRule.density) { 18.dp.toPx() }
        fun boundary(meters: Double) = chart.left + grip + (chart.width - 2 * grip) * (meters / total).toFloat()
        fun SemanticsNodeInteraction.centerX() = assertWidthIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot.center.x
        assertThat(start.centerX() + grip / 2).isWithin(1f).of(boundary(range.value.startMeters))
        assertThat(end.centerX() - grip / 2).isWithin(1f).of(boundary(range.value.endMeters))
    }
}
