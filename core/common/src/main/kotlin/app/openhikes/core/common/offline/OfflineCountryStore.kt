package app.openhikes.core.common.offline

import app.openhikes.core.common.storage.syncDirectory
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import app.openhikes.core.model.PendingCountryDownload
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Tri-state read result for device-owned `index.json` and `pending.json` lists.
 *
 * When a file exists on disk but cannot be read or decoded strictly, [Unreadable] signals callers
 * to sweep nothing, overwrite nothing, and refuse new downloads until a later read succeeds.
 */
sealed interface OfflineStoreList<out T> {
    data class Holding<T>(val items: List<T>) : OfflineStoreList<T>
    data object Unreadable : OfflineStoreList<Nothing>
}

/**
 * Atomic file store managing downloaded country PMTiles archives, staging files, and the device's
 * atomic ownership index (`index.json`), pending transfer log (`pending.json`), and cached catalog
 * (`manifest.json`) under `noBackupFilesDir/OfflineCountries`.
 *
 * An archive is on the disk before the index names it, and the index before what it no longer names is
 * deleted: each archive is synced where it is staged ([syncStaged]), and the folder once the archives
 * are in place ([install]) and once the index is ([writeInstalled]). Otherwise a phone that loses power
 * soon after an update can come back with the new build listed, its files empty, and the earlier build
 * gone. The other two lists may come back as they were before their last write, which loses no map.
 */
