package app.openhikes.core.testing.android

import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * In-memory [WidgetSnapshotStore] for deterministic JVM and Robolectric tests.
 */
@Singleton
@Suppress("TooManyFunctions")
class FakeWidgetSnapshotStore @Inject constructor() : WidgetSnapshotStore {
    private val mutex = Mutex()
    private val snapshotVersionState = MutableStateFlow(0L)
    override val snapshotVersion: StateFlow<Long> = snapshotVersionState.asStateFlow()
    private var selectedTrail: SharedTrailSnapshot? = null
    private val pinnedTrails = LinkedHashMap<HikeId, SharedTrailSnapshot>()
    private var recording: SharedRecordingSnapshot? = null
    private var weather: SharedWeatherReading? = null

    var failWeatherWrites: Boolean = false

    /** Simulates a full disk for both [savePinnedTrail] and [updatePinnedTrail], keeping earlier snapshots. */
    var failPinnedTrailWrites: Boolean = false

    override suspend fun loadSelectedTrail(): SharedTrailSnapshot? = mutex.withLock { selectedTrail }

    override suspend fun saveSelectedTrail(snapshot: SharedTrailSnapshot) = mutex.withLock {
        selectedTrail = snapshot
        snapshotVersionState.update { it + 1L }
    }

    override suspend fun updateSelectedTrail(transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?): Boolean =
        mutex.withLock {
            val next = transform(selectedTrail) ?: return@withLock false
            selectedTrail = next
            snapshotVersionState.update { it + 1L }
            true
        }

    override suspend fun clearSelectedTrail(expectedHikeId: HikeId?): Boolean = mutex.withLock {
        val current = selectedTrail ?: return@withLock false
        if (expectedHikeId != null && current.hikeId != expectedHikeId) return@withLock false
        selectedTrail = null
        snapshotVersionState.update { it + 1L }
        true
    }

    override suspend fun loadPinnedTrail(hikeId: HikeId): SharedTrailSnapshot? = mutex.withLock {
        pinnedTrails[hikeId]
    }

    override suspend fun savePinnedTrail(snapshot: SharedTrailSnapshot): Result<Unit> = mutex.withLock {
        if (failPinnedTrailWrites) return@withLock Result.failure(IOException("Simulated pinned trail write failure"))
        pinnedTrails[snapshot.hikeId] = snapshot
        snapshotVersionState.update { it + 1L }
        Result.success(Unit)
    }

    override suspend fun updatePinnedTrail(
        hikeId: HikeId,
        transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?
    ): Boolean = mutex.withLock {
        val next = transform(pinnedTrails[hikeId])?.takeIf { it.hikeId == hikeId } ?: return@withLock false
        if (failPinnedTrailWrites) return@withLock false
        pinnedTrails[hikeId] = next
        snapshotVersionState.update { it + 1L }
        true
    }

    override suspend fun removePinnedTrail(hikeId: HikeId) = mutex.withLock {
        pinnedTrails.remove(hikeId)
        snapshotVersionState.update { it + 1L }
    }

    override suspend fun listPinnedHikeIds(): Set<HikeId> = mutex.withLock {
        pinnedTrails.keys.toSet()
    }

    override suspend fun prunePinnedTrails(validHikeIds: Set<HikeId>) = mutex.withLock {
        if (pinnedTrails.keys.retainAll(validHikeIds)) {
            snapshotVersionState.update { it + 1L }
        }
    }

    override suspend fun loadRecording(): SharedRecordingSnapshot? = mutex.withLock { recording }

    override suspend fun saveRecording(snapshot: SharedRecordingSnapshot) = mutex.withLock {
        recording = snapshot
        snapshotVersionState.update { it + 1L }
    }

    override suspend fun clearRecording(sessionId: String?): Boolean = mutex.withLock {
        val current = recording ?: return@withLock false
        if (sessionId != null && current.sessionId != sessionId) return@withLock false
        recording = null
        snapshotVersionState.update { it + 1L }
        true
    }

    override suspend fun loadWeather(): SharedWeatherReading? = mutex.withLock { weather }

    override suspend fun saveWeather(reading: SharedWeatherReading) = mutex.withLock {
        if (!failWeatherWrites) {
            weather = reading
            snapshotVersionState.update { it + 1L }
        }
    }

    override suspend fun clearWeather() = mutex.withLock {
        if (!failWeatherWrites) {
            weather = null
            snapshotVersionState.update { it + 1L }
        }
    }

    suspend fun reset() = mutex.withLock {
        selectedTrail = null
        pinnedTrails.clear()
        recording = null
        weather = null
        failWeatherWrites = false
        failPinnedTrailWrites = false
        snapshotVersionState.update { it + 1L }
    }
}

/**
 * Counting [WidgetUpdateDispatcher] fake recording redraw, tile refresh, and expiry scheduling calls.
 */
@Singleton
class FakeWidgetUpdateDispatcher @Inject constructor(private val snapshotStore: WidgetSnapshotStore) :
    WidgetUpdateDispatcher {
    var trailWidgetUpdateCount: Int = 0
        private set
    var suppressedTrailUpdateCount: Int = 0
        private set
    var quickSettingsTileUpdateCount: Int = 0
        private set
    var scheduledWeatherExpiryMillis: Long? = null
        private set
    var weatherExpiryCancelCount: Int = 0
        private set

    var recordingClockRedrawCount: Int = 0
        private set

    override fun requestTrailWidgetUpdate() {
        trailWidgetUpdateCount += 1
    }

    override suspend fun requestTrailWidgetUpdateUnlessRecording(): Boolean {
        if (snapshotStore.loadRecording() != null) {
            suppressedTrailUpdateCount += 1
            return false
        }
        trailWidgetUpdateCount += 1
        return true
    }

    override fun requestRecordingClockRedraw() {
        recordingClockRedrawCount += 1
    }

    /** Whether a trail widget is on the home screen: one is, unless a test takes it off. */
    var trailWidgetPlaced: Boolean = true

    override suspend fun isTrailWidgetPlaced(): Boolean = trailWidgetPlaced

    override fun requestQuickSettingsTileUpdate() {
        quickSettingsTileUpdateCount += 1
    }

    override fun scheduleWeatherExpiryRefresh(expiresAtEpochMillis: Long) {
        scheduledWeatherExpiryMillis = expiresAtEpochMillis
    }

    override fun cancelWeatherExpiryRefresh() {
        scheduledWeatherExpiryMillis = null
        weatherExpiryCancelCount += 1
    }

    fun reset() {
        trailWidgetUpdateCount = 0
        suppressedTrailUpdateCount = 0
        quickSettingsTileUpdateCount = 0
        scheduledWeatherExpiryMillis = null
        weatherExpiryCancelCount = 0
        recordingClockRedrawCount = 0
    }
}
