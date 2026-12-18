package app.openhikes.releasetest

import android.app.Instrumentation
import android.content.Intent
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import app.openhikes.core.ui.testing.OpenHikesTestTags

/**
 * Drives the installed OpenHikes app from outside, through what is on screen, the way a hiker
 * does: no test hooks, no injected fakes, nothing but the app's own semantic tags (Compose
 * exposes them as resource ids) and the platform's shell.
 *
 * Steps are shared by every journey in this module, so each takes the app as it is between
 * them: on the map, the recording screen, or a hike's details. A step that times out says what
 * it waited for and, when the app crashed on the way, the crash.
 */
class OpenHikesDevice(private val instrumentation: Instrumentation, val packageName: String) {
    val device: UiDevice = UiDevice.getInstance(instrumentation)
    val crashLog = AppCrashLog(device, packageName)

    /** Opens the app from its launcher icon, cold when its process is not running. */
    fun launch() {
        val context = instrumentation.targetContext
        val intent = checkNotNull(context.packageManager.getLaunchIntentForPackage(packageName)) {
            "$packageName has no launcher activity"
        }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    /** Ends the app's process, as Android does to an app in the background. */
    fun stopApp() {
        device.executeShellCommand("am force-stop $packageName")
        check(device.wait(Until.gone(By.pkg(packageName)), STEP_TIMEOUT_MILLIS)) {
            "$packageName is still on screen"
        }
    }

    /** Waits until the map is on screen and has drawn its tiles, not just a flat background. */
    fun awaitMap() {
        val mapArea = awaitTag(OpenHikesTestTags.TRAIL_MAP, LAUNCH_TIMEOUT_MILLIS).visibleBounds
        awaitTag(OpenHikesTestTags.RECORD_BUTTON)
        await("the map to draw its tiles", LAUNCH_TIMEOUT_MILLIS) {
            ScreenColors.inMiddleBand(instrumentation.uiAutomation, mapArea) >= DRAWN_MAP_MIN_COLORS
        }
    }

    /** Taps Record and waits until the recording has [points] points of the walk in it. */
    fun recordUntil(points: Int) {
        tapTag(OpenHikesTestTags.RECORD_BUTTON)
        awaitTag(OpenHikesTestTags.RECORDING_SCREEN)
        await("$points recorded points", RECORDING_TIMEOUT_MILLIS) { recordedPoints() >= points }
    }

    /** Stops the recording and saves it as [title], leaving the hike's details on screen. */
    fun stopAndSave(title: String) {
        tapTag(OpenHikesTestTags.RECORDING_STOP_BUTTON)
        awaitTag(OpenHikesTestTags.RECORDING_STOP_DIALOG)
        awaitTag(OpenHikesTestTags.RECORDING_STOP_NAME_FIELD).text = title
        tapTag(OpenHikesTestTags.RECORDING_STOP_SAVE_BUTTON)
        awaitTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
    }

    /**
     * Turns the phone on its side and back with the hike's details open. Android recreates the
     * activity each time, so the back stack's route keys are serialized and read back.
     */
    fun rotateWithHikeDetailsOpen() {
        device.setOrientationLeft()
        awaitTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        device.setOrientationNatural()
        awaitTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
        device.unfreezeRotation()
    }

    /** Leaves the hike's details for the home sheet's My Hikes. */
    fun closeHikeDetails() {
        device.pressBack()
        awaitTag(OpenHikesTestTags.RECORD_BUTTON)
    }

    /** Raises the home sheet from its peek when it rests there, and waits until My Hikes lists [title]. */
    fun awaitHikeInMyHikes(title: String) {
        awaitTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE)
        if (!device.hasObject(By.res(OpenHikesTestTags.HIKE_LIST))) tapTag(OpenHikesTestTags.SHEET_DRAG_HANDLE)
        awaitTag(OpenHikesTestTags.HIKE_LIST)
        awaitObject(By.text(title))
    }

    /** Picks [title] on the widget's setup screen, which then closes. */
    fun pinWidgetTo(title: String) {
        awaitTag(OpenHikesTestTags.WIDGET_CONFIG_SCREEN)
        awaitObject(By.text(title)).click()
        check(device.wait(Until.gone(By.res(OpenHikesTestTags.WIDGET_CONFIG_SCREEN)), STEP_TIMEOUT_MILLIS)) {
            "The widget's setup screen stayed open${crashLog.report()}"
        }
    }

    /** Waits until [condition] holds, checking it again each time UiAutomator polls. */
    fun await(what: String, timeoutMillis: Long = STEP_TIMEOUT_MILLIS, condition: () -> Boolean) {
        val met = device.wait(Condition<UiDevice, Boolean> { condition() }, timeoutMillis)
        check(met == true) { "Timed out waiting for $what${crashLog.report()}" }
    }

    private fun recordedPoints(): Int = device.findObject(By.res(OpenHikesTestTags.RECORDING_POINT_COUNT))
        ?.text
        ?.filter(Char::isDigit)
        ?.toIntOrNull()
        ?: 0

    private fun tapTag(testTag: String) {
        awaitTag(testTag).click()
    }

    private fun awaitTag(testTag: String, timeoutMillis: Long = STEP_TIMEOUT_MILLIS): UiObject2 =
        awaitObject(By.res(testTag), timeoutMillis)

    private fun awaitObject(selector: BySelector, timeoutMillis: Long = STEP_TIMEOUT_MILLIS): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector), timeoutMillis)) {
            "Timed out waiting for $selector${crashLog.report()}"
        }

    private companion object {
        // A cold start on a hosted CI emulator, drawing MapLibre through software Vulkan, takes
        // several seconds; each wait still ends as soon as its condition holds.
        const val LAUNCH_TIMEOUT_MILLIS = 30_000L
        const val STEP_TIMEOUT_MILLIS = 15_000L
        const val RECORDING_TIMEOUT_MILLIS = 60_000L

        // A map with no tiles is one flat color; the Thumsee area's tiles showed about 400 on the
        // managed Pixel 8, within five seconds of launch.
        const val DRAWN_MAP_MIN_COLORS = 100
    }
}
