package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.ArrivalConfirmation
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeArmedTrailStore
import app.openhikes.core.testing.FakeBackgroundAllowancesSource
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
import org.junit.Before

/**
 * *Background Trail Tracking* end to end on the JVM: the trail a screen opened is armed, stored,
 * and watched for; a fix delivered while the app is closed starts, in the real walk engine's
 * foreground service, a confirmation that the hiker sets off, which GPS fixes then turn into a
 * walk or which gives up, or stands down, as [app.openhikes.core.model.TrailArrivalDecision] and
 * [ArrivalConfirmation] say. No real location, clock, network, or notification is touched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal open class BackgroundTrailFixture {
    protected lateinit var clock: TestClock

    /** The process's own, which stamps every fix; a new one with each [createTracker]. */
    protected lateinit var hikeClock: HikeClock
    protected lateinit var hike: Hike
    protected lateinit var profile: RouteProfile
    protected lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    protected lateinit var settings: LocalFakeUserSettingsRepository
    protected lateinit var recordingController: LocalFakeRecordingController
    protected lateinit var serviceBridge: LocalFakeServiceBridge
    protected lateinit var store: FakeArmedTrailStore
    protected lateinit var watch: FakeTrailArrivalWatch
    protected lateinit var access: FakeBackgroundLocationAccessSource
    protected lateinit var allowances: FakeBackgroundAllowancesSource
    protected lateinit var notifier: RecordingArrivalNotifier
    protected lateinit var locationFeed: LocalFakeLocationFeed
    protected lateinit var giveUpAlarm: RecordingGiveUpAlarm
    protected var wrapController: (TrailWalkController) -> TrailWalkController = { it }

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
        allowances = FakeBackgroundAllowancesSource()
        notifier = RecordingArrivalNotifier()
        locationFeed = LocalFakeLocationFeed()
        giveUpAlarm = RecordingGiveUpAlarm()
    }

    /** GPS fixes [alongMeters] along the trail, half a minute apart, on foot. */
    protected suspend fun TestScope.walkAlong(vararg alongMeters: Double) {
        for (meters in alongMeters) {
            clock.advanceBy(Duration.ofSeconds(30))
            val point = requireNotNull(profile.coordinateAt(meters))
            locationFeed.emitFix(
                LocationFix(
                    latitude = point.latitude,
                    longitude = point.longitude,
                    timestampEpochMillis = hikeClock.nowEpochMillis() - 1_000L,
                    horizontalAccuracyMeters = 6.0,
                    speedMps = 1.3
                )
            )
            testScheduler.runCurrent()
        }
    }

    /**
     * A tracker armed for the hike in the app, and then told by a first delivery that the hiker is
     * elsewhere: the trail was armed from home, so being at it later is an arrival.
     */
    protected suspend fun TestScope.createArmedTracker(
        junctionProvider: TrailJunctionProvider = NoJunctions
    ): Pair<DefaultTrailWalkController, BackgroundTrailTracker> {
        val created = createTracker(junctionProvider)
        created.first.attachForegroundHike(hike, profile)
        created.first.detachForegroundHike(hike.id)
        created.second.onBackgroundFix(fixAt(FAR_FROM_TRAIL))
        assertThat(watch.isWatching).isTrue()
        assertThat(store.stored?.seenAway).isTrue()
        return created
    }

    protected fun TestScope.createTracker(
        junctionProvider: TrailJunctionProvider = NoJunctions,
        libraryStorage: LibraryStorage = LibraryStorage.Durable,
        trackingSettings: UserSettingsRepository = settings
    ): Pair<DefaultTrailWalkController, BackgroundTrailTracker> {
        hikeClock = HikeClock(clock)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val reminderController = DefaultHikeReminderController(
            notifier = LocalFakeHikeReminderNotifier(),
            userSettingsRepository = settings,
            clock = hikeClock,
            applicationScope = scope
        ).apply {
            hasActiveRecording = { recordingController.state.value.isActive }
        }
        val controller = DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settings,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(context),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(serviceBridge).also { it.recorderIs(recordingController.state) { false } },
            hikeReminderController = reminderController,
            junctionProvider = junctionProvider,
            junctionVoice = SilentJunctionVoice(),
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope,
            giveUpAlarm = giveUpAlarm,
            allowancesSource = allowances,
            accessSource = access
        )
        val tracker = BackgroundTrailTracker(
            userSettingsRepository = trackingSettings,
            hikeRepository = hikeRepository,
            trailWalkController = wrapController(controller),
            recordingController = recordingController,
            store = store,
            watch = watch,
            accessSource = access,
            allowancesSource = allowances,
            notifier = notifier,
            clock = hikeClock,
            libraryStorage = libraryStorage,
            applicationScope = scope
        )
        tracker.start()
        return controller to tracker
    }

    /** A background delivery: a little old, as they are, and by default carrying a walking speed. */
    protected fun fixAt(coordinate: GeoCoordinate, speedMps: Double? = 1.3, accuracyMeters: Double = 15.0) =
        LocationFix(
            latitude = coordinate.latitude,
            longitude = coordinate.longitude,
            timestampEpochMillis = hikeClock.nowEpochMillis() - FIX_AGE_MILLIS,
            horizontalAccuracyMeters = accuracyMeters,
            speedMps = speedMps
        )

    private object NoJunctions : TrailJunctionProvider {
        override suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction>): TrailJunctionRead =
            TrailJunctionRead(emptyList())
    }

    protected class RecordingGiveUpAlarm : ArrivalGiveUpAlarm {
        var scheduledAt: Long? = null

        override fun schedule(atElapsedMillis: Long) {
            scheduledAt = atElapsedMillis
        }

        override fun cancel() {
            scheduledAt = null
        }
    }

    private class SilentJunctionVoice : JunctionVoice {
        override val speechStatus = kotlinx.coroutines.flow.MutableStateFlow(
            app.openhikes.core.model.JunctionSpeechStatus.READY
        )

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    protected companion object {
        const val START_TIME_MILLIS = 1_781_510_400_000L
        const val FIX_AGE_MILLIS = 20_000L
        val TEMPORARY_LIBRARY = LibraryStorage { LibraryStorageState.TEMPORARY }

        /** Several kilometers from the Thumsee loop. */
        val FAR_FROM_TRAIL = GeoCoordinate(latitude = 47.69, longitude = 12.78)
    }
}
