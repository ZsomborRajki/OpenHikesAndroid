package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapWalkTimeLeft
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.time.Duration
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The walk's time left drawn on the walked line itself, ported from the iOS walk time-left UI
 * tests: where it stands for forward and reverse travel, that panning and resizing leave it be, and
 * that it is never left on a line the map is not drawing.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class WalkTimeLeftJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private val fakeMap: FakeTrailMapRenderer
        get() = trailMapRenderer as FakeTrailMapRenderer

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        ShellCompositionCounter.uninstall()
        trailWalkController.endWalk()
        recordingController.discard()
        journalDir.deleteRecursively()
        RuntimeEnvironment.setQualifiers("w411dp-h891dp-port")
        Unit
    }

    @Test
    fun forwardTravelStandsHalfwayAheadAndMovesWithFixesWithoutMovingTheCamera() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            val (hike, profile) = openSeededHikeDetailAndWaitForFollowFeed()
            assertThat(fakeMap.lastWalkTimeLeft.value).isNull()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TIME_LEFT).assertDoesNotExist()

            walkAlong(profile, distancesMeters = listOf(0.0, 70.0, 160.0))
            val first = awaitTimeLeftAt(profile, hike, walkedToMeters = 160.0) { position ->
                position +
                    (profile.totalDistanceMeters - position) / 2
            }
            assertThat(first.coordinate.isOnRoute(profile)).isTrue()
            val seconds = first.minutesLeft * SECONDS_PER_MINUTE
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TIME_LEFT)
                .assertContentDescriptionEquals("${HikeMetricsFormatter.formatSpokenDuration(seconds)} left")
            composeRule.onNode(
                hasTestTag(OpenHikesTestTags.WALK_TIME_LEFT) and
                    hasText("${HikeMetricsFormatter.formatDuration(seconds)} left")
            ).assertExists()
            // The hike's own progress row reads the same figure, not one a minute apart.
            composeRule.onNode(
                hasTestTag(OpenHikesTestTags.TRAIL_PROGRESS) and
                    hasText("${HikeMetricsFormatter.formatDuration(seconds)} left", substring = true)
            ).assertExists()

            val commandsBefore = fakeMap.handledCommands.value.size
            val cameraBefore = fakeMap.lastCameraState.value
            composeRule.waitForIdle()
            val rendersBefore = fakeMap.renderCount.value
            val shellCompositions = ShellCompositionCounter.install()
            walkAlong(profile, distancesMeters = listOf(260.0, 360.0))
            val moved = awaitTimeLeftAt(profile, hike, walkedToMeters = 360.0) { position ->
                position + (profile.totalDistanceMeters - position) / 2
            }
            assertThat(moved.coordinate).isNotEqualTo(first.coordinate)
            // The fixes moved the figure without composing the shell or the map around it again.
            composeRule.waitForIdle()
            ShellCompositionCounter.uninstall()
            assertThat(shellCompositions).isEmpty()
            assertThat(fakeMap.renderCount.value).isEqualTo(rendersBefore)
            assertThat(fakeMap.handledCommands.value).hasSize(commandsBefore)
            assertThat(fakeMap.lastCameraState.value).isEqualTo(cameraBefore)
        }
    }

    @Test
    fun reverseTravelStandsHalfwayBackToTheStart() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            val (hike, profile) = openSeededHikeDetailAndWaitForFollowFeed()
            val middle = profile.totalDistanceMeters / 2
            walkAlong(profile, distancesMeters = listOf(middle, middle - 80.0, middle - 170.0, middle - 260.0))
            composeRule.waitUntilMainLooperShows {
                trailWalkController.sessionState.value.phase == TrailWalkPhase.FOLLOWING
            }

            // One more step back once the walk follows, so the last matched fix is known.
            walkAlong(profile, distancesMeters = listOf(middle - 350.0))
            val timeLeft = awaitTimeLeftAt(profile, hike, walkedToMeters = middle - 350.0) { position -> position / 2 }
            assertThat(timeLeft.coordinate.isOnRoute(profile)).isTrue()
        }
    }

    @Test
    fun panningAndResizingKeepItOnTheLineAndAnotherHikeOrTheWalkEndingTakesItAway() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use { scenario ->
            val (hike, profile) = openSeededHikeDetailAndWaitForFollowFeed()
            walkAlong(profile, distancesMeters = listOf(0.0, 70.0, 160.0))
            val shown = awaitTimeLeftAt(profile, hike, walkedToMeters = 160.0) { position ->
                position + (profile.totalDistanceMeters - position) / 2
            }

            // A hand on the map moves the camera, not the figure.
            fakeMap.simulateCameraMove(MapCameraState(center = GeoCoordinate(47.80, 12.90), zoom = 12.0))
            composeRule.waitForIdle()
            assertThat(fakeMap.lastWalkTimeLeft.value).isEqualTo(shown)

            // Another hike on the map: the walk goes on, but its figure is not drawn on that line.
            val other = runBlocking { hikeRepository.importGpxBytes(TestFixtures.thumseeLoopPlacesGpxBytes()) }
            assertThat(other).isNotNull()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilAtLeastOneExists(
                hasText(TestFixtures.THUMSEE_LOOP_PLACES_TITLE),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNode(hasText(TestFixtures.THUMSEE_LOOP_PLACES_TITLE)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ELEVATION_CHART), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.WALK_TIME_LEFT), WAIT_TIMEOUT_MILLIS)
            assertThat(fakeMap.lastWalkTimeLeft.value).isNull()
            assertThat(trailWalkController.sessionState.value.walkedHikeId).isEqualTo(hike.id)

            // Back on the walked hike it returns, on the same point of the same line.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_TIMEOUT_MILLIS)
            composeRule.onNode(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_TIME_LEFT), WAIT_TIMEOUT_MILLIS)
            assertThat(fakeMap.lastWalkTimeLeft.value?.hikeId).isEqualTo(hike.id)
            assertThat(fakeMap.lastWalkTimeLeft.value?.coordinate).isEqualTo(shown.coordinate)

            // Side panel: the same back stack, the same walk, the same figure on the same line.
            RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_TIME_LEFT), WAIT_TIMEOUT_MILLIS)
            assertThat(fakeMap.lastWalkTimeLeft.value?.hikeId).isEqualTo(hike.id)
            assertThat(fakeMap.lastWalkTimeLeft.value?.coordinate).isEqualTo(shown.coordinate)

            // Ending the walk takes it away.
            runBlocking { trailWalkController.endWalk() }
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.WALK_TIME_LEFT), WAIT_TIMEOUT_MILLIS)
            assertThat(fakeMap.lastWalkTimeLeft.value).isNull()
        }
    }

    /**
     * Waits for the walk to have matched the fix at [walkedToMeters] and for the map's figure to stand
     * on [hike]'s line where [expectedDistance] puts it for that position, within a metre.
     */
    private fun awaitTimeLeftAt(
        profile: RouteProfile,
        hike: Hike,
        walkedToMeters: Double,
        expectedDistance: (Double) -> Double
    ): MapWalkTimeLeft {
        composeRule.waitUntilMainLooperShows {
            val position = trailWalkController.progressState.value.lastMatchedDistanceMeters
                ?.takeIf { abs(it - walkedToMeters) < MATCH_TOLERANCE_METERS }
            val current = fakeMap.lastWalkTimeLeft.value
            val target = position?.let { profile.coordinateAt(expectedDistance(it)) }
            current != null &&
                current.hikeId == hike.id &&
                target != null &&
                RouteGeometry.distanceMeters(current.coordinate, target) < 1.0
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_TIME_LEFT), WAIT_TIMEOUT_MILLIS)
        return checkNotNull(fakeMap.lastWalkTimeLeft.value)
    }

    private fun GeoCoordinate.isOnRoute(profile: RouteProfile): Boolean =
        profile.coordinates.zipWithNext().any { (from, to) ->
            RouteGeometry.distanceMeters(from, this) + RouteGeometry.distanceMeters(this, to) -
                RouteGeometry.distanceMeters(from, to) < 1.0
        }

    private fun openSeededHikeDetailAndWaitForFollowFeed(): Pair<Hike, RouteProfile> {
        composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Loop", substring = true), WAIT_TIMEOUT_MILLIS)
        composeRule.onNode(hasText("Thumsee Loop", substring = true)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.ELEVATION_CHART), WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntilMainLooperShows { locationFeed.startCount > 0 }
        val hike = runBlocking {
            val summary = hikeRepository.hikes.first { it.isNotEmpty() }.first()
            checkNotNull(hikeRepository.observeHike(summary.id).first())
        }
        return hike to RouteProfile.from(hike.route)
    }

    private fun walkAlong(profile: RouteProfile, distancesMeters: List<Double>) {
        distancesMeters.forEach { dist ->
            clock.advanceBy(Duration.ofSeconds(15))
            val coord = checkNotNull(profile.coordinateAt(dist))
            val fix = LocationFix(
                latitude = coord.latitude,
                longitude = coord.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 550.0,
                verticalAccuracyMeters = 4.0,
                speedMps = 1.4
            )
            composeRule.emitFixAndWaitUntilHandled(locationFeed, fix)
        }
    }

    private fun buildLaunchIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
        const val SECONDS_PER_MINUTE = 60.0
        const val MATCH_TOLERANCE_METERS = 15.0
    }
}

/**
 * Notes every composable of the shell (`app.openhikes.shell`) that runs while installed, by the
 * markers the Compose compiler puts at the start of each composable function.
 */
@OptIn(InternalComposeTracingApi::class)
private object ShellCompositionCounter : CompositionTracer {
    private val composed = java.util.Collections.synchronizedList(mutableListOf<String>())

    fun install(): List<String> {
        composed.clear()
        Composer.setTracer(this)
        return composed
    }

    fun uninstall() = Composer.setTracer(null)

    override fun isTraceInProgress(): Boolean = true

    override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
        if (info.startsWith("app.openhikes.shell.")) composed += info
    }

    override fun traceEventEnd() = Unit
}
