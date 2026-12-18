package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.MotionSensorsDisclosure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.FakeStepCountSensor
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A recording across a GPS gap at a fork round a lake, through the app's own graph: the real
 * step-count distance evidence the app binds, reading the shared fake counter, and the recording
 * controller's Stop. With the hiker's agreement the count draws the long east shore path they
 * walked; without it the same walk saves on GPS alone, along the short west one.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class RecordingStepEvidenceJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var stepCounter: FakeStepCountSensor

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var userSettings: UserSettingsRepository

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private var steps = 12_000L

    @Before
    fun setUp() {
        hiltRule.inject()
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
    }

    @After
    fun tearDown() = runBlocking {
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun agreedStepsDrawTheLongerShorePathTheHikerWalked() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use { _ ->
            runBlocking { userSettings.setMotionDisclosureAccepted(MotionSensorsDisclosure.CURRENT_VERSION) }
            composeRule.waitUntilMainLooperShows {
                runBlocking { userSettings.userSettings.first() }.motionDisclosureAcceptedVersion ==
                    MotionSensorsDisclosure.CURRENT_VERSION
            }

            val hike = recordAroundTheLake(expectsCounting = true)

            assertThat(hike.route.any { it.longitude > EAST_SHORE.longitude - EDGE_DEGREES }).isTrue()
            assertThat(hike.route.none { it.longitude < WEST_SHORE.longitude + EDGE_DEGREES }).isTrue()
        }
    }

    @Test
    fun withoutAgreementTheSameWalkSavesOnGpsAlone() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use { _ ->
            val hike = recordAroundTheLake(expectsCounting = false)

            assertThat(stepCounter.startCount).isEqualTo(0)
            assertThat(hike.route.none { it.longitude > SOUTH.longitude + EDGE_DEGREES }).isTrue()
            assertThat(hike.route.any { it.longitude < WEST_SHORE.longitude + EDGE_DEGREES }).isTrue()
        }
    }

    /**
     * Walks the approach north on dense fixes, 18 steps between each, then 340 s without a fix
     * while the counter reads 18 steps every 10 s (about the 446 m east shore path at the
     * approach's stride), then a fix where the paths meet again, and stops.
     */
    private fun recordAroundTheLake(expectsCounting: Boolean): Hike {
        runBlocking { recordingController.start() }
        composeRule.waitUntilMainLooperShows {
            recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX &&
                stepCounter.isListening == expectsCounting
        }
        for (index in 0..APPROACH_LEGS) {
            if (index > 0) {
                clock.advanceBy(Duration.ofSeconds(APPROACH_FIX_SECONDS))
                steps += STEPS_PER_READING
            }
            stepCounter.emit(steps)
            emitFix(GeoCoordinate(APPROACH_START.latitude + index * APPROACH_STEP_DEGREES, APPROACH_START.longitude))
        }
        repeat(GAP_READINGS) {
            clock.advanceBy(Duration.ofSeconds(GAP_READING_SECONDS))
            steps += STEPS_PER_READING
            stepCounter.emit(steps)
        }
        emitFix(NORTH)
        return runBlocking { recordingController.stop() }.getOrThrow()
    }

    private fun emitFix(coordinate: GeoCoordinate) {
        val fix = LocationFix(
            latitude = coordinate.latitude,
            longitude = coordinate.longitude,
            timestampEpochMillis = clock.now().toEpochMilli(),
            horizontalAccuracyMeters = 5.0,
            elevationMeters = 540.0,
            verticalAccuracyMeters = 3.0,
            speedMps = 1.3
        )
        composeRule.emitFixAndWaitUntilHandled(locationFeed, fix)
    }

    private fun buildLaunchIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
            putExtra(LaunchConfigReader.EXTRA_TRAIL_GRAPH, TestFixtures.THUMSEE_LAKE_FORK_GRAPH_NAME)
        }
    }

    private companion object {
        const val APPROACH_LEGS = 25
        const val APPROACH_FIX_SECONDS = 9L
        const val APPROACH_STEP_DEGREES = 0.00012
        const val STEPS_PER_READING = 18L
        const val GAP_READINGS = 34
        const val GAP_READING_SECONDS = 10L
        const val EDGE_DEGREES = 0.0001

        /** The nodes of [TestFixtures.THUMSEE_LAKE_FORK_GRAPH_NAME]. */
        val APPROACH_START = GeoCoordinate(47.71500, 12.83170)
        val SOUTH = GeoCoordinate(47.71800, 12.83170)
        val WEST_SHORE = GeoCoordinate(47.71880, 12.83080)
        val EAST_SHORE = GeoCoordinate(47.71880, 12.83443)
        val NORTH = GeoCoordinate(47.71960, 12.83170)
    }
}
