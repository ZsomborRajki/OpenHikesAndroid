package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteShade
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailDraftRepository
import app.openhikes.core.testing.android.FakeTrailGraphCoverage
import app.openhikes.core.testing.android.FakeTrailStopGround
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerRouteColoringViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val startCoord = GeoCoordinate(47.7200, 12.8200)
    private val endCoord = GeoCoordinate(47.7280, 12.8320)

    @Test
    fun failedColoringSaveRestoresTheSavedChoiceUntilARetrySaves() = runTest(testDispatcher) {
        val settingsRepo = FakeUserSettingsRepository(UserSettings(routeColoring = RouteColoring.DIFFICULTY))
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(settingsRepo, overlayState)
        advanceUntilIdle()
        drawShadedTrail(vm, overlayState)
        assertThat(shadesOnMap(overlayState)).containsExactly(RouteShade.EASY)

        settingsRepo.nextWriteFailure = IOException("No space left on device")
        vm.onAction(TrailMakerAction.SelectRouteColoring(RouteColoring.OFF))
        assertThat(vm.uiState.value.routeColoring).isEqualTo(RouteColoring.OFF)
        assertThat(shadesOnMap(overlayState)).isEmpty()
        advanceUntilIdle()

        assertThat(settingsRepo.currentSettings.routeColoring).isEqualTo(RouteColoring.DIFFICULTY)
        assertThat(vm.uiState.value.routeColoring).isEqualTo(RouteColoring.DIFFICULTY)
        assertThat(vm.uiState.value.hasColoringSaveError).isTrue()
        assertThat(shadesOnMap(overlayState)).containsExactly(RouteShade.EASY)

        vm.onAction(TrailMakerAction.SelectRouteColoring(RouteColoring.OFF))
        advanceUntilIdle()

        assertThat(settingsRepo.currentSettings.routeColoring).isEqualTo(RouteColoring.OFF)
        assertThat(vm.uiState.value.routeColoring).isEqualTo(RouteColoring.OFF)
        assertThat(vm.uiState.value.hasColoringSaveError).isFalse()
        assertThat(shadesOnMap(overlayState)).isEmpty()
    }

    @Test
    fun failureOfAnEarlierChoiceLeavesANewerChoiceInPlace() = runTest(testDispatcher) {
        val savedSettings = FakeUserSettingsRepository(UserSettings(routeColoring = RouteColoring.DIFFICULTY))
        val settingsRepo = HeldColoringWritesRepository(savedSettings)
        val vm = createViewModel(settingsRepo, TrailDraftOverlayState())
        advanceUntilIdle()

        val firstWrite = settingsRepo.holdNextColoringWrite()
        val secondWrite = settingsRepo.holdNextColoringWrite()
        vm.onAction(TrailMakerAction.SelectRouteColoring(RouteColoring.OFF))
        vm.onAction(TrailMakerAction.SelectRouteColoring(RouteColoring.ELEVATION))
        advanceUntilIdle()

        firstWrite.complete(IOException("No space left on device"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.routeColoring).isEqualTo(RouteColoring.ELEVATION)
        assertThat(vm.uiState.value.hasColoringSaveError).isFalse()

        secondWrite.complete(null)
        advanceUntilIdle()
        assertThat(savedSettings.currentSettings.routeColoring).isEqualTo(RouteColoring.ELEVATION)
        assertThat(vm.uiState.value.routeColoring).isEqualTo(RouteColoring.ELEVATION)
        assertThat(vm.uiState.value.hasColoringSaveError).isFalse()
    }

    private fun TestScope.drawShadedTrail(vm: TrailMakerViewModel, overlayState: TrailDraftOverlayState) {
        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        handler.onDropPin(endCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
    }

    private fun shadesOnMap(overlayState: TrailDraftOverlayState): List<RouteShade> =
        overlayState.overlay.value?.shadedStretches.orEmpty().map { it.shade }

    private fun createViewModel(
        userSettingsRepository: UserSettingsRepository,
        overlayState: TrailDraftOverlayState
    ): TrailMakerViewModel {
        val graph = mountainHikingGraph()
        val appScope = CoroutineScope(SupervisorJob() + testDispatcher)
        return TrailMakerViewModel(
            trailDraftRepository = FakeTrailDraftRepository(),
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = userSettingsRepository,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = FakeTrailLegRouter { ends, _ ->
                TrailLegRoute(listOf(ends.start, ends.end), distanceMeters = 1_200.0, snap = TrailLegSnap.Snapped)
            },
            trailGraphProvider = FakeTrailGraphProvider(graph = graph, cachedGraph = graph),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = overlayState,
            draftWriteCoordinator = TrailDraftWriteCoordinator(appScope),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
    }

    private fun mountainHikingGraph(): TrailGraph = TrailGraph(
        nodes = listOf(
            TrailGraphNode(1L, startCoord.latitude, startCoord.longitude),
            TrailGraphNode(2L, endCoord.latitude, endCoord.longitude)
        ),
        edges = listOf(
            TrailGraphEdge(
                id = TrailGraphEdgeId(77L, 0),
                fromNodeId = 1L,
                toNodeId = 2L,
                lengthMeters = 1_200.0,
                highway = "path",
                sacScale = "mountain_hiking"
            )
        )
    )

    /**
     * Holds route-coloring writes in call order until the test settles each one with a failure
     * (an [IOException]) or success (`null`), the way DataStore runs writes one after another.
     */
    private class HeldColoringWritesRepository(private val saved: FakeUserSettingsRepository) :
        UserSettingsRepository by saved {
        private val heldWrites = ArrayDeque<CompletableDeferred<IOException?>>()

        fun holdNextColoringWrite(): CompletableDeferred<IOException?> =
            CompletableDeferred<IOException?>().also(heldWrites::addLast)

        override suspend fun setRouteColoring(coloring: RouteColoring) {
            heldWrites.removeFirstOrNull()?.await()?.let { failure -> throw failure }
            saved.setRouteColoring(coloring)
        }
    }
}
