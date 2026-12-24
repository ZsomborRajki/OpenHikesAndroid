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
import java.nio.ByteBuffer
import java.security.MessageDigest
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
 *   and it gives that one up before each hike it thins.
 * - A hike whose encoded route did not change keeps its line, so a new color or name thins nothing,
 *   and [keptLines] hands the lines on to the next launch.
 *
 * Nothing is replayed once the last collector has left: the next one reads the library as it is then.
 *
 * A test of something else leaves out [sharingScope] and [keptLines]: each collector then reads the
 * library by itself, and nothing is written.
 */
@Singleton
internal class LibraryLineStore(
    private val hikeDao: HikeDao,
    defaultDispatcher: CoroutineDispatcher,
    sharingScope: CoroutineScope? = null,
    private val keptLines: KeptLibraryLines? = null,
    private val ruleVersion: Int = LibraryLineOutline.RULE_VERSION,
    private val thin: (List<RouteCoordinate>) -> List<List<GeoCoordinate>> = { route -> LibraryLineOutline.runs(route) }
) {
    @Inject
    constructor(
        hikeDao: HikeDao,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope,
        keptLines: KeptLibraryLines
    ) : this(hikeDao, defaultDispatcher, sharingScope = applicationScope, keptLines = keptLines)

    /** A hike's route as it is stored, and the [fingerprint] of it and of the rule that thins it. */
    private class StoredRoute(val chunks: List<HikeMapRouteChunkRow>, ruleVersion: Int) {
        val fingerprint: ByteArray = MessageDigest.getInstance("SHA-256").run {
            update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(ruleVersion).array())
            chunks.forEach { update(it.chunkBlob) }
            digest()
        }
    }

    private class ThinnedLine(private val fingerprint: ByteArray, val runs: List<List<GeoCoordinate>>) {
        fun isOf(route: StoredRoute): Boolean = fingerprint.contentEquals(route.fingerprint)
    }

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

    /** Lets go of the line kept for a hike that was just deleted from the library. */
    suspend fun forget(hikeId: HikeId) {
        keptLines?.forget(hikeId.value)
    }

    private suspend fun linesOf(rows: List<HikeMapRouteChunkRow>): List<LibraryLine> {
        val routes = rows.groupBy { it.hikeId }
            .mapValues { (_, chunks) -> StoredRoute(chunks.sortedBy { it.chunkIndex }, ruleVersion) }
        thinnedLines.keys.retainAll(routes.keys)
        keptLines?.forgetAllBut(routes.keys)
        val changed = routes.filter { (hikeId, route) -> thinnedLines[hikeId]?.isOf(route) != true }
        val kept = keptLines?.read(changed.mapValues { it.value.fingerprint }).orEmpty()
        return routes.mapNotNull { (hikeId, route) ->
            val line = thinnedLines[hikeId]?.takeIf { it.isOf(route) }
                ?: ThinnedLine(route.fingerprint, kept[hikeId] ?: thinnedAndKept(hikeId, route))
            thinnedLines[hikeId] = line
            line.runs.takeIf { it.isNotEmpty() }?.let { runs ->
                LibraryLine(HikeId(hikeId), tintHex = route.chunks.first().tintHex, runs = runs)
            }
        }
    }

    private suspend fun thinnedAndKept(hikeId: String, route: StoredRoute): List<List<GeoCoordinate>> {
        // Whatever else waits for this thread goes first.
        yield()
        val runs = thin(RouteBlobCodec.decodeChunksOrEmpty(route.chunks.map { it.chunkBlob }))
        // A route too short or broken to draw costs next to nothing to look at again.
        if (runs.isNotEmpty()) {
            keptLines?.keep(hikeId, route.fingerprint, runs) { hikeDao.getHikeById(hikeId) != null }
        }
        return runs
    }
}
