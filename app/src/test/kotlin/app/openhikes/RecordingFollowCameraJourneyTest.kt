package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The recording screen keeps the camera on the hiker, one camera command a fix. A command is for
 * the map alone: the shell around it has nothing to show for one.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class RecordingFollowCameraJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var clock: TestClock

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    private val fakeMap: FakeTrailMapRenderer
        get() = trailMapRenderer as FakeTrailMapRenderer

    private var shellRuns: ComposableRunWatch? = null

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        shellRuns?.close()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun fixesWhileRecordingMoveTheCameraWithoutComposingTheShellAroundTheMap() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            startRecordingFromToolbar()
            walkTo(latitude = 47.71842)
            walkTo(latitude = 47.71900)
            composeRule.waitUntilAtLeastOneExists(hasText("Recording"), timeoutMillis = WAIT_TIMEOUT_MILLIS)
            awaitCameraAt(latitude = 47.71900)
            composeRule.waitForIdle()

            val shell = ComposableRunWatch.open(SHELL_PACKAGE).also { watch -> shellRuns = watch }
            walkTo(latitude = 47.71960)
            awaitCameraAt(latitude = 47.71960)
            walkTo(latitude = 47.72020)
            awaitCameraAt(latitude = 47.72020)
            composeRule.waitForIdle()
            shell.close()

            // The fixes moved the camera, and of the shell only the map and its scale bar ran again.
            val lastTwoCommands = fakeMap.handledCommands.value.takeLast(2)
            assertThat(lastTwoCommands.map { command -> command is MapCameraCommand.MoveTo })
                .containsExactly(true, true)
            val ran = shell.runs.map(::functionName).toSet()
            assertThat(ran).contains("ShellTrailMap")
            assertThat(ran - MAP_ONLY).isEmpty()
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
        }
    }

    private fun startRecordingFromToolbar() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntilMainLooperShows { recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX }
    }

    /** Ten seconds on, one fix further north. */
    private fun walkTo(latitude: Double) {
        clock.advanceBy(Duration.ofSeconds(SECONDS_BETWEEN_FIXES))
        val fix = LocationFix(
            latitude = latitude,
            longitude = LONGITUDE,
            timestampEpochMillis = clock.now().toEpochMilli(),
            horizontalAccuracyMeters = 4.0,
            elevationMeters = 540.0,
            verticalAccuracyMeters = 3.0,
            speedMps = 1.4
        )
        runBlocking { locationFeed.emitFix(fix) }
    }

    private fun awaitCameraAt(latitude: Double) {
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
            fakeMap.lastCameraState.value.center.latitude == latitude
        }
    }

    /** `app.openhikes.shell.ShellTrailMap (OpenHikesShellStage.kt:393)` as `ShellTrailMap`. */
    private fun functionName(run: String): String = run.removePrefix(SHELL_PACKAGE).substringBefore(" (")

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
        const val SECONDS_BETWEEN_FIXES = 10L
        const val LONGITUDE = 12.83177
        const val SHELL_PACKAGE = "app.openhikes.shell."

        /**
         * What a camera command is for: the map, and the scale bar, which shows after the zoom to
         * the hiker and reads the scale of the map as it moves north.
         */
        val MAP_ONLY = setOf(
            "ShellTrailMap",
            "mapCameraAccessibilityActions",
            "MapScaleBarSlot.<anonymous>",
            "MapScaleBarSlot.<anonymous>.<anonymous>",
            "MapScaleBarIndicator",
            "MapScaleBarIndicator.<anonymous>",
            "scaleLabel"
        )
    }
}
