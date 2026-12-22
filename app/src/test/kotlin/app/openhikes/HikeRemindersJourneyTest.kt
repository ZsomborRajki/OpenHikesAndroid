package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.WeatherLaunchScenarios
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.location.HikeReminderController
import app.openhikes.core.location.HikeReminderResumeScreen
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeReminderNotifier
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.quicksettings.QuickSettingsCommandActivity
import app.openhikes.quicksettings.QuickSettingsCommandRelay
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class HikeRemindersJourneyTest {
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
    lateinit var weatherRepository: WeatherRepository

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    lateinit var hikeReminderController: HikeReminderController

    @Inject
    lateinit var hikeReminderNotifier: FakeHikeReminderNotifier

    @Inject
    lateinit var resumeScreen: HikeReminderResumeScreen

    @Inject
    lateinit var quickSettingsCommandRelay: QuickSettingsCommandRelay

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
        hikeReminderNotifier.reset()
    }

    @After
    fun tearDown() = runBlocking {
        quickSettingsCommandRelay.clear()
        trailWalkController.endWalk()
        recordingController.discard()
        hikeReminderNotifier.reset()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun pausedRecordingMovementPostsResumeReminderAndItsActionResumesIt() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            startRecordingFromToolbar()

            emitFix(47.71842, stepSeconds = 0L)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.stats.value.pointCount >= 1
            }
            emitFix(47.71900, stepSeconds = 10L)
            composeRule.waitUntilAtLeastOneExists(hasText("Recording"), WAIT_TIMEOUT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PAUSE_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_RESUME_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.PausedWatch)

            // Walk ~700 m north while paused -> RESUME_RECORDING notification is posted.
            emitFix(47.72550, stepSeconds = 600L)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                HikeReminderKind.RESUME_RECORDING in hikeReminderNotifier.postedKinds
            }

            // Resume opens the app the way the Quick Settings tile does, with the recording it is about.
            val reminded = hikeReminderNotifier.postedReminders
                .last { reminder -> reminder.kind == HikeReminderKind.RESUME_RECORDING }
            Robolectric.buildActivity(QuickSettingsCommandActivity::class.java, resumeScreen.intentFor(reminded.target))
                .create()
                .destroy()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_PAUSE_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                HikeReminderKind.RESUME_RECORDING in hikeReminderNotifier.withdrawn
            }
        }
    }

    @Test
    fun disablingHikeRemindersInSettingsStopsPausedWatchAndWithdrawsReminders() {
        ActivityScenario.launch<MainActivity>(buildLaunchIntent()).use {
            startRecordingFromToolbar()

            emitFix(47.71842, stepSeconds = 0L)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                recordingController.stats.value.pointCount >= 1
            }
            emitFix(47.71900, stepSeconds = 10L)
            composeRule.waitUntilAtLeastOneExists(hasText("Recording"), WAIT_TIMEOUT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PAUSE_BUTTON).performClick()
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                locationFeed.activeProfile.value == RecordingEnergyProfile.PausedWatch
            }

            // Close recording screen back to library, open Settings, and toggle Hike Reminders OFF.
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_BUTTON), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_NOTIFICATIONS).performScrollTo().performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_REMINDERS_TOGGLE).performScrollTo().performClick()

            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                locationFeed.activeProfile.value == null &&
                    HikeReminderKind.RESUME_RECORDING in hikeReminderNotifier.withdrawn
            }
        }
    }

    @Test
    fun followingSeededTrailBeforeCivilDuskPostsAfterDarkAndOffTrailBannerWithDialog() {
        // Set clock to 19:30 Europe/Berlin so seeded 20:35 civil dusk falls before the 9.3 km loop finishes.
        val eveningInstant = LocalDateTime.of(2026, 7, 15, 19, 30)
            .atZone(ZoneId.of("Europe/Berlin"))
            .toInstant()
        clock.set(eveningInstant)

        val intent = buildLaunchIntent(
            importGpx = TestFixtures.THUMSEE_LOOP_FAST_NAME,
            weatherScenario = WeatherLaunchScenarios.SEEDED
        )
        ActivityScenario.launch<MainActivity>(intent).use {
            val profile = openSeededTrailAndWaitForDaylight()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_CONTROLS), WAIT_TIMEOUT_MILLIS)

            emitCoordinate(checkNotNull(profile.coordinateAt(0.0)), stepSeconds = 15L)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                trailWalkController.progressState.value.lastMatchedDistanceMeters != null
            }
            emitCoordinate(checkNotNull(profile.coordinateAt(120.0)), stepSeconds = 90L)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                (trailWalkController.progressState.value.lastMatchedDistanceMeters ?: 0.0) >= 100.0
            }
            emitCoordinate(checkNotNull(profile.coordinateAt(240.0)), stepSeconds = 90L)

            // Weather daylight + pace ETA triggers AFTER_DARK once.
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                HikeReminderKind.AFTER_DARK in hikeReminderNotifier.postedKinds
            }
            assertThat(hikeReminderNotifier.postedKinds.count { kind -> kind == HikeReminderKind.AFTER_DARK })
                .isEqualTo(1)

            // Drift off trail for >= 2 min -> both LEFT_THE_TRAIL notification and OffTrailQuestionDialog appear.
            emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepSeconds = 10L)
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                !trailWalkController.progressState.value.isOnRoute
            }
            emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepSeconds = 125L)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_OFF_TRAIL_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                HikeReminderKind.LEFT_THE_TRAIL in hikeReminderNotifier.postedKinds
            }

            // Rejoin route -> standing banner is withdrawn and dialog clears.
            emitCoordinate(checkNotNull(profile.coordinateAt(300.0)), stepSeconds = 20L)
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.WALK_OFF_TRAIL_DIALOG),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
                HikeReminderKind.LEFT_THE_TRAIL in hikeReminderNotifier.withdrawn
            }
        }
    }

    private fun buildLaunchIntent(importGpx: String? = null, weatherScenario: String? = null): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            if (weatherScenario == null) {
                putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            }
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
            if (importGpx != null) {
                putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, importGpx)
            }
            if (weatherScenario != null) {
                putExtra(LaunchConfigReader.EXTRA_WEATHER, weatherScenario)
            }
        }
    }

    private fun startRecordingFromToolbar() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORDING_SCREEN), WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
            recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX
        }
    }

    private fun openSeededTrailAndWaitForDaylight(): RouteProfile {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WEATHER_BADGE), WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntilExactlyOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).assertIsDisplayed()
        composeRule.onNode(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)
        val hike = runBlocking {
            val summary = hikeRepository.hikes.first().first()
            checkNotNull(hikeRepository.observeHike(summary.id).first())
        }
        val profile = RouteProfile.from(hike.route)
        composeRule.waitUntilMainLooperShows(WAIT_TIMEOUT_MILLIS) {
            weatherRepository.daylightForWalk(hike.id, profile.coordinateAt(0.0)) != null
        }
        return profile
    }

    private fun emitFix(lat: Double, stepSeconds: Long) {
        if (stepSeconds > 0L) clock.advanceBy(Duration.ofSeconds(stepSeconds))
        runBlocking {
            locationFeed.emitFix(
                LocationFix(
                    latitude = lat,
                    longitude = 12.83177,
                    timestampEpochMillis = clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 4.0,
                    elevationMeters = 540.0,
                    verticalAccuracyMeters = 3.0,
                    speedMps = 1.4
                )
            )
        }
    }

    private fun emitCoordinate(coordinate: GeoCoordinate, stepSeconds: Long) {
        clock.advanceBy(Duration.ofSeconds(stepSeconds))
        runBlocking {
            locationFeed.emitFix(
                LocationFix(
                    latitude = coordinate.latitude,
                    longitude = coordinate.longitude,
                    timestampEpochMillis = clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 6.0,
                    elevationMeters = 535.0,
                    speedMps = 1.3
                )
            )
        }
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
