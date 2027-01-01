package app.openhikes.core.location

import android.app.Notification
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Location switched off on the phone while a trail is followed, and switched on again. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkLocationOffTest {
    private val clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
    private val hike = thumseeLoop()
    private val profile = RouteProfile.from(hike.route)
    private val hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
    private val settingsRepository = LocalFakeUserSettingsRepository()
    private val reminderNotifier = LocalFakeHikeReminderNotifier()
    private val locationFeed = LocalFakeLocationFeed(clock)
    private val recordingController = LocalFakeRecordingController()
    private val serviceBridge = LocalFakeServiceBridge()
    private val notificationPoster = LocalFakeNotificationPoster()

    @Test
    fun aWalkWaitsForLocationSaysSoAndGoesOnByItselfOnceItIsBack() = runTest {
        val controller = createController()
        assertThat(controller.startByHand(hike.id)).isTrue()
        walkTo(20.0)
        walkTo(40.0)
        val walkedSeconds = controller.activeSeconds()
        val covered = controller.progressState.value.coveredFraction
        val servicesStarted = serviceBridge.ensureStartedCount

        locationFeed.isLocationOn = false
        passes(Duration.ofSeconds(4))

        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(controller.sessionState.value.isLocationOff).isTrue()
        assertThat(controller.sessionState.value.permissionIssue).isNull()
        assertThat(statusShown()).isEqualTo("Location is off")
        assertThat(actionsShown()).containsExactly("Turn On Location")

        passes(Duration.ofMinutes(20))
        assertThat(controller.activeSeconds()).isEqualTo(walkedSeconds)
        locationFeed.isLocationOn = true
        passes(Duration.ofSeconds(1))
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(controller.sessionState.value.isLocationOff).isFalse()
        assertThat(statusShown()).isEqualTo("Following trail")
        // Android refuses a service start from the background, so none is asked for.
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(servicesStarted)

        // Farther along: the trail between was not seen, so it is not covered. Of the places within
        // 20 m of the best match the follower takes the one nearest to the last, hence no exact spot.
        walkTo(600.0)
        assertThat(controller.progressState.value.lastMatchedDistanceMeters).isGreaterThan(500.0)
        assertThat(controller.progressState.value.coveredFraction - covered).isLessThan(0.02)
    }

    @Test
    fun offAndOnWithinASecondIsNotTold() = runTest {
        val controller = createController()
        controller.startByHand(hike.id)
        walkTo(20.0)
        val posted = notificationPoster.posted.size

        locationFeed.isLocationOn = false
        passes(Duration.ofMillis(800))
        locationFeed.isLocationOn = true
        passes(Duration.ofSeconds(10))

        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(notificationPoster.posted).hasSize(posted)
    }

    @Test
    fun anOutageTooShortToBeToldIsNeitherCoveredNorWalkedTime() = runTest {
        val controller = createController()
        controller.startByHand(hike.id)
        walkTo(20.0)
        locationFeed.isLocationOn = false
        passes(Duration.ofSeconds(5))
        locationFeed.isLocationOn = true
        walkTo(40.0)
        walkTo(60.0)
        val covered = controller.progressState.value.coveredFraction
        val walkedSeconds = controller.activeSeconds()

        locationFeed.isLocationOn = false
        passes(Duration.ofSeconds(25))
        locationFeed.isLocationOn = true
        walkTo(260.0)

        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(controller.progressState.value.lastMatchedDistanceMeters).isGreaterThan(200.0)
        assertThat(controller.progressState.value.coveredFraction).isEqualTo(covered)
        assertThat(controller.activeSeconds()).isEqualTo(walkedSeconds)
    }

    @Test
    fun aWalkEndedBeforeAFixCameAgainLeavesTheOutageOut() = runTest {
        val controller = createController()
        controller.startByHand(hike.id)
        for (distance in 1..12) walkTo(distance * 20.0)
        val walkedSeconds = controller.activeSeconds()
        locationFeed.isLocationOn = false
        // Asleep, no coroutine's delay runs on; the phone's elapsed realtime does.
        clock.advanceBy(Duration.ofMinutes(9))
        locationFeed.isLocationOn = true
        runCurrent()

        val end = controller.endWalk() as TrailWalkEnd.Kept

        assertThat(end.walk.durationSeconds).isEqualTo(walkedSeconds)
    }

    @Test
    fun closingTheHikeWhileTheWaitIsStoredStillSaysThatTheWalkWaits() = runTest {
        val controller = createController()
        locationFeed.isLocationOn = false
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred())
        hikeRepository.nextPersistGate = gates.first()
        val sheet = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val start = sheet.launch { controller.startByHand(hike.id) }
        hikeRepository.nextPersistGate = gates.last()
        gates.first().complete(Unit)
        runCurrent()

        start.cancel()
        gates.last().complete(Unit)
        runCurrent()

        assertThat(controller.sessionState.value.isLocationOff).isTrue()
        assertThat(statusShown()).isEqualTo("Location is off")
    }

    @Test
    fun aQuestionWhetherTheHikerLeftTheTrailMakesWayForTheSwitch() = runTest {
        val controller = createController()
        controller.startByHand(hike.id)
        walkTo(20.0)
        repeat(14) { emitFix(GeoCoordinate(47.7300, 12.7900)) }
        assertThat(controller.sessionState.value.offTrailQuestion).isNotNull()

        locationFeed.isLocationOn = false
        passes(Duration.ofSeconds(4))

        assertThat(controller.sessionState.value.isLocationOff).isTrue()
        assertThat(controller.sessionState.value.offTrailQuestion).isNull()
    }

    @Test
    fun aWaitForLocationIsNotTimeOffTheTrail() = runTest {
        val controller = createController()
        controller.startByHand(hike.id)
        walkTo(20.0)
        val hut = GeoCoordinate(47.7300, 12.7900)
        emitFix(hut)
        locationFeed.isLocationOn = false
        passes(Duration.ofMinutes(10))
        assertThat(controller.sessionState.value.isLocationOff).isTrue()
        locationFeed.isLocationOn = true
        passes(Duration.ofSeconds(1))

        emitFix(hut)
        assertThat(controller.sessionState.value.offTrailQuestion).isNull()
        repeat(14) { emitFix(hut) }
        assertThat(controller.sessionState.value.offTrailQuestion).isNotNull()
    }

    @Test
    fun anOutageSleptThroughIsNotTimeOffTheTrail() = runTest {
        val controller = createController()
        controller.startByHand(hike.id)
        walkTo(20.0)
        val hut = GeoCoordinate(47.7300, 12.7900)
        emitFix(hut)
        locationFeed.isLocationOn = false
        // Asleep, no coroutine's delay runs on, so the walk never waits for Location.
        clock.advanceBy(Duration.ofMinutes(10))
        locationFeed.isLocationOn = true
        runCurrent()

        emitFix(hut)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(controller.sessionState.value.offTrailQuestion).isNull()
        repeat(14) { emitFix(hut) }
        assertThat(controller.sessionState.value.offTrailQuestion).isNotNull()
    }

    @Test
    fun aStartAndAResumeWithLocationOffWaitForIt() = runTest {
        val controller = createController()
        locationFeed.isLocationOn = false

        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.sessionState.value.isLocationOff).isTrue()
        locationFeed.isLocationOn = true
        runCurrent()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        assertThat(controller.pause()).isTrue()
        locationFeed.isLocationOn = false
        assertThat(controller.sessionState.value.isLocationOff).isFalse()
        assertThat(controller.resume()).isTrue()
        assertThat(controller.sessionState.value.isLocationOff).isTrue()
        locationFeed.isLocationOn = true
        runCurrent()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aWalkPausedWhileItWaitsDoesNotGoOnByItself() = runTest {
        val controller = createController()
        controller.startByHand(hike.id)
        walkTo(20.0)
        locationFeed.isLocationOn = false
        passes(Duration.ofSeconds(4))

        val walk = controller.sessionState.value.activeWalkKey!!
        assertThat(controller.pause(walk)).isEqualTo(TrailWalkPhaseChange.CHANGED)
        locationFeed.isLocationOn = true
        passes(Duration.ofSeconds(10))

        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(controller.sessionState.value.isLocationOff).isFalse()
        assertThat(actionsShown()).containsExactly("Resume")
    }

    @Test
    fun aWalkRestoredWithLocationOffWaitsAndGoesOn() = runTest {
        createController().startByHand(hike.id)
        locationFeed.stopUpdates()
        locationFeed.isLocationOn = false

        val relaunched = createController()
        relaunched.restoreAtLaunch()
        assertThat(relaunched.sessionState.value.isLocationOff).isTrue()

        locationFeed.isLocationOn = true
        runCurrent()
        assertThat(relaunched.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aWalkLeftWithLocationOffForAsLongAsOneIsAbandonedAfterEnds() = runTest {
        val controller = createController()
        controller.startByHand(hike.id)
        walkTo(20.0)
        locationFeed.isLocationOn = false
        passes(Duration.ofSeconds(4))

        clock.advanceBy(Duration.ofMillis(TrailWalkPolicy.ABANDON_AFTER_MILLIS))
        locationFeed.isLocationOn = true
        runCurrent()

        assertThat(controller.sessionState.value.phase).isNull()
    }

    private suspend fun TestScope.walkTo(distanceMeters: Double) = emitFix(profile.coordinateAt(distanceMeters)!!)

    private suspend fun TestScope.emitFix(coordinate: GeoCoordinate) {
        passes(Duration.ofSeconds(10))
        locationFeed.emitFix(
            LocationFix(
                latitude = coordinate.latitude,
                longitude = coordinate.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 5.0
            )
        )
        runCurrent()
    }

    /** Time passes with the phone awake: by its clocks and for every delay. */
    private fun TestScope.passes(duration: Duration) {
        clock.advanceBy(duration)
        testScheduler.advanceTimeBy(duration.toMillis())
        runCurrent()
    }

    private fun statusShown(): String =
        notificationPoster.posted.last().extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString()

    private fun actionsShown(): List<String> =
        notificationPoster.posted.last().actions.orEmpty().map { it.title.toString() }

    private fun thumseeLoop(): Hike {
        val parsed = GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success
        val track = parsed.value.first()
        return Hike(
            id = HikeId("thumsee-1"),
            title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
            distanceMeters = track.distanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = track.route
        )
    }

    private fun TestScope.createController(): DefaultTrailWalkController {
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settingsRepository,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = notificationPoster,
                clock = clock
            ),
            outings = OutingOwner(serviceBridge),
            hikeReminderController = DefaultHikeReminderController(
                notifier = reminderNotifier,
                userSettingsRepository = settingsRepository,
                clock = hikeClock,
                applicationScope = scope
            ),
            junctionProvider = object : TrailJunctionProvider {
                override suspend fun junctionsAlong(
                    profile: RouteProfile,
                    earlier: List<TrailJunction>
                ): TrailJunctionRead = TrailJunctionRead(emptyList())
            },
            junctionVoice = object : JunctionVoice {
                override val speechStatus: StateFlow<JunctionSpeechStatus> =
                    MutableStateFlow(JunctionSpeechStatus.READY)
                override fun speak(prompt: JunctionSpeechPrompt) = Unit
                override fun stopSpeaking() = Unit
            },
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
    }

    private companion object {
        const val START_TIME_MILLIS = 1_710_000_000_000L
    }
}
