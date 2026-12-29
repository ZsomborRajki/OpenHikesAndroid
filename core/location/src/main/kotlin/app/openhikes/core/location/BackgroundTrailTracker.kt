package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.ArmedHikeState
import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.ArmedTrailStore
import app.openhikes.core.model.BackgroundAllowancesSource
import app.openhikes.core.model.BackgroundLocationAccessSource
import app.openhikes.core.model.Hike
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.TrailArming
import app.openhikes.core.model.TrailArrivalDecision
import app.openhikes.core.model.TrailArrivalOutcome
import app.openhikes.core.model.TrailArrivalReason
import app.openhikes.core.model.TrailArrivalWatch
import app.openhikes.core.model.UserSettings
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What Settings shows of *Background Trail Tracking*, and the hook it calls when the hiker comes
 * back from Android's settings, where location access may have changed.
 */
interface BackgroundTrailTracking {
    val arming: StateFlow<TrailArming>

    /** Reads Android's location grant again and starts or stops watching to match. */
    fun refreshAccess()
}

/** Tells the hiker they reached the armed trail when the walk could not start by itself. */
interface TrailArrivalNotifier {
    fun notifyArrival(armed: ArmedTrail)

    fun cancel()
}

internal const val TRACKING_READ_RETRY_MILLIS = 5_000L

/** Pause tracking on a read error and try again without waiting for the app to restart. */
internal fun UserSettingsRepository.observeTrackingSettings(): Flow<UserSettings?> {
    val settings: Flow<UserSettings?> = trackingSettings
    return settings.retryWhen { cause, _ ->
        if (cause !is IOException) return@retryWhen false
        emit(null)
        delay(TRACKING_READ_RETRY_MILLIS)
        true
    }
}

