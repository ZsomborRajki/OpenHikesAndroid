package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.widget.WidgetSnapshotCodec
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Atomic device-local snapshot storage shared between the main app, Glance home screen widgets,
 * and the Quick Settings recording tile without touching Room on widget render threads.
 */
@Suppress("TooManyFunctions")
interface WidgetSnapshotStore {
    /**
     * Monotonic in-process revision bumped after every snapshot write, clear, or prune so active
     * Jetpack Glance sessions immediately reload updated snapshots without waiting for a new session.
     * A write that fails on disk leaves it unchanged.
     */
    val snapshotVersion: StateFlow<Long>

    suspend fun loadSelectedTrail(): SharedTrailSnapshot?

    suspend fun saveSelectedTrail(snapshot: SharedTrailSnapshot)

    /** Checks [expectedHikeId] under the write lock and returns whether a snapshot was removed. */
    suspend fun clearSelectedTrail(expectedHikeId: HikeId? = null): Boolean

    /**
     * Reads the selected trail and writes [transform]'s answer in one step under the store's lock,
     * so a concurrent writer can never land between the read and the write. A `null` answer leaves
     * the file as it is. Returns whether it wrote, `false` also when the disk refused. [transform] must
     * be quick and free of side effects.
     */
    suspend fun updateSelectedTrail(transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?): Boolean {
        val next = transform(loadSelectedTrail()) ?: return false
        saveSelectedTrail(next)
        return true
    }

    suspend fun loadPinnedTrail(hikeId: HikeId): SharedTrailSnapshot?

    /**
     * Writes the snapshot that widgets pinned to [SharedTrailSnapshot.hikeId] draw. A failure keeps
     * any earlier snapshot, so widget setup can keep the previous pin and let the hiker try again.
     * Background refreshes may ignore the result: the next change writes the snapshot again.
     */
    suspend fun savePinnedTrail(snapshot: SharedTrailSnapshot): Result<Unit>

    suspend fun removePinnedTrail(hikeId: HikeId)

    /**
     * Like [updateSelectedTrail] for [hikeId]'s pinned trail. [transform] is given `null` when that
     * hike has no pinned snapshot, and decides whether it gets one.
     */
    suspend fun updatePinnedTrail(hikeId: HikeId, transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?): Boolean {
        val next = transform(loadPinnedTrail(hikeId)) ?: return false
        return savePinnedTrail(next).isSuccess
    }

    suspend fun listPinnedHikeIds(): Set<HikeId>

    suspend fun prunePinnedTrails(validHikeIds: Set<HikeId>)

    suspend fun loadRecording(): SharedRecordingSnapshot?

    suspend fun saveRecording(snapshot: SharedRecordingSnapshot)

    suspend fun clearRecording(sessionId: String? = null): Boolean

    suspend fun loadWeather(): SharedWeatherReading?

    suspend fun saveWeather(reading: SharedWeatherReading)

    suspend fun clearWeather()
}

/**
 * Atomic no-backup file store persisting widget JSON files inside [rootDir].
 *
 * Pinned trail files are keyed by SHA-256 hex digest of [HikeId.value] so arbitrary identifiers can
 * never trigger path traversal or platform filename violations.
 */
