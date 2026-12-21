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
import java.util.concurrent.atomic.AtomicReference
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
    private val fontScaleState = AtomicReference<Float?>(null)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        recordingWidgetSync.start()
        trailWalkWidgetSync.start()
        observeDistanceUnit()
        applicationScope.launch {
            if (!libraryStorage.isDurable()) return@launch
            followStoredSelection()
            observeSelectedHike()
            observePinnedHikes()
            observeLibraryChanges()
        }
    }

    fun onHikeSelected(hikeId: HikeId) {
        selectedHikeIdState.value = hikeId
    }

    /**
     * The text scale the app runs at, at start and at each change of configuration. The Trail
     * Stats widget sets each line at a size measured to fit at the scale it was drawn at, while the
     * launcher sets the text it was given at the phone's scale now: so a change of scale draws the
     * trail widgets again, or a line laid out for 100% is cut at 200% until something else redraws
     * them (for an idle trail, the six-hour update).
     */
    fun onFontScale(fontScale: Float) {
        val previous = fontScaleState.getAndSet(fontScale)
        if (previous != null && previous != fontScale) {
            updateDispatcher.requestTrailWidgetUpdate()
        }
    }

    /**
     * Re-reads which hikes installed Trail widgets pin. Call it after a widget is configured,
     * reconfigured, or removed, so a pin no widget uses any more stops being observed.
     */
    fun onInstalledWidgetsChanged() {
        installedWidgetsRevision.update { it + 1L }
    }

    /**
     * Until a hike is opened in this process, follows the one the stored selected snapshot shows,
     * so it is rewritten at start as every pinned snapshot is: a snapshot an older release wrote
     * gains what this one draws (such as the elevation profile) without waiting for the hiker to
     * open the hike again. A hike the library cannot find is left as it is, never cleared here.
     */
    private fun followStoredSelection() {
        applicationScope.launch {
            val stored = snapshotStore.loadSelectedTrail()?.hikeId ?: return@launch
            selectedHikeIdState.compareAndSet(expect = null, update = stored)
        }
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
            ?: SharedTrailSnapshot.fromHike(hike = hike, updatedAtEpochMillis = nowEpochMillis).let { candidate ->
                if (preserved == null) candidate else candidate.retainingProgressOf(preserved)
            }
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
     *
     * Kept progress keeps the moment it was written, too: a walk's arrival and how long it reads as
     * live count from that moment, so a rewrite of the route alone, such as the one at start after
     * an upgrade, must not make a walk that stopped writing (its process died) read as live again,
     * nor push its arrival back by the time since.
     */
    private fun SharedTrailSnapshot.withRouteContentOver(current: SharedTrailSnapshot?): SharedTrailSnapshot? = when {
        current == null -> this
        current.hasSameTrailContent(this) -> null
        else -> retainingProgressOf(current)
    }
}

private fun SharedTrailSnapshot.retainingProgressOf(current: SharedTrailSnapshot): SharedTrailSnapshot {
    val sameLine = polyline == current.polyline &&
        pauseIndices == current.pauseIndices &&
        polylineDistancesMeters == current.polylineDistancesMeters
    return copy(
        liveFix = current.liveFix,
        // A match on the route before an edit cannot place a direction cue on the new line.
        walk = current.walk?.let { if (sameLine) it else it.copy(direction = null) },
        updatedAtEpochMillis = if (current.hasWalkProgress) current.updatedAtEpochMillis else updatedAtEpochMillis
    )
}

private val SharedTrailSnapshot.hasWalkProgress: Boolean
    get() = walk != null || liveFix != null
