package app.openhikes.feature.routeedit

import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.ElevationFetchResult
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.samplesOf
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** What *Edit Route* does when the hike's line is written while it is open. */
@OptIn(ExperimentalCoroutinesApi::class)
class RouteEditLineChangeTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val hike = hikeWithoutHeights()
    private val hikeRepository = FakeHikeRepository(listOf(hike))

    @Test
    fun heightsThatComeWhileItIsOpenAreSavedWithTheEdit() = runTest(testDispatcher) {
        val viewModel = editor()
        advanceUntilIdle()
        val total = viewModel.rangeState.value.totalMeters
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = false, meters = total * 0.6))

        val source = FakeRouteElevationSource(
            handler = { asked -> ElevationFetchResult.Heights(asked.indices.map { 500.0 + it }) }
        )
        hikeRepository.fillHikeElevation(hike.id, source.samplesOf(hike.route)!!).getOrThrow()
        var savedDone = false
        viewModel.onSave { savedDone = true }
        advanceUntilIdle()

        assertThat(savedDone).isTrue()
        assertThat(viewModel.uiState.value.refusal).isNull()
        val saved = hikeRepository.observeHike(hike.id).first()!!
        assertThat(RouteGeometry.routeLengthMeters(saved.route)).isWithin(1.0).of(total * 0.6)
        assertThat(saved.route.all { it.elevationMeters != null }).isTrue()
    }

    @Test
    fun aLineThatChangedIsLoadedWithTheRefusalAndTheNextTrySaves() = runTest(testDispatcher) {
        val viewModel = editor()
        advanceUntilIdle()
        viewModel.onAction(RouteEditAction.ReverseRoute)
        advanceUntilIdle()
        val total = viewModel.rangeState.value.totalMeters
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = total * 0.2))
        assertThat(viewModel.uiState.value.canUndo).isTrue()

        val newLine = hike.route.take(hike.route.size / 2)
        hikeRepository.replaceRouteForTest(hike.id, newLine)
        var savedDone = false
        viewModel.onSave { savedDone = true }
        advanceUntilIdle()

        assertThat(savedDone).isFalse()
        assertThat(hikeRepository.observeHike(hike.id).first()!!.route).isEqualTo(newLine)
        val reloaded = viewModel.uiState.value
        assertThat(reloaded.refusal).isEqualTo(RouteEditRefusal.LINE_CHANGED)
        assertThat(reloaded.profile?.coordinates).isEqualTo(newLine.map { it.coordinate })
        // The edit that was not saved is gone, and there is no way back to the line it was made on.
        assertThat(reloaded.hasChanges).isFalse()
        assertThat(reloaded.hasSteps).isFalse()
        assertThat(reloaded.canUndo).isFalse()
        val newTotal = RouteGeometry.routeLengthMeters(newLine)
        assertThat(viewModel.rangeState.value.startMeters).isEqualTo(0.0)
        assertThat(viewModel.rangeState.value.endMeters).isWithin(0.01).of(newTotal)

        viewModel.onAction(RouteEditAction.DismissRefusal)
        viewModel.onAction(RouteEditAction.MoveHandle(isStart = false, meters = newTotal * 0.5))
        viewModel.onSave { savedDone = true }
        advanceUntilIdle()

        assertThat(savedDone).isTrue()
        val saved = hikeRepository.observeHike(hike.id).first()!!
        assertThat(RouteGeometry.routeLengthMeters(saved.route)).isWithin(1.0).of(newTotal * 0.5)
    }

    @Test
    fun aStepMeasuredOnTheOldLineNeverLandsOnTheNewOne() = runTest(testDispatcher) {
        val measuring = HoldingDispatcher(testDispatcher)
        val viewModel = editor(measuring)
        advanceUntilIdle()

        // Reverse is still being measured when a revert is refused over the line that changed.
        measuring.holdsNext = true
        viewModel.onAction(RouteEditAction.ReverseRoute)
        advanceUntilIdle()
        val newLine = hike.route.take(hike.route.size / 2)
        hikeRepository.replaceRouteForTest(hike.id, newLine)
        viewModel.onConfirmRevert { }
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.refusal).isEqualTo(RouteEditRefusal.LINE_CHANGED)
        requireNotNull(measuring.held).run()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hasSteps).isFalse()
        assertThat(viewModel.uiState.value.canMakeSteps).isTrue()
        assertThat(viewModel.uiState.value.profile?.coordinates).isEqualTo(newLine.map { it.coordinate })
    }

    private fun editor(defaultDispatcher: CoroutineDispatcher = testDispatcher) = RouteEditViewModel(
        rawHikeId = hike.id.value,
        hikeRepository = hikeRepository,
        userSettingsRepository = FakeUserSettingsRepository(),
        trailWalkController = FakeTrailWalkController(),
        routeStretchRouter = FakeRouteStretchRouter(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeEditOverlayState = RouteEditOverlayState(),
        defaultDispatcher = defaultDispatcher
    )

    private fun hikeWithoutHeights(): Hike {
        val parsed = GpxParser.parseAll(TestFixtures.thumseeWalkThenDriveGpxBytes()) as GpxParseResult.Success
        val track = parsed.value.first()
        return Hike(
            id = HikeId("no-heights"),
            title = track.name.orEmpty(),
            distanceMeters = track.distanceMeters,
            dateEpochMillis = track.startTimeEpochMillis ?: 0L,
            route = track.route.map { it.copy(elevationMeters = null) }
        )
    }

    /** Keeps back one piece of work sent to it, for a test to run when it chooses. */
    private class HoldingDispatcher(private val dispatcher: CoroutineDispatcher) : CoroutineDispatcher() {
        var holdsNext = false
        var held: Runnable? = null
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (holdsNext) {
                holdsNext = false
                held = block
            } else {
                dispatcher.dispatch(context, block)
            }
        }
    }
}
