package app.openhikes

import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.LocationsKeptOnPhone
import app.openhikes.core.testing.TestClock
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * With *Background Trail Tracking* on, a location may leave the phone only once OpenHikes is on
 * screen, and the activity is what says when that is.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class BackgroundCheckLocationJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var locationsKeptOnPhone: LocationsKeptOnPhone

    @Inject
    lateinit var userSettingsRepository: UserSettingsRepository

    @Inject
    lateinit var clock: TestClock

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun aLocationIsFreeOnlyWhenMeasuredWhileTheAppIsOnScreen() = runTest {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            userSettingsRepository.setBackgroundTrailTrackingEnabled(true)
            val whileOpen = locationNow()
            // Until the switch is read everything is held back, so the old location being held is no
            // proof that it was: the current one being free as well is.
            composeRule.waitUntilMainLooperShows(JOURNEY_WAIT_MILLIS) {
                locationsKeptOnPhone.keeps(locationAt(elapsedRealtimeMillis = 0L)) &&
                    !locationsKeptOnPhone.keeps(whileOpen)
            }

            // A rotation or a new theme is no new visit.
            clock.advanceBy(Duration.ofSeconds(5))
            scenario.recreate()
            assertThat(locationsKeptOnPhone.keeps(whileOpen)).isFalse()

            scenario.moveToState(Lifecycle.State.CREATED)
            clock.advanceBy(Duration.ofMinutes(20))
            val whileClosed = locationNow()
            assertThat(locationsKeptOnPhone.keeps(whileClosed)).isTrue()

            clock.advanceBy(Duration.ofSeconds(5))
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertThat(locationsKeptOnPhone.keeps(whileClosed)).isTrue()
            assertThat(locationsKeptOnPhone.keeps(locationNow())).isFalse()
        }
    }

    private fun locationNow(): Location = locationAt(clock.monotonicMillis())

    private fun locationAt(elapsedRealtimeMillis: Long): Location = Location(LocationManager.FUSED_PROVIDER).apply {
        elapsedRealtimeNanos = Duration.ofMillis(elapsedRealtimeMillis).toNanos()
    }

    private fun launchIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        }
    }
}
