package app.openhikes.wear.follow

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailFollower
import app.openhikes.wear.trail.WatchTrailRepository
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A junction warning on screen, numbered so dismissing one never takes down the next. */
data class ShownJunctionCue(val id: Int, val cue: JunctionCue)

/** The trail the watch is following, and what it shows. */
data class TrailFollowState(
    val hikeId: String,
    val title: String,
    val reading: WatchFollowReading,
    val cue: ShownJunctionCue? = null
)

/**
 * Starts and keeps the system's foreground service while the watch follows a trail, so fixes and
 * taps go on with the screen off.
 */
interface FollowServiceStarter {
    /**
     * Called only from the app on screen: Android starts a `location` service only from there.
     * `false` when Android refused at once; a service that starts and then cannot enter the
     * foreground says so through [TrailFollowController.onServiceRefused].
     */
    fun start(sessionId: Long = 0L): Boolean

    /** The follow is over. The system's service stops itself on [TrailFollowController.state]. */
    fun stop()
}

/**
 * Follows one kept trail with the watch's own location, by the phone's rules
 * ([WatchTrailFollower]), and taps the wrist before each junction while the phone's Junction Warnings
 * switch is on ([WatchJunctionWarningsSwitch]).
 *
 * Follows and records nothing: nothing of the walk is written, and nothing crosses to the phone.
 * Location is asked for only between [start] and [stop], and stops at the end of the trail. A
 * trail removed while it is followed (by the hiker, or because the phone no longer has it) ends
 * the follow, so nothing of it stays.
 */
