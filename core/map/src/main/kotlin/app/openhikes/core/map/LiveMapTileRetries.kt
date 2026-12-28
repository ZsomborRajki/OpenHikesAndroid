package app.openhikes.core.map

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.network.VectorTileNetworkClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import org.maplibre.compose.sources.VectorTileProvider

/**
 * Asks again for the live map's tiles that could not be read, with no gesture from the hiker.
 *
 * MapLibre never does so by itself. A custom source's tile that failed stays failed for as long as
 * it is in view, and invalidating it does nothing; a raster tile cannot be invalidated at all. So a
 * tile that failed is not reported as failed: its request is kept open ([untilReadable]) and answered
 * once the tile can be read. Meanwhile MapLibre draws what it has from other zooms, as it does for
 * any tile on its way, nothing drawn is taken off, and no other tile is loaded again. MapLibre
 * cancels the request when the tile leaves the view or its source is removed, which ends the
 * retries.
 *
 * A composed tile that was answered without its extras is the other case: it is drawn, and
 * [ExtrasTileRetryTracker] has it replaced. Both wait as [TileBackoff] says, and neither asks for
 * anything while the hiker can see no map ([TileRetriesWhileMapIsSeenEffect]): the app may be in the
 * background for hours, or a photo may fill the window.
 *
 * A request kept open is a suspended coroutine on both sides, MapLibre's and this one: it holds no
 * thread and no connection, and MapLibre sets no limit on them, so waiting tiles never keep others
 * from loading.
 *
 * Only the live map's sources use this. A picture of the map is drawn once and has to hear that a
 * tile failed.
 */
@Singleton
internal class LiveMapTileRetries @Inject constructor(private val clock: OpenHikesClock) {
    private val mapsInSight = MutableStateFlow(0)
    private val isInSight: Flow<Boolean> = mapsInSight.map { it > 0 }.distinctUntilChanged()

    /** Counts a map as one the hiker can see until cancelled. */
    suspend fun keepInSight(): Nothing {
        mapsInSight.update { it + 1 }
        try {
            awaitCancellation()
        } finally {
            mapsInSight.update { it - 1 }
        }
    }

    /** Waits until a map is visible, including when a queued retry wakes just as the last one leaves. */
    suspend fun awaitInSight() {
        mapsInSight.first { it > 0 }
    }

    /** Runs [block] while the hiker can see a map, from its start each time one comes back. */
    suspend fun whileInSight(block: suspend () -> Unit) {
        isInSight.collectLatest { if (it) block() }
    }

    /**
     * What [load] answers, asking it again after each [TileUnavailableException]. It is told
     * whether its server has failed it before; being turned away by a pause is no failure.
     *
     * A tile that failed for want of a connection fails here too: the sources are made anew when
     * the connection comes back ([MissingMapTiles]).
     */
    suspend fun <T> untilReadable(load: suspend (hasFailed: Boolean) -> T): T {
        val backoff = TileBackoff()
        var hasFailed = false
        while (true) {
            val failure = try {
                return load(hasFailed)
            } catch (unavailable: TileUnavailableException) {
                unavailable
            }
            if (failure.isOffline) throw failure
            awaitTurn(clock.monotonicMillis() + backoff.delayAfter(failure))
            if (failure.pausedForMillis == null) hasFailed = true
        }
    }

    /** The clock counts on while the device sleeps, so a tile whose turn passed is asked for on return. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitTurn(atMillis: Long) {
        isInSight.transformLatest { inSight ->
            if (inSight) {
                delay(atMillis - clock.monotonicMillis())
                emit(Unit)
            }
        }.first()
    }
}

/** These tiles for the live map, whose [retries] ask again for one that failed; unchanged without. */
internal fun VectorTileProvider.askedAgainBy(retries: LiveMapTileRetries?): VectorTileProvider =
    if (retries == null) this else VectorTileProvider { tile -> retries.untilReadable { loadTile(tile) } }

/**
 * How long to wait before one tile is asked for again, whatever its source: [FIRST_DELAY_MS], just
 * past the pause its server is given after a failure, then twice as long after each further one, up
 * to [LONGEST_DELAY_MS], where iOS stops too.
 *
 * A tile turned away because its server is still paused was never asked for. That is no failure of
 * its own, and it is asked for when the pause ends, which a server's `Retry-After` may put later
 * than any delay here.
 */
internal class TileBackoff {
    private var failures = 0

    fun delayAfter(failure: Throwable): Long {
        val pausedForMillis = (failure as? TileUnavailableException)?.pausedForMillis
        if (pausedForMillis != null) return pausedForMillis + PAUSE_MARGIN_MS
        val doublings = failures.coerceAtMost(MOST_DOUBLINGS)
        failures++
        return (FIRST_DELAY_MS shl doublings).coerceAtMost(LONGEST_DELAY_MS)
    }

    companion object {
        private const val PAUSE_MARGIN_MS = 1_000L
        const val FIRST_DELAY_MS = VectorTileNetworkClient.DEFAULT_FAILURE_PAUSE_MILLIS + PAUSE_MARGIN_MS
        const val LONGEST_DELAY_MS = 300_000L
        private const val MOST_DOUBLINGS = 3
    }
}
