package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.model.isWalkLiveAt
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Publishes live trail-following progress into [WidgetSnapshotStore] for both the selected trail
 * and any matching pinned trail snapshot while suppressing redundant widget redraws during active
 * recordings via [WidgetUpdateDispatcher.requestTrailWidgetUpdateUnlessRecording].
 */
@Singleton
class TrailWalkWidgetSync @Inject constructor(
    private val trailWalkController: TrailWalkController,
    private val hikeRepository: HikeRepository,
    private val snapshotStore: WidgetSnapshotStore,
    private val updateDispatcher: WidgetUpdateDispatcher,
    private val clock: OpenHikesClock,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val syncMutex = Mutex()
    private var lastWalkedHikeId: HikeId? = null
    private var lastWalkPhase: TrailWalkPhase? = null
    private var lastPublishedAtElapsedMillis: Long? = null
    private var lastPublishedWallClockAtBoot: Long = 0L

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            combine(
                trailWalkController.sessionState,
                trailWalkController.progressState,
                heartbeats()
            ) { session, progress, _ ->
                WalkSyncInput(session = session, progress = progress)
            }.collect { input ->
                handleUpdate(input)
            }
        }
    }

    /**
     * While a walk is being followed, a beat every [TrailWidgetPolicy.WALK_HEARTBEAT_MILLIS]: a
     * hiker standing still sends no new progress, yet the walk is still followed, and a payload
     * left unwritten past [TrailWidgetPolicy.WALK_LIVE_FOR_MILLIS] would read as one nobody
     * follows. A phone without a fix may sleep through the delay even with the service running.
     * [forRedraw] checks the live walk before a widget treats that silence as an interruption.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun heartbeats(): Flow<Long> = trailWalkController.sessionState
        .map { it.isWalkActive && it.phase == TrailWalkPhase.FOLLOWING }
        .distinctUntilChanged()
        .flatMapLatest { following ->
            if (following) {
                flow {
                    var beat = 0L
                    emit(beat)
                    while (true) {
                        delay(TrailWidgetPolicy.WALK_HEARTBEAT_MILLIS)
                        beat += 1
                        emit(beat)
                    }
                }
            } else {
                flowOf(0L)
            }
        }

    /**
     * A widget may draw before the first heartbeat after sleep. Only the same running walk can
     * vouch for a quiet snapshot. Keep the fix's own time and leave the file untouched.
     */
    fun forRedraw(snapshot: SharedTrailSnapshot, nowEpochMillis: Long): SharedTrailSnapshot {
        val walk = snapshot.walk ?: return snapshot
        val session = trailWalkController.sessionState.value
        val following = !snapshot.isWalkLiveAt(nowEpochMillis) &&
            session.isRunning &&
            session.walkedHikeId == snapshot.hikeId &&
            session.walkStartedAtEpochMillis == walk.startedAtEpochMillis
        return if (following) {
            snapshot.copy(
                updatedAtEpochMillis = nowEpochMillis,
                walk = walk.copy(activeSeconds = trailWalkController.activeSeconds())
            )
        } else {
            snapshot
        }
    }

    internal suspend fun handleUpdate(input: WalkSyncInput) {
        syncMutex.withLock { publishIfDue(input) }
    }

    /**
     * The wall clock was changed: writes the walk's snapshot on it, unless one was since. Put
     * forward, the clock would otherwise make a snapshot just written look like one nobody has
     * written for a while. Whether it had the widgets drawn.
     */
    internal suspend fun onWallClockChanged(): Boolean = syncMutex.withLock {
        publishIfDue(
            WalkSyncInput(
                session = trailWalkController.sessionState.value,
                progress = trailWalkController.progressState.value
            )
        )
    }

    /** Called holding [syncMutex]. Whether it had the widgets drawn. */
    private suspend fun publishIfDue(input: WalkSyncInput): Boolean {
        val session = input.session
        val walkedId = session.walkedHikeId
        val phase = session.phase
        val now = clock.nowEpochMillis()
        // Elapsed realtime: a wall clock put back an hour would keep the widget still for the hour.
        val nowElapsed = clock.monotonicMillis()

        if (!session.isWalkActive || walkedId == null || phase == null) {
            val endedHikeId = lastWalkedHikeId
            lastWalkedHikeId = null
            lastWalkPhase = null
            lastPublishedAtElapsedMillis = null
            return endedHikeId != null && clearWalkProgressFromStoredSnapshots(endedHikeId, now)
        }

        val lifecycleChanged = walkedId != lastWalkedHikeId || phase != lastWalkPhase
        val intervalElapsed = lastPublishedAtElapsedMillis?.let { previous ->
            nowElapsed - previous >= TrailWidgetPolicy.WALK_SNAPSHOT_THROTTLE_MILLIS
        } ?: true
        val wallClockChanged = clock.wallClockShiftSince(lastPublishedWallClockAtBoot) != 0L

        return (lifecycleChanged || intervalElapsed || wallClockChanged) &&
            publish(walkedId, input, nowEpochMillis = now, nowElapsedMillis = nowElapsed)
    }

    private suspend fun publish(
        walkedId: HikeId,
        input: WalkSyncInput,
        nowEpochMillis: Long,
        nowElapsedMillis: Long
    ): Boolean {
        val hike = hikeRepository.observeHike(walkedId).first() ?: return false
        val snapshot = withContext(defaultDispatcher) {
            buildWalkSnapshot(
                hike = hike,
                session = input.session,
                progress = input.progress,
                activeSeconds = trailWalkController.activeSeconds(),
                nowEpochMillis = nowEpochMillis
            )
        }
        val wroteSelected = snapshotStore.updateSelectedTrail { selected ->
            snapshot.takeIf { selected == null || selected.hikeId == walkedId }
        }
        // Which hikes a widget is pinned to is the snapshot coordinator's to know: a walk only
        // carries its progress onto the snapshot of a pinned hike, never makes one.
        val wrotePinned = snapshotStore.updatePinnedTrail(walkedId) { pinned -> snapshot.takeIf { pinned != null } }
        val wroteAny = wroteSelected || wrotePinned
        lastWalkedHikeId = walkedId
        lastWalkPhase = input.session.phase
        lastPublishedAtElapsedMillis = nowElapsedMillis
        lastPublishedWallClockAtBoot = nowEpochMillis - nowElapsedMillis
        return wroteAny && updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
    }

    /**
     * Builds a snapshot for [hike] enriched with live walk progress if [hike] is currently being
     * followed, or returns `null` when [hike] is not the active walked trail.
     */
    fun buildSnapshotIfActiveWalk(hike: app.openhikes.core.model.Hike, nowEpochMillis: Long): SharedTrailSnapshot? {
        val session = trailWalkController.sessionState.value
        if (!session.isWalkActive || session.walkedHikeId != hike.id) return null
        return buildWalkSnapshot(
            hike = hike,
            session = session,
            progress = trailWalkController.progressState.value,
            activeSeconds = trailWalkController.activeSeconds(),
            nowEpochMillis = nowEpochMillis
        )
    }

    private suspend fun clearWalkProgressFromStoredSnapshots(hikeId: HikeId, nowEpochMillis: Long): Boolean {
        // Each clear is one locked read-and-write, so a route refresh saved meanwhile is kept.
        val clearedSelected = snapshotStore.updateSelectedTrail { selected ->
            selected?.takeIf { it.hikeId == hikeId && it.hasLiveWalkData() }
                ?.copy(liveFix = null, walk = null, updatedAtEpochMillis = nowEpochMillis)
        }
        val clearedPinned = snapshotStore.updatePinnedTrail(hikeId) { pinned ->
            pinned?.takeIf { it.hasLiveWalkData() }
                ?.copy(liveFix = null, walk = null, updatedAtEpochMillis = nowEpochMillis)
        }
        return (clearedSelected || clearedPinned) && updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
    }

    private fun SharedTrailSnapshot.hasLiveWalkData(): Boolean = walk != null || liveFix != null

    private fun buildWalkSnapshot(
        hike: app.openhikes.core.model.Hike,
        session: TrailWalkSessionState,
        progress: TrailWalkProgressState,
        activeSeconds: Double,
        nowEpochMillis: Long
    ): SharedTrailSnapshot {
        val profile = RouteProfile.from(hike.route)
        val matchedDistance = progress.lastMatchedDistanceMeters
        val liveFix = if (matchedDistance != null) {
            profile.coordinateAt(matchedDistance)?.let { coordinate ->
                SharedTrailSnapshot.LiveFix(
                    coordinate = coordinate,
                    distanceAlongRouteMeters = matchedDistance,
                    offRouteMeters = 0.0,
                    timestampEpochMillis = nowEpochMillis,
                    elevationMeters = profile.sampleAt(matchedDistance)?.elevationMeters
                )
            }
        } else {
            null
        }
        val walkState = when (session.phase) {
            TrailWalkPhase.FOLLOWING -> SharedTrailSnapshot.Walk.State.ACTIVE
            TrailWalkPhase.PAUSED -> SharedTrailSnapshot.Walk.State.PAUSED
            null -> SharedTrailSnapshot.Walk.State.FINISHED
        }
        val walk = SharedTrailSnapshot.Walk(
            state = walkState,
            coveredFraction = progress.coveredFraction,
            furthestDistanceMeters = matchedDistance ?: 0.0,
            activeSeconds = activeSeconds,
            startedAtEpochMillis = session.walkStartedAtEpochMillis ?: nowEpochMillis,
            secondsLeft = progress.secondsLeft,
            metersLeft = progress.metersLeft,
            ascentLeftMeters = progress.ascentLeftMeters
        )
        val snapshot = SharedTrailSnapshot.fromHike(
            hike = hike,
            updatedAtEpochMillis = nowEpochMillis,
            profile = profile,
            liveFix = liveFix,
            walk = walk
        )
        // The repository can deliver an edit before the controller ends the walk along the old line.
        val direction = progress.direction?.takeIf {
            progress.hikeId == hike.id && progress.routeRevision == snapshot.routeRevision
        } ?: return snapshot
        return snapshot.copy(walk = walk.copy(direction = direction))
    }

    internal data class WalkSyncInput(val session: TrailWalkSessionState, val progress: TrailWalkProgressState)
}
