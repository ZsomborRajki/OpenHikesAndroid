package app.openhikes.core.location

import android.database.SQLException
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.ArmedHikeState
import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.ArmedTrailStore
import app.openhikes.core.model.BackgroundLocationAccessSource
import app.openhikes.core.model.Hike
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.TrailArming
import app.openhikes.core.model.TrailArrivalDecision
import app.openhikes.core.model.TrailArrivalOutcome
import app.openhikes.core.model.TrailArrivalReason
import app.openhikes.core.model.TrailArrivalWatch
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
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
fun interface TrailArrivalNotifier {
    fun notifyArrival(armed: ArmedTrail)
}

/**
 * *Background Trail Tracking*: starts following the trail the hiker last opened when they arrive
 * at it, while OpenHikes is closed. Off until the hiker turns it on in Settings.
 *
 * ## How the arrival is noticed
 *
 * The phone's own fused location delivers fixes to [TrailArrivalWatch] through a broadcast, at
 * most every half hour while the app is in the background (Android's throttle), sooner when another
 * app's request makes a fix anyway. Each fix is judged by [TrailArrivalDecision] against the armed
 * trail's simplified line, kept on the phone ([ArmedTrailStore]), so a fix nowhere near the trail
 * costs a comparison and nothing else. Android lets an app start a foreground service from a
 * location delivery, so a fix at the line starts the walk in the same `location` foreground
 * service a walk started on screen uses, with its ongoing notification.
 *
 * No Google Play services: the platform `LocationManager` does this alone, so the feature works on
 * every Android phone and only `:core:wearable` touches Play services.
 *
 * ## What it arms, and when it lets go
 *
 * [TrailArming] owns those rules. This class only feeds it: the switch, the trail screen opened
 * ([TrailWalkController.openedTrail]), the armed hike as the library has it, walks that start, and
 * Android's grant, read again whenever the app comes forward, Settings resumes, or a fix arrives.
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
    private val notifier: TrailArrivalNotifier,
    private val clock: OpenHikesClock,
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
            try {
                mutex.withLock { loadLocked() }
            } finally {
                loaded.complete(Unit)
            }
            launch { observeSwitch() }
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
            armingFlow.value = armingFlow.value.withAccess(accessSource.current())
            isWatching = null
            applyWatchLocked()
        }
    }

    override fun refreshAccess() {
        applicationScope.launch {
            loaded.await()
            update { it.withAccess(accessSource.current()) }
        }
    }

    /**
     * Judges [fix], delivered while OpenHikes may be closed, and starts the walk when the hiker has
     * arrived. Returns once the walk is started or the fix is set aside, so the broadcast that
     * brought it can finish.
     */
    suspend fun onBackgroundFix(fix: LocationFix) {
        start()
        loaded.await()
        mutex.withLock {
            setLocked(armingFlow.value.withAccess(accessSource.current()))
            val arming = armingFlow.value
            var decision = TrailArrivalDecision(
                isSwitchOn = arming.isSwitchOn,
                access = arming.access,
                armed = arming.armed,
                fix = fix,
                nowEpochMillis = clock.now().toEpochMilli(),
                isRecording = recordingController.state.value.isActive,
                walkedHikeId = trailWalkController.sessionState.value.walkedHikeId
            )
            var hike: Hike? = null
            if (decision.outcome == TrailArrivalOutcome.ReadHike) {
                val armed = arming.armed ?: return@withLock
                // A process started by this fix has restored neither a walk nor a recording yet.
                trailWalkController.restoreAtLaunch()
                // A library that can't be read decides nothing; the next fix at the line asks again.
                hike = readHike(armed).getOrElse { return@withLock }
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
            actOnLocked(outcome)
        }
    }

    private suspend fun actOnLocked(outcome: TrailArrivalOutcome) {
        when (outcome) {
            is TrailArrivalOutcome.StartWalk -> startWalkLocked()
            is TrailArrivalOutcome.StandDown -> setLocked(armingFlow.value.stoodDown())
            TrailArrivalOutcome.Suspend -> applyWatchLocked()
            is TrailArrivalOutcome.KeepWatching, TrailArrivalOutcome.ReadHike -> Unit
        }
    }

    private suspend fun startWalkLocked() {
        val armed = armingFlow.value.armed ?: return
        when (trailWalkController.startOnArrival(armed.hikeId)) {
            TrailArrivalStart.STARTED -> setLocked(armingFlow.value.walkStarted(armed.hikeId))
            TrailArrivalStart.SERVICE_REFUSED -> {
                notifier.notifyArrival(armed)
                setLocked(armingFlow.value.stoodDown())
            }
            TrailArrivalStart.NOT_STARTED -> Unit
        }
    }

    /** The armed hike as the library has it now: `null` once deleted, a failure when unreadable. */
    private suspend fun readHike(armed: ArmedTrail): Result<Hike?> = try {
        Result.success(hikeRepository.observeHike(armed.hikeId).first())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: SQLException) {
        Result.failure(error)
    } catch (error: IOException) {
        Result.failure(error)
    } catch (error: IllegalStateException) {
        Result.failure(error)
    }

    private suspend fun loadLocked() {
        val isOn = try {
            userSettingsRepository.userSettings.first().backgroundTrailTrackingEnabled
        } catch (_: IOException) {
            false
        }
        val stored = store.read()
        if (!isOn && stored != null) store.write(null)
        armingFlow.value = TrailArming(
            isSwitchOn = isOn,
            access = accessSource.current(),
            armed = stored.takeIf { isOn }
        )
        applyWatchLocked()
    }

    private suspend fun observeSwitch() {
        userSettingsRepository.userSettings
            .map { it.backgroundTrailTrackingEnabled }
            .distinctUntilChanged()
            .catch { }
            .collect { isOn ->
                update { current ->
                    val switched = current.switched(isOn).withAccess(accessSource.current())
                    val opened = trailWalkController.openedTrail.value
                    if (isOn && !current.isSwitchOn && opened != null) {
                        switched.opened(opened.hike, now(), freshVisit = true)
                    } else {
                        switched
                    }
                }
            }
    }

    private suspend fun observeOpenedTrail() {
        trailWalkController.openedTrail.filterNotNull().collect { opened ->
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
            .collect { (hikeId, hike) -> update { it.armedHikeChanged(hikeId, hike, now()) } }
    }

    private suspend fun observeWalks() {
        trailWalkController.sessionState
            .map { it.walkedHikeId }
            .distinctUntilChanged()
            .filterNotNull()
            .collect { hikeId -> update { it.walkStarted(hikeId) } }
    }

    private suspend fun update(transform: (TrailArming) -> TrailArming) {
        mutex.withLock { setLocked(transform(armingFlow.value)) }
    }

    /** Publishes [next], stores its armed trail when that changed, and asks the phone to match. */
    private suspend fun setLocked(next: TrailArming) {
        val previous = armingFlow.value
        armingFlow.value = next
        if (next.armed != previous.armed) store.write(next.armed)
        applyWatchLocked()
    }

    private fun applyWatchLocked() {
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
