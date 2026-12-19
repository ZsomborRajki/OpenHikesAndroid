package app.openhikes.releasetest

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/**
 * Drives the installed OpenHikes app from outside, through what is on screen, the way a hiker
 * does: no test hooks, no injected fakes, nothing but the app's own semantic tags (Compose
 * exposes them as resource ids, and [AppTestTags] holds the journeys' copies) and the platform's
 * shell.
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

    /**
     * Waits until the map is on screen and MapLibre has drawn the map style across its middle. With
     * no signal ([NoSignal]) and no downloaded country, that is the style's own background, so this
     * proves the renderer and the style survived R8 without asking any server for tiles.
     */
    fun awaitMap() {
        val mapArea = awaitTag(AppTestTags.TRAIL_MAP, LAUNCH_TIMEOUT_MILLIS).visibleBounds
        awaitTag(AppTestTags.RECORD_BUTTON)
        awaitMapBand("the map to draw its style", MapBands.homeMiddle(mapArea)) { colors ->
            colors.backgroundShare >= HOME_MIN_BACKGROUND_SHARE
        }
    }

    /** Taps Record and waits until the recording has [points] points of the walk in it. */
    fun recordUntil(points: Int) {
        tapTag(AppTestTags.RECORD_BUTTON)
        awaitTag(AppTestTags.RECORDING_SCREEN)
        await("$points recorded points", RECORDING_TIMEOUT_MILLIS) { recordedPoints() >= points }
    }

    /** Stops the recording and saves it as [title], leaving the hike's details on screen. */
    fun stopAndSave(title: String) {
        tapTag(AppTestTags.RECORDING_STOP_BUTTON)
        awaitTag(AppTestTags.RECORDING_STOP_DIALOG)
        awaitTag(AppTestTags.RECORDING_STOP_NAME_FIELD).text = title
        tapTag(AppTestTags.RECORDING_STOP_SAVE_BUTTON)
        awaitTag(AppTestTags.HIKE_DETAIL_SCREEN)
    }

    /**
     * Turns the phone on its side and back with the hike's details open. Android recreates the
     * activity each time, so the back stack's route keys are serialized and read back. On its side
     * the details dock in the side panel, and the map beside it must draw the hike over the style's
     * background: MapLibre drawing the app's own layers from the saved hike.
     */
    fun rotateWithHikeDetailsOpen() {
        device.setOrientationLeft()
        awaitTag(AppTestTags.HIKE_DETAIL_SCREEN)
        val panel = awaitTag(AppTestTags.MAP_SIDE_PANEL).visibleBounds
        val mapArea = awaitTag(AppTestTags.TRAIL_MAP).visibleBounds
        awaitMapBand("the map to draw the hike beside its details", MapBands.besidePanel(mapArea, panel)) { colors ->
            colors.background >= MIN_SAMPLES_DRAWN && colors.hikeLine >= MIN_SAMPLES_DRAWN
        }
        device.setOrientationNatural()
        awaitTag(AppTestTags.HIKE_DETAIL_SCREEN)
        device.unfreezeRotation()
    }

    /** Leaves the hike's details for the home sheet's My Hikes. */
    fun closeHikeDetails() {
        device.pressBack()
        awaitTag(AppTestTags.RECORD_BUTTON)
    }

    /** Raises the home sheet from its peek when it rests there, and waits until My Hikes lists [title]. */
    fun awaitHikeInMyHikes(title: String) {
        awaitTag(AppTestTags.HIKE_LIBRARY_TITLE)
        if (!device.hasObject(By.res(AppTestTags.HIKE_LIST))) tapTag(AppTestTags.SHEET_DRAG_HANDLE)
        awaitTag(AppTestTags.HIKE_LIST)
        awaitObject(By.text(title))
    }

    /** Picks [title] on the widget's setup screen, which then closes. */
    fun pinWidgetTo(title: String) {
        awaitTag(AppTestTags.WIDGET_CONFIG_SCREEN)
        awaitObject(By.text(title)).click()
        check(device.wait(Until.gone(By.res(AppTestTags.WIDGET_CONFIG_SCREEN)), STEP_TIMEOUT_MILLIS)) {
            "The widget's setup screen stayed open${crashLog.report()}"
        }
    }

    /** Waits until [condition] holds, checking it again each time UiAutomator polls. */
    fun await(what: String, timeoutMillis: Long = STEP_TIMEOUT_MILLIS, condition: () -> Boolean) {
        val met = device.wait(Condition<UiDevice, Boolean> { condition() }, timeoutMillis)
        check(met == true) { "Timed out waiting for $what${crashLog.report()}" }
    }

    /** Waits until what [band] of the map shows is [accepted], saying what it last showed if it never is. */
    private fun awaitMapBand(what: String, band: Rect, accepted: (BandColors) -> Boolean) {
        val background = AppMapLook.DEFAULT_STYLE_BACKGROUND_RGB
        val hikeLine = AppMapLook.HIKE_LINE_PALETTE_RGB
        var last: BandColors? = null
        val met = device.wait(
            Condition<UiDevice, Boolean> {
                val colors = ScreenColors.inBand(instrumentation.uiAutomation, band, background, hikeLine)
                last = colors
                accepted(colors)
            },
            LAUNCH_TIMEOUT_MILLIS
        )
        check(met == true) { "Timed out waiting for $what; the band $band last showed $last${crashLog.report()}" }
    }

    private fun recordedPoints(): Int = device.findObject(By.res(AppTestTags.RECORDING_POINT_COUNT))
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

        // Where the home map has nothing drawn over it, it shows only the style's background; a
        // quarter leaves room for the hiker's dot, a library line, or a tip card over the band.
        const val HOME_MIN_BACKGROUND_SHARE = 0.25f

        // A hike's line a few density-independent pixels wide, framed in the band, covers far more,
        // and the background shows round it.
        const val MIN_SAMPLES_DRAWN = 8
    }
}
