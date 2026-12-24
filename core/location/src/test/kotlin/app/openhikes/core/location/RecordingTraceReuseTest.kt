package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingTraceBuilder
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.testing.AutoPauseWalkFixture
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingTraceReuseTest {
    private val fixtureJson = Json { ignoreUnknownKeys = true }

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun rejectedAccuracyUpdatesReachStatsWithoutRebuildingOrReplacingTraceSnapshot() = runTest {
        for (matchingOn in listOf(false, true)) {
            val harness = createHarness(
                dispatcher = UnconfinedTestDispatcher(testScheduler),
                trailGraphProvider = if (matchingOn) {
                    reviewableTrailGraphProvider()
                } else {
                    FakeTrailGraphProvider(isAvailable = false)
                }
            )
            try {
                harness.controller.start()
                emitWalk(harness, count = RecordingTraceBuilder.DEFAULT_CHUNK_SIZE + 40)
                val traceBefore = harness.controller.trace.value
                assertThat(traceBefore.sealedChunks).isNotEmpty()

                // Emit a current fix with loose accuracy that RecordingFixPolicy rejects.
                harness.clock.advanceBy(Duration.ofSeconds(5))
                harness.locationFeed.emitFix(
                    LocationFix(
                        latitude = 47.7000,
                        longitude = 12.8300,
                        timestampEpochMillis = harness.clock.now().toEpochMilli(),
                        horizontalAccuracyMeters = 95.0,
                        speedMps = 0.0
                    )
                )

                assertThat(harness.controller.stats.value.horizontalAccuracyMeters).isEqualTo(95.0)
                assertThat(harness.controller.trace.value).isSameInstanceAs(traceBefore)
            } finally {
                harness.scope.cancel()
            }
        }
    }

    @Test
    fun pauseAtChunkBoundaryPreservesTraceSegmentsWidgetOutputAndSavedHike() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher)
        val snapshotStore = SyncWidgetStore()
        val updateDispatcher = SyncWidgetDispatcher(snapshotStore)
        val minuteTicks = SyncMinuteTicks()
        val widgetSync = RecordingWidgetSync(
            recordingController = harness.controller,
            snapshotStore = snapshotStore,
            updateDispatcher = updateDispatcher,
            clock = harness.clock,
            minuteTicks = minuteTicks,
            defaultDispatcher = dispatcher,
            applicationScope = harness.scope
        )
        widgetSync.start()
        try {
            harness.controller.start()
            val boundaryIndex = RecordingTraceBuilder.DEFAULT_CHUNK_SIZE
            emitWalk(harness, count = boundaryIndex)

            harness.controller.pause()
            harness.clock.advanceBy(Duration.ofSeconds(30))
            harness.controller.resume()

            emitWalk(harness, count = 4, startIndex = boundaryIndex, latShift = 0.0020)

            val trace = harness.controller.trace.value
            assertThat(trace.sealedChunks).hasSize(1)
            assertThat(trace.pointCount).isEqualTo(boundaryIndex + 4)
            assertThat(trace.points[boundaryIndex].boundary).isEqualTo(RouteBoundary.PAUSED)
            assertThat(trace.tail.pausedSegments).hasSize(1)

            // Trigger widget minute publication and verify pause index is preserved.
            minuteTicks.tick()
            val widgetSnapshot = snapshotStore.loadRecording()
            assertThat(widgetSnapshot).isNotNull()
            assertThat(widgetSnapshot!!.pauseIndices).isNotEmpty()

            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            assertThat(saved.route).hasSize(boundaryIndex + 4)
            assertThat(saved.route[boundaryIndex].boundary).isEqualTo(RouteBoundary.PAUSED)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun liveMatchingSharesSealedChunksAcrossAppendsAndRematchesAndPreservesFinalMatch() = runTest {
        val harness = createHarness(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            trailGraphProvider = reviewableTrailGraphProvider()
        )
        try {
            harness.controller.start()
            val totalBeforeTail = RecordingTraceBuilder.DEFAULT_CHUNK_SIZE + 25
            emitWalk(harness, count = totalBeforeTail)
            val beforeAppend = harness.controller.trace.value
            assertThat(beforeAppend.sealedChunks).isNotEmpty()

            // One ordinary append on the same straight walk shares the sealed chunks list.
            emitWalk(harness, count = 1, startIndex = totalBeforeTail)
            val afterAppend = harness.controller.trace.value
            assertThat(afterAppend.sealedChunks).isSameInstanceAs(beforeAppend.sealedChunks)
            assertThat(afterAppend.sealedRevision).isEqualTo(beforeAppend.sealedRevision)
            assertThat(beforeAppend.pointCount).isEqualTo(totalBeforeTail)
            assertThat(afterAppend.pointCount).isEqualTo(totalBeforeTail + 1)

            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            assertThat(saved.route.size).isAtLeast(totalBeforeTail + 1)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun autoPauseTrimmingRebuildsTraceWithoutMutatingEarlierSnapshots() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = createHarness(
            dispatcher = dispatcher,
            launchConfig = LaunchConfig(isUiTesting = true, autoPauseSecondsOverride = 20.0)
        )
        try {
            harness.controller.start()
            val walkCount = RecordingTraceBuilder.DEFAULT_CHUNK_SIZE + 10
            emitWalk(harness, count = walkCount, stepSeconds = 5L, latStep = 0.0001)
            // A last stride well outside the stop radius anchors the stop at this fix.
            harness.clock.advanceBy(Duration.ofSeconds(10))
            val stopLatitude = 47.71760 + walkCount * 0.0001 + 0.0004
            emitFixAt(harness, stopLatitude, speedMps = 1.4)
            // Standing still: recorded on the interval, then discarded by the auto-pause backdate.
            harness.clock.advanceBy(Duration.ofSeconds(12))
            emitFixAt(harness, stopLatitude, speedMps = 0.0)

            val snapshotBeforeStop = harness.controller.trace.value
            val beforeStopPoints = snapshotBeforeStop.points.toList()
            assertThat(snapshotBeforeStop.sealedChunks).isNotEmpty()
            assertThat(beforeStopPoints).hasSize(walkCount + 2)
            val retainedPoints = beforeStopPoints.dropLast(1)
            val standingFix = beforeStopPoints.last()

            // Still past the auto-pause threshold: the stop is backdated to the stride's fix.
            harness.clock.advanceBy(Duration.ofSeconds(12))
            emitFixAt(harness, stopLatitude, speedMps = 0.0)

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(harness.controller.state.value.isAutoPaused).isTrue()

            val afterTrim = harness.controller.trace.first { it.pointCount == retainedPoints.size }
            assertThat(afterTrim.points.map { it.timestampEpochMillis })
                .containsExactlyElementsIn(retainedPoints.map { it.timestampEpochMillis })
                .inOrder()
            assertThat(afterTrim.points.map { it.coordinate })
                .containsExactlyElementsIn(retainedPoints.map { it.coordinate })
                .inOrder()
            // The snapshot published before the trim still holds the fix the trim removed.
            assertThat(snapshotBeforeStop.pointCount).isEqualTo(walkCount + 2)
            assertThat(snapshotBeforeStop.points).isEqualTo(beforeStopPoints)
            assertThat(snapshotBeforeStop.points.last()).isEqualTo(standingFix)
        } finally {
            harness.scope.cancel()
        }
    }

    /** The watch's recorder is held to the same fixture, so a rest breaks a hike alike on either device. */
    @Test
    fun aWalkWithARestKeepsWhatTheWatchKeepsOfIt() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            val startMillis = harness.clock.now().toEpochMilli()

            AutoPauseWalkFixture.fixes(startMillis).values.forEach { fix ->
                harness.clock.advanceBy(Duration.ofSeconds(5))
                harness.locationFeed.emitFix(fix)
            }

            val points = harness.controller.trace.value.points
            assertThat(points.map { (checkNotNull(it.timestampEpochMillis) - startMillis) / 1_000L })
                .containsExactlyElementsIn(AutoPauseWalkFixture.KEPT_SECONDS).inOrder()
            assertThat(points.filter { it.boundary == RouteBoundary.PAUSED }.map { it.timestampEpochMillis })
                .containsExactly(startMillis + AutoPauseWalkFixture.RESUMED_AT_SECOND * 1_000L)
            val stats = harness.controller.stats.value
            assertThat(stats.elevationGainMeters).isEqualTo(AutoPauseWalkFixture.CLIMB_METERS)
            assertThat(stats.averageSpeedMps).isWithin(0.005).of(AutoPauseWalkFixture.AVERAGE_SPEED_MPS)
        } finally {
            harness.scope.cancel()
        }
    }

    private suspend fun emitFixAt(harness: Harness, latitude: Double, speedMps: Double) {
        harness.locationFeed.emitFix(
            LocationFix(
                latitude = latitude,
                longitude = 12.83170,
                timestampEpochMillis = harness.clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 540.0 + RecordingTraceBuilder.DEFAULT_CHUNK_SIZE * 0.2,
                speedMps = speedMps
            )
        )
    }

    @Test
    fun recoveryAndNewSessionRebuildAndResetChunkedTraceCleanly() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder("journal-recovery")
        val first = createHarness(dispatcher = dispatcher, journalDir = journalDir)
        val totalPoints = RecordingTraceBuilder.DEFAULT_CHUNK_SIZE + 6
        val firstSessionId: String
        try {
            first.controller.start()
            firstSessionId = first.controller.state.value.sessionId!!
            emitWalk(first, count = totalPoints)
            first.controller.flushJournal()
            assertThat(first.controller.trace.value.sealedChunks).hasSize(1)
        } finally {
            first.scope.cancel()
        }

        // Recover in a fresh controller over the same journal.
        val recovered = createHarness(dispatcher = dispatcher, journalDir = journalDir)
        try {
            recovered.controller.recoverOpenSession()
            val recoveredTrace = recovered.controller.trace.value
            assertThat(recovered.controller.state.value.sessionId).isEqualTo(firstSessionId)
            assertThat(recoveredTrace.pointCount).isEqualTo(totalPoints)
            assertThat(recoveredTrace.sealedChunks).hasSize(1)

            val saved = recovered.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            assertThat(saved.route).hasSize(totalPoints)

            // Start a brand-new session and confirm old sealed chunks are gone.
            recovered.controller.start()
            val newSessionId = recovered.controller.state.value.sessionId!!
            assertThat(newSessionId).isNotEqualTo(firstSessionId)
            assertThat(recovered.controller.trace.value.pointCount).isEqualTo(0)
            assertThat(recovered.controller.trace.value.sealedChunks).isEmpty()

            emitWalk(recovered, count = 3)
            assertThat(recovered.controller.trace.value.pointCount).isEqualTo(3)
            assertThat(recovered.controller.trace.value.sealedChunks).isEmpty()
        } finally {
            recovered.scope.cancel()
        }
    }

    private suspend fun emitWalk(
        harness: Harness,
        count: Int,
        startIndex: Int = 0,
        latShift: Double = 0.0,
        stepSeconds: Long = 5L,
        latStep: Double = 0.0001
    ) {
        for (offset in 0 until count) {
            val index = startIndex + offset
            if (index > 0) {
                harness.clock.advanceBy(Duration.ofSeconds(stepSeconds))
            }
            harness.locationFeed.emitFix(
                LocationFix(
                    latitude = 47.71760 + latShift + index * latStep,
                    longitude = 12.83170,
                    timestampEpochMillis = harness.clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 5.0,
                    elevationMeters = 540.0 + index * 0.2,
                    speedMps = 1.4
                )
            )
        }
    }

    private fun reviewableTrailGraphProvider(): TrailGraphProvider {
        val graph = fixtureJson.decodeFromString(
            TrailGraph.serializer(),
            TestFixtures.thumseeRidgePathGraphJson()
        )
        return FakeTrailGraphProvider(graph = graph, isAvailable = true)
    }

    private fun createHarness(
        dispatcher: CoroutineDispatcher,
        trailGraphProvider: TrailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        launchConfig: LaunchConfig = LaunchConfig.Production,
        journalDir: File = tempFolder.newFolder()
    ): Harness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val locationFeed = LocalFakeLocationFeed()
        val barometerFeed = LocalFakeBarometerFeed()
        val hikeRepository = LocalFakeHikeRepository()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val journal = TrackJournal(journalDir, hikeClock, dispatcher, flushScope = scope)
        val notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
            poster = LocalFakeNotificationPoster(),
            clock = clock
        )
        val reminderController = DefaultHikeReminderController(
            notifier = LocalFakeHikeReminderNotifier(),
            userSettingsRepository = userSettingsRepository,
            clock = hikeClock,
            applicationScope = scope
        )
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = barometerFeed,
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = trailGraphProvider,
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
            journal = journal,
            notificationController = notificationController,
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = reminderController,
            launchConfigHolder = LaunchConfigHolder(launchConfig),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return Harness(
            controller = controller,
            clock = clock,
            locationFeed = locationFeed,
            scope = scope
        )
    }

    private data class Harness(
        val controller: DefaultRecordingController,
        val clock: TestClock,
        val locationFeed: LocalFakeLocationFeed,
        val scope: CoroutineScope
    )
}
