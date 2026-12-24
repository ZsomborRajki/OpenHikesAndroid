package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.motion.MotionSensorAccess
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.model.GapDistanceEvidence
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.MotionSensorsDisclosure
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailMatcher
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeStepCountSensor
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher

/**
 * A recorder over a fork in the trails, with the step-counter evidence source over a fake counter,
 * for tests that walk an approach to calibrate the stride and then cross the fork in a GPS gap.
 *
 * The approach is 26 fixes 9 s and 13.3 m apart, 18 steps between each: a 0.74 m stride at two
 * steps a second, near enough the gaps' 1.8 and 2.6 to calibrate them. On the matcher's diamond
 * the branches are 223 and 232 m, 4% apart; on the long fork ([LONG_EAST_MID]) the east branch is
 * about 446 m, twice the west one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class StepEvidenceRecording(
    testScope: TestScope,
    val journalDirectory: File,
    eastMid: GeoCoordinate = EAST_MID,
    settings: UserSettings = AGREED,
    val access: MotionSensorAccess = FakeMotionSensorAccess(),
    val clock: TestClock = TestClock(),
    counter: StepCountSensor? = null,
    source: ((TestClock, CoroutineDispatcher) -> RecordingDistanceEvidenceSource)? = null,
    val dispatcher: TestDispatcher = UnconfinedTestDispatcher(testScope.testScheduler)
) {
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val hikeClock = HikeClock(clock)
    val locationFeed = LocalFakeLocationFeed()
    val hikeRepository = LocalFakeHikeRepository()
    val userSettings = LocalFakeUserSettingsRepository(settings)
    val sensor = FakeStepCountSensor(clock)
    val serviceBridge = LocalFakeServiceBridge()
    val journal = TrackJournal(journalDirectory, hikeClock, dispatcher, flushScope = scope)
    val evidenceSource: RecordingDistanceEvidenceSource = source?.invoke(clock, dispatcher)
        ?: StepCounterDistanceEvidenceSource(counter ?: sensor, access, userSettings, hikeClock, dispatcher, scope)
    val controller = DefaultRecordingController(
        clock = hikeClock,
        locationFeed = locationFeed,
        motionFeed = LocalFakeMotionFeed(),
        barometerFeed = LocalFakeBarometerFeed(),
        distanceEvidenceSource = evidenceSource,
        trailGraphProvider = FakeTrailGraphProvider(graph = forkGraph(eastMid), isAvailable = true),
        powerMonitor = LocalFakeDevicePowerMonitor(),
        userSettingsRepository = userSettings,
        hikeRepository = hikeRepository,
        journal = journal,
        notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
            poster = LocalFakeNotificationPoster(),
            clock = clock
        ),
        outings = OutingOwner(serviceBridge),
        hikeReminderController = DefaultHikeReminderController(
            notifier = LocalFakeHikeReminderNotifier(),
            userSettingsRepository = userSettings,
            clock = hikeClock,
            applicationScope = scope
        ),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        titleWords = EnglishRecordingTitleWords,
        startTownSource = FakeRecordingStartTownSource(),
        defaultDispatcher = dispatcher,
        applicationScope = scope
    )

    /** The counter's cumulative count, carried on by every reading the helpers emit. */
    var steps: Long = 12_000L

    /** Every count the helpers emitted, in order. */
    val emittedCounts = ArrayList<Long>()

    /** Ends this process's coroutines, as the process ending would. */
    fun close() = scope.cancel()

    fun emitSteps() {
        emittedCounts += steps
        sensor.emit(steps)
    }

    /** Starts recording, carrying [seed] if given, and walks the approach north to the fork. */
    suspend fun walkApproach(emitSteps: Boolean = true, seed: RecordingSeed? = null) {
        controller.start(carrying = seed)
        for (index in 0..APPROACH_LEGS) {
            if (index > 0) clock.advanceBy(Duration.ofSeconds(APPROACH_FIX_SECONDS))
            val coordinate = GeoCoordinate(APPROACH_START.latitude + index * APPROACH_STEP_DEGREES, SOUTH.longitude)
            locationFeed.emitFix(fixAt(coordinate))
            if (emitSteps) {
                if (index > 0) steps += APPROACH_STEPS_PER_FIX
                emitSteps()
            }
        }
    }

    /**
     * No fixes for [gapSeconds], with a reading of [stepsPerReading] more every 10 s (the count
     * starting over at 3 on [resetAfterReading]), then a fix at the fork's north end.
     */
    suspend fun crossTheGap(
        stepsPerReading: Long,
        resetAfterReading: Int? = null,
        emitSteps: Boolean = true,
        gapSeconds: Long = GAP_SECONDS,
        onReading: suspend (Int) -> Unit = {}
    ) {
        for (reading in 1..(gapSeconds / READING_SECONDS).toInt()) {
            clock.advanceBy(Duration.ofSeconds(READING_SECONDS))
            steps = if (reading == resetAfterReading) 3 else steps + stepsPerReading
            if (emitSteps) emitSteps()
            onReading(reading)
        }
        locationFeed.emitFix(fixAt(NORTH))
    }

    /** 34 readings of 18 steps over 340 s: about 450 m at the approach's stride, the long east branch. */
    suspend fun crossTheLongFork(onReading: suspend (Int) -> Unit = {}) = crossTheGap(
        stepsPerReading = LONG_EAST_STEPS_PER_READING,
        gapSeconds = LONG_GAP_SECONDS,
        onReading = onReading
    )

    /** Dense fixes 10 s and 13.3 m apart on north past the fork, 18 steps between each. */
    suspend fun walkOnNorth(fixes: Int) {
        for (index in 1..fixes) {
            clock.advanceBy(Duration.ofSeconds(READING_SECONDS))
            locationFeed.emitFix(fixAt(GeoCoordinate(NORTH.latitude + index * APPROACH_STEP_DEGREES, NORTH.longitude)))
            steps += APPROACH_STEPS_PER_FIX
            emitSteps()
        }
    }

    /** What the evidence source answers now about the recording's sparse legs, as Stop asks it. */
    suspend fun evidenceNow(): Map<Int, GapDistanceEvidence> {
        val points = RecordingPreparation.normalizedPoints(journal.loadSession()!!.points)
        val legs = (1 until points.size).filter { TrailMatcher.needsDistanceEvidence(points[it - 1], points[it]) }
        return evidenceSource.gapDistances(controller.state.value.sessionId!!, points, legs)
    }

    suspend fun stopAndPrepared(): PreparedRecording {
        controller.stop(customName = null, offeredTitle = null).getOrThrow()
        return hikeRepository.lastFinalizedPrepared!!
    }

    fun fixAt(coordinate: GeoCoordinate) = LocationFix(
        latitude = coordinate.latitude,
        longitude = coordinate.longitude,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 5.0,
        elevationMeters = 540.0,
        verticalAccuracyMeters = 3.0,
        speedMps = 1.3
    )

    companion object {
        const val APPROACH_LEGS = 25
        const val APPROACH_FIX_SECONDS = 9L
        const val APPROACH_STEPS_PER_FIX = 18L
        const val APPROACH_STEP_DEGREES = 0.00012
        const val READING_SECONDS = 10L
        const val GAP_SECONDS = 130L

        /** 13 readings of 26 steps at the approach's stride: about 250 m, past the diamond's east branch. */
        const val EAST_STEPS_PER_READING = 26L
        const val LONG_GAP_SECONDS = 340L
        const val LONG_EAST_STEPS_PER_READING = 18L

        val APPROACH_START = GeoCoordinate(47.71500, 12.83170)
        val SOUTH = GeoCoordinate(47.71800, 12.83170)
        val WEST_MID = GeoCoordinate(47.71880, 12.83080)
        val EAST_MID = GeoCoordinate(47.71880, 12.83270)
        val NORTH = GeoCoordinate(47.71960, 12.83170)

        /** Puts the east branch at about 446 m, twice the west branch's 223 m. */
        val LONG_EAST_MID = GeoCoordinate(47.71880, 12.83443)

        /** Auto-Pause on, and Continue on the explanation that names telling paths apart. */
        val AGREED = UserSettings(motionDisclosureAcceptedVersion = MotionSensorsDisclosure.CURRENT_VERSION)

        fun assertKeptForReview(prepared: PreparedRecording) {
            assertThat(prepared.matchResult!!.ambiguousLegCount).isEqualTo(1)
            assertThat(prepared.assembly!!.checks.map { it.kind }).contains(RouteCheck.Kind.AMBIGUOUS)
            assertThat(prepared.route.last().latitude).isWithin(1e-6).of(NORTH.latitude)
        }

        fun assertDrewTheLongEastBranch(prepared: PreparedRecording) {
            assertThat(prepared.matchResult!!.ambiguousLegCount).isEqualTo(0)
            assertThat(prepared.route.any { it.longitude > LONG_EAST_MID.longitude - 0.0001 }).isTrue()
            assertThat(prepared.route.none { it.longitude < WEST_MID.longitude + 0.0001 }).isTrue()
        }

        /** What GPS alone draws across the long fork: the shorter west branch, never the east one. */
        fun assertDrewOnGpsAlone(prepared: PreparedRecording) {
            assertThat(prepared.route.none { it.longitude > EAST_MID.longitude }).isTrue()
            assertThat(prepared.route.any { it.longitude < WEST_MID.longitude + 0.0001 }).isTrue()
        }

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
                nodes = nodes.mapIndexed { index, node ->
                    TrailGraphNode(index.toLong(), node.latitude, node.longitude)
                },
                edges = listOf(
                    edge(way = 3, part = 0, from = 0, to = 1, name = "Approach"),
                    edge(way = 1, part = 0, from = 1, to = 2, name = "West Branch"),
                    edge(way = 1, part = 1, from = 2, to = 4, name = "West Branch"),
                    edge(way = 2, part = 0, from = 1, to = 3, name = "East Branch"),
                    edge(way = 2, part = 1, from = 3, to = 4, name = "East Branch")
                )
            )
        }
    }
}
