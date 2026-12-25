package app.openhikes.core.testing.android

import android.os.SystemClock
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.LocationRegistrationResult
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription

/**
 * Deterministic [LocationFeed] fake for unit, journey, and UI tests.
 *
 * It also tells when every fix emitted has been handled ([hasHandledEveryFix]), so a test that moves
 * a shared clock between fixes can wait for each one first, the way a phone's fixes come seconds
 * apart and are each handled long before the next: moved on while a fix still waits in the queue,
 * the clock makes the fix look older than it is to whatever judges its age when it handles it.
 */
@Singleton
@Suppress("TooManyFunctions")
class FakeLocationFeed @Inject constructor() : LocationFeed {
    private val permissionFlow = MutableStateFlow(LocationPermissionStatus.GRANTED_FINE)
    private val fixesFlow = MutableSharedFlow<NumberedFix>(extraBufferCapacity = FIX_BUFFER_CAPACITY)
    private val activeProfileFlow = MutableStateFlow<RecordingEnergyProfile?>(null)
    private val locationOffFlow = MutableStateFlow(false)
    private val locationOffAtFlow = MutableStateFlow<Long?>(null)
    private val emittedFixCount = AtomicLong(0L)
    private val listeners = ConcurrentHashMap.newKeySet<FixListener>()

    override val permissionStatus: StateFlow<LocationPermissionStatus> = permissionFlow.asStateFlow()

    /** Each collector hears every fix emitted while it collects; one fix is handled before the next. */
    override val fixes: Flow<LocationFix> = flow {
        val listener = FixListener()
        try {
            fixesFlow
                .onSubscription {
                    listener.handledThrough = emittedFixCount.get()
                    listeners += listener
                }
                .collect { numbered ->
                    emit(numbered.fix)
                    listener.handledThrough = numbered.number
                }
        } finally {
            listeners -= listener
        }
    }
    override val activeProfile: StateFlow<RecordingEnergyProfile?> = activeProfileFlow.asStateFlow()
    override val isLocationOff: StateFlow<Boolean> = locationOffFlow.asStateFlow()
    override val locationOffAtElapsedMillis: StateFlow<Long?> = locationOffAtFlow.asStateFlow()

    /**
     * The phone's Location switch; off, a registration is taken all the same, as Android takes it.
     * The fixes after it say that it went off, at this process's elapsed realtime.
     */
    var isLocationOn: Boolean = true
        set(value) {
            field = value
            showSwitch(isOff = !value && activeProfileFlow.value != null)
        }

    private fun showSwitch(isOff: Boolean) {
        if (isOff && !locationOffFlow.value) locationOffAtFlow.value = SystemClock.elapsedRealtime()
        locationOffFlow.value = isOff
    }

    private fun marked(fix: LocationFix): LocationFix =
        locationOffAtFlow.value?.let { fix.copy(locationOffAtElapsedMillis = it) } ?: fix

    var startCount: Int = 0
        private set

    var updateProfileCount: Int = 0
        private set

    var stopCount: Int = 0
        private set

    /** The last place known, which like every position is told only while the app may read location. */
    var lastKnownCoordinateOverride: GeoCoordinate? = null

    /** Whether [lastKnownCoordinateOverride] still counts as where the hiker is now. */
    var lastKnownIsFresh: Boolean = true

    /** Whether [lastKnownCoordinateOverride] has to stay on the phone, as one the arrival check got does. */
    var lastKnownIsKeptOnPhone: Boolean = false

    /** Whether [fixes] have to stay on the phone, as those of an arrival being confirmed do. */
    var fixesAreKeptOnPhone: Boolean = false

    var currentCoordinateProvider: (suspend () -> GeoCoordinate?)? = null

    var currentCoordinateRequestCount: Int = 0
        private set

    private val mayRead: Boolean
        get() = permissionFlow.value != LocationPermissionStatus.DENIED

    override fun mayLeavePhone(fix: LocationFix): Boolean = !fixesAreKeptOnPhone

    override fun lastKnownCoordinate(staysOnPhone: Boolean): GeoCoordinate? =
        lastKnownCoordinateOverride?.takeIf { mayRead && (staysOnPhone || !lastKnownIsKeptOnPhone) }

    override suspend fun requestCurrentCoordinate(): GeoCoordinate? {
        currentCoordinateRequestCount += 1
        return lastKnownCoordinate() ?: currentCoordinateProvider?.takeIf { mayRead }?.invoke()
    }

    override suspend fun freshLastKnownCoordinate(): GeoCoordinate? = lastKnownCoordinate()?.takeIf { lastKnownIsFresh }

    override suspend fun requestFreshCoordinate(): GeoCoordinate? {
        currentCoordinateRequestCount += 1
        return freshLastKnownCoordinate() ?: currentCoordinateProvider?.takeIf { mayRead }?.invoke()
    }

    fun setPermission(status: LocationPermissionStatus) {
        permissionFlow.value = status
    }

    suspend fun emitFix(fix: LocationFix) {
        fixesFlow.emit(NumberedFix(emittedFixCount.incrementAndGet(), marked(fix)))
    }

    /** Emits [fix] unless the buffer is full; a fix it could not take is not waited for. */
    fun tryEmitFix(fix: LocationFix): Boolean = synchronized(emittedFixCount) {
        val number = emittedFixCount.get() + 1
        fixesFlow.tryEmit(NumberedFix(number, marked(fix))).also { emitted -> if (emitted) emittedFixCount.set(number) }
    }

    /** Whether everything collecting [fixes] has finished handling every fix emitted while it did. */
    fun hasHandledEveryFix(): Boolean {
        val emitted = emittedFixCount.get()
        return listeners.all { it.handledThrough >= emitted }
    }

    var nextRegistrationResult: LocationRegistrationResult = LocationRegistrationResult.Registered

    override fun refreshPermissionStatus() = Unit

    override fun startUpdates(profile: RecordingEnergyProfile): LocationRegistrationResult {
        startCount += 1
        return register(profile)
    }

    override fun updateProfile(profile: RecordingEnergyProfile): LocationRegistrationResult {
        updateProfileCount += 1
        return register(profile)
    }

    private fun register(profile: RecordingEnergyProfile): LocationRegistrationResult {
        val answer = nextRegistrationResult
        val result = if (answer.isTaken && !isLocationOn) LocationRegistrationResult.LocationOff else answer
        activeProfileFlow.value = if (result.isTaken) profile else null
        showSwitch(isOff = result == LocationRegistrationResult.LocationOff)
        return result
    }

    override fun stopUpdates() {
        stopCount += 1
        activeProfileFlow.value = null
        locationOffFlow.value = false
    }

    private class NumberedFix(val number: Long, val fix: LocationFix)

    private class FixListener {
        @Volatile
        var handledThrough: Long = 0L
    }

    companion object {
        private const val FIX_BUFFER_CAPACITY = 64
    }
}
