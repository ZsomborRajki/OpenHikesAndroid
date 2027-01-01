package app.openhikes.core.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import androidx.core.content.ContextCompat
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.elevation.GpsHeight
import app.openhikes.core.common.elevation.SeaLevelHeights
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingEnergyReason
import app.openhikes.core.model.RecordingFailure
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Platform registration seam for [AndroidLocationFeed] so unit tests can drive missing providers,
 * permission changes at registration, provider disappearance during replacement, and retries
 * without real GPS hardware or OS permission revocation.
 */
internal interface LocationUpdateRegistrar {
    fun resolveProvider(): ResolvedLocationProvider?

    fun requestUpdates(provider: String, request: LocationRequest, listener: LocationListener)

    fun removeUpdates(listener: LocationListener)
}

/** The provider updates are asked of; not [isEnabled] while Location is switched off on the phone. */
internal data class ResolvedLocationProvider(val name: String, val isEnabled: Boolean)

internal class PlatformLocationUpdateRegistrar(
    private val locationManager: LocationManager?,
    private val executor: Executor
) : LocationUpdateRegistrar {
    /**
     * An enabled provider first. With none, the phone's Location switch is off, which takes them
     * all: the platform still accepts a request for a present but disabled one and delivers nothing
     * until the switch is on, so it is named as disabled rather than look like a receiver waiting
     * for signal.
     */
    override fun resolveProvider(): ResolvedLocationProvider? {
        val manager = locationManager ?: return null
        val allProviders = runCatching { manager.allProviders }.getOrDefault(emptyList())
        val present = PROVIDERS.filter { it in allProviders }.map { provider ->
            ResolvedLocationProvider(
                name = provider,
                isEnabled = runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)
            )
        }
        return present.firstOrNull { it.isEnabled } ?: present.firstOrNull()
    }

    @SuppressLint("MissingPermission")
    override fun requestUpdates(provider: String, request: LocationRequest, listener: LocationListener) {
        val manager = locationManager ?: throw IllegalArgumentException("LocationManager unavailable")
        manager.requestLocationUpdates(provider, request, executor, listener)
    }

    override fun removeUpdates(listener: LocationListener) {
        locationManager?.removeUpdates(listener)
    }

    private companion object {
        /** In the order they are preferred. */
        val PROVIDERS = listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER)
    }
}

/**
 * Production [LocationFeed] backed by Android's [LocationManager] using GPS/Fused providers
 * with explicit permission gating, atomic registration/replacement, and full sensor teardown
 * when paused or stopped.
 *
 * Location switched off on the phone does not end a registration: Android keeps it, says so
 * through the listener, and delivers fixes again once the switch is back on ([isLocationOff]).
 * No one word of that is relied on, because an outing waits for it: each time the listener or a
 * broadcast ([LocationSwitchReceiver]) says anything, and once a request made while Location was off
 * is in, the providers are read again, and any new fix says that Location is on ([LocationSwitch]).
 */