@Singleton
class TrailFollowController @Inject constructor(
    private val trails: WatchTrailRepository,
    private val location: WatchLocationSource,
    private val tapper: WristTapper,
    private val service: FollowServiceStarter,
    private val junctionWarnings: WatchJunctionWarningsSwitch,
    private val clock: HikeClock,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val lock = Any()
    private val mutableState = MutableStateFlow<TrailFollowState?>(null)
    private val mutablePosition = MutableStateFlow<WatchFollowPosition?>(null)
    private val mutableTrail = MutableStateFlow<WatchTrail?>(null)
    private val mutableServiceRefusedHikeId = MutableStateFlow<String?>(null)
    private val mutableLocationLostHikeId = MutableStateFlow<String?>(null)
    private val watchingShelf = AtomicBoolean(false)

    /** The follow under way; read and replaced only under [lock]. */
    private var session: Session? = null
    private var sessionCount = 0L

    /**
     * The latest follow whose service has not yet entered the foreground, and its trail: a late
     * refusal is reported even when that follow ended meanwhile, and never for an older start.
     */
    private var pendingPromotionId: Long? = null
    private var refusableHikeId: String? = null
    private var cueCount = 0

    /** When the junction warning last raised is over; read and written only under [lock]. */
    private var cueEndsAtMillis = 0L

    /** One follow: its rules and the collection of its fixes and of the phone's switch, which ends with it. */
    private class Session(val id: Long, val follower: WatchTrailFollower) {
        var fixes: Job? = null

        /** The phone's switch as last heard; read and written only under [lock]. */
        var warnsOfJunctions = false
    }

    val state: StateFlow<TrailFollowState?> = mutableState.asStateFlow()

    /**
     * Where the hiker is, for the map alone: it changes with every fix, which [state] does not.
     * `null` before the follow's first good fix, and with no follow.
     */
    val position: StateFlow<WatchFollowPosition?> = mutablePosition.asStateFlow()

    /**
     * The trail followed, as it was when the follow began: fixes are matched against that line and
     * junctions warned of along it, also once the phone has sent a newer copy to the shelf. `null` with
     * no follow.
     */
    val trail: StateFlow<WatchTrail?> = mutableTrail.asStateFlow()

    /** The trail whose last follow start Android refused, until the next follow or stop. */
    val serviceRefusedHikeId: StateFlow<String?> = mutableServiceRefusedHikeId.asStateFlow()

    /**
     * The trail whose last follow did not start because Location was off, or ended because its
     * fixes did (Location switched off, no provider), until the next follow or stop. A follow does
     * not go on by itself when Location is back.
     */
    val locationLostHikeId: StateFlow<String?> = mutableLocationLostHikeId.asStateFlow()

    /**
     * Follows [hikeId], ending any other follow. `false` when the watch does not keep that trail,
     * precise location is not allowed, Location is off, or Android refuses to start the foreground
     * service, in which case nothing starts and nothing is pinned on the shelf.
     *
     * Everything that starts or ends a follow (this, [stop], [onServiceRefused], the trail's
     * removal, the end of the trail, the fixes ending for good) happens under one lock, so a
     * removal or late refusal that crosses a start can never leave location running for a follow
     * no longer shown, or stop a newer follow.
     */
    fun start(hikeId: String): Boolean {
        trails.shelf.value?.trail(hikeId)
            ?.takeIf { it.isFollowable && location.hasPreciseLocation() }
            ?: return false
        watchShelf()
        return synchronized(lock) {
            endLocked()
            pendingPromotionId = null
            if (!location.isLocationOn()) {
                noteNotFollowed(locationLost = hikeId)
                return@synchronized false
            }
            val sessionId = ++sessionCount
            if (!service.start(sessionId)) {
                noteNotFollowed(serviceRefused = hikeId)
                return@synchronized false
            }
            // The platform call may have let the trail's removal through: a trail no longer kept,
            // or one the write under way drops, is never followed or pinned. The service, started
            // for nothing, stops itself.
            val trail = trails.startFollowing(hikeId) { it.isFollowable }
            if (trail == null) {
                service.stop()
                return@synchronized false
            }
            noteNotFollowed()
            pendingPromotionId = sessionId
            refusableHikeId = hikeId
            val follower = WatchTrailFollower(trail, startedAtEpochMillis = clock.now().toEpochMilli())
            val started = Session(sessionId, follower)
            session = started
            mutableTrail.value = trail
            mutableState.value = TrailFollowState(trail.hikeId, trail.title, started.follower.reading)
            started.fixes = scope.launch {
                launch { junctionWarnings.isOn().collect { isOn -> onJunctionWarningsTurned(started, isOn) } }
                location.fixes().collect { fix -> onFix(started, fix) }
                // The fixes ended by themselves (Location switched off, no location provider, or
                // permission gone): a follow that can no longer move is over rather than left on
                // screen, and its trail says why.
                synchronized(lock) {
                    if (session === started) {
                        noteNotFollowed(locationLost = hikeId)
                        endLocked()
                    }
                }
            }
            true
        }
    }

    /** The service of follow [sessionId] entered the foreground: no refusal can come for it now. */
    fun onServicePromoted(sessionId: Long?) {
        synchronized(lock) { if (sessionId != null && pendingPromotionId == sessionId) pendingPromotionId = null }
    }

    /**
     * The follow service could not enter the foreground (Android refused it, or took location
     * back). Ends only the session whose start failed, never a newer follow, and notes the
     * refusal so the hiker can try again.
     */
    fun onServiceRefused(sessionId: Long? = null) {
        synchronized(lock) {
            val current = session
            val hikeId = when {
                current != null && (sessionId == null || current.id == sessionId) -> current.follower.trail.hikeId
                // The follow already ended by itself (its fixes stopped) while its service was
                // still starting: the hiker still hears of the refusal.
                current == null && sessionId != null && sessionId == pendingPromotionId -> refusableHikeId
                else -> null
            } ?: return
            pendingPromotionId = null
            endLocked()
            noteNotFollowed(serviceRefused = hikeId)
        }
    }

    fun stop() {
        synchronized(lock) {
            pendingPromotionId = null
            noteNotFollowed()
            endLocked()
        }
    }

    /**
     * The app came to the front. Fixes reach the follow with the app open or closed, so this is no
     * gap in the walk: only junction warnings parked far off the trail start again, as on the phone.
     */
    fun onAppForegrounded() {
        synchronized(lock) { session?.follower?.listenForJunctionsAgain() }
    }

    fun dismissCue(id: Int) {
        mutableState.update { current -> if (current?.cue?.id == id) current.copy(cue = null) else current }
    }

    /** Why a trail is not followed, in place of what was noted before; nothing to forget it. */
    private fun noteNotFollowed(serviceRefused: String? = null, locationLost: String? = null) {
        mutableServiceRefusedHikeId.value = serviceRefused
        mutableLocationLostHikeId.value = locationLost
    }

    private fun endLocked() {
        session?.fixes?.cancel()
        session = null
        mutableState.value = null
        mutablePosition.value = null
        mutableTrail.value = null
        trails.stopFollowing()
        service.stop()
    }

    /** Turned off, a warning on screen goes too. */
    private fun onJunctionWarningsTurned(following: Session, isOn: Boolean) {
        synchronized(lock) {
            if (session !== following) return
            following.warnsOfJunctions = isOn
            if (!isOn) mutableState.update { current -> current?.copy(cue = null) }
        }
    }

    private fun onFix(following: Session, fix: LocationFix) {
        synchronized(lock) {
            if (session !== following) return
            val follower = following.follower
            val cue = follower.onFix(clock.placed(fix), clock.now().toEpochMilli(), following.warnsOfJunctions)
            val shown = cue?.let { raiseLocked(it, readFrom = follower.position) }
            // Under the lock, so a switch turned off or a follow stopped meanwhile is never followed by a tap.
            cue?.let(tapper::tap)
            // With the wrist down the watch sleeps from fix to fix, and the wait in [raiseLocked] with it.
            val isOver = clock.monotonicMillis() >= cueEndsAtMillis
            mutableState.update { current ->
                current?.copy(reading = follower.reading, cue = shown ?: current.cue?.takeUnless { isOver })
            }
            // After what was read from it: the first fix after a lost signal must not make the old figures current.
            mutablePosition.value = follower.position
            if (follower.reading.hasReachedEnd) {
                // The end of the trail: nothing more to match, so the location and the service go.
                following.fixes?.cancel()
                service.stop()
            }
        }
    }

    /**
     * [cue] as it is shown, for [CUE_SHOWN_MILLIS] from now, whatever screen is up and whether or not it
     * is lit: raised later, the wrist must not show a turn that is behind the hiker as one ahead. It is
     * over sooner once the position it was [readFrom] is too old, as one that came late soon is.
     */
    private fun raiseLocked(cue: JunctionCue, readFrom: WatchFollowPosition?): ShownJunctionCue {
        val shown = ShownJunctionCue(++cueCount, cue)
        val now = clock.monotonicMillis()
        val shownFor = minOf(CUE_SHOWN_MILLIS, readFrom?.millisUntilStale(now) ?: CUE_SHOWN_MILLIS)
        cueEndsAtMillis = now + shownFor
        scope.launch {
            delay(shownFor)
            dismissCue(shown.id)
        }
        return shown
    }

    private fun stopIfFollowing(hikeId: String) {
        synchronized(lock) {
            if (session?.follower?.trail?.hikeId == hikeId) {
                pendingPromotionId = null
                endLocked()
            }
        }
    }

    private fun watchShelf() {
        if (!watchingShelf.compareAndSet(false, true)) return
        scope.launch {
            trails.shelf.collect { shelf ->
                if (shelf == null) return@collect
                val followed = mutableState.value?.hikeId
                if (followed != null && shelf.trail(followed) == null) stopIfFollowing(followed)
                synchronized(lock) {
                    val noted = mutableServiceRefusedHikeId.value ?: mutableLocationLostHikeId.value
                    if (noted != null && shelf.trail(noted) == null) noteNotFollowed()
                }
            }
        }
    }

    companion object {
        /** The longest a junction warning stays up unless it is tapped away. */
        const val CUE_SHOWN_MILLIS = 8_000L
    }
}
