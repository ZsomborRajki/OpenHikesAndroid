package app.openhikes.core.location

import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart

/** An in-memory [WidgetSnapshotStore] for the widget sync tests. */
@Suppress("TooManyFunctions")
internal class SyncWidgetStore : WidgetSnapshotStore {
    private val versionFlow = MutableStateFlow(0L)
    override val snapshotVersion: StateFlow<Long> = versionFlow
    private var selected: SharedTrailSnapshot? = null
    private val pinned = LinkedHashMap<HikeId, SharedTrailSnapshot>()
    private var recording: SharedRecordingSnapshot? = null
    private var weather: SharedWeatherReading? = null

    override suspend fun loadSelectedTrail(): SharedTrailSnapshot? = selected
    override suspend fun saveSelectedTrail(snapshot: SharedTrailSnapshot) {
        selected = snapshot
    }
    override suspend fun clearSelectedTrail(expectedHikeId: HikeId?): Boolean {
        val current = selected
        val canClear = current != null && (expectedHikeId == null || current.hikeId == expectedHikeId)
        if (canClear) selected = null
        return canClear
    }
    override suspend fun loadPinnedTrail(hikeId: HikeId): SharedTrailSnapshot? = pinned[hikeId]
    override suspend fun savePinnedTrail(snapshot: SharedTrailSnapshot): Result<Unit> {
        pinned[snapshot.hikeId] = snapshot
        return Result.success(Unit)
    }
    override suspend fun removePinnedTrail(hikeId: HikeId) {
        pinned.remove(hikeId)
    }
    override suspend fun listPinnedHikeIds(): Set<HikeId> = pinned.keys.toSet()
    override suspend fun prunePinnedTrails(validHikeIds: Set<HikeId>) {
        pinned.keys.retainAll(validHikeIds)
    }
    var loadRecordingCalls = 0
        private set
    var beforeClearRecording: (suspend () -> Unit)? = null

    override suspend fun loadRecording(): SharedRecordingSnapshot? {
        loadRecordingCalls += 1
        return recording
    }
    override suspend fun saveRecording(snapshot: SharedRecordingSnapshot) {
        recording = snapshot
        versionFlow.value += 1L
    }
    override suspend fun clearRecording(sessionId: String?): Boolean {
        beforeClearRecording?.invoke()
        val current = recording
        val canClear = current != null && (sessionId == null || current.sessionId == sessionId)
        if (canClear) {
            recording = null
            versionFlow.value += 1L
        }
        return canClear
    }
    override suspend fun loadWeather(): SharedWeatherReading? = weather
    override suspend fun saveWeather(reading: SharedWeatherReading) {
        weather = reading
    }
    override suspend fun clearWeather() {
        weather = null
    }
}

/** Counts each widget and tile update asked for, as [WidgetUpdateDispatcher] would draw them. */
internal class SyncWidgetDispatcher(private val store: WidgetSnapshotStore) : WidgetUpdateDispatcher {
    var trailUpdates = 0
    var suppressedUpdates = 0
    var tileUpdates = 0
    var clockRedraws = 0

    /** Whether a trail widget is on the home screen. */
    var widgetPlaced = true

    override fun requestTrailWidgetUpdate() {
        trailUpdates += 1
    }
    override suspend fun requestTrailWidgetUpdateUnlessRecording(): Boolean {
        if (store.loadRecording() != null) {
            suppressedUpdates += 1
            return false
        }
        trailUpdates += 1
        return true
    }
    override fun requestRecordingClockRedraw() {
        clockRedraws += 1
    }
    override suspend fun isTrailWidgetPlaced(): Boolean = widgetPlaced
    override fun requestQuickSettingsTileUpdate() {
        tileUpdates += 1
    }
    override fun scheduleWeatherExpiryRefresh(expiresAtEpochMillis: Long) = Unit
    override fun cancelWeatherExpiryRefresh() = Unit
}

/** Minutes a test turns by hand, counting who listens. */
internal class SyncMinuteTicks : MinuteTicks {
    private val minutes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    var listeners = 0

    override val ticks: Flow<Unit> = minutes
        .onStart { listeners += 1 }
        .onCompletion { listeners -= 1 }

    fun tick() {
        minutes.tryEmit(Unit)
    }
}

/** A [TrailWalkController] whose walk a test sets by hand. */
@Suppress("TooManyFunctions")
internal class SyncWalkStub(
    override val sessionState: MutableStateFlow<TrailWalkSessionState> = MutableStateFlow(TrailWalkSessionState()),
    override val progressState: MutableStateFlow<TrailWalkProgressState> =
        MutableStateFlow(TrailWalkProgressState())
) : TrailWalkController {
    override fun activeSeconds(): Double = 600.0
    override suspend fun restoreAtLaunch() = Unit
    override fun selectForegroundHike(hikeId: HikeId) = Unit
    override fun attachForegroundHike(hike: Hike, profile: RouteProfile, generation: Long?) = Unit
    override fun detachForegroundHike(hikeId: HikeId) = Unit
    override suspend fun startByHand(hikeId: HikeId, expectedGeneration: Long?): Boolean = false
    override suspend fun pause(): Boolean = false
    override suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
    override suspend fun resume(): Boolean = false
    override suspend fun resume(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
    override suspend fun endWalk(expectedWalk: AskedWalkKey?): TrailWalkEnd = TrailWalkEnd.Discarded
    override suspend fun commitSyncedFollow(hikeId: HikeId, enabled: Boolean, commit: suspend () -> Boolean): Boolean =
        commit()

    override suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean, expectedGeneration: Long?): Boolean =
        true
    override fun onHikeDeleted(hikeId: HikeId) = Unit
    override fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<RouteCoordinate>) = Unit
    override fun dismissStartNotice() = Unit
    override fun keepFollowingAfterOffTrail(expectedWalk: AskedWalkKey?) = Unit
    override fun consumeLastEndedWalk() = Unit
    override fun onLocationPermissionDenied(hasCoarse: Boolean) = Unit
    override fun dismissPermissionIssue() = Unit
    override suspend fun setJunctionWarningsEnabled(enabled: Boolean) = true
    override fun onAppForegrounded() = Unit
}
