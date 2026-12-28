package app.openhikes.widget

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.location.RecordingWidgetSync
import app.openhikes.core.location.TrailWalkWidgetSync
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedTrailSnapshot
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * App-scoped coordinator keeping device-local widget snapshots synchronized with live recordings,
 * active trail walks, selected/pinned hike edits, and deleted hike pruning. Glance receives
 * Android's locale changes directly, so regional units need no snapshot update.
 *
 * ## Which hikes have a pinned snapshot
 *
 * Every hike that is in the library and that a placed widget is pinned to. A deleted hike's snapshot
 * is pruned while its widget keeps naming it, so a hike that comes back under the same id (a library
 * restore keeps ids) finds its widget again. Each change to the library's set of hikes compares the
 * pins with the snapshots on disk and writes what is missing, so neither a return the hike's own
 * observer never noticed nor a write that failed earlier leaves a widget without its trail for good.
 * No other hike's route is read for that.
 *
 * Every save of the selected or a pinned trail asks under the store's lock whether the library has
 * the hike ([libraryMembership]), and that list moves before a prune does, so a save under way while its
 * hike is deleted either lands first and is pruned or is refused: no save made here brings a deleted
 * hike's route back.
 *
 * On a launch whose library could not be opened ([LibraryStorage]) the selected and pinned trails
 * are left exactly as they are. The empty stand-in would read every pinned hike as deleted and turn
 * its widget to *Trail unavailable*; a hike selected from the stand-in would replace the selected
 * trail with one that is gone at the end of the launch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
