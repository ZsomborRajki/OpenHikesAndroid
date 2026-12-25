package app.openhikes.releasetest

import android.util.Log
import androidx.test.uiautomator.UiDevice
import java.io.ByteArrayOutputStream
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * Writes what was on screen when a journey failed (every window's view hierarchy, with test tags
 * as resource ids) to logcat, which the managed-device run keeps beside the test's results.
 */
class DumpScreenOnFailure(private val device: UiDevice) : TestWatcher() {
    override fun failed(e: Throwable, description: Description) {
        val hierarchy = ByteArrayOutputStream()
        runCatching { device.dumpWindowHierarchy(hierarchy) }
        Log.e(TAG, "Screen when ${description.methodName} failed:")
        hierarchy.toString(Charsets.UTF_8).chunked(LOGCAT_CHUNK).forEach { Log.e(TAG, it) }
    }

    private companion object {
        const val TAG = "ReleaseJourney"

        // Logcat cuts longer messages short.
        const val LOGCAT_CHUNK = 3_000
    }
}
