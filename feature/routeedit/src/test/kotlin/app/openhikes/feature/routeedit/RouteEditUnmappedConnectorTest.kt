package app.openhikes.feature.routeedit

import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RoutedStretchWay
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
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

@OptIn(ExperimentalCoroutinesApi::class)
class RouteEditUnmappedConnectorTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val hike: Hike = run {
        val parsed = GpxParser.parseAll(TestFixtures.thumseeWalkThenDriveGpxBytes()) as GpxParseResult.Success
        val track = parsed.value.first()
        Hike(
            id = HikeId("walk-drive"),
            title = track.name.orEmpty(),
            distanceMeters = track.distanceMeters,
            dateEpochMillis = track.startTimeEpochMillis ?: 0L,
            route = track.route
        )
    }

    private val overlayState = RouteEditOverlayState()

    private fun TestScope.openEditor(router: FakeRouteStretchRouter): RouteEditViewModel {
        val viewModel = RouteEditViewModel(
            rawHikeId = hike.id.value,
            hikeRepository = FakeHikeRepository(listOf(hike)),
            userSettingsRepository = FakeUserSettingsRepository(),
            trailWalkController = FakeTrailWalkController(),
            routeStretchRouter = router,
            mapClaimCoordinator = MapClaimCoordinator(),
            routeEditOverlayState = overlayState,
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return viewModel
    }

    private fun mappedWay(from: GeoCoordinate, to: GeoCoordinate, through: GeoCoordinate?): RoutedStretchWay {
        val bend = through ?: GeoCoordinate(
            (from.latitude + to.latitude) / 2.0 + 0.002,
            (from.longitude + to.longitude) / 2.0
        )
        return RoutedStretchWay(coordinates = listOf(from, bend, to), isMapped = true)
    }

    private fun TestScope.pullLineAt(index: Int) {
        val handler = requireNotNull(overlayState.interactionHandler)
        val grab = hike.route[index].coordinate
        val pulledTo = GeoCoordinate(grab.latitude + 0.004, grab.longitude)
        assertThat(handler.onBeginPull(grab, reachMeters = 400.0)).isTrue()
        handler.onMovePull(pulledTo)
        handler.onEndPull(pulledTo, movedEnough = true)
        advanceUntilIdle()
    }

    @Test
    fun closeLoopWithoutMappedWayIsFlaggedUntilUndone() = runTest(testDispatcher) {
        val viewModel = openEditor(FakeRouteStretchRouter())
        assertThat(viewModel.uiState.value.unmappedLoopClosing).isFalse()

        viewModel.onAction(RouteEditAction.CloseLoop)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hasSteps).isTrue()
        assertThat(viewModel.uiState.value.keptEndsMeet).isTrue()
        assertThat(viewModel.uiState.value.unmappedLoopClosing).isTrue()
        assertThat(viewModel.uiState.value.unmappedPullCount).isEqualTo(0)

        viewModel.onAction(RouteEditAction.UndoStep)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hasSteps).isFalse()
        assertThat(viewModel.uiState.value.unmappedLoopClosing).isFalse()
    }

    @Test
    fun closeLoopAlongMappedWayIsNotFlagged() = runTest(testDispatcher) {
        val router = FakeRouteStretchRouter(handler = ::mappedWay)
        val viewModel = openEditor(router)

        viewModel.onAction(RouteEditAction.CloseLoop)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hasSteps).isTrue()
        assertThat(viewModel.uiState.value.unmappedLoopClosing).isFalse()
    }

    @Test
    fun pullWithoutMappedWayIsFlaggedAndStaysFlaggedUnderLaterSteps() = runTest(testDispatcher) {
        val viewModel = openEditor(FakeRouteStretchRouter())

        pullLineAt(index = 15)

        assertThat(viewModel.uiState.value.hasSteps).isTrue()
        assertThat(viewModel.uiState.value.unmappedPullCount).isEqualTo(1)
        assertThat(viewModel.uiState.value.unmappedLoopClosing).isFalse()

        viewModel.onAction(RouteEditAction.ReverseRoute)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.unmappedPullCount).isEqualTo(1)

        viewModel.onAction(RouteEditAction.UndoStep)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.unmappedPullCount).isEqualTo(1)

        viewModel.onAction(RouteEditAction.UndoStep)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hasSteps).isFalse()
        assertThat(viewModel.uiState.value.unmappedPullCount).isEqualTo(0)
    }

    @Test
    fun pullAlongMappedWayIsNotFlagged() = runTest(testDispatcher) {
        val router = FakeRouteStretchRouter(handler = ::mappedWay)
        val viewModel = openEditor(router)

        pullLineAt(index = 15)

        assertThat(router.requests).isNotEmpty()
        assertThat(viewModel.uiState.value.hasSteps).isTrue()
        assertThat(viewModel.uiState.value.unmappedPullCount).isEqualTo(0)
    }
}
