package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.BackgroundTrailTrackingStatus
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeArmedTrailStore
import app.openhikes.core.testing.FakeBackgroundLocationAccessSource
import app.openhikes.core.testing.FakeTrailArrivalWatch
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * *Background Trail Tracking* end to end on the JVM: the trail a screen opened is armed, stored,
 * and watched for, and a fix delivered while the app is closed starts the real walk engine's walk
 * in the foreground service, or stands down, as [app.openhikes.core.model.TrailArrivalDecision]
 * says. No real location, clock, or notification is touched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BackgroundTrailTrackerTest {
    private lateinit var clock: TestClock
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var settings: LocalFakeUserSettingsRepository
    private lateinit var recordingController: LocalFakeRecordingController
    private lateinit var serviceBridge: LocalFakeServiceBridge
    private lateinit var store: FakeArmedTrailStore
    private lateinit var watch: FakeTrailArrivalWatch
    private lateinit var access: FakeBackgroundLocationAccessSource
    private lateinit var notifier: RecordingArrivalNotifier

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        val track = (GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success).value.first()
        hike = Hike(
            id = HikeId("thumsee-1"),
            title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
            distanceMeters = track.distanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = track.route
        )
        profile = RouteProfile.from(hike.route)
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        settings = LocalFakeUserSettingsRepository(UserSettings(backgroundTrailTrackingEnabled = true))
        recordingController = LocalFakeRecordingController()
        serviceBridge = LocalFakeServiceBridge()
        store = FakeArmedTrailStore()
        watch = FakeTrailArrivalWatch()
        access = FakeBackgroundLocationAccessSource(BackgroundLocationAccess.ALL_THE_TIME)
        notifier = RecordingArrivalNotifier()
    }

    @Test
    fun withTheSwitchOffOpeningATrailArmsAndWatchesNothing() = runTest {
        settings.setBackgroundTrailTrackingEnabled(false)
        val (controller, tracker) = createTracker()

        controller.attachForegroundHike(hike, profile)

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.OFF)
        assertThat(store.stored).isNull()
        assertThat(watch.watchCount).isEqualTo(0)
    }

    @Test
    fun openingATrailArmsItStoresItAndWatchesForIt() = runTest {
        val (controller, tracker) = createTracker()

        controller.attachForegroundHike(hike, profile)
        controller.detachForegroundHike(hike.id)

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.WATCHING)
        assertThat(store.stored?.hikeId).isEqualTo(hike.id)
        assertThat(store.stored?.title).isEqualTo(hike.displayTitle)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun arrivingStartsFollowingInTheForegroundServiceAndSpendsTheArming() = runTest {
        val (controller, tracker) = createArmedTracker()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        val session = controller.sessionState.value
        assertThat(session.walkedHikeId).isEqualTo(hike.id)
        assertThat(session.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(session.startNotice?.hikeId).isEqualTo(hike.id)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(tracker.arming.value.armed).isNull()
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aFixAwayFromTheTrailKeepsWatching() = runTest {
        val (controller, tracker) = createArmedTracker()

        tracker.onBackgroundFix(fixAt(FAR_FROM_TRAIL))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun arrivingTwiceStartsOneWalk() = runTest {
        val (controller, tracker) = createArmedTracker()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val firstWalkStart = controller.sessionState.value.walkStartedAtEpochMillis
        clock.advanceBy(Duration.ofMinutes(1))
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[4]))

        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(controller.sessionState.value.walkStartedAtEpochMillis).isEqualTo(firstWalkStart)
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun arrivingWhileARecordingRunsStartsNoWalkAndStandsDown() = runTest {
        val (controller, tracker) = createArmedTracker()
        recordingController.start()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun locationAllTheTimeDeclinedWatchesNothingAndSaysWhy() = runTest {
        access.access = BackgroundLocationAccess.WHILE_IN_USE
        val (controller, tracker) = createTracker()

        controller.attachForegroundHike(hike, profile)
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_LOCATION_ALL_THE_TIME)
        assertThat(watch.watchCount).isEqualTo(0)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun accessLoweredLaterStopsWatchingAndGivingItBackWatchesTheSameTrailAgain() = runTest {
        val (_, tracker) = createArmedTracker()

        access.access = BackgroundLocationAccess.ALL_THE_TIME_APPROXIMATE
        tracker.refreshAccess()
        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_PRECISE_LOCATION)
        assertThat(watch.isWatching).isFalse()
        assertThat(store.stored?.hikeId).isEqualTo(hike.id)

        access.access = BackgroundLocationAccess.ALL_THE_TIME
        tracker.refreshAccess()
        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.WATCHING)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun accessWithdrawnWhileClosedIsNoticedByTheNextDeliveryAndStartsNothing() = runTest {
        val (controller, tracker) = createArmedTracker()
        access.access = BackgroundLocationAccess.NONE

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(watch.isWatching).isFalse()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)
    }

    @Test
    fun afterARebootTheStoredTrailIsWatchedAgainAndItsArrivalStartsTheWalk() = runTest {
        createArmedTracker()
        // The phone restarts: the process and Android's location request are both gone.
        watch.forgetRegistration()
        val (controller, tracker) = createTracker()

        tracker.rearm()
        assertThat(watch.isWatching).isTrue()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.walkedHikeId).isEqualTo(hike.id)
    }

    @Test
    fun deletingTheArmedHikeLeavesNoFence() = runTest {
        val (_, tracker) = createArmedTracker()

        hikeRepository.replaceHikes(emptyList())

        assertThat(tracker.arming.value.armed).isNull()
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aHikeDeletedWhileTheAppWasClosedStandsDownAtItsArrival() = runTest {
        store = FakeArmedTrailStore(requireNotNull(ArmedTrail.of(hike, START_TIME_MILLIS)))
        hikeRepository.replaceHikes(emptyList())
        val (controller, tracker) = createTracker()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun turningTheSwitchOffForgetsTheTrailAndADeliveryStillInFlightStartsNothing() = runTest {
        val (controller, tracker) = createArmedTracker()

        settings.setBackgroundTrailTrackingEnabled(false)
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun followThisTrailTurnedOffStandsTheArmingDown() = runTest {
        val (controller, tracker) = createArmedTracker()

        val followOff = hike.copy(autoFollowEnabled = false)
        hikeRepository.replaceHikes(listOf(followOff))
        controller.attachForegroundHike(followOff, profile)

        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aWalkTheOpenScreenStartsSpendsTheArming() = runTest {
        val (controller, tracker) = createArmedTracker()
        controller.attachForegroundHike(hike, profile)

        assertThat(controller.startByHand(hike.id)).isTrue()

        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun whenAndroidRefusesTheServiceTheHikerIsToldTheyArrived() = runTest {
        val (controller, tracker) = createArmedTracker()
        serviceBridge.nextEnsureStartedError = IllegalStateException("Background start not allowed")

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(notifier.notified.map { it.hikeId }).containsExactly(hike.id)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    private fun TestScope.createArmedTracker(): Pair<DefaultTrailWalkController, BackgroundTrailTracker> {
        val created = createTracker()
        created.first.attachForegroundHike(hike, profile)
        created.first.detachForegroundHike(hike.id)
        assertThat(watch.isWatching).isTrue()
        return created
    }

    private fun TestScope.createTracker(): Pair<DefaultTrailWalkController, BackgroundTrailTracker> {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val reminderController = DefaultHikeReminderController(
            notifier = LocalFakeHikeReminderNotifier(),
            userSettingsRepository = settings,
            clock = clock,
            applicationScope = scope
        ).apply {
            hasActiveRecording = { recordingController.state.value.isActive }
        }
        val controller = DefaultTrailWalkController(
            clock = clock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settings,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = LocalFakeLocationFeed(),
            recordingController = recordingController,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(context),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            serviceBridge = serviceBridge,
            hikeReminderController = reminderController,
            junctionProvider = object : TrailJunctionProvider {
                override suspend fun junctionsAlong(
                    profile: RouteProfile,
                    earlier: List<app.openhikes.core.model.TrailJunction>
                ): TrailJunctionRead = TrailJunctionRead(emptyList())
            },
            junctionVoice = SilentJunctionVoice(),
            applicationScope = scope
        )
        val tracker = BackgroundTrailTracker(
            userSettingsRepository = settings,
            hikeRepository = hikeRepository,
            trailWalkController = controller,
            recordingController = recordingController,
            store = store,
            watch = watch,
            accessSource = access,
            notifier = notifier,
            clock = clock,
            applicationScope = scope
        )
        tracker.start()
        return controller to tracker
    }

    private fun fixAt(coordinate: GeoCoordinate) = LocationFix(
        latitude = coordinate.latitude,
        longitude = coordinate.longitude,
        timestampEpochMillis = clock.now().toEpochMilli() - FIX_AGE_MILLIS,
        horizontalAccuracyMeters = 15.0,
        speedMps = 1.3
    )

    private class RecordingArrivalNotifier : TrailArrivalNotifier {
        val notified = mutableListOf<ArmedTrail>()

        override fun notifyArrival(armed: ArmedTrail) {
            notified += armed
        }
    }

    private class SilentJunctionVoice : JunctionVoice {
        override val speechStatus = kotlinx.coroutines.flow.MutableStateFlow(
            app.openhikes.core.model.JunctionSpeechStatus.READY
        )

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    private companion object {
        const val START_TIME_MILLIS = 1_781_510_400_000L
        const val FIX_AGE_MILLIS = 20_000L

        /** Several kilometers from the Thumsee loop. */
        val FAR_FROM_TRAIL = GeoCoordinate(latitude = 47.69, longitude = 12.78)
    }
}
