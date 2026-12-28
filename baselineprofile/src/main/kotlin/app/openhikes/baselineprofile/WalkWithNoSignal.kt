package app.openhikes.baselineprofile

import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.releasetest.DeviceGrants
import app.openhikes.releasetest.NoSignal
import app.openhikes.releasetest.OpenHikesDevice
import app.openhikes.releasetest.WalkingGps
import org.junit.rules.ExternalResource

/**
 * The device as `MinifiedReleaseJourneyTest` (`:releasetest`) sets it up, for the length of a test: the
 * app's permissions granted, no signal ([NoSignal]), and a test provider that walks north from Thumsee
 * in place of GPS ([WalkingGps]). So neither the profile nor its measurements depend on a server, a
 * real fix, or a permission dialog.
 */
class WalkWithNoSignal : ExternalResource() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val gps = WalkingGps(instrumentation.targetContext)
    private val noSignal = NoSignal(instrumentation)

    /** The steps a hiker takes in the app, shared with the release journeys. */
    val app = OpenHikesDevice(instrumentation, packageName = APP_PACKAGE)

    override fun before() {
        // JUnit runs no after() for a before() that fails.
        runCatching {
            val grants = DeviceGrants(instrumentation)
            grants.allowTestPackageToMockLocationAndBindWidgets()
            grants.grantRuntimePermissions(APP_PACKAGE)
            app.crashLog.clear()
            noSignal.start()
            gps.start()
        }.onFailure { after() }.getOrThrow()
    }

    override fun after() {
        // The device gets its settings back even when GPS fails to let go.
        noSignal.use { gps.close() }
    }

    companion object {
        val APP_PACKAGE: String
            get() = InstrumentationRegistry.getInstrumentation().context.packageName.removeSuffix(".baselineprofile")
    }
}
