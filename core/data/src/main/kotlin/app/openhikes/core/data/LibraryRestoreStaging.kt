package app.openhikes.core.data

import android.annotation.SuppressLint
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.LibraryArchiveReadResult
import app.openhikes.core.common.backup.LibraryArchiveReader
import app.openhikes.core.model.LibraryBackupFailure
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Stages both kinds of restore under the same archive validation and free-space bounds. */
internal class LibraryRestoreStaging(
    private val root: File,
    private val fileIo: LibraryArchiveFileIo,
    private val ioDispatcher: CoroutineDispatcher
) {
    suspend fun <T> read(
        uriString: String,
        configured: LibraryArchiveLimits,
        failure: (LibraryBackupFailure) -> T,
        useStaged: suspend (LibraryArchiveReadResult.Staged, LibraryArchiveLimits) -> T
    ): T = withContext(ioDispatcher) {
        // A restore the process did not live to finish may have left staged files behind.
        root.deleteRecursively()
        val stagingDir = File(root, UUID.randomUUID().toString())
        try {
            if (!stagingDir.mkdirs()) throw IOException("Unable to stage the backup")
            val limits = configured.copy(maxTotalBytes = minOf(configured.maxTotalBytes, stagingBudgetBytes()))
            when (val read = readStaged(uriString, stagingDir, limits)) {
                is LibraryArchiveReadResult.Failure -> failure(read.reason)
                is LibraryArchiveReadResult.Staged -> useStaged(read, limits)
            }
        } catch (_: IOException) {
            failure(LibraryBackupFailure.UNREADABLE)
        } finally {
            withContext(NonCancellable) { stagingDir.deleteRecursively() }
        }
    }

    private suspend fun readStaged(
        uriString: String,
        stagingDir: File,
        limits: LibraryArchiveLimits
    ): LibraryArchiveReadResult = try {
        fileIo.read(uriString) { input -> LibraryArchiveReader.read(input, stagingDir, limits) }
    } catch (_: SecurityException) {
        LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE)
    }

    /**
     * Free space is a ceiling on what a zip may decompress to. The staged files are deleted after
     * the restore, so there is no need to ask the system to clear other apps' caches.
     */
    @SuppressLint("UsableSpace")
    private fun stagingBudgetBytes(): Long {
        val usable = root.parentFile?.usableSpace ?: 0L
        return (usable - FREE_SPACE_RESERVE_BYTES).coerceIn(0L, LibraryArchiveLimits.STANDARD_MAX_TOTAL_BYTES)
    }

    companion object {
        /** Kept free on the phone by whatever stages a library in the cache. */
        const val FREE_SPACE_RESERVE_BYTES = 256L * 1024L * 1024L
    }
}
