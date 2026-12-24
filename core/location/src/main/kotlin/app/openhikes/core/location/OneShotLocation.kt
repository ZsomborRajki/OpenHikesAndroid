package app.openhikes.core.location

import android.annotation.SuppressLint
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.CancellationSignal
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Asks Android where the phone is now, once, for [AndroidLocationFeed].
 *
 * Android may answer `getCurrentLocation` with a location it already had, up to half a minute old by
 * its source: one [BackgroundTrailTracker] was given just before the app was opened, too. Such a one
 * is not passed on ([LocationsKeptOnPhone]); the next one measured is. Either way it looks only for
 * as long as OpenHikes is on screen.
 */
internal class OneShotLocation(
    private val executor: Executor,
    private val registrar: LocationUpdateRegistrar,
    private val keptOnPhone: LocationsKeptOnPhone
) {
    /**
     * Where the phone is, or `null` when Android finds no location, or none that may leave the phone
     * in time, or the hiker leaves the app first.
     */
    suspend fun find(manager: LocationManager, provider: String, access: LocationPermissionStatus): Location? =
        keptOnPhone.untilAppLeaves {
            val answer = currentLocation(manager, provider)
            if (answer != null && keptOnPhone.keeps(answer)) nextLocation(provider, access) else answer
        }

    @SuppressLint("MissingPermission")
    private suspend fun currentLocation(manager: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            val started = runCatching {
                manager.getCurrentLocation(provider, signal, executor) { location ->
                    if (continuation.isActive) continuation.resume(location)
                }
            }
            if (started.isFailure && continuation.isActive) {
                continuation.resume(null)
            }
        }

    private suspend fun nextLocation(provider: String, access: LocationPermissionStatus): Location? {
        val request = LocationRequest.Builder(INTERVAL_MILLIS)
            .setQuality(
                if (access == LocationPermissionStatus.GRANTED_FINE) {
                    LocationRequest.QUALITY_HIGH_ACCURACY
                } else {
                    LocationRequest.QUALITY_BALANCED_POWER_ACCURACY
                }
            )
            .build()
        val locations = callbackFlow {
            val listener = LocationListener { trySend(it) }
            if (runCatching { registrar.requestUpdates(provider, request, listener) }.isFailure) close()
            awaitClose { runCatching { registrar.removeUpdates(listener) } }
        }
        return withTimeoutOrNull(LIMIT_MILLIS) {
            locations.firstOrNull { it.toValidCoordinate() != null && !keptOnPhone.keeps(it) }
        }
    }

    private companion object {
        /** How long Android itself looks for a current location before it answers with none. */
        const val LIMIT_MILLIS = 30_000L
        const val INTERVAL_MILLIS = 1_000L
    }
}
