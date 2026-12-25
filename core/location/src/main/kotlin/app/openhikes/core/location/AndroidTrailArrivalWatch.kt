package app.openhikes.core.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.location.LocationRequest
import androidx.core.content.ContextCompat
import app.openhikes.core.model.TrailArrivalWatch
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [TrailArrivalWatch] on the platform [LocationManager]: a location request delivered to
 * [TrailArrivalReceiver] through a [PendingIntent], so fixes arrive while OpenHikes is closed.
 *
 * ## Why this request
 *
 * - **The platform, not Play services.** Fused location is part of Android itself, and a delivery
 *   it makes to a `PendingIntent` lets the app start a foreground service for a few seconds, the
 *   allowance Android gives location deliveries, so the arrival can be confirmed in the `location`
 *   service ([TrailWalkController.confirmArrival]).
 *   Play services geofences would do the same only on phones that have Play services, and would
 *   make `:core:location` the second module to touch them.
 * - **Balanced power, every [INTERVAL_MILLIS].** While OpenHikes is in the background Android
 *   lengthens any request to one fix every half hour, so asking for more costs nothing extra.
 *   [MIN_INTERVAL_MILLIS] lets a fix another app already caused (a navigation app on the drive to
 *   the trailhead) arrive sooner, for free.
 * - **Fused, then network, then GPS.** Whichever this phone has, in that order of battery cost.
 *
 * A request survives the app being closed and its process ending, but not a reboot or an update:
 * [BackgroundTrailTrackingRestartReceiver] asks again after either.
 */
@Singleton
internal class AndroidTrailArrivalWatch @Inject constructor(@ApplicationContext private val context: Context) :
    TrailArrivalWatch {
    private val locationManager: LocationManager? = context.getSystemService(LocationManager::class.java)

    override fun watch(): Boolean {
        val manager = locationManager
        val provider = manager?.let(::provider)
        val delivery = if (provider != null && isAllowed()) deliveryIntent(create = true) else null
        return manager != null && provider != null && delivery != null && request(manager, provider, delivery)
    }

    @SuppressLint("MissingPermission") // isAllowed() checked both grants just before.
    private fun request(manager: LocationManager, provider: String, delivery: PendingIntent): Boolean {
        val request = LocationRequest.Builder(INTERVAL_MILLIS)
            .setQuality(LocationRequest.QUALITY_BALANCED_POWER_ACCURACY)
            .setMinUpdateIntervalMillis(MIN_INTERVAL_MILLIS)
            .build()
        return try {
            manager.requestLocationUpdates(provider, request, delivery)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    override fun stopWatching() {
        val pending = deliveryIntent(create = false) ?: return
        try {
            locationManager?.removeUpdates(pending)
        } catch (_: SecurityException) {
            // Nothing is delivered without the permission anyway; the intent is cancelled below.
        }
        pending.cancel()
    }

    private fun isAllowed(): Boolean = granted(Manifest.permission.ACCESS_FINE_LOCATION) &&
        granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun provider(manager: LocationManager): String? = listOf(
        LocationManager.FUSED_PROVIDER,
        LocationManager.NETWORK_PROVIDER,
        LocationManager.GPS_PROVIDER
    ).firstOrNull(manager::hasProvider)

    /**
     * The delivery intent. Mutable, as a location request needs, so Android can add the fix to it;
     * explicit, so nothing but [TrailArrivalReceiver] can receive it.
     */
    private fun deliveryIntent(create: Boolean): PendingIntent? {
        val intent = Intent(context, TrailArrivalReceiver::class.java).setAction(TrailArrivalReceiver.ACTION_FIX)
        val flags = PendingIntent.FLAG_MUTABLE or
            if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags)
    }

    private companion object {
        const val REQUEST_CODE = 5101
        const val INTERVAL_MILLIS = 10L * 60_000L
        const val MIN_INTERVAL_MILLIS = 60_000L
    }
}
