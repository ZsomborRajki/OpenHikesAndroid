package app.openhikes.core.location

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeStepCountSensor
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorBuilder

/**
 * Two-branch forks through the recording controller with the step-counter evidence source: a
 * dense approach walk to calibrate the stride, then a GPS gap across the fork. On the matcher's
 * diamond, two branches 4% apart, no count can pick the branch: steps are good to about 30%. On
 * the long fork, the east branch twice as long as the west, a credible count draws the east
 * branch the hiker walked, where GPS alone draws the shorter west one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingStepEvidenceTrailMatchTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * As shipped, with no Physical activity access declared: the real sensor never registers,
     * on a phone with a step counter or without one, and the saved recording is exactly the one
     * a source that never has evidence (main's) gives.
     */
    @Test
    fun withoutActivityRecognitionNothingListensAndTheSaveIsWhatMainSaves() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sensorManager = Shadows.shadowOf(app.getSystemService(SensorManager::class.java))
        val noEvidence = recordAndSave { _, _ -> LocalFakeDistanceEvidenceSource() }

        for (hasCounter in listOf(false, true)) {
            if (hasCounter) {
                sensorManager.addSensor(SensorBuilder.newBuilder().setType(Sensor.TYPE_STEP_COUNTER).build())
            }
            val shipped = recordAndSave(
                onRecording = { assertThat(sensorManager.listeners).isEmpty() },
                source = { clock, dispatcher ->
                    StepCounterDistanceEvidenceSource(AndroidStepCountSensor(app, clock), clock, dispatcher)
                }
            )

            assertThat(sensorManager.listeners).isEmpty()
            assertThat(shipped).isEqualTo(noEvidence)
            assertKeptForReview(shipped)
        }
    }

    private suspend fun TestScope.recordAndSave(
        onRecording: () -> Unit = {},
        source: (TestClock, CoroutineDispatcher) -> RecordingDistanceEvidenceSource
    ): PreparedRecording {
        val harness = createHarness(source)
        try {
            walkApproach(harness)
            onRecording()
            crossTheGap(harness, stepsPerReading = EAST_STEPS_PER_READING)
            return stopAndPrepared(harness)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aRecordingCarryingAWalkStillResolvesTheForkFromItsOwnSteps() = runTest {
        val harness = createHarness(eastMid = LONG_EAST_MID)
        try {
            val now = harness.clock.now().toEpochMilli()
            // A trail walk's ground, handed over with its own clock: before any step was counted.
            val carried = (0..3).map { index ->
                RecordingPoint(
                    latitude = 47.7100 + index * 0.0010,
                    longitude = SOUTH.longitude,
                    timestampEpochMillis = now - 20 * 60_000L + index * 120_000L,
                    horizontalAccuracyMeters = RecordingSeed.CARRIED_ACCURACY_METERS,
                    flags = RecordingPointFlags.CARRIED
                )
            }
            val seed = RecordingSeed(startedAtEpochMillis = carried.first().timestampEpochMillis, points = carried)
            walkApproach(harness, seed = seed)
            crossTheLongFork(harness)

            assertDrewTheLongEastBranch(stopAndPrepared(harness))
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aCredibleStepCountDrawsTheClearlyLongerBranchTheHikerWalked() = runTest {
        val withSteps = createHarness(eastMid = LONG_EAST_MID)
        val gpsAlone = createHarness(eastMid = LONG_EAST_MID)
        gpsAlone.sensor.isAvailable = false
        try {
            walkApproach(withSteps)
            crossTheLongFork(withSteps)
            walkApproach(gpsAlone)
            crossTheLongFork(gpsAlone)

            assertDrewTheLongEastBranch(stopAndPrepared(withSteps))
            val shorter = stopAndPrepared(gpsAlone)
            assertThat(shorter.route.none { it.longitude > EAST_MID.longitude }).isTrue()
            assertThat(shorter.route.any { it.longitude < WEST_MID.longitude + 0.0001 }).isTrue()
        } finally {
            withSteps.scope.cancel()
            gpsAlone.scope.cancel()
        }
    }

    /** 338 steps across the diamond, about the east branch: the west one is 4% shorter, well within a count's error. */
    @Test
    fun aCredibleCountLeavesBranchesOfAboutTheSameLengthForReview() = runTest {
        val harness = createHarness()
        try {
            walkApproach(harness)
            crossTheGap(harness, stepsPerReading = EAST_STEPS_PER_READING)

            assertKeptForReview(stopAndPrepared(harness))
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun withoutAStepCounterTheForkStaysForTheHikerToReview() = runTest {
        val harness = createHarness()
        harness.sensor.isAvailable = false
        try {
            walkApproach(harness)
            crossTheGap(harness, stepsPerReading = EAST_STEPS_PER_READING)

            assertKeptForReview(stopAndPrepared(harness))
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun missingReadingsAcrossTheGapLeaveItForReview() = runTest {
        val harness = createHarness()
        try {
            walkApproach(harness)
            // Nothing reaches the app until well after the gap's last fix.
            harness.clock.advanceBy(Duration.ofSeconds(GAP_SECONDS))
            harness.locationFeed.emitFix(fixAt(NORTH, harness.clock))
            harness.clock.advanceBy(Duration.ofSeconds(60))
            harness.steps += 13 * EAST_STEPS_PER_READING + 100
            harness.sensor.emit(harness.steps)

            assertKeptForReview(stopAndPrepared(harness))
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aCounterResetInsideTheGapLeavesItForReview() = runTest {
        val harness = createHarness()
        try {
            walkApproach(harness)
            crossTheGap(harness, stepsPerReading = EAST_STEPS_PER_READING, resetAfterReading = 6)

            assertKeptForReview(stopAndPrepared(harness))
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aFewStepsOnTheSpotNeverBendTheRoute() = runTest {
        val harness = createHarness()
        try {
            walkApproach(harness)
            crossTheGap(harness, stepsPerReading = 2)

            assertKeptForReview(stopAndPrepared(harness))
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aCountNoHikerCouldStepLeavesItForReview() = runTest {
        val harness = createHarness()
        try {
            walkApproach(harness)
            crossTheGap(harness, stepsPerReading = 60)

            assertKeptForReview(stopAndPrepared(harness))
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun aSensorThatNeverAnswersTimesOutAndTheSaveStillSucceeds() = runTest {
        val harness = createHarness()
        harness.sensor.flushGate = CompletableDeferred()
        try {
            walkApproach(harness)
            crossTheGap(harness, stepsPerReading = EAST_STEPS_PER_READING)

            assertKeptForReview(stopAndPrepared(harness))
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun stepsWhilePausedAreNotCountedAndCountingResumesWithTheRecording() = runTest {
        val harness = createHarness(eastMid = LONG_EAST_MID)
        try {
            walkApproach(harness)
            harness.controller.pause()
            assertThat(harness.sensor.isListening).isFalse()
            // Walking about at the viewpoint while paused: the stopped counter's readings are lost.
            repeat(6) {
                harness.clock.advanceBy(Duration.ofSeconds(10))
                harness.steps += 18
                harness.sensor.emit(harness.steps)
            }
            harness.controller.resume()
            harness.clock.advanceBy(Duration.ofSeconds(1))
            harness.locationFeed.emitFix(fixAt(SOUTH, harness.clock))
            assertThat(harness.sensor.isListening).isTrue()
            harness.sensor.emit(harness.steps)
            crossTheLongFork(harness)

            val prepared = stopAndPrepared(harness)

            assertDrewTheLongEastBranch(prepared)
            assertThat(prepared.route.count { it.boundary != null }).isEqualTo(1)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun theLastHikesStepsNeverReachTheNextOne() = runTest {
        val harness = createHarness(eastMid = LONG_EAST_MID)
        try {
            val startedAt = harness.clock.now()
            walkApproach(harness)
            crossTheLongFork(harness)
            assertDrewTheLongEastBranch(stopAndPrepared(harness))
            assertThat(harness.sensor.isListening).isFalse()

            // The same walk at the very same times, with a counter that now stays silent: the
            // first hike's readings would cover every leg if any of them had been kept.
            harness.clock.set(startedAt)
            walkApproach(harness, emitSteps = false)
            crossTheGap(harness, stepsPerReading = 0, emitSteps = false, gapSeconds = LONG_GAP_SECONDS)

            assertThat(stopAndPrepared(harness).route.none { it.longitude > EAST_MID.longitude }).isTrue()
        } finally {
            harness.scope.cancel()
        }
    }

    private fun assertKeptForReview(prepared: PreparedRecording) {
        assertThat(prepared.matchResult!!.ambiguousLegCount).isEqualTo(1)
        assertThat(prepared.assembly!!.checks.map { it.kind }).contains(RouteCheck.Kind.AMBIGUOUS)
        assertThat(prepared.route.last().latitude).isWithin(1e-6).of(NORTH.latitude)
    }

    private fun assertDrewTheLongEastBranch(prepared: PreparedRecording) {
        assertThat(prepared.matchResult!!.ambiguousLegCount).isEqualTo(0)
        assertThat(prepared.route.any { it.longitude > LONG_EAST_MID.longitude - 0.0001 }).isTrue()
        assertThat(prepared.route.none { it.longitude < WEST_MID.longitude + 0.0001 }).isTrue()
    }

    /** 34 readings of 18 steps over 340 s: about 450 m at the approach's stride, the long east branch. */
    private suspend fun crossTheLongFork(harness: Harness) =
        crossTheGap(harness, stepsPerReading = LONG_EAST_STEPS_PER_READING, gapSeconds = LONG_GAP_SECONDS)

    private suspend fun stopAndPrepared(harness: Harness): PreparedRecording {
        harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()
        return harness.hikeRepository.lastFinalizedPrepared!!
    }

    /** 26 fixes 10 s and 13.3 m apart, 18 steps between each: a 0.74 m stride. */
    private suspend fun walkApproach(harness: Harness, emitSteps: Boolean = true, seed: RecordingSeed? = null) {
        harness.controller.start(carrying = seed)
        for (index in 0..APPROACH_LEGS) {
            if (index > 0) harness.clock.advanceBy(Duration.ofSeconds(10))
            val coordinate = GeoCoordinate(APPROACH_START.latitude + index * APPROACH_STEP_DEGREES, SOUTH.longitude)
            harness.locationFeed.emitFix(fixAt(coordinate, harness.clock))
            if (emitSteps) {
                if (index > 0) harness.steps += 18
                harness.sensor.emit(harness.steps)
            }
        }
    }

    /** No fixes for [gapSeconds], with a reading every 10 s, then a fix at the fork's north end. */
    private suspend fun crossTheGap(
        harness: Harness,
        stepsPerReading: Long,
        resetAfterReading: Int? = null,
        emitSteps: Boolean = true,
        gapSeconds: Long = GAP_SECONDS
    ) {
        for (reading in 1..gapSeconds / 10) {
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.steps = if (reading.toInt() == resetAfterReading) 3 else harness.steps + stepsPerReading
            if (emitSteps) harness.sensor.emit(harness.steps)
        }
        harness.locationFeed.emitFix(fixAt(NORTH, harness.clock))
    }

    private fun TestScope.createHarness(
        source: ((TestClock, CoroutineDispatcher) -> RecordingDistanceEvidenceSource)? = null,
        eastMid: GeoCoordinate = EAST_MID
    ): Harness {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val clock = TestClock()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val locationFeed = LocalFakeLocationFeed()
        val hikeRepository = LocalFakeHikeRepository()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val sensor = FakeStepCountSensor(clock)
        val controller = DefaultRecordingController(
            clock = clock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            distanceEvidenceSource = source?.invoke(clock, dispatcher)
                ?: StepCounterDistanceEvidenceSource(sensor, clock, dispatcher),
            trailGraphProvider = FakeTrailGraphProvider(graph = forkGraph(eastMid), isAvailable = true),
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
            journal = TrackJournal(tempFolder.newFolder(), clock, dispatcher, flushScope = scope),
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            serviceBridge = LocalFakeServiceBridge(),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = userSettingsRepository,
                clock = clock,
                applicationScope = scope
            ),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return Harness(clock, scope, locationFeed, hikeRepository, sensor, controller)
    }

    private class Harness(
        val clock: TestClock,
        val scope: CoroutineScope,
        val locationFeed: LocalFakeLocationFeed,
        val hikeRepository: LocalFakeHikeRepository,
        val sensor: FakeStepCountSensor,
        val controller: DefaultRecordingController
    ) {
        var steps: Long = 12_000L
    }

    private fun fixAt(coordinate: GeoCoordinate, clock: TestClock) = LocationFix(
        latitude = coordinate.latitude,
        longitude = coordinate.longitude,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 5.0,
        elevationMeters = 540.0,
        verticalAccuracyMeters = 3.0,
        speedMps = 1.3
    )

    /** A two-branch fork, its east branch through [eastMid], reached by an approach trail from the south. */
    private fun forkGraph(eastMid: GeoCoordinate): TrailGraph {
        val nodes = listOf(APPROACH_START, SOUTH, WEST_MID, eastMid, NORTH)
        fun edge(way: Long, part: Int, from: Int, to: Int, name: String) = TrailGraphEdge(
            id = TrailGraphEdgeId(way, part),
            fromNodeId = from.toLong(),
            toNodeId = to.toLong(),
            lengthMeters = RouteGeometry.distanceMeters(nodes[from], nodes[to]),
            name = name
        )
        return TrailGraph(
            nodes = nodes.mapIndexed { index, node -> TrailGraphNode(index.toLong(), node.latitude, node.longitude) },
            edges = listOf(
                edge(way = 3, part = 0, from = 0, to = 1, name = "Approach"),
                edge(way = 1, part = 0, from = 1, to = 2, name = "West Branch"),
                edge(way = 1, part = 1, from = 2, to = 4, name = "West Branch"),
                edge(way = 2, part = 0, from = 1, to = 3, name = "East Branch"),
                edge(way = 2, part = 1, from = 3, to = 4, name = "East Branch")
            )
        )
    }

    private companion object {
        const val APPROACH_LEGS = 25
        const val APPROACH_STEP_DEGREES = 0.00012
        const val GAP_SECONDS = 130L

        /** 13 readings of 26 steps at the approach's stride: about 250 m, past the east branch. */
        const val EAST_STEPS_PER_READING = 26L

        val APPROACH_START = GeoCoordinate(47.71500, 12.83170)
        val SOUTH = GeoCoordinate(47.71800, 12.83170)
        val WEST_MID = GeoCoordinate(47.71880, 12.83080)
        val EAST_MID = GeoCoordinate(47.71880, 12.83270)
        val NORTH = GeoCoordinate(47.71960, 12.83170)

        /** Puts the east branch at about 446 m, twice the west branch's 223 m. */
        val LONG_EAST_MID = GeoCoordinate(47.71880, 12.83443)
        const val LONG_GAP_SECONDS = 340L
        const val LONG_EAST_STEPS_PER_READING = 18L
    }
}
