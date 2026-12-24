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
import kotlinx.coroutines.test.advanceUntilIdle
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

    @Test
    fun aPositionKeptOnThePhoneIsNeitherForecastNorShownAndTheFirstFixIs() = runTest {
        val fix = CompletableDeferred<GeoCoordinate?>()
        val claimCoordinator = MapClaimCoordinator()
        val weather = FakeWeatherRepository()
        val locationFeed = FakeLocationFeed().apply {
            lastKnownCoordinateOverride = GeoCoordinate(47.7184, 12.8317)
            lastKnownIsKeptOnPhone = true
            currentCoordinateProvider = { fix.await() }
        }
        val shell = MapShellViewModel(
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
            hikerPositionFeed = FakeHikerPositionFeed(),
            clock = TestClock(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            appReviewPrompt = FakeAppReviewPrompt()
        )
        advanceUntilIdle()

        assertThat(shell.initialCameraState.value).isEqualTo(MapCameraState())
        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
        assertThat(weather.defaultHikerCoordinates).isEmpty()
        assertThat(weather.movedHikerCoordinates).isEmpty()

        val here = GeoCoordinate(47.674, 13.019)
        fix.complete(here)
        advanceUntilIdle()

        val glide = claimCoordinator.pendingCameraCommand.value as MapCameraCommand.MoveTo
        assertThat(glide.center).isEqualTo(here)
        assertThat(weather.defaultHikerCoordinates).containsExactly(here)
        assertThat(weather.movedHikerCoordinates).isEmpty()
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(1)
    }
}
