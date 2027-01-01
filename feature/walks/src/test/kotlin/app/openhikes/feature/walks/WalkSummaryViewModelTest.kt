package app.openhikes.feature.walks

import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WalkSummaryViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val route = sampleRoute()
    private val distance = RouteGeometry.routeLengthMeters(route)
    private val profile = RouteProfile.from(route)
    private val hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Loop",
        distanceMeters = distance,
        dateEpochMillis = 1_767_225_600_000L,
        route = route
    )
    private val halfWalk = HikeWalk(
        id = "w1",
        hikeId = hike.id,
        startedAtEpochMillis = 1_767_225_600_000L,
        endedAtEpochMillis = 1_767_228_600_000L,
        distanceMeters = distance / 2.0,
        durationSeconds = 3_000.0,
        coveredIntervals = listOf(0.0, distance / 2.0),
        furthestDistanceMeters = distance / 2.0,
        routeDistanceMeters = distance,
        endReason = TrailWalkEndReason.ENDED,
        routeRevision = TrailWalkRecord.routeRevision(route)
    )

    private val coordinator = MapClaimCoordinator()
    private val overlayState = WalkOverlayState()
    private val highlightState = RouteHighlightState()

    @Test
    fun opensWithTheGraphTheWalksFiguresAndItsStretchesOnTheMap() = runTest {
        val viewModel = summaryViewModel(FakeHikeRepository(listOf(hike)).apply { seedWalkForTest(halfWalk) })

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.isLoaded).isTrue()
            assertThat(loaded.hasHike).isTrue()
            assertThat(loaded.isRouteChanged).isFalse()
            assertThat(loaded.canShowOnMap).isTrue()
            assertThat(loaded.canShare).isTrue()
            assertThat(loaded.trailAscentMeters).isWithin(1e-6).of(80.0)
            val graph = loaded.graph as WalkSummaryGraph.Profile
            assertThat(graph.coverage.ranges).isEqualTo(halfWalk.coverage.ranges)
            assertThat(loaded.figures?.coveredMeters).isWithin(1e-6).of(distance / 2.0)
            assertThat(loaded.figures?.completion).isWithin(1e-6).of(0.5)
            cancelAndIgnoreRemainingEvents()
        }

        // On the map while the summary is up, without asking.
        assertThat(overlayState.coverageOverlay.value?.hikeId).isEqualTo(hike.id)
        assertThat(overlayState.coverageOverlay.value?.segments).isNotEmpty()
        // The tracker starts where the walk got to, with the map's pin under it.
        assertThat(viewModel.scrubDistanceMeters.value).isWithin(1e-6).of(distance / 2.0)
        assertPinAt(distance / 2.0)
    }

    @Test
    fun showOnMapFitsTheTrailAndLowersTheSheet() = runTest {
        val viewModel = summaryViewModel(FakeHikeRepository(listOf(hike)).apply { seedWalkForTest(halfWalk) })
        advanceUntilIdle()

        var collapsed = false
        viewModel.onShowOnMap { collapsed = true }

        assertThat(collapsed).isTrue()
        val command = coordinator.pendingCameraCommand.value as MapCameraCommand.FitBounds
        assertThat(command.bounds).isEqualTo(profile.boundingBox)
        assertThat(overlayState.coverageOverlay.value?.segments).isNotEmpty()
    }

    @Test
    fun scrubMovesThePinAndLeavingTakesStretchesAndPinWithIt() = runTest {
        val viewModel = summaryViewModel(FakeHikeRepository(listOf(hike)).apply { seedWalkForTest(halfWalk) })
        val store = ViewModelStore().apply { put("summary", viewModel) }
        advanceUntilIdle()

        viewModel.onScrubDistance(distance * 0.8)
        assertThat(viewModel.scrubDistanceMeters.value).isWithin(1e-6).of(distance * 0.8)
        assertPinAt(distance * 0.8)

        viewModel.onScrubDistance(distance * 4.0)
        assertThat(viewModel.scrubDistanceMeters.value).isWithin(1e-6).of(distance)

        store.clear()
        assertThat(overlayState.coverageOverlay.value).isNull()
        assertThat(highlightState.highlight.value).isNull()
        assertThat(coordinator.activeClaim.value).isNull()
    }

    @Test
    fun aScreenThatClaimsTheMapOverTheSummaryTakesBothOffAndBackKeepsTheScrubbedPoint() = runTest {
        val viewModel = summaryViewModel(FakeHikeRepository(listOf(hike)).apply { seedWalkForTest(halfWalk) })
        advanceUntilIdle()
        viewModel.onScrubDistance(distance * 0.25)

        coordinator.registerClaim(MapClaim(routeKey = "offline-maps", depth = PUSHED_DEPTH))
        advanceUntilIdle()
        assertThat(overlayState.coverageOverlay.value).isNull()
        assertThat(highlightState.highlight.value).isNull()

        coordinator.releaseClaim("offline-maps")
        advanceUntilIdle()
        assertThat(overlayState.coverageOverlay.value?.segments).isNotEmpty()
        assertThat(viewModel.scrubDistanceMeters.value).isWithin(1e-6).of(distance * 0.25)
        assertPinAt(distance * 0.25)
    }

    @Test
    fun leavingKeepsAPinAnotherScreenPlacedSince() = runTest {
        val viewModel = summaryViewModel(FakeHikeRepository(listOf(hike)).apply { seedWalkForTest(halfWalk) })
        val store = ViewModelStore().apply { put("summary", viewModel) }
        advanceUntilIdle()
        val photoPin = MapRouteHighlight(hike.id, GeoCoordinate(47.72, 12.835), hike.tintHex)
        highlightState.move(photoPin)

        store.clear()

        assertThat(highlightState.highlight.value).isEqualTo(photoPin)
    }

    @Test
    fun aTrailChangedSinceTheWalkDrawsNothingAndStartsAtTheTrailhead() = runTest {
        val stale = halfWalk.copy(id = "w-old", endReason = TrailWalkEndReason.ROUTE_CHANGED, routeRevision = "stale")
        val viewModel = summaryViewModel(FakeHikeRepository(listOf(hike)).apply { seedWalkForTest(stale) }, stale.id)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.isRouteChanged).isTrue()
            assertThat(loaded.canShowOnMap).isFalse()
            assertThat(loaded.canShare).isTrue()
            assertThat((loaded.graph as WalkSummaryGraph.Profile).coverage.ranges).isEmpty()
            assertThat(loaded.figures?.ascentMeters).isNull()
            assertThat(loaded.trailAscentMeters).isNull()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(overlayState.coverageOverlay.value).isNull()
        assertThat(viewModel.scrubDistanceMeters.value).isEqualTo(0.0)
    }

    @Test
    fun aTrailWithNoHeightsKeepsTheBar() = runTest {
        val flat = hike.copy(route = route.map { it.copy(elevationMeters = null) })
        val viewModel = summaryViewModel(FakeHikeRepository(listOf(flat)).apply { seedWalkForTest(halfWalk) })

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.graph).isEqualTo(WalkSummaryGraph.Bar)
            assertThat(loaded.canShowOnMap).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aWalkWhoseHikeIsGoneKeepsTheBarAndItsOwnFigures() = runTest {
        val viewModel = summaryViewModel(FakeHikeRepository(emptyList()).apply { seedWalkForTest(halfWalk) })

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.walk?.id).isEqualTo(halfWalk.id)
            assertThat(loaded.hasHike).isFalse()
            assertThat(loaded.graph).isEqualTo(WalkSummaryGraph.Bar)
            assertThat(loaded.canShowOnMap).isFalse()
            assertThat(loaded.photos).isEmpty()
            assertThat(loaded.figures?.coveredMeters).isWithin(1e-6).of(distance / 2.0)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(overlayState.coverageOverlay.value).isNull()
        assertThat(highlightState.highlight.value).isNull()
    }

    @Test
    fun aWalkThatCouldNotBeOpenedIsNotCalledMissing() = runTest {
        val viewModel = summaryViewModel(
            FakeHikeRepository(emptyList()),
            libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.isLoaded).isTrue()
            assertThat(loaded.walk).isNull()
            assertThat(loaded.isLibraryUnavailable).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun summaryViewModel(
        repository: FakeHikeRepository,
        walkId: String = halfWalk.id,
        libraryStorage: LibraryStorage = LibraryStorage.Durable
    ) = WalkSummaryViewModel(
        rawHikeId = hike.id.value,
        walkId = walkId,
        hikeRepository = repository,
        userSettingsRepository = FakeUserSettingsRepository(),
        mapClaimCoordinator = coordinator,
        walkOverlayState = overlayState,
        routeHighlightState = highlightState,
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        libraryStorage = libraryStorage
    )

    private fun assertPinAt(distanceMeters: Double) {
        val expected = checkNotNull(profile.coordinateAt(distanceMeters))
        val pin = checkNotNull(highlightState.highlight.value)
        assertThat(pin.hikeId).isEqualTo(hike.id)
        assertThat(pin.coordinate.latitude).isWithin(1e-9).of(expected.latitude)
        assertThat(pin.coordinate.longitude).isWithin(1e-9).of(expected.longitude)
    }

    private fun sampleRoute(): List<RouteCoordinate> = listOf(
        RouteCoordinate(47.7180, 12.8300, elevationMeters = 520.0, timestampEpochMillis = 0L),
        RouteCoordinate(47.7210, 12.8340, elevationMeters = 560.0, timestampEpochMillis = 600_000L),
        RouteCoordinate(47.7240, 12.8380, elevationMeters = 600.0, timestampEpochMillis = 1_200_000L)
    )

    private companion object {
        const val PUSHED_DEPTH = 5
    }
}
