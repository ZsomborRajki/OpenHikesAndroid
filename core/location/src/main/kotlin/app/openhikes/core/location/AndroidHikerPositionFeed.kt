package app.openhikes.core.location

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.view.Display
import android.view.Surface
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.LocationFixPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Production [HikerPositionFeed] combining [LocationManager] fixes with the rotation-vector
 * compass.
 *
 * The fused provider is preferred over raw GPS because it shows the dot quickly, including indoors
 * at a trailhead hut, and approximate-only access is honored by drawing a wider accuracy ring
 * instead of refusing to show the hiker at all.
 *
 * With precise access the request asks for high accuracy. A default (balanced-power) request
 * leaves GNSS off and positions from Wi-Fi and cell towers only, which a trail rarely has: on
 * such a request the fused provider delivered no fix at all in emulator testing.
 *
 * Only fixes younger than [LocationFreshness.MAX_FIX_AGE_MILLIS] are drawn. The platform's last known location can be
 * hours old, and drawing it as live would put the dot, its small accuracy ring, and the followed
 * camera where the hiker stood long ago while GNSS is still locking. A stale fix leaves the dot
 * hidden until a fresh one arrives.
 *
 * Nor is one that has to stay on the phone ([LocationsKeptOnPhone]): the map follows the hiker, and
 * what it shows is fetched for where they are. The live fixes come within seconds of opening the app.
 *
 * The compass reports magnetic north, so each fix carries the local declination and headings are
 * corrected to true north, matching the map's bearing. Compass updates are dropped until the
 * heading has turned by [MINIMUM_HEADING_CHANGE_DEGREES], which keeps a hand-held phone's sensor
 * jitter from redrawing the dot dozens of times per second.
 */
