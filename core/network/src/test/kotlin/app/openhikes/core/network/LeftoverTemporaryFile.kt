package app.openhikes.core.network

import app.openhikes.core.common.OpenHikesClock
import java.io.File
import java.time.Duration
import java.util.UUID

/**
 * A temporary file for [keptName] in [directory] that a process killed between its write and its
 * rename left there two hours ago by [clock].
 */
internal fun leftoverTemporaryFile(directory: File, keptName: String, clock: OpenHikesClock): File {
    directory.mkdirs()
    return File(directory, "$keptName.${UUID.randomUUID()}.tmp").apply {
        writeBytes(byteArrayOf(1))
        setLastModified(clock.nowEpochMillis() - Duration.ofHours(2).toMillis())
    }
}
