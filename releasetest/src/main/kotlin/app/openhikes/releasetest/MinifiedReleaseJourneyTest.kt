package app.openhikes.releasetest

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The release build as testers install it, after R8 and resource shrinking, launched once and
 * walked through what a first hike touches: the map, a short recording, the hike's details turned
 * on their side and back, My Hikes, the library after the process is gone, and a Home Screen
 * widget pinned to the hike.
 *
 * What R8 can break shows up only at run time (Proto DataStore, serialized route keys and codecs,
 * Hilt, Room, Glance, WorkManager, MapLibre), and only in this build, so the journey drives the
 * installed app from its own process with the real GPS replaced by a walking test provider. Any
 * crash the app logs on the way fails the journey, even one the next screen hides.
 */
@RunWith(AndroidJUnit4::class)
class MinifiedReleaseJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = OpenHikesDevice(instrumentation, packageName = APP_PACKAGE)
    private val gps = WalkingGps(instrumentation.targetContext)

    @get:Rule
    val dumpScreenOnFailure = DumpScreenOnFailure(app.device)

    @Before
    fun setUp() {
        val grants = DeviceGrants(instrumentation)
        grants.allowTestPackageToMockLocationAndBindWidgets()
        grants.grantRuntimePermissions(APP_PACKAGE)
        app.crashLog.clear()
        gps.start()
    }

    @After
    fun tearDown() {
        gps.close()
    }

    @Test
    fun recordsAHikeKeepsItThroughARelaunchAndShowsItOnAWidget() {
        app.launch()
        app.awaitMap()

        app.recordUntil(points = RECORDED_POINTS)
        app.stopAndSave(HIKE_TITLE)
        app.rotateWithHikeDetailsOpen()
        app.closeHikeDetails()
        app.awaitHikeInMyHikes(HIKE_TITLE)

        app.stopApp()
        app.launch()
        app.awaitMap()
        app.awaitHikeInMyHikes(HIKE_TITLE)

        HostedAppWidget.place(instrumentation, APP_PACKAGE).use { widget ->
            widget.startSetup(instrumentation.targetContext)
            app.pinWidgetTo(HIKE_TITLE)
            app.await("the widget to show $HIKE_TITLE") {
                widget.shownText().any { HIKE_TITLE in it }
            }
        }

        assertWithMessage("The app's crash log").that(app.crashLog.lines()).isEmpty()
    }

    private companion object {
        const val APP_PACKAGE = "app.openhikes"
        const val HIKE_TITLE = "Minified build walk"
        const val RECORDED_POINTS = 3
    }
}
