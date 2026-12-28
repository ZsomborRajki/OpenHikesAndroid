package app.openhikes.core.database

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Only the live pair has a history. A recovery stage deliberately starts with just one member. */
internal class LibraryStartup(
    private val files: LibraryRecoveryFiles,
    private val stage: (LibraryOpening) -> OpenHikesDatabases
) {
    fun markInitialized() = files.markInitialized()

    /**
     * First creation always starts with the portable file. An interruption can leave it empty,
     * but never beside an initialized local database. Check before SQLite touches either file.
     */
    fun checkForLoss(): List<LibraryFileOpenResult>? {
        files.rollBackInterrupted()
        if (files.portableFile.sizeOrZero() > 0L) return null
        return when {
            files.localFile.sizeOrZero() > 0L -> listOf(LibraryFileOpenResult.CORRUPT, inspectLocalCopy())
            hasHistory() -> listOf(LibraryFileOpenResult.CORRUPT, LibraryFileOpenResult.ABSENT)
            else -> null
        }
    }

    /** Even a successful open can migrate the local file or checkpoint its WAL. Try a copy. */
    private fun inspectLocalCopy(): LibraryFileOpenResult = try {
        files.prepare(keepPortable = false, keepLocal = true)
        val opening = LibraryOpening()
        val copy = stage(opening)
        try {
            val result = opening.outcome()
            when {
                result.storage == LibraryStorageState.DURABLE -> LibraryFileOpenResult.OPEN
                result.canRecoverCorruption -> LibraryFileOpenResult.CORRUPT
                else -> LibraryFileOpenResult.UNAVAILABLE
            }
        } finally {
            copy.portable.close()
            copy.local.close()
        }
    } finally {
        files.rollBackInterrupted()
    }

    private fun hasHistory(): Boolean {
        val lines = File(files.photoDirectory.parentFile, LibraryStorage.LINE_DIRECTORY_NAME)
        val savedFiles = files.photoDirectory.hasFiles() || lines.hasFiles()
        return savedFiles ||
            !Files.notExists(files.initialized.toPath()) ||
            files.portableFile.hasLog() ||
            files.localFile.hasLog()
    }

    private fun File.hasFiles(): Boolean {
        if (Files.notExists(toPath())) return false
        val entries = listFiles() ?: throw IOException("Unable to inspect library files")
        return entries.any { it.isFile }
    }

    private fun File.sizeOrZero(): Long = if (Files.notExists(toPath())) 0L else Files.size(toPath())

    private fun File.hasLog(): Boolean {
        val journal = File(path + "-journal")
        val bytes = journal.sizeOrZero()
        return File(path + "-wal").sizeOrZero() > 0L ||
            (bytes > 0L && (bytes !in BLOCK_SIZES || !journal.isInitialHeader()))
    }

    /**
     * In TRUNCATE mode a killed CREATE can leave a single unsynced journal header. Its first
     * twelve bytes (magic and record count) are zero, followed by a random checksum seed, the
     * original page count, sector size and page size, in big endian. Never ignore page records.
     */
    private fun File.isInitialHeader(): Boolean = DataInputStream(inputStream()).use { input ->
        val magic = input.readLong()
        val records = input.readInt()
        input.readInt() // checksum seed
        val originalPages = input.readInt()
        val sector = input.readInt()
        val page = input.readInt()
        val empty = magic == 0L && records == 0 && originalPages == 0
        empty && sector.isBlockSize() && page.isBlockSize() && length() == sector.toLong()
    }

    private fun Int.isBlockSize(): Boolean = this in BLOCK_SIZES && countOneBits() == 1

    private companion object {
        val BLOCK_SIZES = 512..65_536
    }
}
