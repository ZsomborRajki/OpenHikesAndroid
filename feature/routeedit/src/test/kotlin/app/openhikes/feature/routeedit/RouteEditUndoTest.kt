package app.openhikes.feature.routeedit

import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapRouteEditOverlay
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteStep
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.RouteTrimSpan
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** *Undo* takes back one change a tap: what the handles cut since the last step, then the step. */
@OptIn(ExperimentalCoroutinesApi::class)
class RouteEditUndoTest {
    private val testDispatcher = StandardTestDispatcher()
    private val overlayState = RouteEditOverlayState()
    private val overlay: MapRouteEditOverlay
        get() = requireNotNull(overlayState.overlay.value)

    private val walked = List(10) { RouteCoordinate(latitude = 47.0 + it * 0.001, longitude = 12.0) }

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    @Test
    fun theCutGoesFirstAndTheStepWithTheNextTap() = runTest(testDispatcher) {
        val viewModel = openEditor(repositoryOf(walked))
        val original = overlay.line.coordinates
        viewModel.make(RouteEditAction.ReverseRoute)
        val reversed = overlay
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = 500.0))
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = false, meters = 800.0))

        viewModel.make(RouteEditAction.UndoStep)
        assertThat(overlay.line).isSameInstanceAs(reversed.line)
        assertUncut()
        assertThat(overlay.startHandle).isEqualTo(original.last())
        assertThat(overlay.endHandle).isEqualTo(original.first())
        assertThat(viewModel.rangeState.value.startMeters).isEqualTo(0.0)
        assertThat(viewModel.rangeState.value.endMeters).isEqualTo(viewModel.rangeState.value.totalMeters)
        assertThat(viewModel.uiState.value.canUndo).isTrue()

        viewModel.make(RouteEditAction.UndoStep)
        assertThat(overlay.line.coordinates).isEqualTo(original)
        assertUncut()
        assertThat(viewModel.uiState.value.hasSteps).isFalse()
        assertThat(viewModel.uiState.value.hasChanges).isFalse()
    }

    @Test
    fun aHikeSavedWithAStepAndACutGivesBackTheCutFirst() = runTest(testDispatcher) {
        val repository = repositoryOf(walked)
        openEditor(repository).run {
            make(RouteEditAction.ReverseRoute)
            onAction(RouteEditAction.MoveHandle(isStart = true, meters = 500.0))
            onSave()
            advanceUntilIdle()
        }

        val reopened = openEditor(repository)
        assertThat(reopened.uiState.value.hasChanges).isFalse()
        reopened.make(RouteEditAction.UndoStep)
        assertUncut()
        assertThat(reopened.uiState.value.hasChanges).isTrue()
        reopened.onSave()
        advanceUntilIdle()

        val saved = repository.observeHike(HIKE).first()!!
        assertThat(saved.route.map { it.coordinate }).isEqualTo(walked.reversed().map { it.coordinate })
        assertThat(saved.routeEdit?.steps).containsExactly(RouteStep.Reverse)
        assertThat(saved.routeEdit?.trimRange).isNull()
    }

    @Test
    fun aPauseTakenOffTheEndMovesNoHandleAndIsAChangeOfItsOwn() = runTest(testDispatcher) {
        val drivenHome = RouteCoordinate(latitude = 47.2, longitude = 12.0, boundary = RouteBoundary.PAUSED)
        val viewModel = openEditor(repositoryOf(walked + drivenHome))
        viewModel.make(RouteEditAction.BeginStretch)
        viewModel.make(RouteEditAction.StraightenStretch)
        val straightened = overlay.line
        assertThat(viewModel.uiState.value.trailingCarriedOfferMeters).isNotNull()
        viewModel.onAction(RouteEditAction.RemoveCarriedEnd)
        assertThat(overlay.endHandle).isEqualTo(walked.last().coordinate)
        assertThat(viewModel.uiState.value.trailingCarriedOfferMeters).isNull()

        viewModel.make(RouteEditAction.UndoStep)

        assertThat(overlay.line).isSameInstanceAs(straightened)
        assertUncut()
        assertThat(overlay.endHandle).isEqualTo(drivenHome.coordinate)
        assertThat(viewModel.uiState.value.trailingCarriedOfferMeters).isNotNull()
        assertThat(viewModel.uiState.value.hasSteps).isTrue()
    }

    /** Builds that kept the pause and the fix past it when the stretch after a pause was removed. */
    @Test
    fun aRemoveSavedWithItsPauseIsNoChangeOnOpeningAndUndoesToTheOriginal() = runTest(testDispatcher) {
        val drive = List(3) {
            RouteCoordinate(
                latitude = 47.2 + it * 0.001,
                longitude = 12.0,
                boundary = if (it == 0) RouteBoundary.PAUSED else null
            )
        }
        val route = walked + drive
        val savedThen = walked + drive.first()
        val distances = RouteTrim.distances(route)
        val repository = repositoryOf(route)
        val edited = EditedLine.build(
            whole = savedThen,
            distances = RouteTrim.distances(savedThen),
            cuts = EditedLine.Cuts(),
            replacing = route,
            steps = EditedLine.Steps(made = listOf(RouteStep.Pause(distances[walked.lastIndex], distances.last())))
        )!!
        assertThat(repository.applyRouteEdit(HIKE, route, edited)).isEqualTo(RouteEditOutcome.Saved(savedThen))

        val viewModel = openEditor(repository)
        assertThat(viewModel.uiState.value.hasChanges).isFalse()
        viewModel.onSave()
        advanceUntilIdle()
        assertThat(repository.observeHike(HIKE).first()!!.route).isEqualTo(savedThen)

        viewModel.make(RouteEditAction.UndoStep)
        assertThat(overlay.line.coordinates).isEqualTo(route.map { it.coordinate })
        assertUncut()
        viewModel.onSave()
        advanceUntilIdle()
        assertThat(repository.observeHike(HIKE).first()!!.route).isEqualTo(route)
    }

    private fun assertUncut() {
        assertThat(overlay.kept).isEqualTo(RouteTrimSpan(0, overlay.line.coordinates.lastIndex))
    }

    private fun RouteEditViewModel.make(action: RouteEditAction) {
        onAction(action)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    private fun repositoryOf(route: List<RouteCoordinate>) = FakeHikeRepository(
        listOf(
            Hike(
                id = HIKE,
                title = "Undone",
                distanceMeters = RouteGeometry.routeLengthMeters(route),
                dateEpochMillis = 1_780_000_000_000L,
                route = route
            )
        )
    )

    private fun TestScope.openEditor(repository: FakeHikeRepository) = RouteEditViewModel(
        rawHikeId = HIKE.value,
        hikeRepository = repository,
        userSettingsRepository = FakeUserSettingsRepository(),
        trailWalkController = FakeTrailWalkController(),
        routeStretchRouter = FakeRouteStretchRouter(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeEditOverlayState = overlayState,
        defaultDispatcher = testDispatcher
    ).also { advanceUntilIdle() }

    private companion object {
        val HIKE = HikeId("undone")
    }
}