@Singleton
internal class AndroidLocationFeed internal constructor(
    private val context: Context,
    private val clock: HikeClock,
    private val keptOnPhone: LocationsKeptOnPhone,
    private val heights: SeaLevelHeights,
    private val registrar: LocationUpdateRegistrar,
    private val permissionReader: () -> LocationPermissionStatus
) : LocationFeed {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        clock: HikeClock,
        keptOnPhone: LocationsKeptOnPhone,
        heights: SeaLevelHeights
    ) : this(
        context = context,
        clock = clock,
        keptOnPhone = keptOnPhone,
        heights = heights,
        registrar = PlatformLocationUpdateRegistrar(
            locationManager = context.getSystemService(LocationManager::class.java),
            executor = context.mainExecutor
        ),
        permissionReader = { readPermissionStatus(context) }
    )

    private val locationManager: LocationManager? =
        context.getSystemService(LocationManager::class.java)

    private val oneShotLocation = OneShotLocation(context.mainExecutor, registrar, keptOnPhone)

    private val permissionStatusState = MutableStateFlow(permissionReader())
    private val fixesFlow = MutableSharedFlow<LocationFix>(extraBufferCapacity = FIX_BUFFER_CAPACITY)
    private val activeProfileState = MutableStateFlow<RecordingEnergyProfile?>(null)
    private val switch = LocationSwitch(clock)
    private val switchReceiver = LocationSwitchReceiver(context) { locationSwitched() }

    @Volatile
    private var isListening = false

    /** The provider updates were asked of; read and written under this feed's lock. */
    private var listenedProvider: String? = null

    @Volatile
    private var latestFix: Location? = null

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (location.toValidCoordinate() != null) latestFix = location
            val fix = synchronized(this@AndroidLocationFeed) { switch.marked(location.toLocationFix(clock, heights)) }
            fixesFlow.tryEmit(fix)
        }

        override fun onProviderDisabled(provider: String) = locationSwitched(wentOff = true)

        override fun onProviderEnabled(provider: String) = locationSwitched()
    }

    override val permissionStatus: StateFlow<LocationPermissionStatus> = permissionStatusState.asStateFlow()
    override val fixes: Flow<LocationFix> = fixesFlow.asSharedFlow()
    override val activeProfile: StateFlow<RecordingEnergyProfile?> = activeProfileState.asStateFlow()
    override val isLocationOff: StateFlow<Boolean> = switch.isOff
    override val locationOffAtElapsedMillis: StateFlow<Long?> = switch.offAtElapsedMillis

    /**
     * Android said something of the switch: how it stands is read afresh, because the word can come
     * late or twice, and one still on its way as updates ended says nothing. When the provider
     * listened to is off and another is on, updates are asked of that one.
     */
    @Synchronized
    private fun locationSwitched(wentOff: Boolean = false) {
        val profile = activeProfileState.value
        if (!isListening || profile == null) return
        val provider = registrar.resolveProvider()
        val isOff = provider?.isEnabled != true
        switch.stands(isOff = isOff, wentOff = isOff || wentOff)
        if (provider != null && !isOff && provider.name != listenedProvider) startUpdates(profile)
    }

    override fun mayLeavePhone(fix: LocationFix): Boolean = !keptOnPhone.keeps(fix)

    override fun refreshPermissionStatus() {
        permissionStatusState.value = permissionReader()
    }

    @Synchronized
    override fun startUpdates(profile: RecordingEnergyProfile): LocationRegistrationResult {
        refreshPermissionStatus()
        val status = permissionStatusState.value
        val provider = if (status == LocationPermissionStatus.GRANTED_FINE) registrar.resolveProvider() else null
        removeListener()
        val result = when {
            status != LocationPermissionStatus.GRANTED_FINE -> LocationRegistrationResult.PermissionDenied(status)
            provider == null -> LocationRegistrationResult.ProviderUnavailable("No usable location provider available")
            else -> requestUpdatesWithRegistrar(provider, profile)
        }
        if (result.isTaken) {
            switchReceiver.start()
        } else {
            switchReceiver.stop()
            switch.isNotWatched()
        }
        return result
    }

    private fun requestUpdatesWithRegistrar(
        provider: ResolvedLocationProvider,
        profile: RecordingEnergyProfile
    ): LocationRegistrationResult {
        val request = buildLocationRequest(profile)
        isListening = true
        listenedProvider = provider.name
        return try {
            registrar.requestUpdates(provider.name, request, listener)
            activeProfileState.value = profile
            // Android tells a listener that its provider is off, but not that it came on between the
            // look at it and the request.
            val current = if (provider.isEnabled) provider else registrar.resolveProvider() ?: provider
            switch.stands(isOff = !current.isEnabled)
            when {
                !current.isEnabled -> LocationRegistrationResult.LocationOff
                current.name != provider.name -> startUpdates(profile)
                else -> LocationRegistrationResult.Registered
            }
        } catch (_: SecurityException) {
            isListening = false
            activeProfileState.value = null
            refreshPermissionStatus()
            LocationRegistrationResult.PermissionDenied(permissionStatusState.value)
        } catch (error: IllegalArgumentException) {
            isListening = false
            activeProfileState.value = null
            LocationRegistrationResult.ProviderUnavailable(error.message)
        }
    }

    @Synchronized
    override fun updateProfile(profile: RecordingEnergyProfile): LocationRegistrationResult =
        if (activeProfileState.value == profile && isListening && !switch.isOff.value) {
            LocationRegistrationResult.Registered
        } else {
            startUpdates(profile)
        }

    @Synchronized
    override fun stopUpdates() {
        removeListener()
        switchReceiver.stop()
        switch.isNotWatched()
    }

    private fun removeListener() {
        if (isListening) {
            runCatching { registrar.removeUpdates(listener) }
            isListening = false
        }
        activeProfileState.value = null
    }

    override fun lastKnownCoordinate(staysOnPhone: Boolean): GeoCoordinate? =
        lastKnownLocation { staysOnPhone || !keptOnPhone.keeps(it) }?.toValidCoordinate()

    override suspend fun freshLastKnownCoordinate(): GeoCoordinate? {
        keptOnPhone.awaitSettings()
        return lastKnownLocation { LocationFreshness.isFresh(it) && !keptOnPhone.keeps(it) }?.toValidCoordinate()
    }

    @SuppressLint("MissingPermission")
    private fun lastKnownLocation(mayAnswer: (Location) -> Boolean): Location? {
        refreshPermissionStatus()
        val status = permissionStatusState.value
        val manager = locationManager
        val usable: (Location?) -> Location? = { location ->
            location?.takeIf { it.toValidCoordinate() != null && mayAnswer(it) }
        }
        return when {
            status == LocationPermissionStatus.DENIED -> null
            manager == null -> usable(latestFix)
            else -> lastKnownProvidersFor(status).firstNotNullOfOrNull { provider ->
                usable(runCatching { manager.getLastKnownLocation(provider) }.getOrNull())
            } ?: usable(latestFix)
        }
    }

    override suspend fun requestFreshCoordinate(): GeoCoordinate? = keptOnPhone.whileAppIsOpen {
        freshLastKnownCoordinate() ?: fetchFreshFix()
    }

    override suspend fun requestCurrentCoordinate(): GeoCoordinate? = keptOnPhone.whileAppIsOpen {
        keptOnPhone.awaitSettings()
        lastKnownCoordinate() ?: fetchFreshFix()
    }

    private suspend fun fetchFreshFix(): GeoCoordinate? {
        val status = permissionStatusState.value
        val manager = locationManager?.takeIf { status != LocationPermissionStatus.DENIED }
        val provider = manager?.let { resolveOneShotProvider(it, status) }
        if (manager == null || provider == null) return null
        val location = oneShotLocation.find(manager, provider, status)
        val coordinate = location?.toValidCoordinate()
        if (coordinate != null) latestFix = location
        return coordinate
    }

    private fun buildLocationRequest(profile: RecordingEnergyProfile): LocationRequest {
        val minDistanceMeters = when (profile.reason) {
            RecordingEnergyReason.AUTO_PAUSED -> AUTO_PAUSE_MIN_DISTANCE_METERS
            RecordingEnergyReason.PAUSED_WATCH -> PAUSED_WATCH_MIN_DISTANCE_METERS
            else -> ACTIVE_MIN_DISTANCE_METERS
        }
        return LocationRequest.Builder(profile.updateIntervalMillis)
            .setMinUpdateIntervalMillis(profile.updateIntervalMillis)
            .setMinUpdateDistanceMeters(minDistanceMeters)
            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .apply {
                profile.endsAtElapsedMillis?.let { endsAt ->
                    setDurationMillis((endsAt - clock.monotonicMillis()).coerceAtLeast(1L))
                }
            }
            .build()
    }

    private companion object {
        const val FIX_BUFFER_CAPACITY = 64
        const val ACTIVE_MIN_DISTANCE_METERS = 0f
        const val AUTO_PAUSE_MIN_DISTANCE_METERS = 25f
        const val PAUSED_WATCH_MIN_DISTANCE_METERS = 100f

        fun readPermissionStatus(context: Context): LocationPermissionStatus {
            val hasFine = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (hasFine) return LocationPermissionStatus.GRANTED_FINE

            val hasCoarse = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            return if (hasCoarse) LocationPermissionStatus.GRANTED_COARSE else LocationPermissionStatus.DENIED
        }
    }
}

