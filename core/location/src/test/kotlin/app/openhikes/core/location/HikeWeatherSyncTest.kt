package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.WeatherLaunchScenarios
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.WeatherAlertSession
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What the weather is told of a hike with no screen and no ViewModel anywhere: only the recording,
 * the followed trail and the location feed, as after OpenHikes is swiped away.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeWeatherSyncTest {
    private val recording = ControllableRecordingController()
    private val walk = SyncWalkStub()
    private val locationFeed = LocalFakeLocationFeed()
    private val weather = LocalFakeWeatherRepository()

    @Test
    fun aRecordingWithNoScreenIsFollowedThroughAPauseAndUntilItEnds() = runTest {
        startSync()
        recording.moveTo(RecordingPhase.WAITING_FOR_FIX)
        assertThat(weather.isPinned).isTrue()
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Recording)

        locationFeed.emitFix(fixAt(TRAILHEAD))
        recording.moveTo(RecordingPhase.RECORDING)
        locationFeed.emitFix(fixAt(RIDGE))
        assertThat(weather.moves).containsExactly(TRAILHEAD, RIDGE).inOrder()

        // The hiker's own pause is still their hike: the watch for them moving on is followed too.
        recording.moveTo(RecordingPhase.PAUSED)
        locationFeed.emitFix(fixAt(HUT))
        recording.moveTo(RecordingPhase.RECORDING)
        assertThat(weather.moves).containsExactly(TRAILHEAD, RIDGE, HUT).inOrder()
        assertThat(weather.isPinned).isTrue()
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Recording)

        recording.stateFlow.value = RecordingSessionState()
        assertThat(weather.isPinned).isFalse()
        assertThat(weather.sessions)
            .containsExactly(WeatherAlertSession.Recording, WeatherAlertSession.Browsing)
            .inOrder()
    }

    @Test
    fun aRecordingBeingSavedOrFailedIsNoLongerAHikeUnderWay() = runTest {
        startSync()
        for (ended in listOf(RecordingPhase.SAVING, RecordingPhase.FAILED)) {
            weather.sessions.clear()
            recording.moveTo(RecordingPhase.RECORDING)

            recording.moveTo(ended)

            assertWithMessage("$ended").that(weather.isPinned).isFalse()
            assertWithMessage("$ended").that(weather.sessions)
                .containsExactly(WeatherAlertSession.Recording, WeatherAlertSession.Browsing)
                .inOrder()
        }
    }

    @Test
    fun aFollowedTrailIsFollowedThroughAPauseAndUntilItEnds() = runTest {
        startSync()
        walk.sessionState.value = walking(TrailWalkPhase.FOLLOWING)
        locationFeed.emitFix(fixAt(TRAILHEAD))
        walk.sessionState.value = walking(TrailWalkPhase.PAUSED)
        locationFeed.emitFix(fixAt(RIDGE))
        assertThat(weather.moves).containsExactly(TRAILHEAD, RIDGE).inOrder()
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Walking(TRAIL))

        walk.sessionState.value = TrailWalkSessionState()

        assertThat(weather.sessions)
            .containsExactly(WeatherAlertSession.Walking(TRAIL), WeatherAlertSession.Browsing)
            .inOrder()
        // Only a recording holds the badge: a followed trail leaves it on what the hiker looks at.
        assertThat(weather.pins).isEmpty()
    }

    @Test
    fun aWalkHandedToARecordingGoesOnAsTheRecording() = runTest {
        startSync()
        walk.sessionState.value = walking(TrailWalkPhase.FOLLOWING)
        recording.moveTo(RecordingPhase.WAITING_FOR_FIX)
        walk.sessionState.value = TrailWalkSessionState()

        assertThat(weather.isPinned).isTrue()
        assertThat(weather.sessions)
            .containsExactly(WeatherAlertSession.Walking(TRAIL), WeatherAlertSession.Recording)
            .inOrder()
    }

    @Test
    fun aProcessWithNoHikeUnderWayNeverTouchesTheWeather() = runTest {
        startSync()
        recording.stateFlow.value = RecordingSessionState(phase = RecordingPhase.RECOVERING)
        recording.stateFlow.value = RecordingSessionState(recoverySettled = true)
        walk.sessionState.value = TrailWalkSessionState(isJunctionWarningsEnabled = true)

        assertThat(weather.isUntouched).isTrue()
    }

    @Test
    fun anOpenAppWithNoHikeUnderWayStillMovesTheForecastWithTheHiker() = runTest {
        startSync()

        locationFeed.emitFix(fixAt(TRAILHEAD))

        assertThat(weather.moves).containsExactly(TRAILHEAD)
        assertThat(weather.sessions).isEmpty()
    }

    /** The feed passes on whatever the phone reports, and this collector starts once per process. */
    @Test
    fun aPositionThatIsNoPlaceOnEarthDoesNotEndTheFollowing() = runTest {
        startSync()
        recording.moveTo(RecordingPhase.RECORDING)

        locationFeed.emitFix(fixAt(TRAILHEAD).copy(latitude = 91.0))
        locationFeed.emitFix(fixAt(TRAILHEAD).copy(longitude = Double.NaN))
        locationFeed.emitFix(fixAt(RIDGE))

        assertThat(weather.moves).containsExactly(RIDGE)
    }

    @Test
    fun theHikeIsKnownToBeOverBeforeTheWeatherIsTold() = runTest {
        startSync(dispatcher = StandardTestDispatcher(testScheduler))
        recording.moveTo(RecordingPhase.RECORDING)
        runCurrent()
        val hike = checkNotNull(weather.check)
        assertThat(hike.session).isEqualTo(WeatherAlertSession.Recording)

        recording.moveTo(RecordingPhase.SAVING)

        assertThat(hike.session).isEqualTo(WeatherAlertSession.Browsing)
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Recording)
    }

    @Test
    fun whatTrailFollowingKeepsOnThePhoneIsNeverHandedToTheWeather() = runTest {
        startSync()
        val hidden = TrailWalkSessionState(usesPhoneDataOnly = true)
        walk.sessionState.value = hidden.copy(arrivingTrail = ArrivingTrail(TRAIL, "Ridge"))
        locationFeed.emitFix(fixAt(TRAILHEAD))
        walk.sessionState.value = walking(TrailWalkPhase.FOLLOWING).copy(usesPhoneDataOnly = true)
        locationFeed.emitFix(fixAt(RIDGE))
        walk.sessionState.value = hidden
        locationFeed.emitFix(fixAt(HUT))
        assertThat(weather.isUntouched).isTrue()

        // A recording is always the hiker's own start.
        recording.moveTo(RecordingPhase.RECORDING)
        locationFeed.emitFix(fixAt(HUT))
        assertThat(weather.moves).containsExactly(HUT)
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Recording)
    }

    @Test
    fun aUiTestIsToldOfOnlyWithAWeatherScenario() = runTest {
        val config = LaunchConfigHolder(LaunchConfig(isUiTesting = true))
        startSync(config)
        recording.moveTo(RecordingPhase.RECORDING)
        locationFeed.emitFix(fixAt(TRAILHEAD))
        recording.stateFlow.value = RecordingSessionState()
        assertThat(weather.isUntouched).isTrue()

        config.mergeWith { it.copy(weatherScenarioName = WeatherLaunchScenarios.ALERTS) }
        recording.moveTo(RecordingPhase.RECORDING)
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Recording)
    }

    private fun TestScope.startSync(
        config: LaunchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        dispatcher: TestDispatcher = UnconfinedTestDispatcher(testScheduler)
    ) {
        HikeWeatherSync(
            recordingController = recording,
            trailWalkController = walk,
            locationFeed = locationFeed,
            weatherRepository = weather,
            launchConfigHolder = config,
            applicationScope = CoroutineScope(backgroundScope.coroutineContext + dispatcher)
        ).start()
    }

    private fun walking(phase: TrailWalkPhase) = TrailWalkSessionState(walkedHikeId = TRAIL, phase = phase)

    private fun fixAt(coordinate: GeoCoordinate) = LocationFix(
        latitude = coordinate.latitude,
        longitude = coordinate.longitude,
        timestampEpochMillis = 1_750_000_000_000L,
        horizontalAccuracyMeters = 6.0
    )

    private class ControllableRecordingController : RecordingController by LocalFakeRecordingController() {
        val stateFlow = MutableStateFlow(RecordingSessionState())
        override val state: StateFlow<RecordingSessionState> = stateFlow

        fun moveTo(phase: RecordingPhase) {
            stateFlow.value = RecordingSessionState(phase = phase, sessionId = "rec-1")
        }
    }

    private companion object {
        val TRAIL = HikeId("ridge")
        val TRAILHEAD = GeoCoordinate(47.7184, 12.8317)
        val RIDGE = GeoCoordinate(47.7284, 12.8417)
        val HUT = GeoCoordinate(47.7384, 12.8517)
    }
}
