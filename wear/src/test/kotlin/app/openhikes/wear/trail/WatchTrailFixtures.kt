package app.openhikes.wear.trail

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailShelf
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred

internal const val METERS_PER_DEGREE = 111_195.08

/** A 2 km trail due north from 46° N 8° E with one left turn halfway. */
internal fun watchTrail(hikeId: String = "hike-1", sentAt: Long = 1_000L, title: String = "Ridge") = WatchTrail(
    hikeId = hikeId,
    title = title,
    points = listOf(GeoCoordinate(46.0, 8.0), GeoCoordinate(46.0 + 2_000.0 / METERS_PER_DEGREE, 8.0)),
    pauseIndices = emptyList(),
    junctions = listOf(TrailJunction(1_000.0, JunctionManeuver.TURN_LEFT, JunctionManeuver.TURN_RIGHT)),
    lengthMeters = 2_000.0,
    toleranceMeters = 2.0,
    sentAtEpochMillis = sentAt
)

/** Keeps the shelf in memory and counts writes, with optional failure injection. */
internal class InMemoryWatchTrailStore(var stored: WatchTrailShelf = WatchTrailShelf()) : WatchTrailStore {
    var writes = 0
    var failRead = false
    var failWrite = false

    /** When set, each read waits for it, as on a slow disk. */
    var beforeRead: CompletableDeferred<Unit>? = null

    /** When set, each write lands in [stored] and then waits for it before returning. */
    var afterWrite: CompletableDeferred<Unit>? = null

    override suspend fun read(): WatchTrailRead {
        beforeRead?.await()
        return if (failRead) WatchTrailRead.Failed else WatchTrailRead.Loaded(stored)
    }

    override suspend fun write(shelf: WatchTrailShelf): Boolean {
        writes++
        if (failWrite) return false
        stored = shelf
        afterWrite?.await()
        return true
    }
}

/** [WatchTrailFileOps] delegating to the real filesystem with toggleable failures for tests. */
internal class FaultyWatchTrailFileOps(private val delegate: WatchTrailFileOps = DefaultWatchTrailFileOps) :
    WatchTrailFileOps {
    var failRead = false
    var failWrite = false
    var failReplace = false
    var failDelete = false

    /** Fails the directory sync after the rename or unlink has already happened. */
    var failSync = false

    override fun readBytes(file: File): ByteArray {
        if (failRead) throw IOException("Injected read failure")
        return delegate.readBytes(file)
    }

    override fun writeAndSync(file: File, bytes: ByteArray) {
        if (failWrite) {
            file.writeBytes(bytes.copyOf(bytes.size.coerceAtMost(8)))
            throw IOException("Injected write failure")
        }
        delegate.writeAndSync(file, bytes)
    }

    override fun replace(staging: File, target: File) {
        if (failReplace) throw IOException("Injected replace failure")
        delegate.replace(staging, target)
    }

    override fun delete(file: File): Boolean {
        if (failDelete) throw IOException("Injected delete failure")
        return delegate.delete(file)
    }

    override fun syncDirectory(directory: File) {
        if (failSync) throw IOException("Injected directory sync failure")
        delegate.syncDirectory(directory)
    }
}