@Suppress("TooManyFunctions")
internal class FileWidgetSnapshotStore(
    private val rootDir: File,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : WidgetSnapshotStore {
    private val ioMutex = Mutex()
    private val snapshotVersionState = MutableStateFlow(0L)
    override val snapshotVersion: StateFlow<Long> = snapshotVersionState.asStateFlow()
    private val selectedTrailFile: File get() = File(rootDir, SELECTED_TRAIL_FILE)
    private val recordingFile: File get() = File(rootDir, RECORDING_FILE)
    private val weatherFile: File get() = File(rootDir, WEATHER_FILE)
    private val pinnedDir: File get() = File(rootDir, PINNED_DIR_NAME)

    override suspend fun loadSelectedTrail(): SharedTrailSnapshot? = withContext(ioDispatcher) {
        ioMutex.withLock {
            readTextOrNull(selectedTrailFile)?.let(WidgetSnapshotCodec::decodeTrail)
        }
    }

    override suspend fun saveSelectedTrail(snapshot: SharedTrailSnapshot) {
        withContext(ioDispatcher) {
            ioMutex.withLock {
                writeAtomic(selectedTrailFile, WidgetSnapshotCodec.encodeTrail(snapshot))
            }
        }
    }

    override suspend fun updateSelectedTrail(transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?): Boolean =
        withContext(ioDispatcher) {
            ioMutex.withLock {
                val current = readTextOrNull(selectedTrailFile)?.let(WidgetSnapshotCodec::decodeTrail)
                val next = transform(current) ?: return@withLock false
                writeAtomic(selectedTrailFile, WidgetSnapshotCodec.encodeTrail(next)).isSuccess
            }
        }

    override suspend fun clearSelectedTrail(expectedHikeId: HikeId?): Boolean = withContext(ioDispatcher) {
        ioMutex.withLock {
            if (expectedHikeId != null) {
                val current = readTextOrNull(selectedTrailFile)?.let(WidgetSnapshotCodec::decodeTrail)
                if (current?.hikeId != expectedHikeId) return@withLock false
            }
            val deleted = selectedTrailFile.delete()
            if (deleted) bumpVersion()
            deleted
        }
    }

    override suspend fun loadPinnedTrail(hikeId: HikeId): SharedTrailSnapshot? = withContext(ioDispatcher) {
        ioMutex.withLock {
            val file = pinnedFileFor(hikeId)
            readTextOrNull(file)?.let(WidgetSnapshotCodec::decodeTrail)?.takeIf { it.hikeId == hikeId }
        }
    }

    override suspend fun savePinnedTrail(snapshot: SharedTrailSnapshot): Result<Unit> = withContext(ioDispatcher) {
        ioMutex.withLock {
            writeAtomic(pinnedFileFor(snapshot.hikeId), WidgetSnapshotCodec.encodeTrail(snapshot))
        }
    }

    override suspend fun updatePinnedTrail(
        hikeId: HikeId,
        transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?
    ): Boolean = withContext(ioDispatcher) {
        ioMutex.withLock {
            val file = pinnedFileFor(hikeId)
            val current = readTextOrNull(file)?.let(WidgetSnapshotCodec::decodeTrail)?.takeIf { it.hikeId == hikeId }
            val next = transform(current)?.takeIf { it.hikeId == hikeId } ?: return@withLock false
            writeAtomic(file, WidgetSnapshotCodec.encodeTrail(next)).isSuccess
        }
    }

    override suspend fun removePinnedTrail(hikeId: HikeId) = withContext(ioDispatcher) {
        ioMutex.withLock {
            pinnedFileFor(hikeId).delete()
            bumpVersion()
        }
    }

    override suspend fun listPinnedHikeIds(): Set<HikeId> = withContext(ioDispatcher) {
        ioMutex.withLock {
            val files = pinnedDir.listFiles().orEmpty()
            files.mapNotNullTo(HashSet()) { file ->
                if (!file.isFile || !file.name.endsWith(JSON_SUFFIX)) return@mapNotNullTo null
                readTextOrNull(file)?.let(WidgetSnapshotCodec::decodeTrail)?.hikeId
            }
        }
    }

    override suspend fun prunePinnedTrails(validHikeIds: Set<HikeId>) = withContext(ioDispatcher) {
        ioMutex.withLock {
            val files = pinnedDir.listFiles().orEmpty()
            var removedAny = false
            for (file in files) {
                if (!file.isFile || !file.name.endsWith(JSON_SUFFIX)) continue
                val decoded = readTextOrNull(file)?.let(WidgetSnapshotCodec::decodeTrail)
                if (decoded == null || decoded.hikeId !in validHikeIds) {
                    if (file.delete()) {
                        removedAny = true
                    }
                }
            }
            if (removedAny) {
                bumpVersion()
            }
        }
    }

    override suspend fun loadRecording(): SharedRecordingSnapshot? = withContext(ioDispatcher) {
        ioMutex.withLock {
            readTextOrNull(recordingFile)?.let(WidgetSnapshotCodec::decodeRecording)
        }
    }

    override suspend fun saveRecording(snapshot: SharedRecordingSnapshot) {
        withContext(ioDispatcher) {
            ioMutex.withLock {
                writeAtomic(recordingFile, WidgetSnapshotCodec.encodeRecording(snapshot))
            }
        }
    }

    override suspend fun clearRecording(sessionId: String?): Boolean = withContext(ioDispatcher) {
        ioMutex.withLock {
            if (sessionId != null) {
                val current = readTextOrNull(recordingFile)?.let(WidgetSnapshotCodec::decodeRecording)
                if (current != null && current.sessionId != sessionId) return@withLock false
            }
            val deleted = recordingFile.delete()
            if (deleted) {
                bumpVersion()
            }
            deleted
        }
    }

    override suspend fun loadWeather(): SharedWeatherReading? = withContext(ioDispatcher) {
        ioMutex.withLock {
            readTextOrNull(weatherFile)?.let(WidgetSnapshotCodec::decodeWeather)
        }
    }

    override suspend fun saveWeather(reading: SharedWeatherReading) {
        withContext(ioDispatcher) {
            ioMutex.withLock {
                writeAtomic(weatherFile, WidgetSnapshotCodec.encodeWeather(reading))
            }
        }
    }

    override suspend fun clearWeather() = withContext(ioDispatcher) {
        ioMutex.withLock {
            weatherFile.delete()
            bumpVersion()
        }
    }

    private fun bumpVersion() {
        snapshotVersionState.update { it + 1L }
    }

    private fun pinnedFileFor(hikeId: HikeId): File = File(pinnedDir, "pinned_${sha256Hex(hikeId.value)}$JSON_SUFFIX")

    private fun readTextOrNull(file: File): String? = if (file.isFile) {
        runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    } else {
        null
    }

    /**
     * Replaces [target] through a temp file and bumps [snapshotVersion] only once the new content is
     * in place. It never falls back to writing [target] directly: a half-written snapshot decodes to
     * nothing, so keeping the previous file whole is better than a partial one.
     */
    private fun writeAtomic(target: File, content: String): Result<Unit> {
        val tempFile = File(target.parentFile, "${target.name}.tmp")
        return try {
            target.parentFile?.mkdirs()
            tempFile.writeText(content, Charsets.UTF_8)
            if (!tempFile.renameTo(target)) throw IOException("Could not replace ${target.name}")
            bumpVersion()
            Result.success(Unit)
        } catch (error: IOException) {
            tempFile.delete()
            Result.failure(error)
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(digest.size * 2)
        for (byte in digest) {
            out.append(HEX_CHARS[(byte.toInt() ushr HEX_SHIFT) and HEX_MASK])
            out.append(HEX_CHARS[byte.toInt() and HEX_MASK])
        }
        return out.toString()
    }

    companion object {
        const val DIRECTORY_NAME = "widget"
        private const val SELECTED_TRAIL_FILE = "selected_trail.json"
        private const val RECORDING_FILE = "recording.json"
        private const val WEATHER_FILE = "weather.json"
        private const val PINNED_DIR_NAME = "pinned"
        private const val JSON_SUFFIX = ".json"
        private const val HEX_SHIFT = 4
        private const val HEX_MASK = 0x0F
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
