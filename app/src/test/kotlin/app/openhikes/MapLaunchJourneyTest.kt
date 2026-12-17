package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapLaunchCamera
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import app.openhikes.testing.JourneyApplication_Application
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The map opens on the hiker when location access was already granted, instead of on the same
 * default spot every launch.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class MapLaunchJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var locationFeed: LocationFeed

    private val renderer: FakeTrailMapRenderer
        get() = trailMapRenderer as FakeTrailMapRenderer

    private val fakeLocationFeed: FakeLocationFeed
        get() = locationFeed as FakeLocationFeed

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun theMapOpensOnTheHikerWhenTheirPositionIsAlreadyKnown() {
        fakeLocationFeed.lastKnownCoordinateOverride = KOENIGSSEE

        ActivityScenario.launch<MainActivity>(locationIntent()).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_MAP), WAIT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
                renderer.lastCameraState.value.center == KOENIGSSEE
            }
            assertThat(renderer.lastCameraState.value.zoom).isEqualTo(MapLaunchCamera.HIKER_ZOOM)
            assertThat(renderer.handledCommands.value).isEmpty()
        }
    }

    @Test
    fun aFixFoundJustAfterLaunchGlidesTheMapToTheHikerOnce() {
        fakeLocationFeed.lastKnownCoordinateOverride = null
        fakeLocationFeed.currentCoordinateProvider = { KOENIGSSEE }

        ActivityScenario.launch<MainActivity>(locationIntent()).use { _ ->
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
                renderer.handledCommands.value.any { it is MapCameraCommand.MoveTo && it.center == KOENIGSSEE }
            }
            assertThat(renderer.lastCameraState.value.center).isEqualTo(KOENIGSSEE)
            assertThat(renderer.lastCameraState.value.zoom).isEqualTo(MapLaunchCamera.HIKER_ZOOM)
            assertThat(fakeLocationFeed.currentCoordinateRequestCount).isEqualTo(1)
        }
    }

    private fun locationIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_ENABLE_LOCATION, "true")
        }
    }

    private companion object {
        val KOENIGSSEE = GeoCoordinate(latitude = 47.5547, longitude = 12.9772)
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
