package app.openhikes.core.testing.android

import app.openhikes.core.data.TrailWidgetPins
import app.openhikes.core.model.HikeId
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * In-memory [TrailWidgetPins] whose loads, saves, and redraws can each be made to fail, so widget
 * setup tests cover a failed preference write apart from a failed snapshot write.
 */
@Singleton
class FakeTrailWidgetPins @Inject constructor() : TrailWidgetPins {
    private val mutex = Mutex()
    private val pins = HashMap<Int, HikeId>()
    private val redraws = ArrayList<Int>()

    var failLoads: Boolean = false
    var failSaves: Boolean = false
    var failRedraws: Boolean = false

    /** While set, every save waits for it, as on a slow disk. */
    var saveGate: CompletableDeferred<Unit>? = null

    /** Makes every save fail once a redraw has failed, as when the widget state store goes away. */
    var failSavesAfterFailedRedraw: Boolean = false

    override suspend fun loadPinnedHikeId(appWidgetId: Int): Result<HikeId?> = mutex.withLock {
        if (failLoads) return@withLock Result.failure(IOException("Simulated widget state read failure"))
        Result.success(pins[appWidgetId])
    }

    override suspend fun savePinnedHikeId(appWidgetId: Int, hikeId: HikeId?): Result<Unit> {
        saveGate?.await()
        return mutex.withLock {
            if (failSaves) return@withLock Result.failure(IOException("Simulated widget state write failure"))
            if (hikeId != null) pins[appWidgetId] = hikeId else pins.remove(appWidgetId)
            Result.success(Unit)
        }
    }

    override suspend fun redraw(appWidgetId: Int): Result<Unit> = mutex.withLock {
        if (failRedraws) {
            if (failSavesAfterFailedRedraw) failSaves = true
            return@withLock Result.failure(IllegalStateException("Simulated widget redraw failure"))
        }
        redraws += appWidgetId
        Result.success(Unit)
    }

    /** The hike widget [appWidgetId] is pinned to right now, read without any simulated failure. */
    suspend fun pinnedHikeId(appWidgetId: Int): HikeId? = mutex.withLock { pins[appWidgetId] }

    /** Every hike a widget is pinned to right now, whether or not anything can be drawn for it. */
    suspend fun pinnedHikeIds(): Set<HikeId> = mutex.withLock { pins.values.toSet() }

    /** Every widget drawn again so far, in order. */
    suspend fun redrawnWidgetIds(): List<Int> = mutex.withLock { redraws.toList() }
}
