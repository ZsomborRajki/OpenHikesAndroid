package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlin.math.PI
import kotlin.math.cos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Walks a straight trail past two real forks with the production [DefaultTrailJunctionProvider]
 * reading a seeded trail graph, covering an offline walk, a late download, and a missing graph.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailForkWarningsIntegrationTest {
    private lateinit var clock: TestClock
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var voice: CueRecordingVoice
    private lateinit var archives: RevisionArchives
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile
    private var answer: AssembledTrailGraph = AssembledTrailGraph(graph = null)
    private var reads = 0
    private val settingsRepository = LocalFakeUserSettingsRepository()

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        locationFeed = LocalFakeLocationFeed()
        voice = CueRecordingVoice()
        archives = RevisionArchives()
        val route = (0..ROUTE_METERS step POINT_SPACING_METERS).map { north ->
            val point = at(0.0, north.toDouble())
            RouteCoordinate(latitude = point.latitude, longitude = point.longitude, elevationMeters = 540.0)
        }
        hike = Hike(
            id = HikeId("fork-walk"),
            title = "Fork walk",
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            dateEpochMillis = START_TIME_MILLIS,
            route = route
        )
        profile = RouteProfile.from(route)
    }

    @Test
    fun lateDownloadAddsTheMissingForkWithoutRepeatingTheFirst() = runTest {
        answer = AssembledTrailGraph(graph = forkGraph(includeSecondFork = false), isComplete = false)
        val controller = startGuidedWalk()

        walk(0..200)
        assertThat(voice.cues.map { it.maneuver to it.isImminent })
            .containsExactly(JunctionManeuver.KEEP_RIGHT to false)
        assertThat(controller.sessionState.value.junctionCoverage).isEqualTo(TrailJunctionCoverage.PARTIAL)

        answer = AssembledTrailGraph(graph = forkGraph(includeSecondFork = true), isComplete = true)
        archives.revision.value = 1L
        testScheduler.advanceUntilIdle()
        assertThat(controller.sessionState.value.junctionCoverage).isEqualTo(TrailJunctionCoverage.COMPLETE)
        walk(220..ROUTE_METERS)

        assertThat(voice.cues.map { it.maneuver to it.isImminent }).containsExactly(
            JunctionManeuver.KEEP_RIGHT to false,
            JunctionManeuver.KEEP_RIGHT to true,
            JunctionManeuver.KEEP_LEFT to false,
            JunctionManeuver.KEEP_LEFT to true
        ).inOrder()
        assertThat(reads).isEqualTo(2)

        // A whole-line read is not repeated when the downloads change again.
        archives.revision.value = 2L
        testScheduler.advanceUntilIdle()
        assertThat(reads).isEqualTo(2)
        controller.endWalk(null)
    }

    @Test
    fun offlineWalkWithDownloadedAreaWarnsAtBothForks() = runTest {
        answer = AssembledTrailGraph(graph = forkGraph(includeSecondFork = true), isComplete = true)
        startGuidedWalk()

        walk(0..ROUTE_METERS)

        assertThat(voice.cues.map { it.maneuver to it.isImminent }).containsExactly(
            JunctionManeuver.KEEP_RIGHT to false,
            JunctionManeuver.KEEP_RIGHT to true,
            JunctionManeuver.KEEP_LEFT to false,
            JunctionManeuver.KEEP_LEFT to true
        ).inOrder()
    }

    @Test
    fun graphUnreachableOutOfSignalStaysQuietThenReadsAgainInTheForeground() = runTest {
        answer = AssembledTrailGraph(graph = null, outage = TrailLegOutage.OFFLINE)
        val controller = startGuidedWalk()

        walk(0..200)
        assertThat(voice.cues).isEmpty()
        // Silence here is a missing graph, not a trail without forks, and the hiker is told so.
        assertThat(controller.sessionState.value.junctionCoverage).isEqualTo(TrailJunctionCoverage.NONE)

        answer = AssembledTrailGraph(graph = forkGraph(includeSecondFork = true), isComplete = true)
        controller.onAppForegrounded()
        testScheduler.advanceUntilIdle()
        assertThat(controller.sessionState.value.junctionCoverage).isEqualTo(TrailJunctionCoverage.COMPLETE)
        walk(220..ROUTE_METERS)

        assertThat(voice.cues.map { it.maneuver to it.isImminent }).containsExactly(
            JunctionManeuver.KEEP_RIGHT to false,
            JunctionManeuver.KEEP_RIGHT to true,
            JunctionManeuver.KEEP_LEFT to false,
            JunctionManeuver.KEEP_LEFT to true
        ).inOrder()
    }

    @Test
    fun noGraphMeansNoGuessedWarnings() = runTest {
        answer = AssembledTrailGraph(graph = null, isComplete = false)
        val controller = startGuidedWalk(graphAvailable = false)

        walk(0..MIDWAY_METERS)
        // Silence is a missing graph, not a trail without forks, and the hiker is told so.
        assertThat(controller.sessionState.value.junctionCoverage).isEqualTo(TrailJunctionCoverage.NONE)
        walk(MIDWAY_METERS..ROUTE_METERS)

        assertThat(voice.cues).isEmpty()
        assertThat(reads).isEqualTo(0)
    }

    @Test
    fun turningWarningsOffTakesTheMissingGraphNoticeAway() = runTest {
        val controller = startGuidedWalk(graphAvailable = false)
        assertThat(controller.sessionState.value.junctionCoverage).isEqualTo(TrailJunctionCoverage.NONE)

        assertThat(controller.setJunctionWarningsEnabled(false)).isTrue()
        testScheduler.advanceUntilIdle()
        assertThat(controller.sessionState.value.junctionCoverage).isEqualTo(TrailJunctionCoverage.UNKNOWN)
    }

    @Test
    fun aWarningsSwitchThatFailsToSaveLeavesWarningsOffWithoutTheNoteOrThePrompt() = runTest {
        val controller = createController(graphAvailable = false)
        assertThat(controller.startByHand(hike.id)).isTrue()
        settingsRepository.nextJunctionWarningsWriteFailure = IOException("Disk full")

        assertThat(controller.setJunctionWarningsEnabled(true)).isFalse()
        testScheduler.advanceUntilIdle()

        val session = controller.sessionState.value
        assertThat(session.isJunctionWarningsEnabled).isFalse()
        // #239's note under the chip speaks only for warnings that are really on.
        assertThat(session.junctionCoverage).isEqualTo(TrailJunctionCoverage.UNKNOWN)
        assertThat(voice.prompts).isEmpty()
        assertThat(settingsRepository.userSettings.first().junctionWarningsEnabled).isFalse()
        assertThat(session.isWalkActive).isTrue()

        // Trying again once storage recovers turns them on for real.
        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        testScheduler.advanceUntilIdle()
        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isTrue()
        assertThat(controller.sessionState.value.junctionCoverage).isEqualTo(TrailJunctionCoverage.NONE)
        assertThat(voice.prompts).containsExactly(JunctionSpeechPrompt.WarningsEnabled)
    }

    @Test
    fun turningWarningsOffThatFailsToSaveKeepsThemOnWithTheNote() = runTest {
        val controller = startGuidedWalk(graphAvailable = false)
        settingsRepository.nextJunctionWarningsWriteFailure = IllegalStateException("Store closed")

        assertThat(controller.setJunctionWarningsEnabled(false)).isFalse()
        testScheduler.advanceUntilIdle()

        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isTrue()
        assertThat(controller.sessionState.value.junctionCoverage).isEqualTo(TrailJunctionCoverage.NONE)
        assertThat(settingsRepository.userSettings.first().junctionWarningsEnabled).isTrue()
    }

    @Test
    fun aCancelledWarningsSaveIsNotSwallowed() = runTest {
        val controller = createController(graphAvailable = false)
        settingsRepository.nextJunctionWarningsWriteFailure = CancellationException("Screen closed")

        val thrown = runCatching { controller.setJunctionWarningsEnabled(true) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(CancellationException::class.java)
        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isFalse()
    }

    private suspend fun TestScope.startGuidedWalk(graphAvailable: Boolean = true): DefaultTrailWalkController {
        val controller = createController(graphAvailable)
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        testScheduler.advanceUntilIdle()
        return controller
    }

    private suspend fun TestScope.walk(meters: IntProgression) {
        for (distance in meters step FIX_SPACING_METERS) {
            clock.advanceBy(Duration.ofSeconds(FIX_INTERVAL_SECONDS))
            val coordinate = checkNotNull(profile.coordinateAt(distance.toDouble()))
            locationFeed.emitFix(
                LocationFix(
                    latitude = coordinate.latitude,
                    longitude = coordinate.longitude,
                    timestampEpochMillis = clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 5.0,
                    elevationMeters = 540.0,
                    speedMps = 1.4
                )
            )
            testScheduler.advanceUntilIdle()
        }
    }

    private fun TestScope.createController(graphAvailable: Boolean): DefaultTrailWalkController {
        val hikeClock = HikeClock(clock)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher)
        val graphProvider = FakeTrailGraphProvider(
            isAvailable = graphAvailable,
            assembledOverride = {
                reads += 1
                answer
            }
        )
        return DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike)),
            userSettingsRepository = settingsRepository,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = locationFeed,
            recordingController = LocalFakeRecordingController(),
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(context),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = settingsRepository,
                clock = hikeClock,
                applicationScope = scope
            ),
            junctionProvider = DefaultTrailJunctionProvider(
                graphProvider = graphProvider,
                offlineArchives = archives,
                defaultDispatcher = dispatcher
            ),
            junctionVoice = voice,
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
    }

    /**
     * The trail north along the route, a branch leaving 31 degrees left at 300 m (keep right going
     * straight on) and, when [includeSecondFork], one leaving 45 degrees right at 700 m.
     */
    private fun forkGraph(includeSecondFork: Boolean): TrailGraph {
        val nodes = ArrayList<TrailGraphNode>()
        val edges = ArrayList<TrailGraphEdge>()
        fun node(id: Long, east: Double, north: Double): Long {
            val point = at(east, north)
            nodes += TrailGraphNode(id, point.latitude, point.longitude)
            return id
        }
        fun edge(wayId: Long, index: Int, from: Long, to: Long) {
            edges += TrailGraphEdge(TrailGraphEdgeId(wayId, index), from, to, lengthMeters = 0.0, highway = "path")
        }
        val trail = (0..ROUTE_METERS step 100).map { north -> node(north.toLong() + 1, 0.0, north.toDouble()) }
        trail.zipWithNext().forEachIndexed { index, (from, to) -> edge(1, index, from, to) }
        edge(2, 0, trail[3], node(10_001, -60.0, 400.0))
        if (includeSecondFork) edge(3, 0, trail[7], node(10_002, 100.0, 800.0))
        return TrailGraph(nodes, edges)
    }

    private class CueRecordingVoice : JunctionVoice {
        override val speechStatus: StateFlow<JunctionSpeechStatus> = MutableStateFlow(JunctionSpeechStatus.READY)
        val cues = ArrayList<JunctionCue>()

        val prompts = ArrayList<JunctionSpeechPrompt>()

        override fun speak(prompt: JunctionSpeechPrompt) {
            prompts += prompt
            if (prompt is JunctionSpeechPrompt.Cue) cues += prompt.cue
        }

        override fun stopSpeaking() = Unit
    }

    private class RevisionArchives : OfflineTileArchiveSource {
        val revision = MutableStateFlow(0L)
        override val archiveRevision: StateFlow<Long> = revision
        override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(0)
        override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(0)
        override fun readBasemapTile(address: TileAddress): ByteArray? = null
        override fun readExtrasTile(address: TileAddress): ByteArray? = null
        override fun containsTile(address: TileAddress): Boolean = false
    }

    private companion object {
        const val START_TIME_MILLIS = 1_780_000_000_000L
        const val ROUTE_METERS = 1_000
        const val MIDWAY_METERS = 500
        const val POINT_SPACING_METERS = 20
        const val FIX_SPACING_METERS = 20
        const val FIX_INTERVAL_SECONDS = 14L
        const val BASE_LATITUDE = 47.0
        const val BASE_LONGITUDE = 12.0

        fun at(east: Double, north: Double): GeoCoordinate = GeoCoordinate(
            latitude = BASE_LATITUDE + north / RouteGeometry.METERS_PER_DEGREE_LATITUDE,
            longitude = BASE_LONGITUDE +
                east / (RouteGeometry.METERS_PER_DEGREE_LATITUDE * cos(BASE_LATITUDE * PI / 180.0))
        )
    }
}
