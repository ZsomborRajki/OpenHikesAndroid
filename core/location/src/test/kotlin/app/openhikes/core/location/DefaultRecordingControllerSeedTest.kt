package app.openhikes.core.location

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlin.math.PI
import kotlin.math.cos
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A recording that takes over from a walk (*Record Instead*) begins with the ground the walk
 * covered: committed with the journal session, shown from the first second, kept through a crash,
 * kept for a retry when the start fails, and never handed to an unrelated start.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultRecordingControllerSeedTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val walkStartMillis = TestClock().now().toEpochMilli() - WALK_AGO_MILLIS

    @Test
    fun seededStartShowsWalkedGroundAtOnceAndSavesItAsTheHikesOpeningSegment() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        val seed = walkSeed()
        try {
            harness.controller.start(carrying = seed)

            val state = harness.controller.state.value
            assertThat(state.phase).isEqualTo(RecordingPhase.RECORDING)
            // Felt as a start, never as a first fix the carried ground did not need.
            assertThat(state.hapticCue?.haptic).isEqualTo(ActivityHaptic.BEGAN)
            assertThat(state.sessionStartedAtEpochMillis).isEqualTo(walkStartMillis)
            assertThat(harness.controller.stats.value.distanceMeters).isWithin(1.0).of(COVERED_METERS)
            assertThat(harness.controller.trace.value.points).hasSize(seed.points.size)
            assertThat(harness.controller.elapsedSeconds()).isWithin(1.0).of(WALK_AGO_MILLIS / 1_000.0)
            // The points are in the journal from the call that opened it, flags and all.
            assertThat(harness.journal.loadSession()?.points).isEqualTo(seed.points)
            // The notification says Recording from its first post, its clock running from the walk's start.
            val recordingLabel = ApplicationProvider.getApplicationContext<Context>()
                .getString(R.string.recording_notification_state_recording)
            val posted = harness.notificationPoster.posted.toList()
            assertThat(posted).isNotEmpty()
            assertThat(posted.map { it.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() })
                .containsExactlyElementsIn(List(posted.size) { recordingLabel })
            assertThat(posted.first().`when`).isEqualTo(walkStartMillis)

            // Where the hiker stands now is off the trail; the leg there was never seen.
            harness.locationFeed.emitFix(fixAt(harness.clock, metersNorth = COVERED_METERS, metersEast = 150.0))
            harness.clock.advanceBy(Duration.ofSeconds(20))
            harness.locationFeed.emitFix(fixAt(harness.clock, metersNorth = COVERED_METERS + 30.0, metersEast = 150.0))

            val trace = harness.controller.trace.value.points
            assertThat(trace[seed.points.size].boundary).isEqualTo(RouteBoundary.PAUSED)
            assertThat(harness.controller.stats.value.distanceMeters).isWithin(2.0).of(COVERED_METERS + 30.0)

            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            assertThat(saved.dateEpochMillis).isEqualTo(walkStartMillis)
            assertThat(harness.controller.state.value.hapticCue?.haptic).isEqualTo(ActivityHaptic.SAVED)
            assertThat(saved.distanceMeters).isWithin(2.0).of(COVERED_METERS + 30.0)
            val route = checkNotNull(harness.hikeRepository.lastFinalizedPrepared).route
            assertThat(route.first().timestampEpochMillis).isEqualTo(walkStartMillis)
            assertThat(route.count { it.boundary == RouteBoundary.PAUSED }).isEqualTo(1)
            val gpx = GpxExporter.exportXml(checkNotNull(harness.hikeRepository.observeHike(saved.id).first()))
            assertThat(Regex("<trkseg>").findAll(gpx).count()).isEqualTo(2)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun carriedGroundSurvivesProcessDeathThroughTheJournal() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("seeded-recovery")
        val first = createHarness(dispatcher, journalDir)
        val seed = walkSeed()
        first.controller.start(carrying = seed)
        // The process ends here: nothing flushed or finished beyond what start itself wrote.
        first.scope.cancel()

        val relaunched = createHarness(dispatcher, journalDir)
        try {
            relaunched.clock.advanceBy(Duration.ofSeconds(30))
            relaunched.controller.recoverOpenSession(automaticallyResume = true)

            val state = relaunched.controller.state.value
            assertThat(state.isActive).isTrue()
            // Restored, not started: nothing for the phone to feel.
            assertThat(state.hapticCue).isNull()
            assertThat(state.sessionStartedAtEpochMillis).isEqualTo(walkStartMillis)
            assertThat(relaunched.controller.stats.value.distanceMeters).isWithin(1.0).of(COVERED_METERS)
            assertThat(relaunched.controller.trace.value.points).hasSize(seed.points.size)
        } finally {
            relaunched.scope.cancel()
        }
    }

    @Test
    fun refusedLocationKeepsTheSeedForTheRetryAndAnOrdinaryStartLetsItGo() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        val seed = walkSeed()
        try {
            harness.locationFeed.setPermission(LocationPermissionStatus.DENIED)
            harness.controller.onPermissionResult(grantedFine = false, carrying = seed)
            assertThat(harness.controller.state.value.failure).isEqualTo(RecordingFailure.LocationDenied)
            assertThat(harness.controller.unclaimedSeed).isEqualTo(seed)

            // Dismissing the explanation keeps the walk for the screen's Start.
            harness.controller.dismissFailure()
            assertThat(harness.controller.unclaimedSeed).isEqualTo(seed)

            harness.locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
            harness.controller.onPermissionResult(grantedFine = true, carrying = harness.controller.unclaimedSeed)
            assertThat(harness.controller.unclaimedSeed).isNull()
            assertThat(harness.controller.stats.value.distanceMeters).isWithin(1.0).of(COVERED_METERS)

            val sessionId = checkNotNull(harness.controller.state.value.sessionId)
            assertThat(harness.controller.discardSession(sessionId)).isTrue()
            assertThat(harness.journal.loadSession()).isNull()
            assertThat(harness.hikeRepository.observeHike(HikeId(sessionId)).first()).isNull()

            harness.locationFeed.setPermission(LocationPermissionStatus.DENIED)
            harness.controller.start(carrying = seed)
            assertThat(harness.controller.unclaimedSeed).isEqualTo(seed)
            harness.locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
            harness.controller.start()
            assertThat(harness.controller.unclaimedSeed).isNull()
            assertThat(harness.controller.state.value.sessionStartedAtEpochMillis).isNotEqualTo(walkStartMillis)
            assertThat(harness.controller.stats.value.distanceMeters).isEqualTo(0.0)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun journalThatWillNotOpenKeepsTheSeedUntilAWalkStarts() = runTest {
        val blocked = tempFolder.newFile("not-a-directory")
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), journalDir = File(blocked, "journal"))
        val seed = walkSeed()
        try {
            harness.controller.start(carrying = seed)

            val state = harness.controller.state.value
            assertThat(state.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(state.sessionId).isNull()
            assertThat(harness.controller.unclaimedSeed).isEqualTo(seed)

            harness.controller.letGoOfUnclaimedWalk()
            assertThat(harness.controller.unclaimedSeed).isNull()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun seedWithoutPointsStartsAnOrdinaryRecording() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start(
                carrying = RecordingSeed(startedAtEpochMillis = walkStartMillis, points = emptyList())
            )

            val state = harness.controller.state.value
            assertThat(state.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(state.sessionStartedAtEpochMillis).isNotEqualTo(walkStartMillis)
            assertThat(harness.journal.loadSession()?.points).isEmpty()
        } finally {
            harness.scope.cancel()
        }
    }

    /** A walk begun 30 minutes ago that covered the first [COVERED_METERS] of a straight trail in 10. */
    private fun walkSeed(): RecordingSeed {
        val route = (0..TRAIL_POINTS).map { step ->
            RouteCoordinate(
                latitude = ORIGIN_LAT + step * TRAIL_SPACING_METERS / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
                longitude = ORIGIN_LON,
                elevationMeters = 600.0 + step
            )
        }
        val profile = RouteProfile.from(route)
        var record = TrailWalkRecord(
            hikeId = "followed-trail",
            startedAtEpochMillis = walkStartMillis,
            routeDistanceMeters = profile.totalDistanceMeters,
            routeRevision = TrailWalkRecord.routeRevision(route)
        )
        var meters = 0.0
        while (meters <= COVERED_METERS) {
            record = record.copy(coverage = record.coverage.withRecordedMatch(meters))
            meters += TRAIL_SPACING_METERS
        }
        record = record.copy(lastMatchedAtEpochMillis = walkStartMillis + LAST_MATCH_AFTER_MILLIS)
        val seed = checkNotNull(RecordingSeed.carrying(record, along = profile))
        assertThat(seed.points.all { it.hasFlag(RecordingPointFlags.CARRIED) }).isTrue()
        return seed
    }

    private fun fixAt(clock: TestClock, metersNorth: Double, metersEast: Double): LocationFix = LocationFix(
        latitude = ORIGIN_LAT + metersNorth / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
        longitude = ORIGIN_LON +
            metersEast / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cos(ORIGIN_LAT * PI / HALF_TURN_DEGREES)),
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 640.0,
        verticalAccuracyMeters = 3.0,
        speedMps = 1.4
    )

    private fun createHarness(dispatcher: CoroutineDispatcher, journalDir: File = tempFolder.newFolder()): Harness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(journalDir, hikeClock, dispatcher, flushScope = scope)
        val locationFeed = LocalFakeLocationFeed()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val hikeRepository = LocalFakeHikeRepository()
        val notificationPoster = LocalFakeNotificationPoster()
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
            journal = journal,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = notificationPoster,
                clock = clock
            ),
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = DefaultHikeReminderController(
                LocalFakeHikeReminderNotifier(),
                userSettingsRepository,
                hikeClock,
                scope
            ),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return Harness(clock, journal, locationFeed, hikeRepository, notificationPoster, scope, controller)
    }

    private data class Harness(
        val clock: TestClock,
        val journal: TrackJournal,
        val locationFeed: LocalFakeLocationFeed,
        val hikeRepository: LocalFakeHikeRepository,
        val notificationPoster: LocalFakeNotificationPoster,
        val scope: CoroutineScope,
        val controller: DefaultRecordingController
    )

    private companion object {
        const val ORIGIN_LAT = 47.70
        const val ORIGIN_LON = 12.83
        const val TRAIL_POINTS = 20
        const val TRAIL_SPACING_METERS = 50.0
        const val COVERED_METERS = 600.0
        const val WALK_AGO_MILLIS = 30L * 60_000L
        const val LAST_MATCH_AFTER_MILLIS = 10L * 60_000L
        const val HALF_TURN_DEGREES = 180.0
    }
}
