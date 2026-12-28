package app.openhikes.core.location

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.HikeClockUse
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeArmedTrailStore
import app.openhikes.core.testing.FakeBackgroundAllowancesSource
import app.openhikes.core.testing.FakeBackgroundLocationAccessSource
import app.openhikes.core.testing.FakeTrailArrivalWatch
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.format.HikeMetricsFormatter
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Following a trail on a phone whose clock is changed meanwhile: the walk still starts, keeps
 * matching, and keeps its times on the clock it began with, in the same process, the next, and
 * after a reboot. Fixes are stamped as the location feed stamps them, on the hike clock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkClockChangeTest {
    private val clock = TestClock(START)
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository

    @Before
    fun setUp() {
        val track = (GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success).value.first()
        hike = Hike(
            id = HikeId("thumsee-1"),
            title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
            distanceMeters = track.distanceMeters,
            dateEpochMillis = START.toEpochMilli(),
            autoFollowEnabled = true,
            route = track.route
        )
        profile = RouteProfile.from(hike.route)
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
    }

    @Test
    fun aClockPutBackAsTheHikerSetsOffStillStartsTheWalk() = runTest {
        val process = process()
        process.controller.attachForegroundHike(hike, profile)
        process.walkAlong(0.0, 40.0)
        val departure = clock.now()

        clock.set(clock.now().minus(Duration.ofHours(1)))
        process.walkAlong(80.0, 120.0, 160.0, 200.0)

        assertThat(process.controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        process.controller.endWalk()
        assertThat(hikeRepository.savedWalks().single().startedAtEpochMillis).isEqualTo(departure.toEpochMilli())
    }

    private suspend fun TestScope.expiredDeparture(
        recorder: LocalFakeRecordingController = LocalFakeRecordingController()
    ): Process {
        val process = process(recorder)
        process.controller.attachForegroundHike(hike, profile)
        process.walkAlong(0.0, 40.0)
        process.controller.detachForegroundHike(hike.id)
        clock.advanceBy(Duration.ofMinutes(40))
        clock.set(clock.now().minus(Duration.ofHours(1)))
        return process
    }

    @Test
    fun anArrivalAfterAnExpiredDepartureHoldsTheCorrectedClock() = runTest {
        val process = expiredDeparture()
        val arrival = clock.now()
        assertThat(process.controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        clock.set(clock.now().plus(Duration.ofHours(1)))

        assertThat(process.hikeClock.now()).isEqualTo(arrival)
    }

    @Test
    fun anExpiredDepartureLetsTheNextWalkStartOnTheCorrectedClock() = runTest {
        val process = expiredDeparture()
        process.controller.attachForegroundHike(hike, profile)
        process.walkAlong(0.0, 40.0)
        val departure = clock.now()
        process.walkAlong(80.0, 120.0, 160.0, 200.0)
        process.controller.endWalk()

        val walk = hikeRepository.savedWalks().single()
        assertThat(walk.startedAtEpochMillis).isEqualTo(departure.toEpochMilli())
        assertThat(walk.endedAtEpochMillis).isEqualTo(clock.now().toEpochMilli())
    }

    @Test
    fun aRecordingCannotLeaveAnExpiredDepartureInTheFuture() = runTest {
        val recorder = LocalFakeRecordingController()
        val process = expiredDeparture(recorder)
        // The recording takes a new clock while no detail is attached and no fixes arrive.
        process.hikeClock.hold(HikeClockUse.RECORDING)
        recorder.publish(RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "short", hasRun = true))
        process.hikeClock.release(HikeClockUse.RECORDING)
        recorder.publish(RecordingSessionState())

        process.controller.attachForegroundHike(hike, profile)
        process.walkAlong(0.0, 40.0)
        val departure = clock.now()
        process.walkAlong(80.0, 120.0, 160.0, 200.0)

        assertThat(process.controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        process.controller.endWalk()
        assertThat(hikeRepository.savedWalks().single().startedAtEpochMillis).isEqualTo(departure.toEpochMilli())
    }

    @Test
    fun aRecordingRefusedBeforePublishingItsSessionCannotPreserveAnExpiredDeparture() = runTest {
        val process = expiredDeparture()
        // The journal refused the write before a recording claim could be published.
        process.hikeClock.hold(HikeClockUse.RECORDING)
        process.hikeClock.release(HikeClockUse.RECORDING)

        process.controller.attachForegroundHike(hike, profile)
        process.walkAlong(0.0, 40.0)
        val departure = clock.now()
        process.walkAlong(80.0, 120.0, 160.0, 200.0)
        assertThat(process.controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        process.controller.endWalk()
        assertThat(hikeRepository.savedWalks().single().startedAtEpochMillis).isEqualTo(departure.toEpochMilli())
    }

    @Test
    fun aFixStampedBeforeTheClockWasPutBackStillCounts() = runTest {
        val process = process()
        process.controller.attachForegroundHike(hike, profile)
        process.walkAlong(0.0, 40.0, 80.0, 120.0, 160.0, 200.0, stampedAheadMillis = 3_600_000L)

        assertThat(process.controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aClockPutForwardAndThenBackMidWalkKeepsItsTimesInOrder() = runTest {
        val process = process()
        process.controller.attachForegroundHike(hike, profile)
        assertThat(process.controller.startByHand(hike.id)).isTrue()
        process.walkAlong(0.0, 40.0, 80.0)
        clock.set(clock.now().plus(Duration.ofHours(1)))
        process.walkAlong(120.0, 160.0)
        clock.set(clock.now().minus(Duration.ofHours(2)))
        process.walkAlong(200.0, 240.0)

        process.controller.endWalk()

        val walk = hikeRepository.savedWalks().single()
        assertThat(walk.startedAtEpochMillis).isEqualTo(START.toEpochMilli())
        assertThat(walk.endedAtEpochMillis).isEqualTo(START.plusSeconds(7 * STEP_SECONDS).toEpochMilli())
        assertThat(walk.coverage.walkedMeters).isWithin(15.0).of(240.0)
    }

    @Test
    fun theNotificationKeepsUpWithTheWalkAfterAClockChange() = runTest {
        for (change in listOf(-3_600L, 3_600L)) {
            val process = process()
            process.controller.attachForegroundHike(hike, profile)
            val startedAt = clock.now()
            assertThat(process.controller.startByHand(hike.id)).isTrue()
            process.walkAlong(0.0, 40.0, 80.0)
            clock.set(clock.now().plusSeconds(change))

            // Standing still has no new figures: the stopwatch alone is put right, at once.
            process.walkAlong(80.0)
            assertWithMessage("$change s").that(process.notificationPoster.posted.last().`when`)
                .isEqualTo(startedAt.plusSeconds(change).toEpochMilli())

            process.walkAlong(120.0, 160.0, 200.0)
            val progress = process.controller.progressState.value
            val text = process.notificationPoster.posted.last().extras.getCharSequence(Notification.EXTRA_TEXT)
            assertWithMessage("$change s").that(text.toString())
                .contains(HikeMetricsFormatter.formatDistance(progress.metersLeft, DistanceUnit.METRIC))
            assertWithMessage("$change s").that(text.toString())
                .contains(HikeMetricsFormatter.formatDuration(checkNotNull(progress.secondsLeft)))
            process.controller.endWalk()
            process.scope.cancel()
        }
    }

    @Test
    fun aClockPutBackAsAnArrivalBeginsChangesNeitherItsEndNorItsWalk() = runTest {
        for (setsOff in listOf(false, true)) {
            val process = process()
            // Between the arrival being noticed and its GPS running.
            process.serviceBridge.onEnsureStarted = { clock.set(clock.now().minus(Duration.ofHours(1))) }
            assertThat(process.controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
            process.serviceBridge.onEnsureStarted = null

            if (setsOff) {
                process.walkAlong(0.0, 40.0, 80.0, 120.0, 160.0, 200.0)
                assertThat(process.controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
                // The arrival's GPS had an end; the walk's has none.
                assertThat(process.locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.Precise)
            } else {
                process.assertArrivalEndsAfterFifteenMinutes()
            }
        }
    }

    @Test
    fun anArrivalEndsInTimeThoughARecordingThatCouldNotStartMovedTheHikeClock() = runTest {
        val process = process()
        assertThat(process.controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        clock.set(clock.now().minus(Duration.ofHours(1)))
        // A recording takes the phone's time afresh, and lets go of it when its start fails.
        process.hikeClock.hold(HikeClockUse.RECORDING)
        process.hikeClock.release(HikeClockUse.RECORDING)

        process.assertArrivalEndsAfterFifteenMinutes()
    }

    @Test
    fun aDeliveryWaitingWhileTheClockIsPutBackIsStillAnArrival() = runTest {
        val process = process()
        val tracker = process.backgroundTracker()
        process.controller.attachForegroundHike(hike, profile)
        process.controller.detachForegroundHike(hike.id)
        tracker.onBackgroundFix(process.deliveryAt(GeoCoordinate(latitude = 47.69, longitude = 12.78)))
        val atTheTrail = process.deliveryAt(checkNotNull(profile.coordinateAt(200.0)))

        clock.set(clock.now().minus(Duration.ofHours(1)))
        tracker.onBackgroundFix(atTheTrail)

        assertThat(process.controller.sessionState.value.arrivingTrail?.hikeId).isEqualTo(hike.id)
    }

    private fun Process.deliveryAt(place: GeoCoordinate) = LocationFix(
        latitude = place.latitude,
        longitude = place.longitude,
        timestampEpochMillis = hikeClock.epochMillisAt(clock.monotonicMillis()),
        horizontalAccuracyMeters = 15.0,
        elapsedRealtimeMillis = clock.monotonicMillis()
    )

    private fun Process.backgroundTracker() = BackgroundTrailTracker(
        userSettingsRepository = LocalFakeUserSettingsRepository(UserSettings(backgroundTrailTrackingEnabled = true)),
        hikeRepository = hikeRepository,
        trailWalkController = controller,
        recordingController = LocalFakeRecordingController(),
        store = FakeArmedTrailStore(),
        watch = FakeTrailArrivalWatch(),
        accessSource = FakeBackgroundLocationAccessSource(BackgroundLocationAccess.ALL_THE_TIME),
        allowancesSource = FakeBackgroundAllowancesSource(),
        notifier = RecordingArrivalNotifier(),
        clock = hikeClock,
        libraryStorage = LibraryStorage.Durable,
        applicationScope = scope
    ).also { it.start() }

    private suspend fun Process.assertArrivalEndsAfterFifteenMinutes() {
        clock.advanceBy(Duration.ofMinutes(15))
        controller.giveUpArrivalIfDue()

        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
        assertThat(locationFeed.activeProfile.value).isNull()
    }

    @Test
    fun aStartByHandGivenUpBeforeItIsStoredLetsTheClockAndAnArrivalGo() = runTest {
        val process = process()
        assertThat(process.controller.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        hikeRepository.nextPersistGate = CompletableDeferred()
        // The hike's sheet, whose scope the start runs in, is closed while the walk is being stored.
        val start = process.scope.launch { process.controller.startByHand(hike.id) }
        start.cancelAndJoin()
        clock.set(clock.now().plus(Duration.ofMinutes(10)))

        assertThat(process.hikeClock.now()).isEqualTo(clock.now())
        assertThat(process.controller.sessionState.value.arrivingTrail).isNull()
        assertThat(process.locationFeed.activeProfile.value).isNull()
        assertThat(process.serviceBridge.stopServiceCount).isEqualTo(1)
    }

    @Test
    fun stalePausedWalkEndsAtItsLastMatchBeforeTheLongGap() = runTest {
        checkStaleWalk(earlierPause = Duration.ZERO)
    }

    @Test
    fun stalePausedWalkAlsoExcludesAnEarlierBreak() = runTest {
        checkStaleWalk(earlierPause = Duration.ofMinutes(5))
    }

    private suspend fun TestScope.checkStaleWalk(earlierPause: Duration) {
        val process = process()
        process.controller.attachForegroundHike(hike, profile)
        assertThat(process.controller.startByHand(hike.id)).isTrue()
        process.walkAlong(0.0, 40.0, 80.0)
        if (!earlierPause.isZero) {
            process.controller.pause()
            clock.advanceBy(earlierPause)
            process.controller.resume()
        }
        process.walkAlong(120.0, 160.0, 200.0)
        val lastMatch = clock.now().toEpochMilli()
        clock.advanceBy(Duration.ofMinutes(30))
        process.controller.pause()
        process.scope.cancel()

        clock.advanceBy(Duration.ofHours(25))
        process().controller.restoreAtLaunch()

        val walk = hikeRepository.savedWalks().single()
        assertThat(walk.startedAtEpochMillis).isEqualTo(START.toEpochMilli())
        assertThat(walk.endedAtEpochMillis).isEqualTo(lastMatch)
        assertThat(walk.durationSeconds).isWithin(0.001).of(6.0 * STEP_SECONDS)
    }

    @Test
    fun aWalkRestoredByTheNextProcessGoesOnOnItsOwnClock() = runTest {
        walkAndDie()
        clock.set(clock.now().minus(Duration.ofHours(1)))
        clock.advanceBy(Duration.ofSeconds(60))

        relaunchAndWalkOn(secondsAway = 60L)
    }

    @Test
    fun aWalkRestoredAfterARebootGoesOnBehindNoneOfItsOwnTimes() = runTest {
        walkAndDie()
        clock.reboot(offFor = Duration.ofSeconds(50), upFor = Duration.ofSeconds(10))

        relaunchAndWalkOn(secondsAway = 60L)
    }

    @Test
    fun aWalkHandedToARecordingHandsItsClockOverToo() = runTest {
        val process = process()
        process.controller.attachForegroundHike(hike, profile)
        assertThat(process.controller.startByHand(hike.id)).isTrue()
        process.walkAlong(0.0, 40.0, 80.0, 120.0)
        clock.set(clock.now().minus(Duration.ofHours(1)))

        val walkKey = checkNotNull(process.controller.sessionState.value.activeWalkKey)
        val seed = checkNotNull(process.controller.handOffToRecording(walkKey).seed)

        assertThat(checkNotNull(seed.clockMark).epochMillis)
            .isEqualTo(START.plusSeconds(4 * STEP_SECONDS).toEpochMilli())
        // Nothing is under way any more: the next walk goes by the phone's clock as it is.
        assertThat(process.hikeClock.now()).isEqualTo(clock.now())
    }

    /** A walk of three matches, ten seconds apart, whose process then ends. */
    private suspend fun TestScope.walkAndDie() {
        val process = process()
        process.controller.attachForegroundHike(hike, profile)
        assertThat(process.controller.startByHand(hike.id)).isTrue()
        process.walkAlong(0.0, 40.0, 80.0)
        // Each saves the walk, so the latest match is on disk when the process ends.
        process.controller.pause()
        process.controller.resume()
        process.scope.cancel()
    }

    /** The next process, [secondsAway] after the last, follows the walk four matches more and ends it. */
    private suspend fun TestScope.relaunchAndWalkOn(secondsAway: Long) {
        val relaunched = process()
        relaunched.controller.restoreAtLaunch()
        assertThat(relaunched.controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        relaunched.walkAlong(120.0, 160.0, 200.0, 240.0)
        relaunched.controller.endWalk()

        val walk = hikeRepository.savedWalks().single()
        assertThat(walk.startedAtEpochMillis).isEqualTo(START.toEpochMilli())
        assertThat(walk.endedAtEpochMillis)
            .isEqualTo(START.plusSeconds(3 * STEP_SECONDS + secondsAway + 4 * STEP_SECONDS).toEpochMilli())
        // More than the first process walked, so the fixes after the relaunch were kept, and without
        // the 40 m between the two that nobody saw walked.
        assertThat(walk.coverage.walkedMeters).isGreaterThan(150.0)
        assertThat(walk.coverage.walkedMeters).isLessThan(205.0)
        assertThat(walk.durationSeconds).isWithin(1.0).of(7.0 * STEP_SECONDS)
    }

    private class Process(
        val scope: CoroutineScope,
        val hikeClock: HikeClock,
        val controller: DefaultTrailWalkController,
        val locationFeed: LocalFakeLocationFeed,
        val serviceBridge: LocalFakeServiceBridge,
        val notificationPoster: LocalFakeNotificationPoster
    )

    /** Fixes [alongMeters] along the trail, [STEP_SECONDS] apart, on foot. */
    private suspend fun Process.walkAlong(vararg alongMeters: Double, stampedAheadMillis: Long = 0L) {
        for (meters in alongMeters) {
            clock.advanceBy(Duration.ofSeconds(STEP_SECONDS))
            val point = requireNotNull(profile.coordinateAt(meters))
            locationFeed.emitFix(
                LocationFix(
                    latitude = point.latitude,
                    longitude = point.longitude,
                    timestampEpochMillis = hikeClock.epochMillisAt(clock.monotonicMillis()) + stampedAheadMillis,
                    horizontalAccuracyMeters = 6.0,
                    speedMps = 1.4,
                    elapsedRealtimeMillis = clock.monotonicMillis()
                )
            )
        }
    }

    private fun TestScope.process(
        recordingController: LocalFakeRecordingController = LocalFakeRecordingController()
    ): Process {
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(
            backgroundScope.coroutineContext +
                SupervisorJob(backgroundScope.coroutineContext.job) +
                UnconfinedTestDispatcher(testScheduler)
        )
        val settings = LocalFakeUserSettingsRepository()
        val locationFeed = LocalFakeLocationFeed()
        val serviceBridge = LocalFakeServiceBridge()
        val notificationPoster = LocalFakeNotificationPoster()
        val controller = DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settings,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext<Context>()),
                poster = notificationPoster,
                clock = clock
            ),
            outings = OutingOwner(serviceBridge).apply {
                recorderIs(recordingController.state) { false }
            },
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = settings,
                clock = hikeClock,
                applicationScope = scope
            ),
            junctionProvider = NoJunctions,
            junctionVoice = SilentVoice,
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
        return Process(scope, hikeClock, controller, locationFeed, serviceBridge, notificationPoster)
    }

    private object NoJunctions : TrailJunctionProvider {
        override suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction>): TrailJunctionRead =
            TrailJunctionRead(emptyList())
    }

    private object SilentVoice : JunctionVoice {
        override val speechStatus = MutableStateFlow(JunctionSpeechStatus.READY)

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    private companion object {
        val START: Instant = Instant.parse("2026-08-14T09:00:00Z")
        const val STEP_SECONDS = 30L
    }
}
