package app.openhikes.feature.routeedit

import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapRouteEditOverlay
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteTrimHandle
import app.openhikes.core.model.RouteTrimSpan
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** What a moved trim handle hands the map: the line it had, and where the cut stands on it now. */
@OptIn(ExperimentalCoroutinesApi::class)
class RouteEditHandleMoveTest {
    private val testDispatcher = StandardTestDispatcher()
    private val overlayState = RouteEditOverlayState()
    private val overlay: MapRouteEditOverlay
        get() = requireNotNull(overlayState.overlay.value)
    private val kept: RouteTrimSpan
        get() = requireNotNull(overlay.kept)

    /** Three runs of ten points, paused at points 10 and 20. */
    private val route = List(30) { index ->
        RouteCoordinate(
            latitude = 47.0 + index * 0.001,
            longitude = 12.0 + index / 10 * 0.01,
            boundary = if (index == 10 || index == 20) RouteBoundary.PAUSED else null
        )
    }

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    @Test
    fun aHandleMovedTwiceLeavesTheLineAndTheOtherCutAsTheyWere() = runTest(testDispatcher) {
        val viewModel = openEditor()
        val handler = requireNotNull(overlayState.interactionHandler)
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = 160.0))
        val before = overlay
        val keptBefore = kept
        assertThat(keptBefore.firstIndex).isEqualTo(2)
        assertThat(keptBefore.startSpot).isEqualTo(before.startHandle)

        for (point in listOf(27, 24)) {
            handler.onDragHandle(RouteTrimHandle.END, route[point].coordinate)

            assertThat(overlay.line).isSameInstanceAs(before.line)
            assertThat(overlay.kept).isEqualTo(keptBefore.copy(lastIndex = point))
            assertThat(overlay.endHandle).isEqualTo(route[point].coordinate)
        }
    }

    @Test
    fun aHandleThatCrossesAPauseStandsOnItsOwnSideOfIt() = runTest(testDispatcher) {
        val viewModel = openEditor()
        val line = overlay.line
        val pauseAt = line.distances[20]

        viewModel.onAction(RouteEditAction.MoveHandle(isStart = false, meters = pauseAt + 30.0))
        assertThat(kept.lastIndex).isEqualTo(20)
        assertThat(kept.endSpot).isEqualTo(overlay.endHandle)
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = false, meters = pauseAt))
        assertThat(overlay.kept).isEqualTo(RouteTrimSpan(firstIndex = 0, lastIndex = 19))
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = false, meters = pauseAt - 30.0))
        assertThat(kept.lastIndex).isEqualTo(18)

        viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = line.distances[10]))
        assertThat(kept.firstIndex).isEqualTo(10)
        assertThat(kept.startSpot).isNull()
        assertThat(overlay.line).isSameInstanceAs(line)
    }

    @Test
    fun undoingAStepGivesTheCutBackAndLeavesTheHandlesFree() = runTest(testDispatcher) {
        val viewModel = openEditor()
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = 160.0))
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = false, meters = 2_000.0))
        val cut = overlay

        viewModel.onAction(RouteEditAction.ReverseRoute)
        advanceUntilIdle()
        assertThat(overlay.line).isNotSameInstanceAs(cut.line)
        assertThat(overlay.kept).isEqualTo(RouteTrimSpan(0, overlay.line.coordinates.lastIndex))

        viewModel.onAction(RouteEditAction.UndoStep)
        advanceUntilIdle()
        assertThat(overlay.kept).isEqualTo(cut.kept)
        assertThat(overlay.line.coordinates).isEqualTo(cut.line.coordinates)
        val restored = overlay.line
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = 0.0))
        assertThat(overlay.kept).isEqualTo(requireNotNull(cut.kept).copy(firstIndex = 0, startSpot = null))
        assertThat(overlay.line).isSameInstanceAs(restored)
    }

    @Test
    fun aStretchIsPickedOnTheWholeLineBetweenItsHandles() = runTest(testDispatcher) {
        val viewModel = openEditor()
        viewModel.onAction(RouteEditAction.BeginStretch)
        advanceUntilIdle()
        val line = overlay.line
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = line.distances[3] + 30.0))

        for (point in listOf(24, 15)) {
            viewModel.onAction(RouteEditAction.MoveHandle(isStart = false, meters = line.distances[point] + 30.0))

            assertThat(overlay.line).isSameInstanceAs(line)
            assertThat(overlay.kept).isEqualTo(RouteTrimSpan.whole(line))
            val picked = requireNotNull(overlay.picked)
            assertThat(picked).isEqualTo(RouteTrimSpan(4, point, overlay.startHandle, overlay.endHandle))
        }
    }

    @Test
    fun aSavedTrimWhoseEndsFallOnOneSpotStillShowsTheHandlesThatOpenItAgain() = runTest(testDispatcher) {
        val total = RouteGeometry.routeLengthMeters(route)
        val viewModel = openEditor(RouteEdit(trimStartMeters = total + 100.0, trimEndMeters = total + 400.0))

        assertThat(overlay.kept).isNull()
        assertThat(overlay.startHandle).isEqualTo(route.last().coordinate)
        assertThat(overlay.endHandle).isEqualTo(route.last().coordinate)

        val line = overlay.line
        requireNotNull(overlayState.interactionHandler).onDragHandle(RouteTrimHandle.START, route[23].coordinate)
        assertThat(kept).isEqualTo(RouteTrimSpan(firstIndex = 23, lastIndex = route.lastIndex))
        assertThat(overlay.line).isSameInstanceAs(line)
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = 0.0))
        assertThat(overlay.kept).isEqualTo(RouteTrimSpan.whole(line))
    }

    private fun TestScope.openEditor(edit: RouteEdit? = null): RouteEditViewModel {
        val hike = Hike(
            id = HikeId("three-runs"),
            title = "Three Runs",
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            dateEpochMillis = 1_780_000_000_000L,
            route = route,
            routeEdit = edit
        )
        return RouteEditViewModel(
            rawHikeId = hike.id.value,
            hikeRepository = FakeHikeRepository(listOf(hike)),
            userSettingsRepository = FakeUserSettingsRepository(),
            trailWalkController = FakeTrailWalkController(),
            routeStretchRouter = FakeRouteStretchRouter(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeEditOverlayState = overlayState,
            defaultDispatcher = testDispatcher
        ).also { advanceUntilIdle() }
    }
}
