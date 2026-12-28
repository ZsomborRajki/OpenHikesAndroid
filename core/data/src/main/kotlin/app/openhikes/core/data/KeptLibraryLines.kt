package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.model.GeoCoordinate
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Each hike's thinned line from one launch to the next, so a launch thins only the routes that
 * changed since the last one.
 *
 * It is only a copy that saves work: a file that is missing, damaged, or could not be written costs
 * its hike's thinning again and is never an error. But a line is where a hiker has been, so it is
 * looked after as the hike is:
 *
 * - [directory] is in `noBackupFilesDir`, out of backups and device transfers, with one small file a
 *   hike, named by a digest of the hike's ID.
 * - A file is read back only for the very route it was thinned from, by the rule it was thinned by:
 *   it holds the fingerprint [LibraryLineStore] makes of both, so an edited route never gets its old
 *   line.
 * - A deleted hike's file goes with it ([forget]). [keep] asks, under the lock [forget] takes, that
 *   the hike is still there, so a line thinned while its hike was deleted is not written after it. A
 *   file a killed process left behind goes at the next reading of the library ([forgetAllBut]).
 * - On a launch whose library could not be opened ([LibraryStorage]) nothing is read, written or
 *   deleted: the stand-in's hikes are not the ones the files belong to. The one exception is
 *   [deleteAll], which the hiker asks for.
 */
internal class KeptLibraryLines(
    private val directory: File,
    private val libraryStorage: LibraryStorage,
    private val ioDispatcher: CoroutineDispatcher
) {
    private val mutex = Mutex()

    /** The kept lines of those hikes in [fingerprints] whose file is whole and made from that route. */
    suspend fun read(fingerprints: Map<String, ByteArray>): Map<String, List<List<GeoCoordinate>>> = onDurableLibrary {
        buildMap {
            for ((hikeId, fingerprint) in fingerprints) {
                readLine(fileOf(hikeId), fingerprint)?.let { put(hikeId, it) }
            }
        }
    }.orEmpty()

    /** Keeps [runs] for [hikeId], unless the hike [isStillThere] no longer. */
    suspend fun keep(
        hikeId: String,
        fingerprint: ByteArray,
        runs: List<List<GeoCoordinate>>,
        isStillThere: suspend () -> Boolean
    ) {
        onDurableLibrary {
            if (isStillThere()) writeLine(fileOf(hikeId), encode(fingerprint, runs))
        }
    }

    suspend fun forget(hikeId: String) {
        onDurableLibrary { fileOf(hikeId).delete() }
    }

    /** Deletes the line of every hike that is not in [hikeIds], the whole library. */
    suspend fun forgetAllBut(hikeIds: Set<String>) {
        onDurableLibrary {
            val names = hikeIds.mapTo(HashSet()) { fileOf(it).name }
            directory.listFiles().orEmpty().filterNot { it.name in names }.forEach(File::delete)
        }
    }

    /**
     * Deletes every line, for a hiker who has the files of a damaged library removed: the lines may be
     * of hikes that only those files hold. That is mostly asked for on the temporary launch that
     * recovered the library, so it does not wait for a durable one. A line of a hike that is still
     * there is made again. `false` when something could not be deleted.
     */
    suspend fun deleteAll(): Boolean = withContext(ioDispatcher) {
        mutex.withLock { directory.deleteRecursively() }
    }

    private suspend fun <T> onDurableLibrary(block: suspend () -> T): T? = withContext(ioDispatcher) {
        if (libraryStorage.isDurable()) mutex.withLock { block() } else null
    }

    private fun fileOf(hikeId: String): File =
        File(directory, OfflineCountryDigest.sha256Hex(hikeId.toByteArray()) + FILE_SUFFIX)

    private fun readLine(file: File, fingerprint: ByteArray): List<List<GeoCoordinate>>? = try {
        if (file.length() in 1..MAX_FILE_BYTES) decode(file.readBytes(), fingerprint) else null
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        // A point that is nowhere on Earth.
        null
    }

    /** Written in place: a file cut short by a full phone or a killed process fails its checksum. */
    private fun writeLine(file: File, bytes: ByteArray) {
        try {
            directory.mkdirs()
            file.writeBytes(bytes)
        } catch (_: IOException) {
            file.delete()
        }
    }

    private fun encode(fingerprint: ByteArray, runs: List<List<GeoCoordinate>>): ByteArray {
        val counts = Int.SIZE_BYTES * runs.size
        val points = POINT_BYTES * runs.sumOf { it.size }
        val buffer = ByteBuffer.allocate(fingerprint.size + counts + points + Long.SIZE_BYTES)
        buffer.put(fingerprint)
        for (run in runs) {
            buffer.putInt(run.size)
            for (point in run) buffer.putDouble(point.latitude).putDouble(point.longitude)
        }
        return buffer.putLong(checksum(buffer.array(), buffer.position())).array()
    }

    /** The line in [bytes], or `null` when they are not whole or not of the route [fingerprint] names. */
    private fun decode(bytes: ByteArray, fingerprint: ByteArray): List<List<GeoCoordinate>>? {
        val end = bytes.size - Long.SIZE_BYTES
        val isWhole = end > fingerprint.size && ByteBuffer.wrap(bytes).getLong(end) == checksum(bytes, end)
        if (!isWhole || !bytes.copyOf(fingerprint.size).contentEquals(fingerprint)) return null
        return runsIn(ByteBuffer.wrap(bytes, fingerprint.size, end - fingerprint.size))
    }

    /** Each run's count and its points, to the last byte, or `null` when the counts do not add up to that. */
    private fun runsIn(buffer: ByteBuffer): List<List<GeoCoordinate>>? {
        val runs = mutableListOf<List<GeoCoordinate>>()
        while (buffer.hasRemaining()) {
            val points = if (buffer.remaining() < Int.SIZE_BYTES) 0 else buffer.getInt()
            if (points !in 1..buffer.remaining() / POINT_BYTES) return null
            runs += List(points) { GeoCoordinate(latitude = buffer.getDouble(), longitude = buffer.getDouble()) }
        }
        return runs
    }

    /** Begins with [FORMAT_VERSION], so a file of another format is not a whole one. */
    private fun checksum(bytes: ByteArray, end: Int): Long = CRC32().apply {
        update(FORMAT_VERSION)
        update(bytes, 0, end)
    }.value

    companion object {
        /** The folder in `noBackupFilesDir` production keeps the lines in. */
        const val DIRECTORY_NAME = LibraryStorage.LINE_DIRECTORY_NAME

        /** Raised with every change to what a file holds. */
        internal const val FORMAT_VERSION = 1
        private const val FILE_SUFFIX = ".line"
        private const val POINT_BYTES = 2 * Double.SIZE_BYTES

        /** Far more than the longest line's file takes, about 4 KB. */
        private const val MAX_FILE_BYTES = 64 * 1024L
    }
}
