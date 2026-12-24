package app.openhikes.core.common.storage

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Makes the names last created, moved or deleted in [directory] durable, as far as the platform
 * allows. Syncing a file keeps what it holds, not that it is there under its name.
 */
fun syncDirectory(directory: File) {
    try {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    } catch (_: IOException) {
        // Not every file system lets a directory be synced.
    }
}
