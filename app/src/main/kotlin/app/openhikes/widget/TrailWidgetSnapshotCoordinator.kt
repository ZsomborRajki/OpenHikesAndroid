package app.openhikes.widget

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.location.RecordingWidgetSync
import app.openhikes.core.location.TrailWalkWidgetSync
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedTrailSnapshot
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * App-scoped coordinator keeping device-local widget snapshots synchronized with live recordings,
 * active trail walks, selected/pinned hike edits, deleted hike pruning, and distance-unit changes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
@Suppress("LongParameterList")
class TrailWidgetSnapshotCoordinator @Inject constructor(
    private val recordingWidgetSync: RecordingWidgetSync,
    private val trailWalkWidgetSync: TrailWalkWidgetSync,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val snapshotStore: WidgetSnapshotStore,
    private val updateDispatcher: WidgetUpdateDispatcher,
    private val clock: OpenHikesClock,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val snapshotMutex = Mutex()
    private val selectedHikeIdState = MutableStateFlow<HikeId?>(null)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        recordingWidgetSync.start()
        trailWalkWidgetSync.start()
        observeSelectedHike()
        observePinnedHikes()
        observeLibraryChanges()
        observeDistanceUnit()
    }

    fun onHikeSelected(hikeId: HikeId) {
        selectedHikeIdState.value = hikeId
    }

    private fun observeSelectedHike() {
        applicationScope.launch {
            selectedHikeIdState
                .filterNotNull()
                .distinctUntilChanged()
                .flatMapLatest { hikeId -> hikeRepository.observeHike(hikeId).distinctUntilChanged() }
                .collectLatest { hike ->
                    if (hike == null || hike.isRecording) return@collectLatest
                    publishSelectedTrailSnapshot(hike)
                }
        }
    }

    private fun observePinnedHikes() {
        applicationScope.launch {
            val observerScope = this
            val activeObservers = HashMap<HikeId, Job>()
            combine(
                snapshotStore.snapshotVersion
                    .mapLatest { snapshotStore.listPinnedHikeIds() }
                    .distinctUntilChanged(),
                selectedHikeIdState
            ) { pinnedIds, selectedId ->
                if (selectedId != null) pinnedIds - selectedId else pinnedIds
            }
                .distinctUntilChanged()
                .collect { targetIds ->
                    val removed = activeObservers.keys - targetIds
                    for (hikeId in removed) {
                        activeObservers.remove(hikeId)?.cancel()
                    }
                    for (hikeId in targetIds) {
                        if (hikeId !in activeObservers) {
                            activeObservers[hikeId] = launchPinnedHikeObserver(observerScope, hikeId)
                        }
                    }
                }
        }
    }

    private fun launchPinnedHikeObserver(scope: CoroutineScope, hikeId: HikeId): Job = scope.launch {
        hikeRepository.observeHike(hikeId)
            .distinctUntilChanged()
            .collectLatest { hike ->
                if (hike == null || hike.isRecording) return@collectLatest
                refreshPinnedTrailSnapshot(hike)
            }
    }

    private fun observeLibraryChanges() {
        applicationScope.launch {
            hikeRepository.hikes
                .map { summaries -> summaries.filterNot { it.isRecording }.mapTo(HashSet()) { it.id } }
                .distinctUntilChanged()
                .collect { validIds ->
                    pruneDeletedSnapshots(validIds)
                }
        }
    }

    private fun observeDistanceUnit() {
        applicationScope.launch {
            userSettingsRepository.userSettings
                .catch { error -> if (error !is IOException) throw error }
                .map { it.distanceUnit }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    updateDispatcher.requestTrailWidgetUpdate()
                }
        }
    }

    private suspend fun buildTrailSnapshot(
        hike: Hike,
        preserved: SharedTrailSnapshot?,
        nowEpochMillis: Long
    ): SharedTrailSnapshot = withContext(defaultDispatcher) {
        trailWalkWidgetSync.buildSnapshotIfActiveWalk(hike = hike, nowEpochMillis = nowEpochMillis)
            ?: SharedTrailSnapshot.fromHike(
                hike = hike,
                updatedAtEpochMillis = nowEpochMillis,
                liveFix = preserved?.liveFix,
                walk = preserved?.walk
            )
    }

    private suspend fun publishSelectedTrailSnapshot(hike: Hike) {
        val initialPreserved = snapshotMutex.withLock {
            val existingSelected = snapshotStore.loadSelectedTrail()?.takeIf { it.hikeId == hike.id }
            val existingPinned = snapshotStore.loadPinnedTrail(hike.id)
            existingSelected ?: existingPinned
        }
        val now = clock.nowEpochMillis()
        val candidate = buildTrailSnapshot(hike = hike, preserved = initialPreserved, nowEpochMillis = now)
        val updated = snapshotMutex.withLock {
            if (selectedHikeIdState.value != hike.id) return@withLock false
            val existingSelected = snapshotStore.loadSelectedTrail()?.takeIf { it.hikeId == hike.id }
            val existingPinned = snapshotStore.loadPinnedTrail(hike.id)
            val latestPreserved = existingSelected ?: existingPinned
            val snapshot = candidate.preservingConcurrentWalkState(
                before = initialPreserved,
                latest = latestPreserved
            )
            val selectedNeedsSave = existingSelected == null || !existingSelected.hasSameTrailContent(snapshot)
            val pinnedNeedsSave = existingPinned != null && !existingPinned.hasSameTrailContent(snapshot)
            if (selectedNeedsSave) {
                snapshotStore.saveSelectedTrail(snapshot)
            }
            if (pinnedNeedsSave) {
                snapshotStore.savePinnedTrail(snapshot)
            }
            selectedNeedsSave || pinnedNeedsSave
        }
        if (updated) {
            updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
        }
    }

    private suspend fun refreshPinnedTrailSnapshot(hike: Hike) {
        val existingBefore = snapshotMutex.withLock {
            snapshotStore.loadPinnedTrail(hike.id)
        } ?: return
        val now = clock.nowEpochMillis()
        val candidate = buildTrailSnapshot(hike = hike, preserved = existingBefore, nowEpochMillis = now)
        val updated = snapshotMutex.withLock {
            val existingPinned = snapshotStore.loadPinnedTrail(hike.id) ?: return@withLock false
            if (existingPinned.hasSameTrailContent(candidate)) return@withLock false
            val snapshot = candidate.preservingConcurrentWalkState(
                before = existingBefore,
                latest = existingPinned
            )
            snapshotStore.savePinnedTrail(snapshot)
            true
        }
        if (updated) {
            updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
        }
    }

    private suspend fun pruneDeletedSnapshots(validIds: Set<HikeId>) {
        val changed = snapshotMutex.withLock {
            var removedAny = false
            val selected = snapshotStore.loadSelectedTrail()
            if (selected != null && selected.hikeId !in validIds) {
                snapshotStore.clearSelectedTrail()
                if (selectedHikeIdState.value == selected.hikeId) {
                    selectedHikeIdState.value = null
                }
                removedAny = true
            }
            val pinnedBefore = snapshotStore.listPinnedHikeIds()
            val stalePinned = pinnedBefore - validIds
            if (stalePinned.isNotEmpty()) {
                snapshotStore.prunePinnedTrails(validIds)
                removedAny = true
            }
            removedAny
        }
        if (changed) {
            updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
        }
    }

    private fun SharedTrailSnapshot.preservingConcurrentWalkState(
        before: SharedTrailSnapshot?,
        latest: SharedTrailSnapshot?
    ): SharedTrailSnapshot = if (latest?.liveFix != before?.liveFix || latest?.walk != before?.walk) {
        copy(liveFix = latest?.liveFix, walk = latest?.walk)
    } else {
        this
    }
}
