package app.openhikes.releasetest

import android.Manifest
import android.app.Instrumentation
import androidx.test.uiautomator.UiDevice

/**
 * What a journey has granted before it starts: the app's runtime permissions, as the hiker grants
 * them when asked, so no system dialog interrupts the journey, and this test package's leave to
 * stand in for GPS ([WalkingGps]) and to host the app's widgets ([HostedAppWidget]).
 */
class DeviceGrants(private val instrumentation: Instrumentation) {
    fun grantRuntimePermissions(packageName: String) {
        val automation = instrumentation.uiAutomation
        for (permission in RUNTIME_PERMISSIONS) automation.grantRuntimePermission(packageName, permission)
    }

    fun allowTestPackageToMockLocationAndBindWidgets() {
        val device = UiDevice.getInstance(instrumentation)
        val testPackage = instrumentation.targetContext.packageName
        device.executeShellCommand("cmd location set-location-enabled true")
        device.executeShellCommand("appops set $testPackage android:mock_location allow")
        device.executeShellCommand("appwidget grantbind --package $testPackage")
    }

    private companion object {
        val RUNTIME_PERMISSIONS = listOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS
        )
    }
}
