package app.openhikes.releasetest

import android.os.Build
import android.util.Log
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
 * walked through what a first hike touches: the map, offline redraw, a recording moved to the
 * background (with its ongoing foreground-service notification verified for the device's API
 * level), paused and resumed, stopped and saved, the hike's details turned on their side and back,
 * My Hikes, reopening the saved route after the process is gone, and a Home Screen widget pinned
 * to the hike.
 *
 * What R8 can break shows up only at run time (Proto DataStore, serialized route keys and codecs,
 * Hilt, Room, Glance, WorkManager, MapLibre), and only in this build, so the journey drives the
 * installed app from its own process with the real GPS replaced by a walking test provider. Any
 * crash the app logs on the way fails the journey, even one the next screen hides.
 *
 * The device has no signal throughout ([NoSignal]), so the journey reads no server: the map it
 * checks is the style's own background and the hike's line, both drawn from what the build
 * carries. The app has no clock seam, and must not gain one, so the walk runs on the device's
 * real clock, one fix a second; nothing the journey checks depends on the time.
 */
@RunWith(AndroidJUnit4::class)
class MinifiedReleaseJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = OpenHikesDevice(instrumentation, packageName = APP_PACKAGE)
    private val gps = WalkingGps(instrumentation.targetContext)
    private val noSignal = NoSignal(instrumentation)
    private val lightMode = LightMode(instrumentation)

    @get:Rule
    val dumpScreenOnFailure = DumpScreenOnFailure(app.device)

    @Before
    fun setUp() {
        val grants = DeviceGrants(instrumentation)
        grants.allowTestPackageToMockLocationAndBindWidgets()
        grants.grantRuntimePermissions(APP_PACKAGE)
        lightMode.start()
        noSignal.start()
        app.crashLog.clear()
        gps.start()
    }

    @After
    fun tearDown() {
        // The phone gets its mode and its radios back even when GPS fails to let go.
        lightMode.use {
            noSignal.use { gps.close() }
        }
    }

    @Test
    fun recordsAHikeKeepsItThroughARelaunchAndShowsItOnAWidget() {
        Log.i(
            LOG_TAG,
            "Starting offline minified release journey on API ${Build.VERSION.SDK_INT} " +
                "(Android ${Build.VERSION.RELEASE}, ABIs=${Build.SUPPORTED_ABIS.joinToString()})"
        )
        app.launch()
        app.awaitMap()

        app.recordUntil(points = RECORDED_POINTS)
        app.backgroundApp()
        app.awaitRecordingNotification(apiLevel = Build.VERSION.SDK_INT)
        app.returnToRecordingFromBackground()
        app.pauseAndResumeRecording()
        app.stopAndSave(HIKE_TITLE)
        app.rotateWithHikeDetailsOpen()
        app.closeHikeDetails()
        app.awaitHikeInMyHikes(HIKE_TITLE)

        app.stopApp()
        app.launch()
        app.awaitMap()
        app.openHikeFromMyHikes(HIKE_TITLE)
        app.rotateWithHikeDetailsOpen()
        app.closeHikeDetails()

        HostedAppWidget.place(instrumentation, APP_PACKAGE, TRAIL_WIDGET_RECEIVER).use { widget ->
            widget.startSetup(instrumentation.targetContext)
            app.pinWidgetTo(HIKE_TITLE)
            app.await("the widget to show $HIKE_TITLE") {
                widget.shownText().any { HIKE_TITLE in it }
            }
        }

        assertWithMessage("The app's crash log${app.errorDialogs.report()}").that(app.crashLog.lines()).isEmpty()
    }

    private companion object {
        const val APP_PACKAGE = "app.openhikes"
        const val HIKE_TITLE = "Minified build walk"
        const val RECORDED_POINTS = 3
        const val LOG_TAG = "ReleaseJourney"

        // The trail widget, which follows a picked hike; the app has other widgets beside it.
        const val TRAIL_WIDGET_RECEIVER = "app.openhikes.widget.TrailGlanceWidgetReceiver"
    }
}
