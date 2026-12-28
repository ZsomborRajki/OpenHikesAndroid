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
     * A killed first CREATE can leave one journal header, even after SQLite syncs it but
     * before it writes the main file. The unsynced prefix is all zeros. With SQLite's magic,
     * a count of 0xffffffff means read to EOF, so it too is empty only for exactly one header
     * sector. Never ignore original pages or a record following the header.
     */
    private fun File.isInitialHeader(): Boolean = DataInputStream(inputStream()).use { input ->
        val magic = input.readLong().toULong()
        val records = input.readInt()
        input.readInt() // checksum seed
        val originalPages = input.readInt()
        val sector = input.readInt()
        val page = input.readInt()
        val noRecords = when (magic) {
            0uL -> records == 0
            JOURNAL_MAGIC -> records == 0 || records == READ_TO_EOF
            else -> false
        }
        val singleHeader = sector.isBlockSize() && page.isBlockSize() && length() == sector.toLong()
        noRecords && originalPages == 0 && singleHeader
    }

    private fun Int.isBlockSize(): Boolean = this in BLOCK_SIZES && countOneBits() == 1

    private companion object {
        const val JOURNAL_MAGIC = 0xd9d505f920a163d7uL
        const val READ_TO_EOF = -1
        val BLOCK_SIZES = 512..65_536
    }
}
