package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingSeed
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
import java.io.IOException
import java.time.Duration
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
 * The town a recording started in is asked once, about the walk's first point, and never waited
 * for: the name offered at Stop says it once it is known, a name already offered is the name saved,
 * and a stop that showed no name, from the tile or the watch, takes what has arrived.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultRecordingControllerStartTownTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun asksOnceAboutTheFirstFixAndOffersTheTown() = runTest {
        val towns = FakeRecordingStartTownSource(town = TOWN)
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), towns)
        try {
            harness.controller.start()
            walk(harness, steps = 3)
            val sessionId = checkNotNull(harness.controller.state.value.sessionId)

            assertThat(towns.askedStarts).containsExactly(GeoCoordinate(ORIGIN_LAT, ORIGIN_LON))
            val offered = checkNotNull(harness.controller.suggestedTitleForSession(sessionId))
            assertThat(offered).isEqualTo("$TOWN – ${day(harness)}")
            // The draft, and with it the notification on the lock screen, keeps its time of day.
            assertThat(harness.controller.state.value.draftTitle).doesNotContain(TOWN)

            val saved = harness.controller.stop(customName = offered, offeredTitle = offered).getOrThrow()
            assertThat(saved.title).isEqualTo(offered)
            assertThat(saved.customName).isNull()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun withNoAnswerYetTheTimeOfDayNameIsOfferedAndSavedEvenIfTheTownArrivesBeforeSave() = runTest {
        val towns = FakeRecordingStartTownSource().apply { holdAnswers = true }
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), towns)
        try {
            harness.controller.start()
            walk(harness, steps = 3)
            val sessionId = checkNotNull(harness.controller.state.value.sessionId)
            assertThat(towns.askedStarts).hasSize(1)

            // The lookup is still out: the sheet opens at once, without the town.
            val offered = checkNotNull(harness.controller.suggestedTitleForSession(sessionId))
            val timeOfDayName = RecordingTitle.defaultTitle(
                checkNotNull(harness.controller.state.value.sessionStartedAtEpochMillis),
                EnglishRecordingTitleWords
            )
            assertThat(offered).isEqualTo(timeOfDayName)

            // The town answers while the sheet is up; the field was left as it opened.
            towns.release(TOWN)
            val saved = harness.controller.stop(customName = offered, offeredTitle = offered).getOrThrow()
            assertThat(saved.title).isEqualTo(offered)
            assertThat(saved.customName).isNull()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aStopThatShowedNoNameTakesTheTownThatHasArrived() = runTest {
        val towns = FakeRecordingStartTownSource(town = TOWN)
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), towns)
        try {
            harness.controller.start()
            walk(harness, steps = 3)
            val day = day(harness)

            // As the Quick Settings tile and the watch stop: no name shown, none offered.
            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()

            assertThat(saved.title).isEqualTo("$TOWN – $day")
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aStopWithNoSignalIsSavedWithoutWaitingForTheTown() = runTest {
        val towns = FakeRecordingStartTownSource().apply { holdAnswers = true }
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), towns)
        try {
            harness.controller.start()
            walk(harness, steps = 3)
            val sessionId = checkNotNull(harness.controller.state.value.sessionId)
            val startedAt = checkNotNull(harness.controller.state.value.sessionStartedAtEpochMillis)

            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()

            assertThat(saved.title).isEqualTo(RecordingTitle.defaultTitle(startedAt, EnglishRecordingTitleWords))
            // An answer after the save has no recording to name.
            towns.release(TOWN)
            assertThat(harness.controller.suggestedTitleForSession(sessionId)).isNull()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aWalkTakenOverByARecordingIsNamedForWhereTheHikeBegan() = runTest {
        val towns = FakeRecordingStartTownSource(town = TOWN)
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), towns)
        try {
            val seed = walkSeed(harness.clock)
            harness.controller.start(carrying = seed)
            harness.clock.advanceBy(Duration.ofSeconds(20))
            harness.locationFeed.emitFix(fixAt(harness.clock, metersNorth = 900.0))

            assertThat(towns.askedStarts).containsExactly(seed.points.first().coordinate)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aRecoveredWalkAsksAgainAboutItsFirstPoint() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("recovered")
        val first = createHarness(dispatcher, FakeRecordingStartTownSource(), journalDir)
        first.controller.start()
        walk(first, steps = 3)
        first.controller.flushJournal()
        first.scope.cancel()

        val towns = FakeRecordingStartTownSource(town = TOWN)
        val relaunched = createHarness(dispatcher, towns, journalDir)
        try {
            relaunched.controller.recoverOpenSession(automaticallyResume = true)

            assertThat(relaunched.controller.state.value.isActive).isTrue()
            assertThat(towns.askedStarts).containsExactly(GeoCoordinate(ORIGIN_LAT, ORIGIN_LON))
            val saved = relaunched.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            assertThat(saved.title).startsWith("$TOWN – ")
        } finally {
            relaunched.scope.cancel()
        }
    }

    @Test
    fun aWalkStoppedBeforeTheProcessEndedIsSavedOnRelaunchWithoutWaiting() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("stopped")
        val first = createHarness(dispatcher, FakeRecordingStartTownSource(), journalDir)
        first.controller.start()
        walk(first, steps = 3)
        val startedAt = checkNotNull(first.controller.state.value.sessionStartedAtEpochMillis)
        // Stop writes the end into the journal; the save fails, and the process ends before a retry.
        first.hikeRepository.nextFinalizeFailure = IOException("disk full")
        assertThat(first.controller.stop(customName = null, offeredTitle = null).isFailure).isTrue()
        first.scope.cancel()

        val towns = FakeRecordingStartTownSource().apply { holdAnswers = true }
        val relaunched = createHarness(dispatcher, towns, journalDir)
        try {
            // The lookup never answers; the stopped walk is saved all the same, named for its time of day.
            relaunched.controller.recoverOpenSession(automaticallyResume = true)

            val saved = checkNotNull(relaunched.controller.completedSave.value)
            val hike = checkNotNull(relaunched.hikeRepository.observeHike(saved.hikeId).first())
            assertThat(hike.title).isEqualTo(RecordingTitle.defaultTitle(startedAt, EnglishRecordingTitleWords))
            assertThat(relaunched.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        } finally {
            relaunched.scope.cancel()
        }
    }

    private suspend fun walk(harness: Harness, steps: Int) {
        repeat(steps) { step ->
            if (step > 0) harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(harness.clock, metersNorth = step * 20.0))
        }
    }

    private fun day(harness: Harness): String =
        RecordingTitle.day(checkNotNull(harness.controller.state.value.sessionStartedAtEpochMillis))

    /** A followed walk begun ten minutes ago from a point well south of where the recording takes over. */
    private fun walkSeed(clock: TestClock): RecordingSeed {
        val startedAt = clock.now().toEpochMilli() - 10L * 60_000L
        val route = (0..20).map { step ->
            RouteCoordinate(
                latitude = ORIGIN_LAT + step * 40.0 / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
                longitude = ORIGIN_LON,
                elevationMeters = 600.0 + step
            )
        }
        val profile = RouteProfile.from(route)
        var record = TrailWalkRecord(
            hikeId = "followed-trail",
            startedAtEpochMillis = startedAt,
            routeDistanceMeters = profile.totalDistanceMeters,
            routeRevision = TrailWalkRecord.routeRevision(route)
        )
        var meters = 0.0
        while (meters <= 600.0) {
            record = record.copy(coverage = record.coverage.withRecordedMatch(meters))
            meters += 40.0
        }
        record = record.copy(lastMatchedAtEpochMillis = startedAt + 5L * 60_000L)
        return checkNotNull(RecordingSeed.carrying(record, along = profile))
    }

    private fun fixAt(clock: TestClock, metersNorth: Double): LocationFix = LocationFix(
        latitude = ORIGIN_LAT + metersNorth / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
        longitude = ORIGIN_LON,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 640.0,
        verticalAccuracyMeters = 3.0,
        speedMps = 1.4
    )

    private fun createHarness(
        dispatcher: CoroutineDispatcher,
        towns: FakeRecordingStartTownSource,
        journalDir: File = tempFolder.newFolder()
    ): Harness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(journalDir, hikeClock, dispatcher, flushScope = scope)
        val locationFeed = LocalFakeLocationFeed()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val hikeRepository = LocalFakeHikeRepository()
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
                poster = LocalFakeNotificationPoster(),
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
            startTownSource = towns,
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return Harness(clock, journal, locationFeed, hikeRepository, scope, controller)
    }

    private data class Harness(
        val clock: TestClock,
        val journal: TrackJournal,
        val locationFeed: LocalFakeLocationFeed,
        val hikeRepository: LocalFakeHikeRepository,
        val scope: CoroutineScope,
        val controller: DefaultRecordingController
    )

    private companion object {
        const val TOWN = "Bad Reichenhall"
        const val ORIGIN_LAT = 47.70
        const val ORIGIN_LON = 12.83
    }
}
