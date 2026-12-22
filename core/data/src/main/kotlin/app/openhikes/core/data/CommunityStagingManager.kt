package app.openhikes.core.data

import android.content.Context
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Owns ephemeral per-visit staging directories for downloaded Wikimedia Commons preview and area
 * thumbnails under `cacheDir/community_staging`, sweeping orphaned directories safely off-main.
 *
 * A directory is in use from the moment its path is handed out until it is deleted here
 * ([isInUse]), so whoever asks for one keeps it exactly as long as something reads or writes it: a
 * community trail being saved keeps its preview's after the preview has closed.
 */
@Singleton
class CommunityStagingManager @Inject constructor(
    @ApplicationContext context: Context,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val rootDir: File = File(context.cacheDir, STAGING_DIR_NAME)
    private val pathsInUse: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Whether [directory] was handed out by this process and not deleted yet. Any other directory
     * under the staging root was left behind by an earlier process.
     */
    fun isInUse(directory: File): Boolean = directory.absolutePath in pathsInUse

    fun createVisitDirectory(prefix: String = "visit"): File = newVisitDirectoryPath(prefix).apply { mkdirs() }

    /** Chooses a fresh staging path that the first download can create when it writes. */
    fun newVisitDirectoryPath(prefix: String): File {
        val safePrefix = prefix.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "visit" }
        return File(rootDir, "${safePrefix}_${UUID.randomUUID()}").also { pathsInUse += it.absolutePath }
    }

    suspend fun deleteDirectory(directory: File) = withContext(ioDispatcher) {
        delete(directory)
    }

    private fun delete(directory: File) {
        runCatching { directory.deleteRecursively() }
        pathsInUse -= directory.absolutePath
    }

    /**
     * Deletes every directory [createVisitDirectory] made with [prefix] except those in [keep]:
     * for an owner that knows which of its directories this process still uses, so a directory a
     * killed process left behind goes the next time the owner makes one.
     */
    suspend fun deleteVisitDirectories(prefix: String, keep: Set<File>) = withContext(ioDispatcher) {
        val kept = keep.mapTo(HashSet()) { it.absolutePath }
        rootDir.listFiles { entry -> entry.isDirectory && entry.name.startsWith("${prefix}_") }
            ?.filterNot { it.absolutePath in kept }
            ?.forEach(::delete)
    }

    suspend fun sweepStale(keepPaths: Set<String> = emptySet(), maxAgeMillis: Long = STALE_AGE_MILLIS) =
        withContext(ioDispatcher) {
            if (!rootDir.isDirectory) return@withContext
            val now = clock.nowEpochMillis()
            val entries = rootDir.listFiles() ?: return@withContext
            for (entry in entries) {
                if (entry.absolutePath in keepPaths) continue
                val age = now - entry.lastModified()
                if (age > maxAgeMillis) {
                    runCatching { entry.deleteRecursively() }
                }
            }
        }

    companion object {
        const val STAGING_DIR_NAME = "community_staging"
        private const val STALE_AGE_MILLIS = 2L * 60L * 60L * 1000L
    }
}