@Suppress("TooManyFunctions") // A reader and a writer for each list, and one per step of an archive.
class OfflineCountryStore(
    directory: File,
    private val syncFile: (File) -> Unit = ::syncToDisk,
    private val syncDirectory: (File) -> Unit = ::syncDirectory,
    private val usableBytes: (File) -> Long = File::getUsableSpace,
    private val directoryForLaunch: () -> File = { directory }
) {
    // The application can construct the store before the activity supplies the launch overrides.
    // Choose once at first use. Never switch directories during an archive installation.
    val directory: File by lazy(directoryForLaunch)
    val stagingDirectory: File by lazy { File(this.directory, STAGING_DIR_NAME) }
    val indexFile: File by lazy { File(this.directory, INDEX_FILE_NAME) }
    val pendingFile: File by lazy { File(this.directory, PENDING_FILE_NAME) }
    val manifestFile: File by lazy { File(this.directory, MANIFEST_FILE_NAME) }

    fun prepare() {
        ensureDirectory(directory)
        ensureDirectory(stagingDirectory)
    }

    fun readIndex(): OfflineStoreList<InstalledCountryRecord> {
        if (Files.notExists(indexFile.toPath())) return OfflineStoreList.Holding(emptyList())
        return runCatching {
            OfflineStoreList.Holding(OfflineCountryManifestParser.parseStrictRecords(indexFile.readText()))
        }.getOrElse { OfflineStoreList.Unreadable }
    }

    fun writeInstalled(records: List<InstalledCountryRecord>) {
        prepare()
        val sorted = records.sortedBy { it.country.id }
        writeAtomically(indexFile, OfflineCountryManifestParser.encodeRecords(sorted))
        syncDirectory(directory)
    }

    fun readPending(): OfflineStoreList<PendingCountryDownload> {
        if (Files.notExists(pendingFile.toPath())) return OfflineStoreList.Holding(emptyList())
        return runCatching {
            OfflineStoreList.Holding(OfflineCountryManifestParser.parseStrictPending(pendingFile.readText()))
        }.getOrElse { OfflineStoreList.Unreadable }
    }

    fun writePending(downloads: List<PendingCountryDownload>) {
        prepare()
        val sorted = downloads.sortedBy { it.country.id }
        writeAtomically(pendingFile, OfflineCountryManifestParser.encodePending(sorted))
    }

    fun readCachedManifest(): OfflineCountryManifest? {
        if (!manifestFile.isFile) return null
        return runCatching {
            OfflineCountryManifestParser.parseCatalog(manifestFile.readText())
        }.getOrNull()
    }

    fun writeCachedManifest(manifest: OfflineCountryManifest) {
        // An already active store must never cache a catalog fetched for another launch mode.
        if (directory != directoryForLaunch()) throw IOException("Offline catalog belongs to another launch")
        prepare()
        writeAtomically(manifestFile, OfflineCountryManifestParser.encodeManifest(manifest))
    }

    /**
     * Resolves an installed archive path after validating [OfflineCountryFile.hasSafeName].
     */
    fun fileFor(file: OfflineCountryFile): File {
        require(file.hasSafeName) { "Unsafe offline country file name: ${file.path}" }
        return File(directory, file.fileName)
    }

    /**
     * Resolves a staged archive path after validating [OfflineCountryFile.hasSafeName].
     */
    fun stagedFileFor(file: OfflineCountryFile): File {
        require(file.hasSafeName) { "Unsafe offline country file name: ${file.path}" }
        return File(stagingDirectory, file.fileName)
    }

    /**
     * Resolves an in-progress partial download file in [stagingDirectory].
     */
    fun partialFileFor(file: OfflineCountryFile): File {
        require(file.hasSafeName) { "Unsafe offline country file name: ${file.path}" }
        return File(stagingDirectory, "${file.fileName}$PARTIAL_SUFFIX")
    }

    /**
     * Puts the verified staged [file] on the disk, so that it may be installed. Returns `false` where the
     * disk refuses. The owner must discard that file under its attempt lock, since a second sync
     * could pass after lost bytes, and the staged name could already belong to another attempt.
     */
    fun syncStaged(file: OfflineCountryFile): Boolean = try {
        syncFile(stagedFileFor(file))
        true
    } catch (_: IOException) {
        false
    }

    /**
     * Moves synced archives into place before [commit] writes the index. A repair can replace a
     * file the old index still names. That one steps aside under another name until commit, so that
     * even a failed last move can put back its exact bytes without copying a whole map. It is
     * renamed, never linked, because Android refuses an app any hard link. Where the process dies
     * while the name the index holds is free, the next launch puts the file back
     * ([restoreReplaced]); one left over after that is an unowned archive and swept.
     */
    fun install(
        files: List<OfflineCountryFile>,
        keeping: Collection<InstalledCountryRecord> = emptyList(),
        commit: () -> Unit = {}
    ) {
        prepare()
        val keptNames = keeping.flatMap { it.files }.map { it.fileName }.toSet()
        val moved = mutableSetOf<OfflineCountryFile>()
        val replaced = mutableSetOf<OfflineCountryFile>()
        try {
            for (file in files) {
                val source = stagedFileFor(file)
                val destination = fileFor(file)
                if (!source.isFile) throw IOException("Staged archive missing: ${file.fileName}")
                if (file.fileName in keptNames && destination.isFile) {
                    moveReplacing(destination, replacedFileFor(file))
                    replaced.add(file)
                }
                moveReplacing(source, destination)
                moved.add(file)
            }
            syncDirectory(directory)
            commit()
        } catch (failure: IOException) {
            for (file in files.asReversed()) {
                val installed = fileFor(file)
                if (file in moved) {
                    runCatching { moveReplacing(installed, stagedFileFor(file)) }.onFailure(failure::addSuppressed)
                }
                if (file in replaced) {
                    runCatching { moveReplacing(replacedFileFor(file), installed) }.onFailure(failure::addSuppressed)
                }
            }
            throw failure
        }
        replaced.forEach { replacedFileFor(it).delete() }
    }

    /**
     * Puts back each file of [records] that [install] had moved aside when the process died, where
     * nothing has taken its name yet. Call it before the archives are opened and [sweep] runs.
     */
    fun restoreReplaced(records: List<InstalledCountryRecord>) {
        for (file in records.flatMap { it.files }) {
            val replaced = replacedFileFor(file)
            if (replaced.isFile && Files.notExists(fileFor(file).toPath())) {
                // Where it cannot be moved, the area is missing a file, which the hiker can repair.
                runCatching { moveReplacing(replaced, fileFor(file)) }
            }
        }
    }

    private fun replacedFileFor(file: OfflineCountryFile) = File(directory, "$REPLACED_PREFIX${file.fileName}")

    /**
     * Deletes installed [files] except any still referenced by [keeping].
     */
    fun remove(files: List<OfflineCountryFile>, keeping: List<InstalledCountryRecord> = emptyList()) {
        val keptNames = keeping.flatMap { it.files }.map { it.fileName }.toSet()
        for (file in files) {
            if (file.fileName !in keptNames) {
                fileFor(file).delete()
            }
        }
    }

    /**
     * Deletes every `.pmtiles` (and `.part`) file in [directory] and [stagingDirectory] that is not
     * referenced by [keeping] or [pending]. Never call when [readIndex] or [readPending] returned
     * [OfflineStoreList.Unreadable].
     */
    fun sweep(keeping: List<InstalledCountryRecord>, pending: List<PendingCountryDownload>) {
        val keptInstalled = keeping.flatMap { it.files }.map { it.fileName }.toSet()
        val keptStaged = pending.flatMap { it.files }.flatMap { listOf(it.fileName, "${it.fileName}$PARTIAL_SUFFIX") }
            .toSet()
        sweepFolder(directory, keptInstalled)
        sweepFolder(stagingDirectory, keptStaged)
    }

    /** Whether a download that has [byteCount] bytes to write may start. */
    fun hasRoomToStart(byteCount: Long): Boolean = hasRoomFor(byteCount, SPARE_BYTES)

    /** Whether a download of [files] under way may go on: what they still lack fits, if they lack anything. */
    fun hasRoomToGoOn(files: List<OfflineCountryFile>): Boolean {
        val bytesToWrite = files.filterNot { stagedFileFor(it).length() == it.byteCount }
            .sumOf { (it.byteCount - partialFileFor(it).length()).coerceAtLeast(0L) }
        return bytesToWrite == 0L || hasRoomFor(bytesToWrite, SPARE_BYTES_UNDER_WAY)
    }

    /** Where the folder cannot be made there is nothing to ask, and the write itself has to tell. */
    private fun hasRoomFor(byteCount: Long, spareBytes: Long): Boolean {
        runCatching { ensureDirectory(directory) }
        return !directory.isDirectory || usableBytes(directory) >= byteCount + spareBytes
    }

    companion object {
        const val DIRECTORY_NAME = "OfflineCountries"

        /** What a download leaves free on the phone, or it does not start. */
        const val SPARE_BYTES = 500L * 1024L * 1024L

        /**
         * What a download under way leaves free, or it goes no further. Less than [SPARE_BYTES], so one
         * that just fit when it started is not stopped by the little the phone wrote meanwhile.
         */
        const val SPARE_BYTES_UNDER_WAY = SPARE_BYTES / 2
        private const val REPLACED_PREFIX = ".previous-"
        private const val STAGING_DIR_NAME = "Staging"
        private const val INDEX_FILE_NAME = "index.json"
        private const val PENDING_FILE_NAME = "pending.json"
        private const val MANIFEST_FILE_NAME = "manifest.json"
    }
}

