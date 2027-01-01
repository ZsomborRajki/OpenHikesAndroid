package app.openhikes.wear.follow

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import androidx.core.content.ContextCompat
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.elevation.GpsHeight
import app.openhikes.core.common.elevation.SeaLevelHeights
import app.openhikes.core.model.LocationFix
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * The watch's own location, for following a trail or recording a hike with the phone left behind.
 */
interface WatchLocationSource {
    /** Whether the hiker allowed precise location, which following and recording need. */
    fun hasPreciseLocation(): Boolean

    /**
     * Whether Location is on in the watch's settings. Off, no fix can come, whatever the hiker
     * allowed; on, one can still be long in coming, which is not this.
     */
    fun isLocationOn(): Boolean

    /** [isLocationOn] now, and at each change while collected. */
    fun locationOn(): Flow<Boolean>

    /**
     * Fixes while collected. Ends when none can come any more: without permission, with Location
     * off, now or later, or with no provider left to ask. It does not start again by itself.
     */
    fun fixes(): Flow<LocationFix>
}

/**
 * The platform's location provider, so no Play services location client is needed on the watch:
 * the fused provider where the watch has it (which also uses a connected phone's location), its
 * GPS otherwise.
 *
 * ## A provider that is off
 *
 * The platform takes a request for a provider that is off and never answers it, so only one that is
 * on is asked, and its fixes end when it goes off. Each is asked once, the fused one first. That
 * one can go while Location stays on, as when Play services, which runs it, is updated: the watch's
 * GPS then carries on, and the walk is not paused for it. With Location off every provider is off,
 * and the fixes end. A phone's own Location being off is not seen here: the watch's stays on, and
 * uses its own GPS.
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
 * Recording asks while it records, and while the hike is paused by itself, to see the hiker walk on:
 * that pause costs the battery what recording does. In every other pause, interrupted, or stopped it
 * does not ask. Following and recording at once ask twice, at the same rate, which the platform
 * serves as one request.
 */
@Singleton
class PlatformWatchLocationSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: HikeClock,
    private val heights: SeaLevelHeights
) : WatchLocationSource {
    private val locationManager: LocationManager? = context.getSystemService(LocationManager::class.java)

    override fun hasPreciseLocation(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    override fun isLocationOn(): Boolean = locationManager?.isLocationEnabled != false

    override fun locationOn(): Flow<Boolean> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(isLocationOn())
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(LocationManager.MODE_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        trySend(isLocationOn())
        awaitClose { context.unregisterReceiver(receiver) }
    }

    override fun fixes(): Flow<LocationFix> = flow {
        val manager = locationManager ?: return@flow
        for (provider in PROVIDERS) {
            if (hasPreciseLocation() && manager.isOn(provider)) emitAll(fixesFrom(manager, provider))
        }
    }

    /** The fixes of [provider], until it goes off. */
    private fun fixesFrom(manager: LocationManager, provider: String): Flow<LocationFix> = callbackFlow {
        val executor = Executors.newSingleThreadExecutor()
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                trySend(location.toFix(clock, heights))
            }

            // Called at once when the provider went off just before it was asked.
            override fun onProviderDisabled(provider: String) {
                close()
            }
        }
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

    /**
     * Asks for the switch as well: as it goes off, the providers go one after another, and one may
     * still say that it is on.
     */
    private fun LocationManager.isOn(provider: String): Boolean =
        isLocationEnabled && hasProvider(provider) && isProviderEnabled(provider)

    companion object {
        const val INTERVAL_MILLIS = 5_000L

        /** In the order they are asked. */
        private val PROVIDERS = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER)
    }
}

/**
 * Stamped on the hike [clock] by its elapsed realtime, as on the phone, never by [Location.getTime]:
 * that is the satellites' time, which the watch's own clock may be seconds or hours away from.
 */
internal fun Location.toFix(clock: HikeClock, heights: SeaLevelHeights): LocationFix {
    val height = heights.of(gpsHeight())
    return LocationFix(
        latitude = latitude,
        longitude = longitude,
        timestampEpochMillis = clock.epochMillisAt(elapsedRealtimeMillis),
        horizontalAccuracyMeters = if (hasAccuracy()) accuracy.toDouble() else Double.MAX_VALUE,
        elevationMeters = height?.meters,
        verticalAccuracyMeters = height?.accuracyMeters,
        courseDegrees = if (hasBearing()) bearing.toDouble() else null,
        courseAccuracyDegrees = if (hasBearingAccuracy()) bearingAccuracyDegrees.toDouble() else null,
        speedMps = if (hasSpeed()) speed.toDouble() else null,
        elapsedRealtimeMillis = elapsedRealtimeMillis
    )
}

/** What the location says of its height; [SeaLevelHeights] makes of it the height of a fix. */
private fun Location.gpsHeight() = GpsHeight(
    latitude = latitude,
    longitude = longitude,
    ellipsoidMeters = if (hasAltitude()) altitude else null,
    ellipsoidAccuracyMeters = if (hasVerticalAccuracy()) verticalAccuracyMeters.toDouble() else null,
    seaLevelMeters = if (hasMslAltitude()) mslAltitudeMeters else null,
    seaLevelAccuracyMeters = if (hasMslAltitudeAccuracy()) mslAltitudeAccuracyMeters.toDouble() else null
)