@Singleton
internal class AndroidHikerPositionFeed @Inject constructor(
    @ApplicationContext context: Context,
    locationFeed: LocationFeed,
    private val keptOnPhone: LocationsKeptOnPhone
) : HikerPositionFeed {
    private val mainExecutor: Executor = context.mainExecutor
    private val locationManager: LocationManager? = context.getSystemService(LocationManager::class.java)
    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val displayManager: DisplayManager? = context.getSystemService(DisplayManager::class.java)

    @OptIn(ExperimentalCoroutinesApi::class)
    override val position: Flow<HikerPosition?> = locationFeed.permissionStatus
        .flatMapLatest { status ->
            if (status == LocationPermissionStatus.DENIED) flowOf(null) else trackedPosition(status)
        }
        .distinctUntilChanged()

    private fun trackedPosition(status: LocationPermissionStatus): Flow<HikerPosition?> = combine(
        locationSamples(status),
        magneticHeadings()
    ) { sample, magneticHeading ->
        sample?.toHikerPosition(magneticHeading)
    }

    @SuppressLint("MissingPermission")
    private fun locationSamples(status: LocationPermissionStatus): Flow<FixSample?> = callbackFlow<Location?> {
        keptOnPhone.awaitSettings()
        val manager = locationManager
        val providers = providersFor(status)
        val provider = manager?.let { available -> providers.firstOrNull { it in available.allProviders } }
        val lastKnown = manager?.let { available ->
            providers.firstNotNullOfOrNull { candidate ->
                runCatching { available.getLastKnownLocation(candidate) }.getOrNull()?.takeIf { it.mayBeShown() }
            }
        }
        trySend(lastKnown)
        val listener = LocationListener { location -> if (location.mayBeShown()) trySend(location) }
        if (manager != null && provider != null) {
            runCatching { manager.requestLocationUpdates(provider, locationRequestFor(status), mainExecutor, listener) }
        }
        awaitClose { runCatching { manager?.removeUpdates(listener) } }
    }.conflate().map { location -> location?.toFixSample() }

    private fun magneticHeadings(): Flow<Double?> = callbackFlow<Double?> {
        val manager = sensorManager
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        trySend(null)
        val listener = CompassListener(displayRotation = ::currentDisplayRotation) { heading -> trySend(heading) }
        if (manager != null && sensor != null) {
            manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        }
        awaitClose { manager?.unregisterListener(listener) }
    }.conflate()

    private fun currentDisplayRotation(): Int =
        displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0

    private fun locationRequestFor(status: LocationPermissionStatus): LocationRequest =
        LocationRequest.Builder(UPDATE_INTERVAL_MILLIS)
            .setQuality(
                if (status == LocationPermissionStatus.GRANTED_FINE) {
                    LocationRequest.QUALITY_HIGH_ACCURACY
                } else {
                    LocationRequest.QUALITY_BALANCED_POWER_ACCURACY
                }
            )
            .build()

    private fun providersFor(status: LocationPermissionStatus): List<String> = when (status) {
        LocationPermissionStatus.GRANTED_FINE -> listOf(
            LocationManager.FUSED_PROVIDER,
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER
        )
        LocationPermissionStatus.GRANTED_COARSE -> listOf(
            LocationManager.FUSED_PROVIDER,
            LocationManager.NETWORK_PROVIDER
        )
        LocationPermissionStatus.DENIED -> emptyList()
    }

    private fun Location.mayBeShown(): Boolean = LocationFreshness.isFresh(this) && !keptOnPhone.keeps(this)

    private fun Location.toFixSample(): FixSample? {
        val coordinate = takeIf { latitude.isFinite() && longitude.isFinite() }
            ?.let { runCatching { GeoCoordinate(latitude, longitude) }.getOrNull() }
            ?: return null
        // Asked only for its course: the time it carries is not read.
        val course = LocationFixPolicy.course(
            LocationFix(
                latitude = latitude,
                longitude = longitude,
                timestampEpochMillis = time,
                horizontalAccuracyMeters = if (hasAccuracy()) accuracy.toDouble() else Double.NaN,
                courseDegrees = if (hasBearing()) bearing.toDouble() else null,
                courseAccuracyDegrees = if (hasBearingAccuracy()) bearingAccuracyDegrees.toDouble() else null,
                speedMps = if (hasSpeed()) speed.toDouble() else null
            )
        )
        val declination = GeomagneticField(
            latitude.toFloat(),
            longitude.toFloat(),
            if (hasAltitude()) altitude.toFloat() else 0f,
            time
        ).declination
        return FixSample(
            coordinate = coordinate,
            accuracyMeters = if (hasAccuracy()) accuracy.toDouble().takeIf { it.isFinite() && it >= 0.0 } else null,
            courseDegrees = course,
            declinationDegrees = declination.toDouble()
        )
    }

    private data class FixSample(
        val coordinate: GeoCoordinate,
        val accuracyMeters: Double?,
        val courseDegrees: Double?,
        val declinationDegrees: Double
    ) {
        fun toHikerPosition(magneticHeading: Double?): HikerPosition {
            val compassHeading = magneticHeading?.let { HikerPosition.normalizeHeading(it + declinationDegrees) }
            return HikerPosition(
                coordinate = coordinate,
                accuracyMeters = accuracyMeters,
                headingDegrees = compassHeading ?: courseDegrees?.let(HikerPosition::normalizeHeading)
            )
        }
    }

    /**
     * Turns rotation-vector samples into the magnetic azimuth of the top edge of the screen as the
     * hiker currently holds it, so the heading stays right in landscape and on unfolded devices.
     */
    private class CompassListener(private val displayRotation: () -> Int, private val onHeading: (Double) -> Unit) :
        SensorEventListener {
        private val rotationMatrix = FloatArray(ROTATION_MATRIX_SIZE)
        private val remappedMatrix = FloatArray(ROTATION_MATRIX_SIZE)
        private val orientation = FloatArray(ORIENTATION_SIZE)
        private var lastHeading: Double? = null

        override fun onSensorChanged(event: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            val (axisX, axisY) = when (displayRotation()) {
                Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
            }
            SensorManager.remapCoordinateSystem(rotationMatrix, axisX, axisY, remappedMatrix)
            SensorManager.getOrientation(remappedMatrix, orientation)
            val heading = HikerPosition.normalizeHeading(Math.toDegrees(orientation[0].toDouble())) ?: return
            val previous = lastHeading
            if (previous == null || HikerPosition.headingDelta(previous, heading) >= MINIMUM_HEADING_CHANGE_DEGREES) {
                lastHeading = heading
                onHeading(heading)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private companion object {
        const val UPDATE_INTERVAL_MILLIS = 2_000L

        const val MINIMUM_HEADING_CHANGE_DEGREES = 3.0
        const val ROTATION_MATRIX_SIZE = 9
        const val ORIENTATION_SIZE = 3
    }
}