/**
 * *Background Trail Tracking*: starts following the trail the hiker last opened once they set off
 * along it, while OpenHikes is closed. Off until the hiker turns it on in Settings.
 *
 * ## How the arrival is noticed
 *
 * The platform `LocationManager` delivers fixes to [TrailArrivalWatch] through a broadcast, a few
 * times an hour while the app is in the background (Android's throttle), sooner when another app's
 * request makes a fix anyway. Each fix is judged by [TrailArrivalDecision] against the armed
 * trail's simplified line, kept on the phone ([ArmedTrailStore]), so a fix nowhere near the trail
 * costs a comparison and nothing else, and a fix well away from it marks the hiker as having left
 * ([TrailArming.seenAway]), which an arrival needs.
 *
 * ## An arrival is not a walk
 *
 * A delivery is one fix, usually from Wi-Fi or a cell tower, with no speed: it can place the hiker
 * near the trail, never show them walking it. So an arrival only asks
 * [TrailWalkController.confirmArrival] to watch, on GPS in the `location` foreground service with a
 * notification saying the hiker is near the trail, for them to set off along it the way the open
 * trail screen does (`ArrivalConfirmation`). The walk starts once they have; otherwise the service
 * gives up after a short while, and the arrival leaves nothing behind. Either way the arming is
 * marked as arrived, so a hiker parked beside the trail pays for one confirmation, not one per
 * delivery, until a fix sees them away again.
 *
 * ## The few seconds Android allows, and what they rest on
 *
 * A closed app may start a foreground service only in the moments Android exempts. A location
 * delivered to a `PendingIntent` is one, but not a documented one: the published list of
 * exemptions (developer.android.com, "Restrictions on starting a foreground service from the
 * background") names geofencing and activity-recognition events, not `LocationManager`
 * deliveries. What makes it work is AOSP's `LocationProviderManager`, which sends every
 * `PendingIntent` delivery with a temporary allowlist of about ten seconds
 * (`TEMPORARY_APP_ALLOWLIST_DURATION_MS`, reason `REASON_LOCATION_PROVIDER`) that permits a
 * foreground service start, and, with `ACCESS_BACKGROUND_LOCATION` held, a `location`-type one
 * (`ForegroundServiceTypePolicy`). That is platform behavior, not a promise: a phone maker or a
 * later Android can change it, and an app whose battery use the hiker restricted gets no such
 * deliveries at all. So:
 * - Everything inside the window is as short as correctness allows, and in this order: the stored
 *   arming (already loading since the process started), then, only for a fix at the line, the walk
 *   saved before the process ended and the armed hike, read side by side, then the journal check
 *   for a recording cut off with the process, and then the service is asked for, before the line's
 *   profile is built. Nothing is written to the library before the service runs.
 * - When Android refuses the service anyway, [TrailArrivalNotifier] posts a *You're at* notice
 *   that opens the trail, whose screen starts following as it always does.
 * - Settings promises no start time, and says so when notifications are off (a walk nobody could
 *   see is never started: nothing is watched for) or battery use is restricted.
 *
 * Play services geofencing is the documented exemption, but needs Play services and would make
 * `:core:location` the second module to touch them; the platform's `addProximityAlert` is one
 * circle per alert and rests on the same undocumented allowlist (`REASON_GEOFENCING`). Neither is
 * better for a line-shaped trail on every Android phone.
 *
 * ## What it arms, and when it lets go
 *
 * [TrailArming] owns those rules. This class only feeds it: the switch, the trail screen opened
 * ([TrailWalkController.openedTrail]), the armed hike as the library has it, walks that start, and
 * Android's grants, read again whenever the app comes forward, Settings resumes, or a fix arrives.
 *
 * ## A library that could not be opened
 *
 * On a launch whose hike library is a temporary stand-in ([LibraryStorage]), the stand-in is empty:
 * the armed hike reads as gone though it is still on disk. So on such a launch the tracker forgets
 * nothing, arms nothing, and starts nothing from what the library says: a deleted-looking armed
 * hike keeps its arming, a fix at the line confirms no arrival, and a trail screen or walk changes
 * no arming. The stored arming waits, untouched, for a launch that can read the library. A fix
 * well away from the line still marks the hiker as away, which says nothing about the library.
 *
 * ## Reboots and updates
 *
 * Android forgets the location request when the phone restarts or the app is updated. The armed
 * trail is stored, so the boot and package-replaced receiver, like any start of the process, calls
 * [start], which asks for deliveries again whenever the stored arming still watches.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
class BackgroundTrailTracker @Inject constructor(
    private val userSettingsRepository: UserSettingsRepository,
    private val hikeRepository: HikeRepository,
    private val trailWalkController: TrailWalkController,
    private val recordingController: RecordingController,
    private val store: ArmedTrailStore,
    private val watch: TrailArrivalWatch,
    private val accessSource: BackgroundLocationAccessSource,
    private val allowancesSource: BackgroundAllowancesSource,
    private val notifier: TrailArrivalNotifier,
    private val clock: HikeClock,
    private val libraryStorage: LibraryStorage,
    @ApplicationScope private val applicationScope: CoroutineScope
) : BackgroundTrailTracking {
    private val mutex = Mutex()
    private val armingFlow = MutableStateFlow(TrailArming())
    private val started = AtomicBoolean(false)
    private val loaded = CompletableDeferred<Unit>()

    /** The last visit of [TrailWalkController.openedTrail] seen, to tell a fresh open from an update. */
    private var lastVisit: Long? = null

    /** What the phone was last asked for; `null` in a new process, where a stale request may linger. */
    private var isWatching: Boolean? = null

    override val arming: StateFlow<TrailArming> = armingFlow.asStateFlow()

    /** Loads the stored arming, asks for deliveries if it still watches, and starts following changes. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            launch { observeSwitch() }
            loaded.await()
            launch { observeOpenedTrail() }
            launch { observeArmedHike() }
            launch { observeWalks() }
        }
    }

    /** Waits until the stored arming is loaded and the phone asked for deliveries again if it watches. */
    suspend fun rearm() {
        start()
        loaded.await()
        mutex.withLock {
            armingFlow.value = armingFlow.value.withAccess(accessSource.current(), allowancesSource.current())
            isWatching = null
            applyWatchLocked()
        }
    }

    override fun refreshAccess() {
        applicationScope.launch {
            loaded.await()
            // The delivery can still hold the lock writing the arming while GPS runs.
            val confirming = trailWalkController.sessionState.value.isConfirmingArrival
            if (confirming && (!allowancesSource.current().notifications || !accessSource.current().canWatch)) {
                trailWalkController.dismissArrival()
            }
            update { it.withAccess(accessSource.current(), allowancesSource.current()) }
        }
    }

    /**
     * Judges [fix], delivered while OpenHikes may be closed, and starts confirming an arrival when
     * the hiker is at the trail. Returns once the service is asked for or the fix is set aside, so
     * the broadcast that brought it can finish.
     */
    suspend fun onBackgroundFix(fix: LocationFix) {
        start()
        loaded.await()
        mutex.withLock {
            setLocked(armingFlow.value.withAccess(accessSource.current(), allowancesSource.current()))
            val arming = armingFlow.value
            var decision = TrailArrivalDecision(
                isSwitchOn = arming.isSwitchOn,
                access = arming.access,
                armed = arming.armed,
                fix = clock.placed(fix),
                nowEpochMillis = clock.now().toEpochMilli(),
                allowances = arming.allowances,
                isRecording = recordingController.state.value.isActive,
                walkedHikeId = trailWalkController.sessionState.value.walkedHikeId
            )
            val generation = arming.armed?.let { hikeRepository.hikeGeneration(it.hikeId) }
            var hike: Hike? = null
            if (decision.outcome == TrailArrivalOutcome.ReadHike) {
                val armed = arming.armed ?: return@withLock
                // A process started by this fix has restored neither a walk nor a recording yet;
                // the walk and the armed hike are read side by side to keep the window short.
                val read = coroutineScope {
                    val restored = async { trailWalkController.restoreAtLaunch() }
                    hikeRepository.readTrailForWalk(armed.hikeId).also { restored.await() }
                }
                // A library that can't be read decides nothing; the next fix at the line asks again.
                if (generation != hikeRepository.hikeGeneration(armed.hikeId)) return@withLock
                hike = read.getOrElse { return@withLock }
                // A temporary stand-in lacks every hike: its "gone" is no answer, so nothing changes or starts.
                if (!libraryStorage.isDurable()) return@withLock
                decision = decision.copy(
                    isRecording = recordingController.hasUnsettledRecording(),
                    walkedHikeId = trailWalkController.sessionState.value.walkedHikeId,
                    hike = ArmedHikeState.of(hike)
                )
            }
            var outcome = decision.outcome
            if (outcome == TrailArrivalOutcome.KeepWatching(TrailArrivalReason.LINE_CHANGED) && hike != null) {
                setLocked(armingFlow.value.armedHikeChanged(hike.id, hike, decision.nowEpochMillis))
                outcome = decision.copy(armed = armingFlow.value.armed).outcome
            }
            actOnLocked(outcome, hike, generation)
        }
    }

    private suspend fun actOnLocked(outcome: TrailArrivalOutcome, hike: Hike?, generation: Long?) {
        when (outcome) {
            is TrailArrivalOutcome.ConfirmArrival -> hike?.let { confirmArrivalLocked(it, generation) }
            TrailArrivalOutcome.SeenAway -> setLocked(armingFlow.value.seenAway())
            is TrailArrivalOutcome.StandDown -> setLocked(armingFlow.value.stoodDown())
            TrailArrivalOutcome.Suspend -> applyWatchLocked()
            is TrailArrivalOutcome.KeepWatching, TrailArrivalOutcome.ReadHike -> Unit
        }
    }

    private suspend fun confirmArrivalLocked(hike: Hike, generation: Long?) {
        val armed = armingFlow.value.armed?.takeIf { it.hikeId == hike.id } ?: return
        val result = trailWalkController.confirmArrival(hike, generation)
        // The controller can finish on another dispatcher before this delivery resumes.
        if (generation != hikeRepository.hikeGeneration(hike.id)) return
        when (result) {
            // Arrived: until a fix sees the hiker away again, being here is no new arrival.
            TrailArrivalStart.CONFIRMING -> setLocked(armingFlow.value.arrived())
            TrailArrivalStart.SERVICE_REFUSED -> {
                notifier.notifyArrival(armed)
                setLocked(armingFlow.value.stoodDown())
            }
            TrailArrivalStart.NOT_STARTED -> Unit
        }
    }

    private suspend fun observeSwitch() {
        var needsLoad = true
        userSettingsRepository.observeTrackingSettings()
            .map { it?.backgroundTrailTrackingEnabled }
            .distinctUntilChanged()
            .collect { isOn ->
                // Stop a check at once, then again after any fix being judged meanwhile.
                if (isOn != true) trailWalkController.dismissArrival()
                mutex.withLock {
                    if (isOn != true) trailWalkController.dismissArrival()
                    if (isOn == null) {
                        // This process cannot watch. Only an explicit off may erase the stored trail.
                        armingFlow.value = TrailArming()
                        applyWatchLocked()
                    } else {
                        applySwitchLocked(isOn, needsLoad)
                    }
                }
                needsLoad = isOn == null
                loaded.complete(Unit)
            }
    }

    private suspend fun applySwitchLocked(isOn: Boolean, needsLoad: Boolean) {
        if (needsLoad) {
            val stored = store.read()
            if (!isOn && stored != null) store.write(null)
            armingFlow.value = TrailArming(isSwitchOn = isOn, armed = stored.takeIf { isOn })
        }
        if (!isOn) notifier.cancel()
        val current = armingFlow.value
        val switched = current.switched(isOn).withAccess(accessSource.current(), allowancesSource.current())
        val opened = trailWalkController.openedTrail.value
        val turnedOn = isOn && (needsLoad || !current.isSwitchOn)
        val next = if (turnedOn && opened != null && libraryStorage.isDurable()) {
            switched.opened(opened.hike, now(), freshVisit = true)
        } else {
            switched
        }
        val walking = trailWalkController.sessionState.value.walkedHikeId
        setLocked(if (walking != null && libraryStorage.isDurable()) next.walkStarted(walking) else next)
    }

    private suspend fun observeOpenedTrail() {
        trailWalkController.openedTrail.filterNotNull().collect { opened ->
            if (!libraryStorage.isDurable()) return@collect
            val fresh = opened.visit != lastVisit
            lastVisit = opened.visit
            update { current ->
                val next = current.opened(opened.hike, now(), freshVisit = fresh)
                // A screen opened on the trail being walked arms nothing: that walk spends it.
                if (trailWalkController.sessionState.value.walkedHikeId == opened.hike.id) {
                    next.walkStarted(opened.hike.id)
                } else {
                    next
                }
            }
        }
    }

    private suspend fun observeArmedHike() {
        armingFlow
            .map { it.armed?.hikeId }
            .distinctUntilChanged()
            .flatMapLatest { hikeId ->
                if (hikeId == null) {
                    emptyFlow()
                } else {
                    hikeRepository.observeHike(hikeId).map { hikeId to it }.catch { }
                }
            }
            .collect { (hikeId, hike) ->
                // On a temporary launch the armed hike reads as deleted while it is still on disk.
                if (libraryStorage.isDurable()) update { it.armedHikeChanged(hikeId, hike, now()) }
            }
    }

    private suspend fun observeWalks() {
        trailWalkController.sessionState
            .map { it.walkedHikeId }
            .distinctUntilChanged()
            .filterNotNull()
            .collect { hikeId ->
                update { current ->
                    notifier.cancel()
                    if (libraryStorage.isDurable()) current.walkStarted(hikeId) else current
                }
            }
    }

    private suspend fun update(transform: suspend (TrailArming) -> TrailArming) {
        mutex.withLock { setLocked(transform(armingFlow.value)) }
    }

    /** Publishes [next], stores its armed trail when that changed, and asks the phone to match. */
    private suspend fun setLocked(next: TrailArming) {
        val previous = armingFlow.value
        armingFlow.value = next
        val armedId = next.armed?.hikeId
        if (armedId != null && armedId != previous.armed?.hikeId) notifier.cancel()
        if (next.armed != previous.armed) store.write(next.armed)
        applyWatchLocked()
    }

    private suspend fun applyWatchLocked() {
        // A delivery or rearm can discover the loss too, even if Settings never opens.
        if (!armingFlow.value.canWatch) trailWalkController.dismissArrival()
        val shouldWatch = armingFlow.value.watches
        when {
            shouldWatch && isWatching != true -> isWatching = watch.watch()
            !shouldWatch && isWatching != false -> {
                watch.stopWatching()
                isWatching = false
            }
        }
    }

    private fun now(): Long = clock.now().toEpochMilli()
}
