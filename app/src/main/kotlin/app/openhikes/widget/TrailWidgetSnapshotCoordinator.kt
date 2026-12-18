package app.openhikes.widget

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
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
import kotlinx.coroutines.NonCancellable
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * App-scoped coordinator keeping device-local widget snapshots synchronized with live recordings,
 * active trail walks, selected/pinned hike edits, deleted hike pruning, and distance-unit changes.
 *
 * On a launch whose library could not be opened ([LibraryStorage]) the selected and pinned trails
 * are left exactly as they are. The empty stand-in would read every pinned hike as deleted, and a
 * pinned snapshot is written only when its widget is configured, so a pruned pin would read *Trail
 * unavailable* for good; a hike selected from the stand-in would replace the selected trail with one
 * that is gone at the end of the launch.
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
    private val installedWidgetPins: InstalledTrailWidgetPins,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable
) {
    private val started = AtomicBoolean(false)
    private val selectedHikeIdState = MutableStateFlow<HikeId?>(null)
    private val installedWidgetsRevision = MutableStateFlow(0L)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        recordingWidgetSync.start()
        trailWalkWidgetSync.start()
        observeDistanceUnit()
        applicationScope.launch {
            if (!libraryStorage.isDurable()) return@launch
            observeSelectedHike()
            observePinnedHikes()
            observeLibraryChanges()
        }
    }

    fun onHikeSelected(hikeId: HikeId) {
        selectedHikeIdState.value = hikeId
    }

    /**
     * Re-reads which hikes installed Trail widgets pin. Call it after a widget is configured,
     * reconfigured, or removed, so a pin no widget uses any more stops being observed.
     */
    fun onInstalledWidgetsChanged() {
        installedWidgetsRevision.update { it + 1L }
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
                // Pins come from the widgets still on a home screen, not from snapshot files: a
                // file outlives a widget that was reconfigured or removed.
                installedWidgetsRevision
                    .mapLatest { installedWidgetPins.pinnedHikeIds() }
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
        val preserved = snapshotStore.loadSelectedTrail()?.takeIf { it.hikeId == hike.id }
            ?: snapshotStore.loadPinnedTrail(hike.id)
        val candidate = buildTrailSnapshot(hike = hike, preserved = preserved, nowEpochMillis = clock.nowEpochMillis())
        // A newer emission must not cancel a save before its widget update is requested, or the
        // next pass finds the route already saved and an idle widget keeps the old drawing.
        withContext(NonCancellable) {
            val selectedSaved = snapshotStore.updateSelectedTrail { current ->
                if (selectedHikeIdState.value != hike.id) return@updateSelectedTrail null
                val existing = current?.takeIf { it.hikeId == hike.id }
                candidate.withRouteContentOver(existing)
            }
            val pinnedSaved = snapshotStore.updatePinnedTrail(hike.id) { current ->
                candidate.withRouteContentOver(current)
            }
            if (selectedSaved || pinnedSaved) {
                updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
            }
        }
    }

    private suspend fun refreshPinnedTrailSnapshot(hike: Hike) {
        val preserved = snapshotStore.loadPinnedTrail(hike.id) ?: return
        val candidate = buildTrailSnapshot(hike = hike, preserved = preserved, nowEpochMillis = clock.nowEpochMillis())
        withContext(NonCancellable) {
            val saved = snapshotStore.updatePinnedTrail(hike.id) { current ->
                candidate.withRouteContentOver(current)
            }
            if (saved) {
                updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
            }
        }
    }

    private suspend fun pruneDeletedSnapshots(validIds: Set<HikeId>) {
        val changed = run {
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

    /**
     * This snapshot's route content laid over [current], keeping [current]'s live fix and walk
     * progress: they are read under the store's lock, so a walk that ended (or moved on) while the
     * route was being rebuilt is never undone. Answers `null` when [current] already shows this
     * route, so nothing is written.
     */
    private fun SharedTrailSnapshot.withRouteContentOver(current: SharedTrailSnapshot?): SharedTrailSnapshot? = when {
        current == null -> this
        current.hasSameTrailContent(this) -> null
        else -> copy(liveFix = current.liveFix, walk = current.walk)
    }
}
