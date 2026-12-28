package app.openhikes.releasetest

import android.app.Instrumentation
import android.net.ConnectivityManager
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice

/**
 * Takes the device out of signal for a journey, as a hiker in the mountains is: airplane mode, with
 * Wi-Fi off and location on, until [close].
 *
 * The minified app keeps no test hooks, so nothing can point it at fake servers. Without a network
 * it runs its real no-signal path instead (the tile sources refuse to fetch, and MapLibre draws the
 * style's own background and the app's layers), so no journey depends on a server being up, and a
 * journey that fails names the app, never an outage. [start] fails at once when the device keeps a
 * network, rather than letting the journey reach the internet unnoticed. A journey that checks the
 * app's requests gives it a network of its own on top, which leads only into the test process
 * ([ClosedNetwork]).
 */
class NoSignal(instrumentation: Instrumentation) : AutoCloseable {
    private val device = UiDevice.getInstance(instrumentation)
    private val settings = JourneySettings(
        shell = { device.executeShellCommand(it).trim() },
        await = { ready ->
            check(device.wait(Condition<UiDevice, Boolean> { ready() }, TIMEOUT_MILLIS) == true) {
                "Wi-Fi did not finish changing modes"
            }
        }
    )
    private val connectivity = instrumentation.targetContext.getSystemService(ConnectivityManager::class.java)

    fun start() {
        // The shell prints a refusal rather than failing the call, so keep what it said.
        val replies = settings.start()
        val offline = device.wait(Condition<UiDevice, Boolean> { connectivity.activeNetwork == null }, TIMEOUT_MILLIS)
        check(offline == true) {
            val network = connectivity.activeNetwork
            val said = replies.filterValues(String::isNotEmpty).entries.joinToString { (command, reply) ->
                "$command: $reply"
            }
            "The device kept a network after going offline: ${connectivity.getNetworkCapabilities(network)}" +
                if (said.isEmpty()) "" else "; the shell said $said"
        }
    }

    override fun close() {
        settings.close()
        check(device.wait(Condition<UiDevice, Boolean> { settings.restored() }, TIMEOUT_MILLIS) == true) {
            "The device did not restore airplane mode, Wi-Fi and location"
        }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 15_000L
    }
}
