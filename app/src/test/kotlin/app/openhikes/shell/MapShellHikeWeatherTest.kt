package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapCommunityOverlay
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * The shell gives the weather the hiker's position at launch, and when My Location begins to follow
 * them. The hike under way is `HikeWeatherSync`'s to tell, with or without a shell: twice would be
 * one too many.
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
        startShell(weather, recordingController, locationFeed)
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

    @Test
    fun previewWithoutPinsRequestsItsWeatherWithNoLocationOrReading() {
        verifyPreviewRequest(WeatherBadgeState.Idle)
    }

    @Test
    fun previewWithoutPinsRequestsItsOwnWeatherWhileAnotherTrailHasTheReading() {
        val reading = WeatherBadgeState.Reading(
            snapshot = WeatherTestFixtures.snapshot(),
            subject = WeatherSubject.Trail(WeatherTestFixtures.VIENNA_COORDINATE, HikeId("other"), "Other trail")
        )
        verifyPreviewRequest(reading)
    }

    @Test
    fun myLocationTakesTheWeatherBackToTheHiker() = runTest {
        val weather = FakeWeatherRepository()
        val shell = startShell(weather, locationFeed = FakeLocationFeed())
        showMap(shell)

        shell.createMyLocationChrome().onTap()
        runCurrent()

        assertThat(weather.askedHikerCoordinates).containsExactly(HERE)
    }

    @Test
    fun myLocationLeavesARecordingsWeatherToItsOwnFixes() = runTest {
        val weather = FakeWeatherRepository()
        val recording = FakeRecordingController()
        val shell = startShell(weather, recording, FakeLocationFeed())
        showMap(shell)
        recording.setSessionState(RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "rec-1"))
        runCurrent()

        shell.createMyLocationChrome().onTap()
        runCurrent()

        assertThat(weather.askedHikerCoordinates).isEmpty()
    }

    @Test
    fun aTrailPreviewedBeforeTheFirstPositionKeepsTheWeather() = runTest {
        val weather = FakeWeatherRepository()
        val community = CommunityOverlayState()
        val feed = FakeHikerPositionFeed()
        val shell = startShell(weather, locationFeed = FakeLocationFeed(), community = community, positionFeed = feed)
        showMap(shell)
        shell.createMyLocationChrome().onTap()
        runCurrent()

        val place = WeatherSubject.Place(WeatherTestFixtures.VIENNA_COORDINATE, "Lakeside")
        community.setOverlay(MapCommunityOverlay(previewWeather = place))
        runCurrent()
        feed.emit(HikerPosition(HERE, accuracyMeters = 8.0, headingDegrees = null))
        runCurrent()

        assertThat(weather.focusedPlaces).containsExactly(place.coordinate to place.name)
        assertThat(weather.askedHikerCoordinates).isEmpty()
    }

    @Test
    fun aHikeOpenedBeforeTheFirstPositionKeepsTheWeather() = runTest {
        val weather = FakeWeatherRepository()
        val claims = MapClaimCoordinator()
        val feed = FakeHikerPositionFeed()
        val shell = startShell(weather, locationFeed = FakeLocationFeed(), positionFeed = feed, claims = claims)
        showMap(shell)
        shell.createMyLocationChrome().onTap()
        runCurrent()

        claims.registerClaim(MapClaim(routeKey = "hike", depth = 1, selectedHikeId = HikeId("far")))
        runCurrent()
        feed.emit(HikerPosition(HERE, accuracyMeters = 8.0, headingDegrees = null))
        runCurrent()

        assertThat(weather.askedHikerCoordinates).isEmpty()
    }

    /** Listens for the hiker as the map on screen does. */
    private fun TestScope.showMap(shell: MapShellViewModel) {
        backgroundScope.launch { shell.mapOverlays.hikerPositionState.collect {} }
        runCurrent()
    }

    private fun verifyPreviewRequest(initial: WeatherBadgeState) = runTest {
        val weather = FakeWeatherRepository(initial)
        val community = CommunityOverlayState()
        startShell(weather, community = community)
        advanceUntilIdle()

        val place = WeatherSubject.Place(WeatherTestFixtures.THUMSEE_COORDINATE, "Lakeside")
        community.setOverlay(MapCommunityOverlay(previewWeather = place))
        advanceUntilIdle()

        assertThat(weather.focusedPlaces).containsExactly(place.coordinate to place.name)
        assertThat(weather.defaultHikerCoordinates).isEmpty()
    }

    private fun startShell(
        weather: FakeWeatherRepository,
        recordingController: FakeRecordingController = FakeRecordingController(),
        locationFeed: FakeLocationFeed = FakeLocationFeed().apply { setPermission(LocationPermissionStatus.DENIED) },
        community: CommunityOverlayState = CommunityOverlayState(),
        positionFeed: FakeHikerPositionFeed = FakeHikerPositionFeed().apply {
            emit(HikerPosition(HERE, accuracyMeters = 8.0, headingDegrees = null))
        },
        claims: MapClaimCoordinator = MapClaimCoordinator()
    ): MapShellViewModel = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = FakeHikeRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = claims,
        recordingController = recordingController,
        trailWalkController = FakeTrailWalkController(),
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        communityOverlayState = community,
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
