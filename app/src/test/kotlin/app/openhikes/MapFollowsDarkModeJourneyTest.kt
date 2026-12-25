package app.openhikes

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.location.HikeInterruption
import app.openhikes.core.location.InterruptedHike
import app.openhikes.core.location.InterruptedHikeNotifier
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which map each launch opens with as the phone goes in and out of dark mode. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port-night")
class MapFollowsDarkModeJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var interruptedHikeNotifier: InterruptedHikeNotifier

    private val application = ApplicationProvider.getApplicationContext<Application>()

    private val drawnStyleId: String?
        get() = (trailMapRenderer as FakeTrailMapRenderer).lastOverlayState.value?.mapStyleId

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun terrainDarkPickedInDarkModeTurnsLightWithThePhoneAtTheNextLaunch() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            composeRule.waitUntilMainLooperShows { drawnStyleId == MapStyleId.OPENHIKES_DARK }

            pickMap(MapStyleId.OPENHIKES_TERRAIN_DARK)

            // The phone turns light with the app open: the map under the hiker stays.
            RuntimeEnvironment.setQualifiers("+notnight")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitForIdle()
            assertThat(drawnStyleId).isEqualTo(MapStyleId.OPENHIKES_TERRAIN_DARK)

            // The app's icon, tapped while Android still keeps its screen, is a launch.
            scenario.onActivity { activity -> activity.deliverNewIntent(launcherIntent()) }
            composeRule.waitUntilMainLooperShows { drawnStyleId == MapStyleId.OPENHIKES_TERRAIN }
        }

        RuntimeEnvironment.setQualifiers("+night")
        ActivityScenario.launch<MainActivity>(launcherIntent()).use {
            composeRule.waitUntilMainLooperShows { drawnStyleId == MapStyleId.OPENHIKES_TERRAIN_DARK }
        }
    }

    @Test
    fun aLightMapPickedInDarkModeIsStillTheMapAtTheNextLaunch() {
        ActivityScenario.launch<MainActivity>(launcherIntent()).use {
            composeRule.waitUntilMainLooperShows { drawnStyleId == MapStyleId.OPENHIKES_DARK }
            pickMap(MapStyleId.OPENHIKES)
        }

        ActivityScenario.launch<MainActivity>(launcherIntent()).use {
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES)) and isSelected(),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilMainLooperShows { drawnStyleId == MapStyleId.OPENHIKES }
        }
    }

    @Test
    fun aNotificationTappedOverTheOpenAppLeavesTheMapAsItIs() {
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        interruptedHikeNotifier.tell(InterruptedHike(HikeInterruption.NOT_WRITTEN))
        val notification = shadowOf(application.getSystemService(NotificationManager::class.java))
            .allNotifications.single { it.contentIntent != null }

        ActivityScenario.launch<MainActivity>(launcherIntent()).use { scenario ->
            composeRule.waitUntilMainLooperShows { drawnStyleId == MapStyleId.OPENHIKES_DARK }
            RuntimeEnvironment.setQualifiers("+notnight")
            scenario.recreate()

            scenario.deliverNewIntentKeepingLaunchIntent(shadowOf(notification.contentIntent).savedIntent)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.RECORDING_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitForIdle()
            assertThat(drawnStyleId).isEqualTo(MapStyleId.OPENHIKES_DARK)
        }
    }

    private fun pickMap(styleId: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(styleId)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(styleId)).performClick()
        composeRule.waitUntilMainLooperShows { drawnStyleId == styleId }
    }

    /** The launcher's own intent, which a tap on the app's icon sends each time. */
    private fun launcherIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        }
    }
}
