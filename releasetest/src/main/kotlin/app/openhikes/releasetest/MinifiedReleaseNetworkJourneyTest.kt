package app.openhikes.releasetest

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The release build as testers install it, after R8, reading its own servers: the map draws a
 * basemap tile the app asked for through its HTTP client, from the archive a manifest it fetched
 * and decoded names, and the weather chip shows the temperature of a forecast it fetched and
 * decoded. What R8 can break here shows up only at run time and only in this build: OkHttp and
 * its TLS, the app's request path, and the kotlinx.serialization models of the manifest and the
 * forecast. A minified build with any of them broken never draws the land or never reads 12°.
 *
 * The device has no signal ([NoSignal]); the app's one network is the closed network
 * ([ClosedNetwork]), which answers [ServedPlan]'s requests from this process, refuses everything
 * else, and drops whatever bypasses its proxy, so the journey reads no server on the internet. Each
 * failure names what the app asked of it.
 *
 * The app starts with its data cleared, and is cleared again at the end: the manifest it adopts
 * here would otherwise name, in the other journeys, an archive no server has.
 */
@RunWith(AndroidJUnit4::class)
class MinifiedReleaseNetworkJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val closedNetwork = ClosedNetwork(instrumentation)
    private val app = OpenHikesDevice(instrumentation, packageName = APP_PACKAGE) { closedNetwork.log.report() }
    private val gps = WalkingGps(instrumentation.targetContext)
    private val noSignal = NoSignal(instrumentation)
    private val lightMode = LightMode(instrumentation)

    @get:Rule
    val dumpScreenOnFailure = DumpScreenOnFailure(app.device)

    @Before
    fun setUp() {
        clearApp()
        val grants = DeviceGrants(instrumentation)
        grants.allowTestPackageToMockLocationAndBindWidgets()
        grants.grantRuntimePermissions(APP_PACKAGE)
        lightMode.start()
        noSignal.start()
        closedNetwork.start(APP_PACKAGE)
        app.crashLog.clear()
        gps.start()
    }

    @After
    fun tearDown() {
        // The phone gets its mode and its radios back, and the app loses what it read, even when a
        // step before fails.
        lightMode.use {
            noSignal.use {
                closedNetwork.use { gps.close() }
                clearApp()
            }
        }
    }

    @Test
    fun drawsAServedTileAndShowsAServedForecast() {
        app.launch()
        app.awaitServedLand()
        app.awaitWeatherReading(ServedForecast.CHIP_READINGS)
        // Kept in the device log CI uploads: what the app asked for on a run that passed.
        Log.i(LOG_TAG, "Passed." + closedNetwork.log.report())

        assertWithMessage("The app's crash log${app.errorDialogs.report()}").that(app.crashLog.lines()).isEmpty()
    }

    private fun clearApp() {
        UiDevice.getInstance(instrumentation).executeShellCommand("pm clear $APP_PACKAGE")
    }

    private companion object {
        const val APP_PACKAGE = "app.openhikes"
        const val LOG_TAG = "ReleaseJourney"
    }
}
