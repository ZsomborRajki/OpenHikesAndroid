package app.openhikes.releasetest

import android.app.Instrumentation
import android.net.ConnectivityManager
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice

/**
 * Takes the device out of signal for a journey, as a hiker in the mountains is: airplane mode, with
 * Wi-Fi and mobile data off too, until [close].
 *
 * The minified app keeps no test hooks, so nothing can point it at fake servers. Without a network
 * it runs its real no-signal path instead (the tile sources refuse to fetch, and MapLibre draws the
 * style's own background and the app's layers), so no journey depends on a server being up, and a
 * journey that fails names the app, never an outage. [start] fails at once when the device keeps a
 * network, rather than letting the journey reach the internet unnoticed.
 */
class NoSignal(instrumentation: Instrumentation) : AutoCloseable {
    private val device = UiDevice.getInstance(instrumentation)
    private val connectivity = instrumentation.targetContext.getSystemService(ConnectivityManager::class.java)

    fun start() {
        device.executeShellCommand("cmd connectivity airplane-mode enable")
        device.executeShellCommand("svc wifi disable")
        device.executeShellCommand("svc data disable")
        val offline = device.wait(Condition<UiDevice, Boolean> { connectivity.activeNetwork == null }, TIMEOUT_MILLIS)
        check(offline == true) {
            val network = connectivity.activeNetwork
            "The device kept a network with airplane mode on: ${connectivity.getNetworkCapabilities(network)}"
        }
    }

    override fun close() {
        device.executeShellCommand("cmd connectivity airplane-mode disable")
        device.executeShellCommand("svc wifi enable")
        device.executeShellCommand("svc data enable")
    }

    private companion object {
        const val TIMEOUT_MILLIS = 15_000L
    }
}
