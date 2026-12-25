package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * A launch on which the only position the phone knows is one *Background Trail Tracking* got:
 * nothing about it may be asked of a server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MapShellKeptPositionTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val claimCoordinator = MapClaimCoordinator()
    private val weather = FakeWeatherRepository()
    private val positionFeed = FakeHikerPositionFeed()
    private val locationFeed = FakeLocationFeed().apply {
        lastKnownCoordinateOverride = GeoCoordinate(47.7184, 12.8317)
        lastKnownIsKeptOnPhone = true
    }

    @Test
    fun aPositionKeptOnThePhoneIsNeitherForecastNorShownAndTheFirstFixIs() = runTest {
        val fix = CompletableDeferred<GeoCoordinate?>()
        locationFeed.currentCoordinateProvider = { fix.await() }
        val shell = shell()
        advanceUntilIdle()

        assertThat(shell.initialCameraState.value).isEqualTo(MapCameraState())
        assertNothingAskedAboutTheHiker()

        fix.complete(HERE)
        advanceUntilIdle()

        assertEverythingAskedAboutHere()
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(1)
    }

    /** Indoors, or when the hiker left the app before the phone knew where they are. */
    @Test
    fun aLookupThatFoundNothingLeavesBothToTheFirstPositionTheMapShows() = runTest {
        locationFeed.currentCoordinateProvider = { null }
        val shell = shell()
        advanceUntilIdle()

        // Waiting for it turns no sensor on: the map's own listening does, while it is on screen.
        assertThat(positionFeed.activeCollectorCount).isEqualTo(0)
        backgroundScope.launch { shell.mapOverlays.hikerPositionState.collect {} }
        runCurrent()
        assertThat(positionFeed.activeCollectorCount).isEqualTo(1)
        assertNothingAskedAboutTheHiker()

        positionFeed.emit(HikerPosition(HERE, accuracyMeters = 8.0, headingDegrees = null))
        runCurrent()

        assertEverythingAskedAboutHere()

        // Once: from then on the forecast follows as it always did.
        positionFeed.emit(HikerPosition(GeoCoordinate(47.68, 13.03), accuracyMeters = 8.0, headingDegrees = null))
        runCurrent()
        assertThat(weather.defaultHikerCoordinates).hasSize(1)
        assertThat(weather.movedHikerCoordinates).isEmpty()
    }

    private fun assertNothingAskedAboutTheHiker() {
        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
        assertThat(weather.defaultHikerCoordinates).isEmpty()
        assertThat(weather.movedHikerCoordinates).isEmpty()
    }

    private fun assertEverythingAskedAboutHere() {
        val glide = claimCoordinator.pendingCameraCommand.value as MapCameraCommand.MoveTo
        assertThat(glide.center).isEqualTo(HERE)
        assertThat(weather.defaultHikerCoordinates).containsExactly(HERE)
        assertThat(weather.movedHikerCoordinates).isEmpty()
    }

    private fun shell() = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = FakeHikeRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = claimCoordinator,
        recordingController = FakeRecordingController(),
        trailWalkController = FakeTrailWalkController(),
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        communityOverlayState = CommunityOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        weatherRepository = weather,
        locationFeed = locationFeed,
        hikerPositionFeed = positionFeed,
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt()
    )

    private companion object {
        val HERE = GeoCoordinate(47.674, 13.019)
    }
}
