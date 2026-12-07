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
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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
    private var lastPublishedAtMillis: Long? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            combine(
                trailWalkController.sessionState,
                trailWalkController.progressState
            ) { session, progress ->
                WalkSyncInput(session = session, progress = progress)
            }.collect { input ->
                handleUpdate(input)
            }
        }
    }

    internal suspend fun handleUpdate(input: WalkSyncInput) = syncMutex.withLock {
        val session = input.session
        val walkedId = session.walkedHikeId
        val phase = session.phase
        val now = clock.nowEpochMillis()

        if (!session.isWalkActive || walkedId == null || phase == null) {
            val endedHikeId = lastWalkedHikeId
            lastWalkedHikeId = null
            lastWalkPhase = null
            lastPublishedAtMillis = null
            if (endedHikeId != null) {
                clearWalkProgressFromStoredSnapshots(endedHikeId, now)
            }
            return@withLock
        }

        val lifecycleChanged = walkedId != lastWalkedHikeId || phase != lastWalkPhase
        val intervalElapsed = lastPublishedAtMillis?.let { previous ->
            now - previous >= TrailWidgetPolicy.WALK_SNAPSHOT_THROTTLE_MILLIS
        } ?: true

        if (!lifecycleChanged && !intervalElapsed) return@withLock

        val hike = hikeRepository.observeHike(walkedId).first() ?: return@withLock
        val snapshot = withContext(defaultDispatcher) {
            buildWalkSnapshot(
                hike = hike,
                session = session,
                progress = input.progress,
                activeSeconds = trailWalkController.activeSeconds(),
                nowEpochMillis = now
            )
        }
        val selected = snapshotStore.loadSelectedTrail()
        var wroteAny = false
        if (selected == null || selected.hikeId == walkedId) {
            snapshotStore.saveSelectedTrail(snapshot)
            wroteAny = true
        }
        if (snapshotStore.loadPinnedTrail(walkedId) != null) {
            snapshotStore.savePinnedTrail(snapshot)
            wroteAny = true
        }
        lastWalkedHikeId = walkedId
        lastWalkPhase = phase
        lastPublishedAtMillis = now
        if (wroteAny) {
            updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
        }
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

    private suspend fun clearWalkProgressFromStoredSnapshots(hikeId: HikeId, nowEpochMillis: Long) {
        var updatedAny = false
        val selected = snapshotStore.loadSelectedTrail()?.takeIf { it.hikeId == hikeId }
        if (selected != null && selected.hasLiveWalkData()) {
            snapshotStore.saveSelectedTrail(
                selected.copy(liveFix = null, walk = null, updatedAtEpochMillis = nowEpochMillis)
            )
            updatedAny = true
        }
        val pinned = snapshotStore.loadPinnedTrail(hikeId)
        if (pinned != null && pinned.hasLiveWalkData()) {
            snapshotStore.savePinnedTrail(
                pinned.copy(liveFix = null, walk = null, updatedAtEpochMillis = nowEpochMillis)
            )
            updatedAny = true
        }
        if (updatedAny) {
            updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
        }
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
            metersLeft = progress.metersLeft
        )
        return SharedTrailSnapshot.fromHike(
            hike = hike,
            updatedAtEpochMillis = nowEpochMillis,
            profile = profile,
            liveFix = liveFix,
            walk = walk
        )
    }

    internal data class WalkSyncInput(val session: TrailWalkSessionState, val progress: TrailWalkProgressState)
}
