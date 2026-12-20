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
 * Distinguishes an explicit registration failure (missing permission or no usable provider) from a
 * registered receiver that is temporarily waiting for a GPS signal.
 */
sealed interface LocationRegistrationResult {
    /** A listener is actively registered with the platform for the requested profile. */
    data object Registered : LocationRegistrationResult

    /** Fine location permission was missing or revoked when registering with the platform. */
    data class PermissionDenied(val status: LocationPermissionStatus) : LocationRegistrationResult

    /** No usable location provider exists or the platform refused the registration request. */
    data class ProviderUnavailable(val reason: String? = null) : LocationRegistrationResult
}

/**
 * Injectable location source contract separating Android LocationManager / FusedLocation delivery
 * from recording policy and deterministic test playback.
 */
interface LocationFeed {
    val permissionStatus: StateFlow<LocationPermissionStatus>
    val fixes: Flow<LocationFix>
    val activeProfile: StateFlow<RecordingEnergyProfile?>

    fun refreshPermissionStatus()

    fun startUpdates(profile: RecordingEnergyProfile): LocationRegistrationResult

    fun updateProfile(profile: RecordingEnergyProfile): LocationRegistrationResult

    fun stopUpdates()

    /**
     * One-shot best-effort last known hiker coordinate for sorting nearby offline countries
     * without starting continuous GPS updates.
     */
    fun lastKnownCoordinate(): GeoCoordinate? = null

    /**
     * Permission-aware one-shot lookup returning a cached or freshly requested hiker coordinate
     * without starting continuous recording updates, or `null` when permission is denied,
     * no provider is available, or no fix can be obtained.
     */
    suspend fun requestCurrentCoordinate(): GeoCoordinate? = lastKnownCoordinate()

    /**
     * [lastKnownCoordinate], but only while the cached fix still says where the hiker is now, for
     * decisions such as where the map opens. `null` when the cache is stale, empty, or access is
     * denied.
     */
    fun freshLastKnownCoordinate(): GeoCoordinate? = null

    /**
     * Like [requestCurrentCoordinate], except that a stale cached fix never answers: the platform
     * is asked for a fresh one instead.
     */
    suspend fun requestFreshCoordinate(): GeoCoordinate? = freshLastKnownCoordinate()
}
