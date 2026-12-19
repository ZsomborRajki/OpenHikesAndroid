package app.openhikes.core.location

import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.model.HikeId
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
    override suspend fun clearSelectedTrail() {
        selected = null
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
    override suspend fun loadRecording(): SharedRecordingSnapshot? = recording
    override suspend fun saveRecording(snapshot: SharedRecordingSnapshot) {
        recording = snapshot
    }
    override suspend fun clearRecording(sessionId: String?) {
        if (sessionId == null || recording?.sessionId == sessionId) recording = null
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
