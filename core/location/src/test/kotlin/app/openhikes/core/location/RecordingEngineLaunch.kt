package app.openhikes.core.location

import android.location.Location
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.LocationFix
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.seaLevelHeights
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** A launch that could not open the hike library ([LibraryStorage]). */
internal val TEMPORARY_LIBRARY = LibraryStorage { LibraryStorageState.TEMPORARY }

/**
 * One process of the app as far as recording goes: its own engine and journal over [journalDir],
 * ended by [RecordingEngineLaunch.end], which is what a crash, the system or a flat battery does
 * to it. Two launches over the same folder are two processes, one after the other.
 */
@Suppress("LongParameterList")
internal fun launchRecordingEngine(
    dispatcher: CoroutineDispatcher,
    journalDir: File,
    libraryStorage: LibraryStorage,
    clock: TestClock,
    hikeRepository: LocalFakeHikeRepository = LocalFakeHikeRepository(),
    town: FakeRecordingStartTownSource = FakeRecordingStartTownSource(),
    deleteJournalFile: (File) -> Boolean = File::delete,
    journalHandles: TrackJournalHandleFactory = TrackJournalHandleFactory(::FileTrackJournalHandle),
    launchConfig: LaunchConfig = LaunchConfig.Production,
    /** What the journal writes on, for a test that needs a write to take its time. */
    journalDispatcher: CoroutineDispatcher = dispatcher,
    autoPauseAlarm: AutoPauseReminderAlarm = AutoPauseReminderAlarm.None
): RecordingEngineLaunch {
    val hikeClock = HikeClock(clock)
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    val userSettingsRepository = LocalFakeUserSettingsRepository()
    val serviceBridge = LocalFakeServiceBridge()
    val outings = OutingOwner(serviceBridge)
    val locationFeed = LocalFakeLocationFeed(clock)
    val notificationPoster = LocalFakeNotificationPoster()
    val notificationController = notificationController(notificationPoster, clock)
    val powerMonitor = LocalFakeDevicePowerMonitor()
    val reminderNotifier = LocalFakeHikeReminderNotifier()
    val reminderController =
        DefaultHikeReminderController(reminderNotifier, userSettingsRepository, hikeClock, scope, autoPauseAlarm)
    val journal = TrackJournal(
        directory = journalDir,
        clock = hikeClock,
        ioDispatcher = journalDispatcher,
        handleFactory = journalHandles,
        flushScope = scope,
        deleteFile = deleteJournalFile
    )
    val controller = DefaultRecordingController(
        clock = hikeClock,
        locationFeed = locationFeed,
        motionFeed = LocalFakeMotionFeed(),
        barometerFeed = LocalFakeBarometerFeed(),
        distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        powerMonitor = powerMonitor,
        userSettingsRepository = userSettingsRepository,
        hikeRepository = hikeRepository,
        journal = journal,
        notificationController = notificationController,
        outings = outings,
        hikeReminderController = reminderController,
        launchConfigHolder = LaunchConfigHolder(launchConfig),
        titleWords = EnglishRecordingTitleWords,
        startTownSource = town,
        defaultDispatcher = dispatcher,
        applicationScope = scope,
        libraryStorage = libraryStorage
    )
    return RecordingEngineLaunch(
        scope = scope,
        clock = clock,
        hikeClock = hikeClock,
        journal = journal,
        hikeRepository = hikeRepository,
        serviceBridge = serviceBridge,
        outings = outings,
        notificationPoster = notificationPoster,
        notificationController = notificationController,
        locationFeed = locationFeed,
        powerMonitor = powerMonitor,
        reminderNotifier = reminderNotifier,
        reminderController = reminderController,
        controller = controller
    )
}

private fun notificationController(poster: NotificationPoster, clock: TestClock) = LiveUpdateNotificationController(
    builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
    poster = poster,
    clock = clock
)

@Suppress("LongParameterList")
internal class RecordingEngineLaunch(
    val scope: CoroutineScope,
    val clock: TestClock,
    val hikeClock: HikeClock,
    val journal: TrackJournal,
    val hikeRepository: LocalFakeHikeRepository,
    val serviceBridge: LocalFakeServiceBridge,
    /** For a second engine of the same process. */
    val outings: OutingOwner,
    val notificationPoster: LocalFakeNotificationPoster,
    val notificationController: LiveUpdateNotificationController,
    val locationFeed: LocalFakeLocationFeed,
    val powerMonitor: LocalFakeDevicePowerMonitor,
    val reminderNotifier: LocalFakeHikeReminderNotifier,
    val reminderController: DefaultHikeReminderController,
    val controller: DefaultRecordingController
) {
    suspend fun emitFix(latitude: Double, accuracyMeters: Double = 4.0) {
        locationFeed.emitFix(
            LocationFix(
                latitude = latitude,
                longitude = 12.83177,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = accuracyMeters,
                elevationMeters = 540.0,
                verticalAccuracyMeters = 3.0,
                speedMps = 1.4
            )
        )
    }

    /**
     * What the phone's provider delivers at this moment: a [Location] stamped with the elapsed
     * realtime, and with the satellites' own time, which need not be the phone's.
     */
    suspend fun emitLocation(latitude: Double, satelliteTime: Instant) {
        val location = Location(LocationManager.FUSED_PROVIDER).apply {
            this.latitude = latitude
            longitude = 12.83177
            accuracy = 4f
            speed = 1.4f
            time = satelliteTime.toEpochMilli()
            elapsedRealtimeNanos = clock.monotonicMillis() * NANOS_PER_MILLI
        }
        locationFeed.emitFix(location.toLocationFix(hikeClock, seaLevelHeights()))
    }

    /** Start, two legs either side of a pause, and the clock moved on past the last point. */
    suspend fun walkWithAPause() {
        controller.start()
        emitFix(47.71842)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(47.71900)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(47.71960)
        controller.pause()
        clock.advanceBy(Duration.ofMinutes(3))
        controller.resume()
        emitFix(47.72100)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(47.72160)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(47.72220)
        clock.advanceBy(Duration.ofSeconds(10))
    }

    /** The process ends here, whatever it was doing. */
    fun end() = scope.cancel()

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
