package app.openhikes.core.testing.android

import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * In-memory [WidgetSnapshotStore] for deterministic JVM and Robolectric tests.
 */
@Singleton
@Suppress("TooManyFunctions")
class FakeWidgetSnapshotStore @Inject constructor() : WidgetSnapshotStore {
    private val mutex = Mutex()
    private var selectedTrail: SharedTrailSnapshot? = null
    private val pinnedTrails = LinkedHashMap<HikeId, SharedTrailSnapshot>()
    private var recording: SharedRecordingSnapshot? = null
    private var weather: SharedWeatherReading? = null

    var failWeatherWrites: Boolean = false

    override suspend fun loadSelectedTrail(): SharedTrailSnapshot? = mutex.withLock { selectedTrail }

    override suspend fun saveSelectedTrail(snapshot: SharedTrailSnapshot) = mutex.withLock {
        selectedTrail = snapshot
    }

    override suspend fun clearSelectedTrail() = mutex.withLock {
        selectedTrail = null
    }

    override suspend fun loadPinnedTrail(hikeId: HikeId): SharedTrailSnapshot? = mutex.withLock {
        pinnedTrails[hikeId]
    }

    override suspend fun savePinnedTrail(snapshot: SharedTrailSnapshot) = mutex.withLock {
        pinnedTrails[snapshot.hikeId] = snapshot
    }

    override suspend fun removePinnedTrail(hikeId: HikeId) = mutex.withLock {
        pinnedTrails.remove(hikeId)
        Unit
    }

    override suspend fun listPinnedHikeIds(): Set<HikeId> = mutex.withLock {
        pinnedTrails.keys.toSet()
    }

    override suspend fun prunePinnedTrails(validHikeIds: Set<HikeId>) = mutex.withLock {
        pinnedTrails.keys.retainAll(validHikeIds)
        Unit
    }

    override suspend fun loadRecording(): SharedRecordingSnapshot? = mutex.withLock { recording }

    override suspend fun saveRecording(snapshot: SharedRecordingSnapshot) = mutex.withLock {
        recording = snapshot
    }

    override suspend fun clearRecording(sessionId: String?) = mutex.withLock {
        if (sessionId == null || recording?.sessionId == sessionId) {
            recording = null
        }
    }

    override suspend fun loadWeather(): SharedWeatherReading? = mutex.withLock { weather }

    override suspend fun saveWeather(reading: SharedWeatherReading) = mutex.withLock {
        if (!failWeatherWrites) {
            weather = reading
        }
    }

    override suspend fun clearWeather() = mutex.withLock {
        if (!failWeatherWrites) {
            weather = null
        }
    }

    suspend fun reset() = mutex.withLock {
        selectedTrail = null
        pinnedTrails.clear()
        recording = null
        weather = null
        failWeatherWrites = false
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
    }
}
