package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * One process of the app as far as a reminder's buttons go: both engines as a fresh process has
 * them, with nothing recovered yet, over what an earlier one left in [journalDir] and [library].
 * The two share one location feed and one foreground service, as they do in the app.
 */
internal class HikeReminderLaunch(
    dispatcher: CoroutineDispatcher,
    journalDir: File,
    clock: TestClock,
    val library: DefaultTrailWalkControllerTest.WalkTestHikeRepository =
        DefaultTrailWalkControllerTest.WalkTestHikeRepository(emptyList()),
    recordings: LocalFakeHikeRepository = LocalFakeHikeRepository(),
    libraryStorage: LibraryStorage = LibraryStorage.Durable
) {
    val engine = launchRecordingEngine(dispatcher, journalDir, libraryStorage, clock, recordings)
    val recording: DefaultRecordingController = engine.controller
    val walk = DefaultTrailWalkController(
        clock = engine.hikeClock,
        hikeRepository = library,
        userSettingsRepository = LocalFakeUserSettingsRepository(),
        weatherRepository = LocalFakeWeatherRepository(),
        locationFeed = engine.locationFeed,
        recordingController = recording,
        notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
            poster = LocalFakeNotificationPoster(),
            clock = clock
        ),
        serviceBridge = engine.serviceBridge,
        hikeReminderController = engine.reminderController,
        junctionProvider = object : TrailJunctionProvider {
            override suspend fun junctionsAlong(
                profile: RouteProfile,
                earlier: List<TrailJunction>
            ): TrailJunctionRead = TrailJunctionRead(emptyList())
        },
        junctionVoice = object : JunctionVoice {
            override val speechStatus = MutableStateFlow(JunctionSpeechStatus.IDLE)
            override fun speak(prompt: JunctionSpeechPrompt) = Unit
            override fun stopSpeaking() = Unit
        },
        appReviewPrompt = FakeAppReviewPrompt(),
        applicationScope = engine.scope
    )
    val coordinator = SyncWidgetStore().let { store ->
        QuickSettingsRecordingCoordinator(
            recordingController = recording,
            trailWalkController = walk,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            snapshotStore = store,
            updateDispatcher = SyncWidgetDispatcher(store)
        )
    }
    val handler = HikeReminderActionHandler(
        recordingController = recording,
        trailWalkController = walk,
        recordingCoordinator = coordinator,
        hikeReminderController = engine.reminderController,
        libraryStorage = libraryStorage,
        applicationScope = engine.scope
    )

    /** Records two fixes and answers what a reminder about that recording names. */
    suspend fun startRecording(): LiveUpdateActionTarget.Recording {
        recording.start()
        engine.emitFix(47.71842)
        engine.clock.advanceBy(Duration.ofSeconds(10))
        engine.emitFix(47.71900)
        engine.clock.advanceBy(Duration.ofSeconds(10))
        return LiveUpdateActionTarget.Recording(checkNotNull(recording.state.value.sessionId))
    }

    /** What the app's own start does, whatever opened it. */
    suspend fun openShell() {
        recording.recoverOpenSession()
        walk.restoreAtLaunch()
    }

    /** Whether the walk both says it is followed and has the service and the fixes to be. */
    val isFollowing: Boolean
        get() = walk.sessionState.value.phase == TrailWalkPhase.FOLLOWING &&
            engine.serviceBridge.isRunning &&
            engine.locationFeed.activeProfile.value != null

    suspend fun withdrawnReminders(): List<HikeReminderKind> {
        engine.reminderController.settle()
        return engine.reminderNotifier.withdrawn
    }

    /** The process ends here, as when Android closes the app. */
    fun end() = engine.end()
}

/** A walk along a saved trail, paused a minute ago by a process that is gone. */
internal class PausedWalkFixture(clock: TestClock) {
    private val now = clock.now().toEpochMilli()
    val hike: Hike = run {
        val track = (GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success).value.first()
        Hike(
            id = HikeId("thumsee"),
            title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
            distanceMeters = track.distanceMeters,
            dateEpochMillis = now,
            autoFollowEnabled = true,
            route = track.route
        )
    }
    val record: TrailWalkRecord = TrailWalkRecord(
        hikeId = hike.id.value,
        startedAtEpochMillis = now - 600_000L,
        lastMatchedAtEpochMillis = now - 120_000L,
        lastFollowedDistanceMeters = 100.0,
        routeDistanceMeters = hike.distanceMeters,
        routeRevision = TrailWalkRecord.routeRevision(hike.route)
    ).pausedAt(now - 60_000L)
    val target = LiveUpdateActionTarget.Walk(
        hikeId = hike.id,
        startedAtEpochMillis = record.startedAtEpochMillis,
        walkId = record.durableWalkId
    )
    val library = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike)).apply { seedOpenWalk(record) }
}
