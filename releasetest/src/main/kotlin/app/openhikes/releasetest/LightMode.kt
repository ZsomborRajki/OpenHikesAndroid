package app.openhikes.releasetest

import android.app.Instrumentation
import androidx.test.uiautomator.UiDevice

/**
 * Holds the device in light mode for a journey, until [close] gives it back the mode it had.
 *
 * The app opens the dark map on a phone in dark mode, and the journeys know the map by the light
 * one's colors ([AppMapLook]).
 */
class LightMode(instrumentation: Instrumentation) : AutoCloseable {
    private val device = UiDevice.getInstance(instrumentation)
    private var modeBefore: String? = null

    fun start() {
        val mode = nightMode()
        if (mode == LIGHT) return
        modeBefore = mode
        device.executeShellCommand("$COMMAND $LIGHT")
        check(nightMode() == LIGHT) { "The device stayed in night mode \"$mode\"" }
    }

    override fun close() {
        modeBefore?.let { mode -> device.executeShellCommand("$COMMAND $mode") }
        modeBefore = null
    }

    /** `no`, `yes`, `auto` or a custom schedule's name: what the command prints, and takes back. */
    private fun nightMode(): String = device.executeShellCommand(COMMAND).substringAfter(':').trim()

    private companion object {
        const val COMMAND = "cmd uimode night"
        const val LIGHT = "no"
    }
}
