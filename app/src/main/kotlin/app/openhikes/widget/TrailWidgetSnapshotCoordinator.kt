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
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedTrailSnapshot
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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
    private val selectedHikeIdState = MutableStateFlow<HikeId?>(null)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        recordingWidgetSync.start()
        trailWalkWidgetSync.start()
        observeSelectedHike()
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
                .flatMapLatest { hikeId -> hikeRepository.observeHike(hikeId) }
                .collect { hike ->
                    if (hike == null || hike.isRecording) return@collect
                    publishTrailSnapshot(hike = hike, updateSelected = true)
                }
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

    private suspend fun publishTrailSnapshot(hike: app.openhikes.core.model.Hike, updateSelected: Boolean) {
        val existingSelected = snapshotStore.loadSelectedTrail()?.takeIf { it.hikeId == hike.id }
        val existingPinned = snapshotStore.loadPinnedTrail(hike.id)
        val preserved = existingSelected ?: existingPinned
        val now = clock.nowEpochMillis()
        val snapshot = withContext(defaultDispatcher) {
            trailWalkWidgetSync.buildSnapshotIfActiveWalk(hike = hike, nowEpochMillis = now)
                ?: SharedTrailSnapshot.fromHike(
                    hike = hike,
                    updatedAtEpochMillis = now,
                    liveFix = preserved?.liveFix,
                    walk = preserved?.walk
                )
        }
        if (updateSelected) {
            snapshotStore.saveSelectedTrail(snapshot)
        }
        if (existingPinned != null) {
            snapshotStore.savePinnedTrail(snapshot)
        }
        updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
    }

    private suspend fun pruneDeletedSnapshots(validIds: Set<HikeId>) {
        var changed = false
        val selected = snapshotStore.loadSelectedTrail()
        if (selected != null && selected.hikeId !in validIds) {
            snapshotStore.clearSelectedTrail()
            if (selectedHikeIdState.value == selected.hikeId) {
                selectedHikeIdState.value = null
            }
            changed = true
        }
        val pinnedBefore = snapshotStore.listPinnedHikeIds()
        val stalePinned = pinnedBefore - validIds
        if (stalePinned.isNotEmpty()) {
            snapshotStore.prunePinnedTrails(validIds)
            changed = true
        }
        // Refresh surviving pinned snapshots in case a route or title was updated while another hike was open.
        for (pinnedId in pinnedBefore intersect validIds) {
            refreshPinnedSnapshotIfChanged(pinnedId)
        }
        if (changed) {
            updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
        }
    }

    private suspend fun refreshPinnedSnapshotIfChanged(pinnedId: HikeId) {
        if (pinnedId == selectedHikeIdState.value) return
        val hike = hikeRepository.observeHike(pinnedId).first()
        val existing = snapshotStore.loadPinnedTrail(pinnedId)
        if (hike != null && existing != null && existing.hasStaleMetadata(hike)) {
            publishTrailSnapshot(hike = hike, updateSelected = false)
        }
    }

    private fun SharedTrailSnapshot.hasStaleMetadata(hike: app.openhikes.core.model.Hike): Boolean =
        title != hike.displayTitle || tintHex != hike.tintHex
}
