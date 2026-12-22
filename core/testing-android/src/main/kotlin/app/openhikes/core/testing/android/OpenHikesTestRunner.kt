package app.openhikes.core.testing.android

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.util.Log
import androidx.test.runner.AndroidJUnitRunner
import dagger.hilt.android.testing.HiltTestApplication

/**
 * Custom instrumentation runner booting [HiltTestApplication] for Android tests.
 *
 * It also drops a broadcast that comes while no test has Hilt's component. Android starts the
 * receivers in the app's manifest in the test's process as in any other, and its own broadcasts keep
 * no order with the test: the emulator's `BOOT_COMPLETED` came just before the first test's
 * `HiltAndroidRule` ran, the receiver asked for a component that was not there yet, and the
 * exception ended the process and with it the test. The app has no such moment, since its
 * application makes the component itself.
 *
 * Switching those receivers off would not do. The broadcast can wait in the main thread's queue
 * before any code of the runner runs, and the setting outlives the process and the cleared data, so
 * a test that wants the receiver would not get it.
 */
class OpenHikesTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader?, name: String?, context: Context?): Application =
        super.newApplication(cl, HiltTestApplication::class.java.name, context)

    /**
     * Answers `true`, "as if the exception didn't happen", for a receiver that found no component,
     * and for nothing else. Android has told the sender by then that the broadcast is done, and
     * would do so again, and fail at that, if the receiver still held it: [BroadcastReceiver.goAsync]
     * takes it away. A service in the same place still ends the process: Android would wait for it
     * until it reported the app as not responding.
     */
    override fun onException(obj: Any?, e: Throwable): Boolean {
        if (obj is BroadcastReceiver && e.isFromAskingForTheComponent()) {
            Log.w(TAG, "Dropped a broadcast to ${obj.javaClass.name}: no test has Hilt's component now.", e)
            obj.goAsync()
            return true
        }
        return super.onException(obj, e)
    }

    private companion object {
        const val TAG = "OpenHikesTestRunner"
    }
}

/**
 * Whether [HiltTestApplication.generatedComponent] threw this. It only hands out the component, so
 * it throws when there is none and never for a fault in what the component provides. Looking whether
 * there is one now would not tell: the test's thread may have made it since.
 */
private fun Throwable.isFromAskingForTheComponent(): Boolean = stackTrace.any { frame ->
    frame.className == HiltTestApplication::class.java.name &&
        frame.methodName == HiltTestApplication::generatedComponent.name
}
