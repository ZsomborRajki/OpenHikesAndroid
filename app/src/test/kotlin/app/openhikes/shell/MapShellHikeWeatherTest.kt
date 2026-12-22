package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityOverlayState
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
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * The shell gives the weather the hiker's position once, at launch. The hike under way is
 * `HikeWeatherSync`'s to tell, with or without a shell: twice would be one too many.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MapShellHikeWeatherTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun theHikeUnderWayIsNotFedToTheWeatherByTheShell() = runTest {
        val home = GeoCoordinate(47.674, 13.019)
        val weather = FakeWeatherRepository()
        val recordingController = FakeRecordingController()
        val locationFeed = FakeLocationFeed().apply { lastKnownCoordinateOverride = home }
        MapShellViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            hikeRepository = FakeHikeRepository(),
            offlineCountryRepository = FakeOfflineCountryRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            recordingController = recordingController,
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

        recordingController.setSessionState(
            RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "rec-1")
        )
        locationFeed.emitFix(
            LocationFix(
                latitude = 47.684,
                longitude = 13.029,
                timestampEpochMillis = 1_750_000_000_000L,
                horizontalAccuracyMeters = 6.0
            )
        )
        advanceUntilIdle()
        recordingController.setSessionState(RecordingSessionState())
        advanceUntilIdle()

        assertThat(weather.defaultHikerCoordinates).containsExactly(home)
        assertThat(weather.movedHikerCoordinates).isEmpty()
        assertThat(weather.pinnedCoordinates).isEmpty()
        assertThat(weather.alertSessions).isEmpty()
    }
}
