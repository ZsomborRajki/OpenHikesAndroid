package app.openhikes.core.data

import android.content.Context
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Coordinates temporary camera capture files in `cacheDir/camera_captures`, keeping active
 * captures protected while sweeping abandoned files safely off the main thread.
 */
@Singleton
class CameraCaptureTempStore(
    private val rootDir: File,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        clock: OpenHikesClock,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        rootDir = File(context.cacheDir, DIRECTORY_NAME),
        clock = clock,
        ioDispatcher = ioDispatcher
    )

    private val activePaths: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    fun createCaptureFile(prefix: String = DEFAULT_FILE_PREFIX): File =
        createTempFileInDir(rootDir, prefix).also(::markActive)

    fun markActive(file: File) {
        activePaths.add(file.absolutePath)
    }

    fun unmarkActive(file: File) {
        activePaths.remove(file.absolutePath)
    }

    fun isActive(file: File): Boolean = activePaths.contains(file.absolutePath)

    suspend fun readBytes(file: File): ByteArray? = withContext(ioDispatcher) {
        try {
            if (!file.isFile) {
                null
            } else {
                file.readBytes().takeIf { it.isNotEmpty() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    suspend fun deleteFile(file: File) {
        unmarkActive(file)
        withContext(ioDispatcher) {
            runCatching { file.delete() }
        }
    }

    suspend fun sweepAbandoned(
        extraKeepPaths: Set<String> = emptySet(),
        gracePeriodMillis: Long = ABANDONED_GRACE_PERIOD_MILLIS
    ): Int = withContext(ioDispatcher) {
        if (!rootDir.isDirectory) return@withContext 0
        val now = clock.nowEpochMillis()
        val entries = rootDir.listFiles() ?: return@withContext 0
        var removed = 0
        for (entry in entries) {
            val isAbandonedFile = entry.isFile &&
                entry.absolutePath !in activePaths &&
                entry.absolutePath !in extraKeepPaths &&
                abs(now - entry.lastModified()) >= gracePeriodMillis
            if (isAbandonedFile && runCatching { entry.delete() }.getOrDefault(false)) {
                removed += 1
            }
        }
        removed
    }

    companion object {
        const val DIRECTORY_NAME = "camera_captures"
        const val DEFAULT_FILE_PREFIX = "capture"
        const val ABANDONED_GRACE_PERIOD_MILLIS = 60L * 60L * 1_000L

        fun createTempFile(cacheDir: File, prefix: String = DEFAULT_FILE_PREFIX): File =
            createTempFileInDir(File(cacheDir, DIRECTORY_NAME), prefix)

        private fun createTempFileInDir(directory: File, prefix: String): File {
            val safePrefix = prefix.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
                .ifEmpty { DEFAULT_FILE_PREFIX }
            directory.mkdirs()
            return File(directory, "$safePrefix-${UUID.randomUUID()}.jpg")
        }
    }
}
