package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.QuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommandRelay
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.io.IOException
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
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

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
@Suppress("TooManyFunctions")
class MapActivityCapsuleJourneyTest {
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
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var reviewPrompt: FakeAppReviewPrompt

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var quickSettingsCommandRelay: QuickSettingsCommandRelay

    @Inject
    lateinit var trailDraftRepository: TrailDraftRepository

    @Inject
    lateinit var draftWriteCoordinator: TrailDraftWriteCoordinator

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        quickSettingsCommandRelay.clear()
        trailWalkController.endWalk()
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun recordingCapsuleStandsDownOnRecordingScreenAndControlsRecordingAwayFromIt() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            startRecordingWithTwoFixes()

            // Absent on the recording's own screen; toolbar Record button steps aside.
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).assertDoesNotExist()

            // Leaving the recording screen raises the floating capsule on the map.
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP)
                .assertIsDisplayed()
                .assertContentDescriptionEquals("Stop")
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE)
                .assertIsDisplayed()
                .assertContentDescriptionEquals("Pause")

            // Pause turns into Resume; tapping again resumes recording.
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE).performClick()
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.state.value.phase == RecordingPhase.PAUSED
            }
            composeRule.waitUntilExactlyOneExists(capsulePauseLabeled("Resume"), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE)
                .assertContentDescriptionEquals("Resume")
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE).performClick()
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.state.value.phase == RecordingPhase.RECORDING
            }
            composeRule.waitUntilExactlyOneExists(capsulePauseLabeled("Pause"), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE)
                .assertContentDescriptionEquals("Pause")

            // Stop asks the naming dialog; Keep Recording leaves the recording running.
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_STOP_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_KEEP_BUTTON).performClick()
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.RECORDING_STOP_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

            // Tapping the status pill returns to the Recording screen and hides the capsule.
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).assertDoesNotExist()
        }
    }

    @Test
    fun savingRecordingFromCapsuleOpensSavedHikeDetailWithTypedTitle() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            startRecordingWithTwoFixes()
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP),
                WAIT_TIMEOUT_MILLIS
            )

            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitForIdle()
            ComposableRunWatch.open("app.openhikes.shell.OpenHikesApp (").use { watch ->
                composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD)
                    .performTextReplacement("Alpine Crest")
                composeRule.waitForIdle()
                assertThat(watch.runs).isEmpty()
            }
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON).performClick()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNode(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText("Alpine Crest")
            ).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).assertDoesNotExist()
            // The capsule's save reaches the store's rating prompt through the app's own graph.
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) { reviewPrompt.asked.isNotEmpty() }
            assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.RECORDING_NAMED)
        }
    }

    @Test
    fun discardingFromCapsuleClosesDraftOwnedScreensOverRecording() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX
            }
            emitFix(lat = 47.71842, lon = 12.83177)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.stats.value.pointCount == 1
            }

            // Mark a custom place over the active recording so Stop must ask before removing keepsakes.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_PLACE_ADD_OWN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PLACE_ADD_OWN).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_PLACE_ADDER_ADD),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_ADD).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_PLACE_TITLE),
                WAIT_TIMEOUT_MILLIS
            )

            // Capsule is visible over the place detail pushed atop Recording.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_STOP_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_DISCARD_BUTTON).performClick()

            // Discarding removes both the draft's place screen and the buried Recording screen.
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_PLACE_TITLE), WAIT_TIMEOUT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_EMPTY_STATE), WAIT_TIMEOUT_MILLIS)
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).assertDoesNotExist()
        }
    }

    @Test
    fun aRecordingSavedOverMapModesAndItsOpenAddPlaceLeavesOnlyTheHikeAndAsksForNoRating() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            startRecordingWithTwoFixes()
            waitForScreen(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).performClick()
            waitForScreen(OpenHikesTestTags.RECORDING_PLACE_ADD_OWN)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PLACE_ADD_OWN).performClick()
            waitForScreen(OpenHikesTestTags.HIKE_PLACE_ADDER_ADD)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
            waitForScreen(OpenHikesTestTags.MAP_MODES_SCREEN)

            waitForScreen(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP)
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP).performClick()
            waitForScreen(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON)
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON).performClick()

            waitForScreen(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_MODES_SCREEN), WAIT_TIMEOUT_MILLIS)
            // The form was still open as the recording was saved, and could have had a question to ask.
            assertThat(reviewPrompt.asked).isEmpty()
            Espresso.pressBack()
            waitForScreen(OpenHikesTestTags.HIKE_LIST)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_ADD).assertDoesNotExist()
        }
    }

    @Test
    fun walkCapsuleControlsWalkAwayFromItsTrailAndOpensWalkSummaryOnEnd() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent(seedFixture = true)).use {
            val profile = openSeededHikeAndStartWalkWithCoverage()

            // Hidden while the walked trail's own detail screen is on top.
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).assertDoesNotExist()

            // Returning to the library raises the walk capsule.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP)
                .assertContentDescriptionEquals("End and Save Hike")
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE)
                .assertContentDescriptionEquals("Pause Hike")

            // Pause and Resume directly from the map capsule.
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE).performClick()
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                trailWalkController.sessionState.value.phase == TrailWalkPhase.PAUSED
            }
            composeRule.waitUntilExactlyOneExists(capsulePauseLabeled("Resume Hike"), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE)
                .assertContentDescriptionEquals("Resume Hike")

            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE).performClick()
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                trailWalkController.sessionState.value.phase == TrailWalkPhase.FOLLOWING
            }
            composeRule.waitUntilExactlyOneExists(capsulePauseLabeled("Pause Hike"), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE)
                .assertContentDescriptionEquals("Pause Hike")

            // Tapping status jumps back to the walked trail and hides the capsule.
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).assertDoesNotExist()

            // Leave again and end the walk from the capsule -> opens Walk Summary.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_END_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            // In feet, the unit of the American region this runs in.
            composeRule.onNodeWithText("Hikes shorter than 328 ft", substring = true).assertExists()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_END_CONFIRM_BUTTON).performClick()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).assertDoesNotExist()
            assertThat(profile.totalDistanceMeters).isGreaterThan(150.0)
            // Ended partway along its trail, so no rating is asked for.
            assertThat(reviewPrompt.asked).isEmpty()
        }
    }

    @Test
    fun aWalkEndedOverAScreenStillSavingShowsItsSummaryOnceThatIsDone() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent(seedFixture = true)).use {
            openSeededHikeAndStartWalkWithCoverage()
            quickSettingsCommandRelay.post(QuickSettingsCommand.OPEN_TRAIL_MAKER)
            waitForScreen(OpenHikesTestTags.TRAIL_MAKER_SCREEN)
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.runOnIdle { renderer.simulateTrailDraftLongPress(GeoCoordinate(47.71842, 12.83177)) }
            waitForScreen(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP)
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
            waitForScreen(OpenHikesTestTags.trailDraftPoint(1))
            // Keeping the drawing waits behind this write, as it would on slow storage.
            val write = CompletableDeferred<Unit>()
            draftWriteCoordinator.enqueueSave(trailDraftRepository, StoredTrailDraft.Empty) {
                write.await()
                Result.failure(IOException("Only here to be waited for"))
            }
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE).performClick()
            waitForScreen(OpenHikesTestTags.TRAIL_DRAFT_KEEP_LATER)
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_DRAFT_KEEP_LATER).performClick()

            waitForScreen(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP)
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP).performClick()
            waitForScreen(OpenHikesTestTags.WALK_END_CONFIRM_BUTTON)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_END_CONFIRM_BUTTON).performClick()

            // The walk is over at once; only its summary waits.
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                !trailWalkController.sessionState.value.isWalkActive
            }
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN).assertExists()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN).assertDoesNotExist()

            write.complete(Unit)
            waitForScreen(OpenHikesTestTags.WALK_SUMMARY_SCREEN)
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN), WAIT_TIMEOUT_MILLIS)
            Espresso.pressBack()
            waitForScreen(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        }
    }

    @Test
    fun capsuleSurvivesLiveResizeToLandscapeSidePanel() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use { scenario ->
            startRecordingWithTwoFixes()
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS),
                WAIT_TIMEOUT_MILLIS
            )

            scenario.onActivity { activity ->
                RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
                activity.onConfigurationChanged(activity.resources.configuration)
            }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STOP).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.ACTIVITY_CAPSULE_STATUS).assertIsDisplayed()
        }
    }

    private fun waitForScreen(tag: String) = composeRule.waitUntilExactlyOneExists(hasTestTag(tag), WAIT_TIMEOUT_MILLIS)

    private fun startRecordingWithTwoFixes() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
            recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX
        }
        emitFix(lat = 47.71842, lon = 12.83177)
        clock.advanceBy(Duration.ofSeconds(10))
        emitFix(lat = 47.71900, lon = 12.83177)
        composeRule.waitUntilAtLeastOneExists(hasText("Recording"), timeoutMillis = WAIT_TIMEOUT_MILLIS)
    }

    private fun openSeededHikeAndStartWalkWithCoverage(): RouteProfile {
        composeRule.waitUntilAtLeastOneExists(hasText("Thumsee Loop", substring = true), WAIT_TIMEOUT_MILLIS)
        composeRule.onNode(hasText("Thumsee Loop", substring = true)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
        val hike = runBlocking {
            val summary = hikeRepository.hikes.first { it.isNotEmpty() }.first()
            checkNotNull(hikeRepository.observeHike(summary.id).first())
        }
        val profile = RouteProfile.from(hike.route)

        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).performClick()
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
            trailWalkController.sessionState.value.isWalkActive
        }

        listOf(0.0, 75.0, 155.0).forEach { distance ->
            val coord = checkNotNull(profile.coordinateAt(distance))
            clock.advanceBy(Duration.ofSeconds(15))
            emitFix(lat = coord.latitude, lon = coord.longitude)
        }
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
            trailWalkController.progressState.value.coveredFraction > 0.0
        }
        return profile
    }

    private fun emitFix(lat: Double, lon: Double) {
        val fix = LocationFix(
            latitude = lat,
            longitude = lon,
            timestampEpochMillis = clock.now().toEpochMilli(),
            horizontalAccuracyMeters = 4.0,
            elevationMeters = 540.0,
            verticalAccuracyMeters = 3.0,
            speedMps = 1.4
        )
        runBlocking { locationFeed.emitFix(fix) }
    }

    private fun buildLaunchIntent(seedFixture: Boolean = false): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
            if (seedFixture) {
                putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            }
        }
    }

    // The capsule's label follows the controller's phase through the shell's state, a frame or more later.
    private fun capsulePauseLabeled(label: String): SemanticsMatcher =
        hasTestTag(OpenHikesTestTags.ACTIVITY_CAPSULE_PAUSE) and hasContentDescription(label, substring = false)

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