private const val TEMP_SUFFIX = ".tmp"
private const val PARTIAL_SUFFIX = ".part"

private fun sweepFolder(folder: File, keptNames: Set<String>) {
    val children = folder.listFiles() ?: return
    for (child in children) {
        if (!child.isFile) continue
        val name = child.name
        val isArchiveOrPart = name.endsWith(OfflineCountryFile.FILE_EXTENSION) ||
            name.endsWith("${OfflineCountryFile.FILE_EXTENSION}$PARTIAL_SUFFIX")
        if (isArchiveOrPart && name !in keptNames) {
            child.delete()
        }
    }
}

private fun writeAtomically(target: File, content: String) {
    val tmp = File(target.parentFile, "${target.name}$TEMP_SUFFIX")
    val bytes = content.encodeToByteArray()
    FileOutputStream(tmp).use { stream ->
        stream.write(bytes)
        stream.flush()
        stream.fd.sync()
    }
    moveReplacing(tmp, target)
}

/** Only ever renames, both being in the store's own folder: a copy would not be synced. */
private fun moveReplacing(source: File, target: File) {
    Files.move(
        source.toPath(),
        target.toPath(),
        StandardCopyOption.REPLACE_EXISTING,
        StandardCopyOption.ATOMIC_MOVE
    )
}

private fun syncToDisk(file: File) = FileInputStream(file).use { it.fd.sync() }

private fun ensureDirectory(dir: File) {
    if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
        throw IOException("Failed to create offline directory: ${dir.path}")
    }
}
