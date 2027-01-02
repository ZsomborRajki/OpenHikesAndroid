package app.openhikes.core.common.sync

import app.openhikes.core.model.DriveAccount
import java.io.IOException

/** A list entry is an immutable revision. Concurrent writers can both add one for the same hike. */
data class DriveFile(val id: String, val hikeId: String)

/** Access to the app's hidden Drive folder, scoped to a single short-lived grant. */
interface DriveFiles {
    suspend fun account(access: DriveGrant.Access): DriveAccount
    suspend fun list(access: DriveGrant.Access): List<DriveFile>

    /** Throws [DriveFileMissingException] only if Drive answered that it has no such file. */
    suspend fun read(access: DriveGrant.Access, file: DriveFile): ByteArray
    suspend fun create(access: DriveGrant.Access, hikeId: String, bytes: ByteArray): DriveFile
    suspend fun remove(access: DriveGrant.Access, file: DriveFile)
}

/** Another phone can replace a file between its listing and its read. The connection is fine. */
class DriveFileMissingException : IOException()
