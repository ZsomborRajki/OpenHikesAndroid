package app.openhikes.core.location

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Current runtime location permission level visible to the recording engine.
 */
enum class LocationPermissionStatus {
    GRANTED_FINE,
    GRANTED_COARSE,
    DENIED
}

/**
 * Outcome of registering or updating continuous location updates on [LocationFeed].
 *
 * Distinguishes an explicit registration failure (missing permission or no provider) from a
 * registered receiver that is temporarily waiting for a GPS signal, and from one waiting for the
 * phone's Location switch.
 */
sealed interface LocationRegistrationResult {
    /** A listener is actively registered with the platform for the requested profile. */
    data object Registered : LocationRegistrationResult

    /**
     * A listener is registered, but Location is switched off on the phone ([LocationFeed.isLocationOff]):
     * Android keeps the request and delivers fixes for it by itself once Location is on again.
     */
    data object LocationOff : LocationRegistrationResult

    /** Fine location permission was missing or revoked when registering with the platform. */
    data class PermissionDenied(val status: LocationPermissionStatus) : LocationRegistrationResult

    /** No location provider exists or the platform refused the registration request. */
    data class ProviderUnavailable(val reason: String? = null) : LocationRegistrationResult

    /** Whether Android took the request: fixes come by themselves, now or once Location is on. */
    val isTaken: Boolean
        get() = this == Registered || this == LocationOff
}

/**
 * Injectable location source contract separating Android LocationManager / FusedLocation delivery
 * from recording policy and deterministic test playback.
 *
 * The one-shot lookups answer with positions that are sent on: as the place a forecast is for, or
 * the map around the hiker. So none of them gives a location that has to stay on the phone
 * ([LocationsKeptOnPhone]); to them it is as if the phone did not know it. [requestCurrentCoordinate]
 * and [requestFreshCoordinate] look only while OpenHikes is on screen: asked before, they wait for it,
 * and they end with `null` when the hiker leaves.
 */
interface LocationFeed {
    val permissionStatus: StateFlow<LocationPermissionStatus>

    /**
     * Every fix updates bring, whoever asked for them ([startUpdates]): also those of an arrival
     * being confirmed with OpenHikes closed, so see [mayLeavePhone].
     */
    val fixes: Flow<LocationFix>
    val activeProfile: StateFlow<RecordingEnergyProfile?>

    /**
     * Whether Location is switched off on the phone while updates are registered: not a missing
     * permission, and not a signal still to be found. `false` without a registration.
     */
    val isLocationOff: StateFlow<Boolean>

    /**
     * When Location last went off on the phone while updates were registered, by elapsed realtime,
     * however soon it was back on; `null` before the first time. Off again before a fix came counts
     * as the same time. [fixes] carry it ([LocationFix.locationOffAtElapsedMillis]).
     */
    val locationOffAtElapsedMillis: StateFlow<Long?>

    /**
     * Whether [fix], one of [fixes] that came with no recording or followed trail under way, may be
     * sent on, or anything made from it ([LocationsKeptOnPhone]).
     */
    fun mayLeavePhone(fix: LocationFix): Boolean

    fun refreshPermissionStatus()

    fun startUpdates(profile: RecordingEnergyProfile): LocationRegistrationResult

    fun updateProfile(profile: RecordingEnergyProfile): LocationRegistrationResult

    fun stopUpdates()

    /**
     * One-shot best-effort last known hiker coordinate, however old, without starting continuous
     * GPS updates.
     *
     * @param staysOnPhone the caller sends the answer nowhere, nor anything made from it, so it may
     *   be a location that has to stay on the phone.
     */
    fun lastKnownCoordinate(staysOnPhone: Boolean = false): GeoCoordinate? = null

    /**
     * Permission-aware one-shot lookup returning a cached or freshly requested hiker coordinate
     * without starting continuous recording updates, or `null` when permission is denied,
     * no provider is available, or no fix can be obtained.
     */
    suspend fun requestCurrentCoordinate(): GeoCoordinate? = lastKnownCoordinate()

    /**
     * [lastKnownCoordinate], but only while the cached fix still says where the hiker is now, for
     * decisions such as where the map opens. `null` when the cache is stale, empty, or access is
     * denied. It waits only for the hiker's settings, just after the app started.
     */
    suspend fun freshLastKnownCoordinate(): GeoCoordinate? = null

    /**
     * Like [requestCurrentCoordinate], except that a stale cached fix never answers: the platform
     * is asked for a fresh one instead.
     */
    suspend fun requestFreshCoordinate(): GeoCoordinate? = freshLastKnownCoordinate()
}
