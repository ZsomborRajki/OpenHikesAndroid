package app.openhikes

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.common.WeatherLaunchScenarios
import app.openhikes.core.data.WeatherAlertAppLink
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.MapActivity
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.weather.WeatherWarningActivity
import app.openhikes.weather.WeatherWarningRelay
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Tapping a severe-weather notification shows the forecast holding that warning over whatever is
 * open, and Back returns to it; a warning that is over leaves the open screen alone.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class WeatherWarningTapJourneyTest {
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
    lateinit var weatherRepository: WeatherRepository

    @Inject
    lateinit var weatherAlertAppLink: WeatherAlertAppLink

    @Inject
    lateinit var weatherWarningRelay: WeatherWarningRelay

    @Inject
    lateinit var mapFocusGate: MapFocusGate

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() = runBlocking {
        recordingController.discard()
        journalDir.deleteRecursively()
        Unit
    }

    @Test
    fun aTapDuringARecordingShowsTheWarningAndBackReturnsToTheHalfFilledForm() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            startRecordingAndNameAPlace()

            tapNotificationOf(standingWarning())
            waitForScreen(OpenHikesTestTags.WEATHER_DETAIL_SCREEN)
            composeRule.onNodeWithText("Severe Thunderstorm Warning").assertIsDisplayed()

            // Tapping it again shows the same forecast, not a second one over it.
            tapNotificationOf(standingWarning())
            waitUntilTapIsAnswered()
            Espresso.pressBack()

            waitForScreen(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME)
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
            assertTheFormAndTheRecordingAreUntouched()
        }
    }

    @Test
    fun aTapSurvivesARotationBeforeItsForecastIsUp() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            startRecordingAndNameAPlace()
            composeRule.mainClock.autoAdvance = false
            tapNotificationOf(standingWarning())
            composeRule.waitUntilMainLooperShows { weatherWarningRelay.pending.value?.request != null }

            scenario.recreate()
            composeRule.mainClock.autoAdvance = true

            waitForScreen(OpenHikesTestTags.WEATHER_DETAIL_SCREEN)
            assertThat(weatherWarningRelay.pending.value).isNull()
        }
    }

    @Test
    fun aWarningThatEndsBeforeRotationLeavesTheFormOpen() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            startRecordingAndNameAPlace()
            composeRule.mainClock.autoAdvance = false
            tapNotificationOf(viennaWarning())
            composeRule.waitUntilMainLooperShows { weatherWarningRelay.pending.value?.request != null }

            clock.advanceBy(Duration.ofHours(2))
            scenario.recreate()
            composeRule.mainClock.autoAdvance = true
            waitUntilTapIsAnswered()

            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN).assertDoesNotExist()
            assertTheFormAndTheRecordingAreUntouched()
        }
    }

    @Test
    fun aTapOnAWarningThatIsOverLeavesTheOpenScreenAlone() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            startRecordingAndNameAPlace()
            val waiting = mapFocusGate.claim(underWay = MapActivity.Recording)

            // The same warning, checked two hours ago for a place no forecast is kept for, ended since.
            val checkedAt = clock.nowEpochMillis() - 2 * HOUR_MILLIS
            val ended = standingWarning().run {
                copy(
                    alert = alert.copy(endsAtEpochMillis = checkedAt + HOUR_MILLIS),
                    origin = WeatherAlertOrigin(WeatherTestFixtures.VIENNA_COORDINATE, checkedAt)
                )
            }
            tapNotificationOf(ended)
            waitUntilTapIsAnswered()

            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN).assertDoesNotExist()
            assertTheFormAndTheRecordingAreUntouched()
            // The hiker has turned to something else: a location question still up starts nothing.
            assertThat(mapFocusGate.holds(waiting, underWay = MapActivity.Recording)).isFalse()
        }
    }

    @Test
    fun aPendingWarningThatEndsWhileStoppedLeavesTheFormOpen() = returnToForm(tapWhileStopped = false)

    @Test
    fun aWarningTappedWhileStoppedAndSinceEndedLeavesTheFormOpen() = returnToForm(tapWhileStopped = true)

    private fun returnToForm(tapWhileStopped: Boolean) {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            startRecordingAndNameAPlace()
            composeRule.mainClock.autoAdvance = false
            if (tapWhileStopped) scenario.moveToState(Lifecycle.State.CREATED)
            tapNotificationOf(viennaWarning())
            composeRule.waitUntilMainLooperShows { weatherWarningRelay.pending.value?.request != null }
            if (!tapWhileStopped) scenario.moveToState(Lifecycle.State.CREATED)

            clock.advanceBy(Duration.ofHours(2))
            scenario.moveToState(Lifecycle.State.RESUMED)
            composeRule.mainClock.autoAdvance = true
            waitUntilTapIsAnswered()

            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN).assertDoesNotExist()
            assertTheFormAndTheRecordingAreUntouched()
        }
    }

    @Test
    fun aStandingWarningTappedWhileStoppedOpensOnceOnReturn() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            startRecordingAndNameAPlace()
            scenario.moveToState(Lifecycle.State.CREATED)
            tapNotificationOf(viennaWarning())
            composeRule.waitUntilMainLooperShows { weatherWarningRelay.pending.value?.request != null }
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitForScreen(OpenHikesTestTags.WEATHER_DETAIL_SCREEN)
            Espresso.pressBack()
            waitForScreen(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME)

            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN).assertDoesNotExist()
            assertTheFormAndTheRecordingAreUntouched()
        }
    }

    private fun viennaWarning() = OpenedWeatherWarning(
        alert = WeatherTestFixtures.severeAlert(
            "vienna",
            endsAtEpochMillis = clock.nowEpochMillis() + HOUR_MILLIS
        ),
        origin = WeatherAlertOrigin(WeatherTestFixtures.VIENNA_COORDINATE, clock.nowEpochMillis())
    )

    /** Opens the notification's own intent, whose activity hands the warning over and is gone. */
    private fun tapNotificationOf(warning: OpenedWeatherWarning) {
        val open = weatherAlertAppLink.openIntent(warning)
        val controller = Robolectric.buildActivity(
            WeatherWarningActivity::class.java,
            shadowOf(open).savedIntent
        ).create()
        assertThat(controller.get().isFinishing).isTrue()
        assertThat(shadowOf(controller.get()).nextStartedActivity.component?.className)
            .isEqualTo(MainActivity::class.java.name)
        controller.destroy()
    }

    /** The extreme warning in the seeded forecast of [WeatherLaunchScenarios.ALERTS], where the hiker is. */
    private fun standingWarning() = OpenedWeatherWarning(
        alert = WeatherTestFixtures.severeAlert("alert-storm-1", severity = WeatherAlertSeverity.EXTREME),
        origin = WeatherAlertOrigin(WeatherTestFixtures.THUMSEE_COORDINATE, clock.nowEpochMillis())
    )

    private fun waitUntilTapIsAnswered() {
        composeRule.waitUntilMainLooperShows { Bundle().also(weatherWarningRelay::saveTo).isEmpty }
        composeRule.waitForIdle()
    }

    private fun assertTheFormAndTheRecordingAreUntouched() {
        composeRule.onNode(hasTestTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME) and hasText("Old Spring"))
            .assertIsDisplayed()
        assertThat(recordingController.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
    }

    private fun startRecordingAndNameAPlace() {
        waitForScreen(OpenHikesTestTags.RECORD_BUTTON)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).performClick()
        waitForScreen(OpenHikesTestTags.RECORDING_SCREEN)
        composeRule.waitUntilMainLooperShows {
            recordingController.state.value.phase == RecordingPhase.WAITING_FOR_FIX
        }
        // Where the seeded forecast was checked, so its warnings stand here as well.
        val fix = LocationFix(
            latitude = 47.674,
            longitude = 13.019,
            timestampEpochMillis = clock.nowEpochMillis(),
            horizontalAccuracyMeters = 4.0,
            elevationMeters = 540.0,
            verticalAccuracyMeters = 3.0,
            speedMps = 1.4
        )
        composeRule.emitFixAndWaitUntilHandled(locationFeed, fix)
        waitForScreen(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).performClick()
        waitForScreen(OpenHikesTestTags.RECORDING_PLACE_ADD_OWN)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_PLACE_ADD_OWN).performClick()
        waitForScreen(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME).performTextReplacement("Old Spring")
        composeRule.waitUntilMainLooperShows {
            weatherRepository.badgeState.value.snapshot?.alerts is WeatherAlerts.Active
        }
    }

    private fun waitForScreen(tag: String) = composeRule.waitUntilExactlyOneExists(hasTestTag(tag), JOURNEY_WAIT_MILLIS)

    private fun launchIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java)
            .putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            .putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            .putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            .putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            .putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            .putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
            .putExtra(LaunchConfigReader.EXTRA_DISABLE_AUTO_RECOVERY, "true")
            .putExtra(LaunchConfigReader.EXTRA_WEATHER, WeatherLaunchScenarios.ALERTS)

    private companion object {
        const val HOUR_MILLIS = 3_600_000L
    }
}
