package app.openhikes.core.data

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeMapRouteChunkRow
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryLine
import app.openhikes.core.model.LibraryLineOutline
import app.openhikes.core.model.RouteCoordinate
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.yield

/**
 * The library as the thinned [LibraryLine]s the map and the list rows draw.
 *
 * Thinning is the longest work a launch does with a large library, and the main thread waits for the
 * default dispatcher meanwhile: MapLibre Compose reads its strings with `runBlocking` while the map
 * is composed. So:
 *
 * - Every collector of [lines] shares one reading of the library in [sharingScope], which goes on
 *   for the others when one leaves. One coroutine does the work, so it holds one thread at most,
 *   and it gives that one up between two hikes.
 * - A hike whose encoded route did not change keeps its line, so a new color or name thins nothing.
 *
 * Nothing is replayed once the last collector has left: the next one reads the library as it is then.
 * Without a [sharingScope], which only a test of something else leaves out, each collector reads the
 * library by itself.
 */
@Singleton
internal class LibraryLineStore(
    hikeDao: HikeDao,
    defaultDispatcher: CoroutineDispatcher,
    sharingScope: CoroutineScope? = null,
    private val thin: (List<RouteCoordinate>) -> List<List<GeoCoordinate>> = { route -> LibraryLineOutline.runs(route) }
) {
    @Inject
    constructor(
        hikeDao: HikeDao,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope
    ) : this(hikeDao, defaultDispatcher, sharingScope = applicationScope)

    private class ThinnedLine(val chunkHash: Int, val runs: List<List<GeoCoordinate>>)

    private val thinnedLines = ConcurrentHashMap<String, ThinnedLine>()

    /** Every finished hike's line, newest hike first. */
    val lines: Flow<List<LibraryLine>> = hikeDao.observeAllMapRouteChunks()
        .map(::linesOf)
        .flowOn(defaultDispatcher)
        .conflate()
        .let { lines ->
            if (sharingScope == null) {
                lines
            } else {
                lines.shareIn(sharingScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
            }
        }

    private suspend fun linesOf(rows: List<HikeMapRouteChunkRow>): List<LibraryLine> {
        val chunksByHike = rows.groupBy { it.hikeId }
        thinnedLines.keys.retainAll(chunksByHike.keys)
        return chunksByHike.mapNotNull { (hikeId, chunks) ->
            val runs = runsOf(hikeId, chunks.sortedBy { it.chunkIndex })
            if (runs.isEmpty()) null else LibraryLine(HikeId(hikeId), tintHex = chunks.first().tintHex, runs = runs)
        }
    }

    private suspend fun runsOf(hikeId: String, chunks: List<HikeMapRouteChunkRow>): List<List<GeoCoordinate>> {
        val chunkHash = hashOf(chunks)
        thinnedLines[hikeId]?.takeIf { it.chunkHash == chunkHash }?.let { return it.runs }
        // Whatever else waits for this thread goes first.
        yield()
        val runs = thin(RouteBlobCodec.decodeChunksOrEmpty(chunks.map { it.chunkBlob }))
        thinnedLines[hikeId] = ThinnedLine(chunkHash, runs)
        return runs
    }

    private fun hashOf(chunks: List<HikeMapRouteChunkRow>): Int = chunks.fold(1) { hash, chunk ->
        HASH_MULTIPLIER * (HASH_MULTIPLIER * hash + chunk.chunkIndex) + chunk.chunkBlob.contentHashCode()
    }

    private companion object {
        const val HASH_MULTIPLIER = 31
    }
}
