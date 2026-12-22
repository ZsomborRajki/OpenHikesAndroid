package app.openhikes.wear.follow

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import androidx.core.content.ContextCompat
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.LocationFix
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * The watch's own location, for following a trail or recording a hike with the phone left behind.
 */
interface WatchLocationSource {
    /** Whether the hiker allowed precise location, which following and recording need. */
    fun hasPreciseLocation(): Boolean

    /** Fixes while collected; nothing without permission. */
    fun fixes(): Flow<LocationFix>
}

/**
 * The platform's location provider, so no Play services location client is needed on the watch:
 * the fused provider where the watch has it (which also uses a connected phone's location), its
 * GPS otherwise.
 *
 * ## How often
 *
 * A fix every [INTERVAL_MILLIS] at high accuracy, no oftener. At walking pace that is about 7 m
 * between fixes, inside the junction warning's 30 m and 150 m stages, so each fork is warned of on
 * time. A slower rate would save battery and miss the stage at the junction itself. Updates stop
 * as soon as the hiker stops following or reaches the end ([TrailFollowController]).
 *
 * A hike recorded on the watch takes the same rate ([app.openhikes.wear.record.WatchRecorder]): at
 * walking pace 7 m between kept points draws a switchback true, a faster rate would mostly add
 * points the phone's recording rules drop as jitter, and a slower one cuts corners off the line.
 * Recording asks only while it records, not while paused, interrupted, or stopped. Following and
 * recording at once ask twice, at the same rate, which the platform serves as one request.
 */
@Singleton
class PlatformWatchLocationSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: HikeClock
) : WatchLocationSource {
    private val locationManager: LocationManager? = context.getSystemService(LocationManager::class.java)

    override fun hasPreciseLocation(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    override fun fixes(): Flow<LocationFix> = callbackFlow {
        val manager = locationManager
        val provider = manager?.let(::providerOf)
        if (manager == null || provider == null || !hasPreciseLocation()) {
            close()
            return@callbackFlow
        }
        val executor = Executors.newSingleThreadExecutor()
        val listener = LocationListener { location -> trySend(location.toFix(clock)) }
        val request = LocationRequest.Builder(INTERVAL_MILLIS)
            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(INTERVAL_MILLIS)
            .build()
        try {
            manager.requestLocationUpdates(provider, request, executor, listener)
        } catch (_: SecurityException) {
            close()
        }
        awaitClose {
            manager.removeUpdates(listener)
            executor.shutdown()
        }
    }

    private fun providerOf(manager: LocationManager): String? = when {
        manager.hasProvider(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
        manager.hasProvider(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
        else -> null
    }

    companion object {
        const val INTERVAL_MILLIS = 5_000L
    }
}

/**
 * Stamped on the hike [clock] by its elapsed realtime, as on the phone, never by [Location.getTime]:
 * that is the satellites' time, which the watch's own clock may be seconds or hours away from.
 */
internal fun Location.toFix(clock: HikeClock): LocationFix = LocationFix(
    latitude = latitude,
    longitude = longitude,
    timestampEpochMillis = clock.epochMillisAt(elapsedRealtimeMillis),
    horizontalAccuracyMeters = if (hasAccuracy()) accuracy.toDouble() else Double.MAX_VALUE,
    elevationMeters = if (hasAltitude()) altitude else null,
    verticalAccuracyMeters = if (hasVerticalAccuracy()) verticalAccuracyMeters.toDouble() else null,
    courseDegrees = if (hasBearing()) bearing.toDouble() else null,
    courseAccuracyDegrees = if (hasBearingAccuracy()) bearingAccuracyDegrees.toDouble() else null,
    speedMps = if (hasSpeed()) speed.toDouble() else null,
    elapsedRealtimeMillis = elapsedRealtimeMillis
)
