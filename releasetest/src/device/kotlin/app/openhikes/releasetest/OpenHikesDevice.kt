package app.openhikes.releasetest

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.waitForStable

/**
 * Drives the installed OpenHikes app from outside, through what is on screen, the way a hiker
 * does: no test hooks, no injected fakes, nothing but the app's own semantic tags (Compose
 * exposes them as resource ids, and [AppTestTags] holds the journeys' copies) and the platform's
 * shell.
 *
 * Steps are shared by every journey in this module and by `:baselineprofile`, which records and
 * measures the app's Baseline Profile with them, so each takes the app as it is between
 * them: on the map, the recording screen, or a hike's details. A step that times out says what
 * it waited for and, when the app crashed on the way, the crash. Every wait first deals with an
 * error dialog of Android's over the screen ([ErrorDialogs]): another app's is dismissed, and the
 * app's own fails the step.
 */
// One public function for each step a journey takes, and the few waits they share.
@Suppress("TooManyFunctions")
class OpenHikesDevice(
    private val instrumentation: Instrumentation,
    val packageName: String,
    private val moreNotes: () -> String = { "" }
) {
    val device: UiDevice = UiDevice.getInstance(instrumentation)
    val crashLog = AppCrashLog(device, packageName)
    val errorDialogs = ErrorDialogs(device, packageName, crashLog) {
        val packageManager = instrumentation.targetContext.packageManager
        packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString()
    }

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
        check(errorDialogs.waitFor(STEP_TIMEOUT_MILLIS) { !device.hasObject(By.pkg(packageName)) }) {
            "$packageName is still on screen$failureNotes"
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

    /**
     * Waits until the map draws land across its middle: the default style's `earth` layer, which
     * only a basemap tile from the server carries. With the closed network ([ClosedNetwork]) that
     * proves the app decoded the served manifest, asked for a tile of the archive it names through
     * its own HTTP client, and handed the tile to MapLibre, all in the minified build.
     */
    fun awaitServedLand() {
        val band = MapBands.homeMiddle(awaitTag(AppTestTags.TRAIL_MAP, LAUNCH_TIMEOUT_MILLIS).visibleBounds)
        var last = 0f
        val drawn = errorDialogs.waitFor(LAUNCH_TIMEOUT_MILLIS) {
            last = ScreenColors.shareOf(instrumentation.uiAutomation, band, AppMapLook.DEFAULT_STYLE_LAND_RGB)
            last >= HOME_MIN_LAND_SHARE
        }
        check(drawn) {
            "Timed out waiting for the map to draw the served tile's land; the band $band last showed it " +
                "on ${(last * PERCENT).toInt()}% of its samples$failureNotes"
        }
    }

    /** Waits until the weather chip shows one of [readings], the served forecast's temperature. */
    fun awaitWeatherReading(readings: Set<String>) {
        var last: String? = null
        val shown = errorDialogs.waitFor(LAUNCH_TIMEOUT_MILLIS) {
            // The chip can be redrawn between finding it and reading it; the next poll reads it again.
            val said = runCatching {
                device.findObject(By.res(AppTestTags.WEATHER_CHIP))?.let { chip ->
                    listOfNotNull(chip.text, chip.contentDescription) + chip.children.mapNotNull(UiObject2::getText)
                }
            }.getOrNull()
            last = said?.joinToString(" / ") ?: last
            said.orEmpty().any { text -> readings.any(text::contains) }
        }
        check(shown) {
            "Timed out waiting for the weather chip to read ${readings.joinToString(" or ")}; " +
                (last?.let { "it last read \"$it\"" } ?: "it never showed") + failureNotes
        }
    }

    /** Taps Record and waits until the recording has [points] points of the walk in it. */
    fun recordUntil(points: Int) {
        tapTag(AppTestTags.RECORD_BUTTON)
        awaitTag(AppTestTags.RECORDING_SCREEN)
        awaitTag(AppTestTags.RECORDING_PAUSE_BUTTON)
        await("$points recorded points", RECORDING_TIMEOUT_MILLIS) { recordedPoints() >= points }
    }

    /** Sends the app to the background via Home and waits until it leaves the foreground. */
    fun backgroundApp() {
        device.pressHome()
        await("the app to move to the background") { !device.hasObject(By.pkg(packageName)) }
    }

    /**
     * Checks that the recording foreground service holds an active ongoing notification appropriate
     * for [apiLevel]: ordinary ongoing without promotion on API 35, and ongoing without requiring
     * Android to grant promotion on API 36+.
     */
    fun awaitRecordingNotification(apiLevel: Int) {
        var lastReason = "not checked"
        val valid = errorDialogs.waitFor(STEP_TIMEOUT_MILLIS) {
            val dump = device.executeShellCommand("dumpsys notification --noredact")
            when (
                val verdict = OngoingNotificationDecision.check(
                    dumpsysOutput = dump,
                    packageName = packageName,
                    notificationId = AppRecordingNotification.NOTIFICATION_ID,
                    channelId = AppRecordingNotification.CHANNEL_ID,
                    apiLevel = apiLevel
                )
            ) {
                OngoingNotificationVerdict.Valid -> true
                is OngoingNotificationVerdict.Invalid -> {
                    lastReason = verdict.reason
                    false
                }
            }
        }
        check(valid) {
            "Timed out waiting for a valid recording notification on API $apiLevel: $lastReason$failureNotes"
        }
    }

    /** Brings the backgrounded recording task back to the foreground without clearing it. */
    fun returnToRecordingFromBackground() {
        val context = instrumentation.targetContext
        val intent = checkNotNull(context.packageManager.getLaunchIntentForPackage(packageName)) {
            "$packageName has no launcher activity"
        }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        awaitTag(AppTestTags.RECORDING_SCREEN)
        awaitTag(AppTestTags.RECORDING_PAUSE_BUTTON)
    }

    /**
     * Pauses the active recording, verifies the paused controls appear, resumes it, and waits until
     * at least one new GPS point is recorded after resuming.
     */
    fun pauseAndResumeRecording() {
        tapTag(AppTestTags.RECORDING_PAUSE_BUTTON)
        awaitTag(AppTestTags.RECORDING_RESUME_BUTTON)
        awaitTag(AppTestTags.RECORDING_DISCARD_BUTTON)
        await("Pause button to disappear while paused") {
            !device.hasObject(By.res(AppTestTags.RECORDING_PAUSE_BUTTON))
        }
        // Sampled once Pause shows, so a fix that landed before the pause cannot pass for one after Resume.
        val pointsWhilePaused = recordedPoints()
        tapTag(AppTestTags.RECORDING_RESUME_BUTTON)
        awaitTag(AppTestTags.RECORDING_PAUSE_BUTTON)
        await("recording to collect a point after resuming", RECORDING_TIMEOUT_MILLIS) {
            recordedPoints() > pointsWhilePaused
        }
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

    /**
     * Leaves the hike's details with Back and checks it lands on the home sheet's My Hikes, with the
     * Record button that only the home map has.
     */
    fun closeHikeDetails() {
        device.pressBack()
        await("Back to close the hike's details") { !device.hasObject(By.res(AppTestTags.HIKE_DETAIL_SCREEN)) }
        awaitTag(AppTestTags.HIKE_LIBRARY_TITLE)
        awaitTag(AppTestTags.RECORD_BUTTON)
    }

    /** Raises the home sheet from its peek when it rests there, and waits until My Hikes lists [title]. */
    fun awaitHikeInMyHikes(title: String) {
        awaitTag(AppTestTags.HIKE_LIBRARY_TITLE)
        // The title can return before the rows load. Tapping the handle at half height would
        // expand the sheet and cover Record when we come back from the hike.
        if (!device.hasObject(By.res(AppTestTags.HIKE_LIST)) && !device.hasObject(By.res(AppTestTags.MAP_SIDE_PANEL))) {
            val settled = awaitTag(AppTestTags.SHEET_DRAG_HANDLE)
                .waitForStable(STEP_TIMEOUT_MILLIS, requireStableScreenshot = false)
            check(!settled.isTimeout) { "The home sheet did not settle$failureNotes" }
            val handle = awaitTag(AppTestTags.SHEET_DRAG_HANDLE)
            if (handle.visibleCenter.y > device.displayHeight * PEEK_HANDLE_FRACTION) handle.click()
        }
        awaitTag(AppTestTags.HIKE_LIST)
        awaitObject(By.text(title))
    }

    /** Drags the home sheet by its handle to the top of the screen, and waits until it rests there. */
    fun dragSheetUp() {
        val handle = awaitTag(AppTestTags.SHEET_DRAG_HANDLE)
        handle.drag(Point(handle.visibleCenter.x, 0), SHEET_DRAG_PIXELS_PER_SECOND)
        val settled = awaitTag(AppTestTags.SHEET_DRAG_HANDLE)
            .waitForStable(STEP_TIMEOUT_MILLIS, requireStableScreenshot = false)
        check(!settled.isTimeout) { "The home sheet did not settle after the drag$failureNotes" }
        await("the home sheet to rest at the top") {
            awaitTag(AppTestTags.SHEET_DRAG_HANDLE).visibleCenter.y < device.displayHeight / 2
        }
    }

    /** Taps the raised home sheet's handle, which lowers it to its peek and brings the map's controls back. */
    fun lowerSheet() {
        tapTag(AppTestTags.SHEET_DRAG_HANDLE)
        awaitTag(AppTestTags.RECORD_BUTTON)
    }

    /** Opens [title] from My Hikes and verifies its details screen loads with that title. */
    fun openHikeFromMyHikes(title: String) {
        awaitHikeInMyHikes(title)
        val row = By.clickable(true).hasAncestor(By.res(AppTestTags.HIKE_LIST)).hasDescendant(By.text(title))
        // The title can appear while the sheet is still settling and intercepting touches.
        val result = awaitObject(row).waitForStable(STEP_TIMEOUT_MILLIS, requireStableScreenshot = false)
        check(!result.isTimeout) { "The My Hikes row for $title did not settle$failureNotes" }
        awaitObject(row).click()
        awaitTag(AppTestTags.HIKE_DETAIL_SCREEN)
        await("hike detail title to show $title") {
            device.findObject(By.res(AppTestTags.HIKE_DETAIL_TITLE))?.text?.contains(title) == true
        }
    }

    /** Picks [title] on the widget's setup screen, which then closes. */
    fun pinWidgetTo(title: String) {
        awaitTag(AppTestTags.WIDGET_CONFIG_SCREEN)
        awaitObject(By.text(title)).click()
        val closed = errorDialogs.waitFor(STEP_TIMEOUT_MILLIS) {
            !device.hasObject(By.res(AppTestTags.WIDGET_CONFIG_SCREEN))
        }
        check(closed) { "The widget's setup screen stayed open$failureNotes" }
    }

    /** Waits until [condition] holds, checking it again each time UiAutomator polls. */
    fun await(what: String, timeoutMillis: Long = STEP_TIMEOUT_MILLIS, condition: () -> Boolean) {
        check(errorDialogs.waitFor(timeoutMillis, condition)) { "Timed out waiting for $what$failureNotes" }
    }

    /** Waits until what [band] of the map shows is [accepted], saying what it last showed if it never is. */
    private fun awaitMapBand(what: String, band: Rect, accepted: (BandColors) -> Boolean) {
        var last: BandColors? = null
        val met = errorDialogs.waitFor(LAUNCH_TIMEOUT_MILLIS) {
            val colors = ScreenColors.inBand(instrumentation.uiAutomation, band)
            last = colors
            accepted(colors)
        }
        check(met) { "Timed out waiting for $what; the band $band last showed $last$failureNotes" }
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
        checkNotNull(errorDialogs.waitFor(timeoutMillis) { device.findObject(selector) }) {
            "Timed out waiting for $selector$failureNotes"
        }

    /**
     * What a failed step adds to its message: the app's crash, the dialogs dismissed on the way,
     * and what the journey passed in [moreNotes] (the closed network's log).
     */
    private val failureNotes: String
        get() = crashLog.report() + errorDialogs.report() + moreNotes()

    private companion object {
        // A cold start on a hosted CI emulator, drawing MapLibre through software Vulkan, takes
        // several seconds; each wait still ends as soon as its condition holds.
        const val LAUNCH_TIMEOUT_MILLIS = 30_000L
        const val STEP_TIMEOUT_MILLIS = 15_000L
        const val RECORDING_TIMEOUT_MILLIS = 60_000L

        // Where the home map has nothing drawn over it, it shows only the style's background; a
        // quarter leaves room for the hiker's dot, a library line, or a tip card over the band.
        const val HOME_MIN_BACKGROUND_SHARE = 0.25f

        // A served tile covers the whole band with land; a quarter leaves the same room as above.
        const val HOME_MIN_LAND_SHARE = 0.25f
        const val PERCENT = 100

        // Only the peek puts the settled handle in the bottom quarter of the managed phones.
        const val PEEK_HANDLE_FRACTION = 0.75f

        // From the peek to the top of a phone in well under a second, an unhurried drag.
        const val SHEET_DRAG_PIXELS_PER_SECOND = 3_000

        // A hike's line a few density-independent pixels wide, framed in the band, covers far more,
        // and the background shows round it.
        const val MIN_SAMPLES_DRAWN = 8
    }
}
