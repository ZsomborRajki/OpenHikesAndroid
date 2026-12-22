package app.openhikes.core.data

import android.content.Context
import app.openhikes.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Owns the ephemeral staging directories of downloaded Wikimedia Commons thumbnails under
 * `cacheDir/community_staging`: Community's areas and previews, Trail Maker's drawings, and the
 * photos on their way into a hike.
 *
 * A directory is in use from the moment its path is handed out until it is deleted here
 * ([isInUse]), so whoever asks for one keeps it exactly as long as something reads or writes it: a
 * community trail being saved keeps its preview's after the preview has closed. One whose process
 * ended before that is left behind, and goes at the next launch ([sweepAbandoned]).
 */
@Singleton
class CommunityStagingManager @Inject constructor(
    @ApplicationContext context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val rootDir: File = File(context.cacheDir, STAGING_DIR_NAME)
    private val pathsInUse: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val hasSwept = AtomicBoolean(false)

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

    /**
     * Deletes [directory], even for a caller that is cancelled: this process has no later moment to
     * delete it, since [sweepAbandoned] spares what is in use.
     */
    suspend fun deleteDirectory(directory: File) = withContext(NonCancellable + ioDispatcher) {
        delete(directory)
    }

    /**
     * Deletes the directories earlier processes left behind, once per process however many windows
     * ask. One that can't be deleted is left to the next process.
     *
     * A directory is told apart by its path alone: each has a random name of its own and is in use
     * before it is on disk, so one found there that is not in use was made by another process,
     * whatever the clock or its file times say.
     */
    suspend fun sweepAbandoned() = withContext(ioDispatcher) {
        if (!hasSwept.compareAndSet(false, true)) return@withContext
        rootDir.listFiles()?.filterNot(::isInUse)?.forEach(::delete)
    }

    /** Deletes [directory] and what it holds, removing a symbolic link itself and never its target. */
    @OptIn(ExperimentalPathApi::class)
    private fun delete(directory: File) {
        runCatching { directory.toPath().deleteRecursively() }
        pathsInUse -= directory.absolutePath
    }

    companion object {
        const val STAGING_DIR_NAME = "community_staging"
    }
}
