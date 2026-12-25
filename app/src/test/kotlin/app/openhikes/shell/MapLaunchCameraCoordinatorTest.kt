package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapLaunchCamera
import app.openhikes.core.model.MapViewpoint
import app.openhikes.core.testing.android.FakeMapViewpointRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapLaunchCameraCoordinatorTest {
    private val claimCoordinator = MapClaimCoordinator()
    private var isFollowing = false
    private var launched: MapLaunchCameraCoordinator? = null

    private val initialCamera: MapCameraState?
        get() = launched?.initialCamera?.value

    @Test
    fun opensOnTheHikersKnownPositionWithoutWaitingForTheSavedSpot() = runTest {
        coordinator(FakeMapViewpointRepository(stored = SAVED, holdReads = true), knownHiker = THUMSEE)
        runCurrent()

        assertThat(initialCamera).isEqualTo(MapCameraState(center = THUMSEE, zoom = MapLaunchCamera.HIKER_ZOOM))

        launched?.onHikerLocated(KOENIGSSEE)
        runCurrent()
        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
    }

    @Test
    fun theMapWaitsUntilItIsKnownWhetherThePositionMayBeUsed() = runTest {
        val position = CompletableDeferred<GeoCoordinate?>()
        coordinator(FakeMapViewpointRepository(stored = SAVED), findHiker = position::await)
        runCurrent()
        assertThat(initialCamera).isNull()

        position.complete(THUMSEE)
        runCurrent()

        assertThat(initialCamera).isEqualTo(MapCameraState(center = THUMSEE, zoom = MapLaunchCamera.HIKER_ZOOM))
        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
    }

    @Test
    fun withoutAKnownPositionTheMapWaitsForTheSavedSpotAndOpensThere() = runTest {
        val repository = FakeMapViewpointRepository(stored = SAVED, holdReads = true)
        coordinator(repository)
        runCurrent()
        assertThat(initialCamera).isNull()

        repository.releaseReads()
        runCurrent()

        assertThat(initialCamera).isEqualTo(MapCameraState(center = SAVED.center, zoom = SAVED.zoom))
    }

    @Test
    fun aFixFoundBeforeTheSavedSpotIsReadIsWhereTheMapOpens() = runTest {
        val repository = FakeMapViewpointRepository(stored = SAVED, holdReads = true)
        val coordinator = coordinator(repository)
        runCurrent()

        coordinator.onHikerLocated(THUMSEE)
        repository.releaseReads()
        runCurrent()

        assertThat(initialCamera).isEqualTo(MapCameraState(center = THUMSEE, zoom = MapLaunchCamera.HIKER_ZOOM))
        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
    }

    @Test
    fun theHikersFirstFixGlidesTheMapToThemOnce() = runTest {
        val coordinator = coordinator(FakeMapViewpointRepository(stored = SAVED))
        runCurrent()
        assertThat(initialCamera?.center).isEqualTo(SAVED.center)

        coordinator.onHikerLocated(THUMSEE)
        runCurrent()

        val move = claimCoordinator.pendingCameraCommand.value as MapCameraCommand.MoveTo
        assertThat(move.center).isEqualTo(THUMSEE)
        assertThat(move.zoom).isEqualTo(MapLaunchCamera.HIKER_ZOOM)

        claimCoordinator.consumeCameraCommand(move.id)
        coordinator.onHikerLocated(KOENIGSSEE)
        runCurrent()
        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
    }

    @Test
    fun aHandOnTheMapBeforeTheFixArrivesKeepsTheMapWhereTheHikerPutIt() = runTest {
        val coordinator = coordinator(FakeMapViewpointRepository(stored = SAVED))
        runCurrent()

        coordinator.onHikerMovedMap()
        coordinator.onHikerLocated(THUMSEE)
        runCurrent()

        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
    }

    @Test
    fun somethingFramedBeforeTheFixSpendsTheGlide() = runTest {
        val coordinator = coordinator(FakeMapViewpointRepository(stored = SAVED))
        runCurrent()
        val fitHike = MapCameraCommand.FitBounds(id = claimCoordinator.nextCommandId(), bounds = HIKE_BOUNDS)
        claimCoordinator.requestCameraCommand(MapClaimCoordinator.ROOT_CAMERA_KEY, fitHike)
        runCurrent()
        claimCoordinator.consumeCameraCommand(fitHike.id)

        coordinator.onHikerLocated(THUMSEE)
        runCurrent()

        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
    }

    @Test
    fun followingTheHikerBeforeTheFixSpendsTheGlide() = runTest {
        val coordinator = coordinator(FakeMapViewpointRepository())
        runCurrent()

        isFollowing = true
        coordinator.onHikerLocated(THUMSEE)
        runCurrent()

        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
    }

    @Test
    fun aTestLaunchOpensOnItsNamedStartAndNeverTouchesTheDisk() = runTest {
        val repository = FakeMapViewpointRepository(stored = SAVED)
        val config = LaunchConfig(isUiTesting = true, useIsolatedDataStore = true, mapStart = KOENIGSSEE)
        val coordinator = coordinator(repository, knownHiker = THUMSEE, config = config)
        val camera = MutableStateFlow(MapCameraState())
        coordinator.rememberViewpoints(camera)
        runCurrent()

        assertThat(initialCamera).isEqualTo(MapCameraState(center = KOENIGSSEE))
        camera.value = MapCameraState(center = THUMSEE, zoom = 14.0)
        advanceTimeBy(5_000L)
        runCurrent()

        assertThat(repository.saved).isEmpty()
    }

    @Test
    fun whereTheMapComesToRestIsSavedOnceItSettles() = runTest {
        val repository = FakeMapViewpointRepository()
        val coordinator = coordinator(repository)
        val camera = MutableStateFlow(MapCameraState())
        coordinator.rememberViewpoints(camera)
        runCurrent()

        camera.value = MapCameraState(center = THUMSEE, zoom = 12.0)
        advanceTimeBy(300L)
        camera.value = MapCameraState(center = KOENIGSSEE, zoom = 13.0)
        advanceTimeBy(2_000L)
        runCurrent()

        assertThat(repository.saved).containsExactly(MapViewpoint(KOENIGSSEE, 13.0))
    }

    @Test
    fun aMapOpenedOnTheHikerAndLeftUntouchedIsWhereTheNextLaunchOpens() = runTest {
        val repository = FakeMapViewpointRepository(stored = SAVED)
        val coordinator = coordinator(repository, knownHiker = THUMSEE)
        val opening = checkNotNull(initialCamera)
        coordinator.rememberViewpoints(MutableStateFlow(opening))
        runCurrent()

        advanceTimeBy(2_000L)
        runCurrent()

        assertThat(repository.saved).containsExactly(MapViewpoint(THUMSEE, MapLaunchCamera.HIKER_ZOOM))
    }

    private fun TestScope.coordinator(
        repository: FakeMapViewpointRepository,
        knownHiker: GeoCoordinate? = null,
        config: LaunchConfig = LaunchConfig.Production,
        findHiker: suspend () -> GeoCoordinate? = { knownHiker }
    ): MapLaunchCameraCoordinator = MapLaunchCameraCoordinator(
        launchConfig = config,
        knownHikerCoordinate = findHiker,
        mapViewpointRepository = repository,
        mapClaimCoordinator = claimCoordinator,
        isFollowingHiker = { isFollowing },
        scope = backgroundScope
    ).also { launched = it }

    private companion object {
        val THUMSEE = GeoCoordinate(latitude = 47.71842, longitude = 12.83177)
        val KOENIGSSEE = GeoCoordinate(latitude = 47.5547, longitude = 12.9772)
        val SAVED = MapViewpoint(GeoCoordinate(latitude = 46.55, longitude = 11.35), zoom = 12.25)
        val HIKE_BOUNDS = GeoBoundingBox(southLat = 47.71, westLon = 12.79, northLat = 47.73, eastLon = 12.84)
    }
}