@Suppress("LongParameterList")
class TrailWidgetSnapshotCoordinator @Inject constructor(
    private val recordingWidgetSync: RecordingWidgetSync,
    internal val trailWalkWidgetSync: TrailWalkWidgetSync,
    private val hikeRepository: HikeRepository,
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

    /** The hikes placed widgets are pinned to, whether or not the library holds them. */
    private val installedPins = MutableStateFlow<Set<HikeId>>(emptySet())

    /** Only current members keep their token. A restore after a prune gets a fresh one. */
    private val libraryMembership = MutableStateFlow<Map<HikeId, Membership>>(emptyMap())
    private val fontScaleState = AtomicReference<Float?>(null)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        recordingWidgetSync.start()
        trailWalkWidgetSync.start()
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
                .flatMapLatest { hikeId ->
                    if (hikeId == null) return@flatMapLatest emptyFlow()
                    // The open hike has no pinned observer of its own, so it is published again once
                    // a widget turns out to be pinned to it.
                    val isPinned = installedPins.map { hikeId in it }.distinctUntilChanged()
                    observeLibraryHike(hikeId).combine(isPinned) { hike, _ -> hike }
                }
                .collectLatest { hike ->
                    if (hike != null) publishSelectedTrailSnapshot(hike)
                }
        }
    }

    /** [hikeId]'s hike while it is finished and in the library, `null` while it is not. */
    private fun observeLibraryHike(hikeId: HikeId): Flow<Hike?> = combine(
        hikeRepository.observeHike(hikeId),
        libraryMembership.map { hikeId in it }.distinctUntilChanged()
    ) { hike, isInLibrary -> hike?.takeIf { isInLibrary && !it.isRecording } }
        .distinctUntilChanged()

    private fun observePinnedHikes() {
        applicationScope.launch {
            // Pins come from the widgets still on a home screen, not from snapshot files: a file
            // outlives a widget that was reconfigured or removed, and a deleted hike's file goes
            // while its widget stays.
            installedWidgetsRevision.collectLatest { installedPins.value = installedWidgetPins.pinnedHikeIds() }
        }
        applicationScope.launch {
            val observerScope = this
            val activeObservers = HashMap<HikeId, Job>()
            combine(installedPins, selectedHikeIdState) { pinnedIds, selectedId ->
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
                            activeObservers[hikeId] = observerScope.launch {
                                observeLibraryHike(hikeId).collectLatest { hike ->
                                    if (hike != null) publishPinnedTrailSnapshot(hike)
                                }
                            }
                        }
                    }
                }
        }
    }

    /**
     * A new pin needs its snapshot before it appears in [installedPins]. Check the same durable
     * membership as the observers under the store lock, even when the prune found no file.
     */
    internal suspend fun preparePin(hikeId: HikeId): Boolean {
        // At launch or after an import the route can arrive first. Stop waiting if it disappears.
        // Read the route afresh once listed, so a delayed result cannot inherit a restore's token.
        val membership = if (libraryStorage.isDurable()) {
            libraryMembership.value[hikeId] ?: hikeRepository.awaitMembership(hikeId, libraryMembership)
        } else {
            null
        } ?: return false

        suspend fun save(expected: Membership): Boolean {
            val before = snapshotStore.loadPinnedTrail(hikeId)
            val hike = hikeRepository.observeHike(hikeId).first()?.takeUnless { it.isRecording } ?: return false
            val snapshot = SharedTrailSnapshot.fromHike(hike = hike, updatedAtEpochMillis = clock.nowEpochMillis())
            return snapshotStore.updatePinnedTrail(hikeId) { current ->
                when {
                    libraryMembership.value[hikeId] !== expected -> null
                    current == null -> snapshot
                    // Keep intervening route changes. A walk update alone still permits a refresh.
                    before == null || !current.hasSameTrailContent(before) -> current
                    else -> snapshot.retainingProgressOf(current)
                }
            }
        }

        // A first pin has no installed observer to replace a deleted snapshot. Retry once for
        // a restore already in the list, never wait for a deleted hike to come back.
        val saved = save(membership)
        val restored = libraryMembership.value[hikeId]
        return saved || (restored != null && restored !== membership && save(restored))
    }

    private fun observeLibraryChanges() {
        applicationScope.launch {
            hikeRepository.hikes
                .map { summaries -> summaries.filterNot { it.isRecording }.mapTo(HashSet()) { it.id } }
                .distinctUntilChanged()
                .collect { validIds ->
                    reconcileSnapshots(validIds)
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
                if (selectedHikeIdState.value != hike.id || hike.id !in libraryMembership.value) {
                    return@updateSelectedTrail null
                }
                val existing = current?.takeIf { it.hikeId == hike.id }
                candidate.withRouteContentOver(existing)
            }
            val pinnedSaved = savePinnedTrailSnapshot(candidate)
            if (selectedSaved || pinnedSaved) {
                updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
            }
        }
    }

    private suspend fun publishPinnedTrailSnapshot(hike: Hike, onlyIfMissing: Boolean = false) {
        val preserved = snapshotStore.loadPinnedTrail(hike.id)
        val candidate = buildTrailSnapshot(hike = hike, preserved = preserved, nowEpochMillis = clock.nowEpochMillis())
        withContext(NonCancellable) {
            if (savePinnedTrailSnapshot(candidate, onlyIfMissing)) {
                updateDispatcher.requestTrailWidgetUpdateUnlessRecording()
            }
        }
    }

    /**
     * Lays [candidate] over its hike's pinned snapshot, or writes the first one when a placed widget
     * is pinned to that hike. Refused for a hike that has left the library since [candidate] was built,
     * and with [onlyIfMissing] for one that has a snapshot by now, which may show a newer route.
     */
    private suspend fun savePinnedTrailSnapshot(
        candidate: SharedTrailSnapshot,
        onlyIfMissing: Boolean = false
    ): Boolean = snapshotStore.updatePinnedTrail(candidate.hikeId) { current ->
        val isWanted = if (current == null) candidate.hikeId in installedPins.value else !onlyIfMissing
        if (isWanted && candidate.hikeId in libraryMembership.value) candidate.withRouteContentOver(current) else null
    }

    /** Removes the snapshots of hikes that are not in [validIds], then writes those placed widgets lack. */
    private suspend fun reconcileSnapshots(validIds: Set<HikeId>) {
        // Before anything is read or removed: from here on no save writes a deleted hike's snapshot.
        val previous = libraryMembership.value
        libraryMembership.value = validIds.associateWith { previous[it] ?: Membership() }
        val pinnedBefore = snapshotStore.listPinnedHikeIds()
        val changed = run {
            var removedAny = false
            val selected = snapshotStore.loadSelectedTrail()
            if (selected != null && selected.hikeId !in validIds) {
                // A new selection can reach memory or disk while the prune waits for the store.
                removedAny = snapshotStore.clearSelectedTrail(selected.hikeId)
                selectedHikeIdState.compareAndSet(selected.hikeId, null)
            }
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
        val missing = installedPins.value.filter { it in validIds && it !in pinnedBefore }
        if (missing.isEmpty()) return
        // On its own, so that reading a route never holds up the prune after the next deletion.
        applicationScope.launch {
            for (hikeId in missing) {
                val hike = hikeRepository.observeHike(hikeId).first()
                if (hike != null && !hike.isRecording) publishPinnedTrailSnapshot(hike, onlyIfMissing = true)
            }
        }
    }
}

private class Membership

private suspend fun HikeRepository.awaitMembership(
    hikeId: HikeId,
    membership: Flow<Map<HikeId, Membership>>
): Membership? = combine(observeHike(hikeId), membership) { route, members ->
    route?.takeUnless { it.isRecording } to members[hikeId]
}.first { (route, listed) -> route == null || listed != null }.second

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

private fun SharedTrailSnapshot.retainingProgressOf(current: SharedTrailSnapshot): SharedTrailSnapshot {
    val sameLine = routeRevision != null && routeRevision == current.routeRevision
    return copy(
        liveFix = current.liveFix,
        // A match on the route before an edit cannot place a direction cue on the new line.
        walk = current.walk?.let { if (sameLine) it else it.copy(direction = null) },
        updatedAtEpochMillis = if (current.hasWalkProgress) current.updatedAtEpochMillis else updatedAtEpochMillis
    )
}

private val SharedTrailSnapshot.hasWalkProgress: Boolean
    get() = walk != null || liveFix != null
