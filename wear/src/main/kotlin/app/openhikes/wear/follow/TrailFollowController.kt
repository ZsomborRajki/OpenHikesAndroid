package app.openhikes.wear.follow

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchTrailFollower
import app.openhikes.wear.trail.WatchTrailRepository
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
    val distanceUnit: DistanceUnit,
    val reading: WatchFollowReading,
    val cue: ShownJunctionCue? = null
)

/**
 * Starts and keeps the system's foreground service while the watch follows a trail, so fixes and
 * taps go on with the screen off.
 */
interface FollowServiceStarter {
    /** Called only from the app on screen: Android starts a `location` service only from there. */
    fun start()

    /** The follow is over. The system's service stops itself on [TrailFollowController.state]. */
    fun stop()
}

/**
 * Follows one kept trail with the watch's own location, by the phone's rules
 * ([WatchTrailFollower]), and taps the wrist before each junction.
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
    private val clock: OpenHikesClock,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val lock = Any()
    private val mutableState = MutableStateFlow<TrailFollowState?>(null)
    private val watchingShelf = AtomicBoolean(false)

    /** The follow under way; read and replaced only under [lock]. */
    private var session: Session? = null
    private var cueCount = 0

    /** One follow: its rules and the collection of its fixes, which ends with it. */
    private class Session(val follower: WatchTrailFollower) {
        var fixes: Job? = null
    }

    val state: StateFlow<TrailFollowState?> = mutableState.asStateFlow()

    /**
     * Follows [hikeId], ending any other follow. `false` when the watch does not keep that trail
     * or precise location is not allowed, in which case nothing starts.
     *
     * Everything that starts or ends a follow (this, [stop], the trail's removal, the end of the
     * trail, the fixes ending for good) happens under one lock, so a removal that crosses a start
     * can never leave location running for a follow no longer shown.
     */
    fun start(hikeId: String): Boolean {
        watchShelf()
        synchronized(lock) {
            // Admitted by the repository, which refuses a trail the write under way drops.
            val trail = trails.startFollowing(hikeId) { it.isFollowable && location.hasPreciseLocation() }
                ?: return false
            val started = Session(WatchTrailFollower(trail, startedAtEpochMillis = clock.now().toEpochMilli()))
            endLocked(releaseTrail = false)
            session = started
            mutableState.value =
                TrailFollowState(trail.hikeId, trail.title, trail.distanceUnit, started.follower.reading)
            service.start()
            started.fixes = scope.launch {
                location.fixes().collect { fix -> onFix(started, fix) }
                // The fixes ended by themselves (no location provider, or permission gone): a
                // follow that can no longer move is over rather than left on screen.
                synchronized(lock) { if (session === started) endLocked() }
            }
        }
        return true
    }

    fun stop() {
        synchronized(lock) { endLocked() }
    }

    /**
     * The app came back to the front after its fixes may have stopped: let go of the last
     * position, as the phone does, so the next fix is matched afresh.
     */
    fun resumeAfterGap() {
        synchronized(lock) { session?.follower?.resumeAfterGap() }
    }

    fun dismissCue(id: Int) {
        mutableState.update { current -> if (current?.cue?.id == id) current.copy(cue = null) else current }
    }

    private fun endLocked(releaseTrail: Boolean = true) {
        session?.fixes?.cancel()
        session = null
        mutableState.value = null
        if (releaseTrail) trails.stopFollowing()
        service.stop()
    }

    private fun onFix(following: Session, fix: LocationFix) {
        val cue = synchronized(lock) {
            if (session !== following) return
            val follower = following.follower
            val cue = follower.onFix(fix, clock.now().toEpochMilli(), junctionWarningsEnabled = true)
            val shown = cue?.let { ShownJunctionCue(++cueCount, it) }
            mutableState.update { current ->
                current?.copy(reading = follower.reading, cue = shown ?: current.cue)
            }
            if (follower.reading.hasReachedEnd) {
                // The end of the trail: nothing more to match, so the location and the service go.
                following.fixes?.cancel()
                service.stop()
            }
            cue
        }
        cue?.let(tapper::tap)
    }

    private fun stopIfFollowing(hikeId: String) {
        synchronized(lock) { if (session?.follower?.trail?.hikeId == hikeId) endLocked() }
    }

    private fun watchShelf() {
        if (!watchingShelf.compareAndSet(false, true)) return
        scope.launch {
            trails.shelf.collect { shelf ->
                val followed = mutableState.value?.hikeId ?: return@collect
                if (shelf != null && shelf.trail(followed) == null) stopIfFollowing(followed)
            }
        }
    }
}