/** What a refused registration fails a recording with; one waiting for Location has not failed. */
internal fun LocationRegistrationResult.toRecordingFailure(): RecordingFailure? = when (this) {
    LocationRegistrationResult.Registered,
    LocationRegistrationResult.LocationOff -> null
    is LocationRegistrationResult.PermissionDenied -> when (status) {
        LocationPermissionStatus.GRANTED_COARSE -> RecordingFailure.PreciseLocationRequired
        LocationPermissionStatus.DENIED,
        LocationPermissionStatus.GRANTED_FINE -> RecordingFailure.LocationDenied
    }
    is LocationRegistrationResult.ProviderUnavailable -> RecordingFailure.LocationUnavailable
}

/**
 * The platform [Location] as a [LocationFix]; a missing accuracy reads as unknown, never as exact.
 * It is stamped on the hike [clock] by its elapsed realtime, never by [Location.getTime]: that is
 * the satellites' time, which the phone's own clock may be seconds or hours away from.
 */
internal fun Location.toLocationFix(clock: HikeClock, heights: SeaLevelHeights): LocationFix {
    val height = heights.of(gpsHeight())
    return LocationFix(
        latitude = latitude,
        longitude = longitude,
        timestampEpochMillis = clock.epochMillisAt(elapsedRealtimeMillis),
        horizontalAccuracyMeters = if (hasAccuracy()) accuracy.toDouble() else Double.NaN,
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

private fun lastKnownProvidersFor(status: LocationPermissionStatus): List<String> = when (status) {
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

private fun resolveOneShotProvider(manager: LocationManager, status: LocationPermissionStatus): String? {
    val candidates = lastKnownProvidersFor(status)
    val available = manager.allProviders
    return candidates.firstOrNull {
        it in available &&
            runCatching { manager.isProviderEnabled(it) }.getOrDefault(false)
    }
        ?: candidates.firstOrNull { it in available }
}

internal fun Location.toValidCoordinate(): GeoCoordinate? = takeIf { latitude.isFinite() && longitude.isFinite() }
    ?.let { loc -> runCatching { GeoCoordinate(loc.latitude, loc.longitude) }.getOrNull() }
