package app.openhikes.core.database

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Installs a fully restored library beside the original one using atomic renames on the app's
 * private filesystem. The pending directory is a rollback journal: while its marker is present,
 * the first database open must finish rolling back any interrupted swap. An atomic rename of the
 * entire journal is the commit, after which it is an archive the hiker can remove in Settings.
 *
 * The presence of each original in the journal and each replacement in staging identifies what
 * has already moved. Rollback moves a replacement back before moving the original home. Even an
 * interruption of rollback therefore leaves enough information to resume it. A completed rollback
 * clears the marker before deleting staging, so a partially deleted stage is never replayed.
 */
internal class LibraryRecoveryFiles(
    private val root: File,
    private val portableFile: File,
    private val localFile: File,
    private val photoDirectory: File,
    private val rename: (File, File) -> Unit = { from, to ->
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }
) {
    private val pending = File(root, "pending")
    private val marker = File(pending, "rollback")
    private val originals = File(pending, "originals")
    private val replacement = File(pending, "replacement")
    val portable = File(replacement, "portable.db")
    val local = File(replacement, "local.db")
    val photos = File(replacement, "photos")

    private val entries = databaseEntries(portableFile, "portable", portable) +
        databaseEntries(localFile, "local", local) +
        Entry(photoDirectory, File(originals, photoDirectory.name), photos)

    /** Evidence of a previous library even when both main database files are gone. */
    fun hasLogsOrPhotos(): Boolean {
        if (!Files.notExists(photoDirectory.toPath())) {
            val entries = photoDirectory.listFiles() ?: throw IOException("Unable to inspect the library photos")
            if (entries.any { it.isFile }) return true
        }
        return hasLog(portableFile) || hasLog(localFile)
    }

    private fun hasLog(database: File): Boolean = listOf("-wal", "-journal").any { suffix ->
        val path = File(database.path + suffix).toPath()
        !Files.notExists(path) && Files.size(path) > 0L
    }

    fun prepare(keepPortable: Boolean, keepLocal: Boolean) {
        rollBackInterrupted()
        createDirectory(originals)
        createDirectory(photos)
        if (keepPortable) {
            // The on-disk helpers were closed before making copies. Preserve a healthy portable
            // library and its photos when only device-local state was damaged.
            copyDatabase(portableFile, portable)
            if (photoDirectory.isDirectory && !photoDirectory.copyRecursively(photos, overwrite = true)) {
                throw IOException("Unable to stage the saved photos")
            }
        }
        if (keepLocal) copyDatabase(localFile, local)
    }

    private fun copyDatabase(source: File, target: File) {
        source.copyTo(target)
        for (suffix in listOf("-wal", "-journal")) {
            val sidecar = File(source.path + suffix)
            if (sidecar.isFile) sidecar.copyTo(File(target.path + suffix))
        }
    }

    /** Caller has closed both staged Room databases and validated the result. */
    fun install() {
        beginSwap()
        for (entry in entries) {
            if (entry.live.exists()) {
                createDirectory(checkNotNull(entry.archived.parentFile))
                move(entry.live, entry.archived)
            }
        }
        for (entry in entries) {
            val staged = entry.staged ?: continue
            createDirectory(checkNotNull(entry.live.parentFile))
            move(staged, entry.live)
        }

        // All active names are durable. A successful rename here is the point of no return. If
        // directory syncing fails after it, either on-disk name still describes a recoverable state.
        rename(pending, File(root, "$ARCHIVE_PREFIX${UUID.randomUUID()}"))
        runCatching { syncDirectory(root) }
    }

    private fun beginSwap() {
        for (entry in entries) {
            val staged = entry.staged ?: continue
            if (!staged.exists()) throw IOException("Incomplete recovery stage")
        }
        syncTree(replacement)
        syncDirectory(originals)
        // Persist the journal layout before the first live file can move.
        if (!marker.createNewFile()) throw IOException("Recovery journal already prepared")
        syncDirectory(pending)
        syncDirectory(root)
        syncDirectory(checkNotNull(root.parentFile))
    }

    fun rollBackInterrupted() {
        if (marker.exists()) {
            for (entry in entries.asReversed()) {
                val staged = entry.staged
                if (staged != null && !staged.exists()) {
                    move(entry.live, staged)
                }
                if (entry.archived.exists()) move(entry.archived, entry.live)
            }
            Files.delete(marker.toPath())
            syncDirectory(pending)
        }
        if (pending.exists() && !pending.deleteRecursively()) {
            throw IOException("Unable to clear recovery staging")
        }
    }

    fun hasRetainedLibrary(): Boolean = retainedLibraries().isNotEmpty()

    fun deleteRetainedLibraries(): Boolean {
        var deleted = true
        for (archive in retainedLibraries()) {
            if (!archive.deleteRecursively()) deleted = false
        }
        return deleted
    }

    private fun retainedLibraries(): List<File> =
        root.listFiles { file -> file.isDirectory && file.name.startsWith(ARCHIVE_PREFIX) }?.toList().orEmpty()

    private fun databaseEntries(live: File, key: String, staged: File): List<Entry> =
        listOf("", "-wal", "-shm", "-journal").map { suffix ->
            Entry(
                live = File(live.path + suffix),
                archived = File(originals, "$key/${live.name}$suffix"),
                staged = staged.takeIf { suffix.isEmpty() }
            )
        }

    private fun createDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Unable to make recovery directory")
        directory.parentFile?.let(::syncDirectory)
    }

    private fun move(from: File, to: File) {
        if (!Files.notExists(to.toPath())) throw IOException("Recovery destination is not available")
        rename(from, to)
        syncDirectory(checkNotNull(from.parentFile))
        syncDirectory(checkNotNull(to.parentFile))
    }

    private fun syncTree(path: File) {
        if (path.isDirectory) {
            val children = path.listFiles() ?: throw IOException("Unable to list recovery files")
            for (child in children) syncTree(child)
        }
        FileChannel.open(
            path.toPath(),
            if (path.isDirectory) StandardOpenOption.READ else StandardOpenOption.WRITE
        ).use { it.force(true) }
    }

    private fun syncDirectory(directory: File) {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    private data class Entry(val live: File, val archived: File, val staged: File?)

    companion object {
        const val DIRECTORY_NAME = "library-recovery"
        private const val ARCHIVE_PREFIX = "damaged-"
    }
}
