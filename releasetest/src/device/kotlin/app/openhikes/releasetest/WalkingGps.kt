package app.openhikes.releasetest

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Stands in for the phone's GPS with a test provider that walks a hiker north from the Thumsee
 * trailhead at a brisk 2 m/s, one fix a second, as a phone reports a walk.
 *
 * The app reads the real `gps` provider, so this replaces it for every app on the device until
 * [close]. The test package needs the mock-location app op first (see [DeviceGrants]).
 *
 * Each fix carries the device's own time, as a GPS chip's does: the app drops a fix older than its
 * clock allows or stamped ahead of it, and the minified app has no clock seam a test could set. The
 * walk is therefore paced by the real clock; the journey only waits for enough points, and checks
 * nothing that depends on the time.
 */
class WalkingGps(context: Context) : AutoCloseable {
    private val locationManager = context.getSystemService(LocationManager::class.java)
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private var step = 0

    fun start() {
        locationManager.addTestProvider(
            LocationManager.GPS_PROVIDER,
            ProviderProperties.Builder()
                .setHasAltitudeSupport(true)
                .setHasSpeedSupport(true)
                .setHasBearingSupport(true)
                .setAccuracy(ProviderProperties.ACCURACY_FINE)
                .setPowerUsage(ProviderProperties.POWER_USAGE_HIGH)
                .build()
        )
        locationManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
        executor.scheduleWithFixedDelay(::reportNextFix, 0, FIX_INTERVAL_MILLIS, TimeUnit.MILLISECONDS)
    }

    private fun reportNextFix() {
        val location = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = START_LATITUDE + step * METERS_PER_FIX / METERS_PER_DEGREE_LATITUDE
            longitude = START_LONGITUDE
            altitude = START_ALTITUDE_METERS + step * CLIMB_PER_FIX_METERS
            accuracy = HORIZONTAL_ACCURACY_METERS
            verticalAccuracyMeters = VERTICAL_ACCURACY_METERS
            speed = METERS_PER_FIX * MILLIS_PER_SECOND / FIX_INTERVAL_MILLIS
            bearing = NORTH_DEGREES
            bearingAccuracyDegrees = BEARING_ACCURACY_DEGREES
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        runCatching { locationManager.setTestProviderLocation(LocationManager.GPS_PROVIDER, location) }
        step++
    }

    override fun close() {
        executor.shutdownNow()
        executor.awaitTermination(FIX_INTERVAL_MILLIS, TimeUnit.MILLISECONDS)
        runCatching { locationManager.removeTestProvider(LocationManager.GPS_PROVIDER) }
    }

    private companion object {
        const val START_LATITUDE = 47.71842
        const val START_LONGITUDE = 12.83177
        const val START_ALTITUDE_METERS = 530.0
        const val CLIMB_PER_FIX_METERS = 0.5
        const val METERS_PER_DEGREE_LATITUDE = 111_320.0
        const val FIX_INTERVAL_MILLIS = 1_000L
        const val MILLIS_PER_SECOND = 1_000f

        // Brisk but on foot: far enough between fixes that the recorder keeps most of them.
        const val METERS_PER_FIX = 2f
        const val HORIZONTAL_ACCURACY_METERS = 4f
        const val VERTICAL_ACCURACY_METERS = 3f
        const val NORTH_DEGREES = 0f
        const val BEARING_ACCURACY_DEGREES = 10f
    }
}
