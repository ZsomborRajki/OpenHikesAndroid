package app.openhikes.core.common.storage

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * A [RefetchableCache] that is one flat directory of files, as every square and trail cache the
 * network layer keeps is.
 *
 * Only regular files directly inside [directory] are counted and removed. A subdirectory or a
 * symbolic link is left where it is, so nothing inside the cache can point a clear at a file
 * outside it. A file that vanishes or cannot be removed mid-pass is skipped rather than ending
 * the pass: the cache's own writer may be replacing a file at the same moment.
 */
class DirectoryRefetchableCache(private val directory: File) : RefetchableCache {
    override suspend fun byteCount(): Long = cachedFiles().sumOf { path ->
        try {
            Files.size(path)
        } catch (_: IOException) {
            0L
        }
    }

    override suspend fun hasEntries(): Boolean = cachedFiles().isNotEmpty()

    override suspend fun clear() {
        for (path in cachedFiles()) {
            try {
                Files.deleteIfExists(path)
            } catch (_: IOException) {
                // Left for the next clear; the cache's own trim also reaches it.
            }
        }
    }

    private fun cachedFiles(): List<Path> {
        val entries = directory.listFiles() ?: return emptyList()
        return entries.map(File::toPath).filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
    }
}
