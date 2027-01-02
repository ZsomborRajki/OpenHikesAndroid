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

    /** IDs that no file has yet, to know where a file will be even if the reply to its upload is lost. */
    suspend fun newIds(access: DriveGrant.Access, count: Int): List<String>

    /**
     * [id] is one of [newIds], for a single attempt. Without one Drive chooses. Throws
     * [DriveStorageFullException] only if Drive answered that the account has no room for the file.
     */
    suspend fun create(access: DriveGrant.Access, hikeId: String, bytes: ByteArray, id: String? = null): DriveFile
    suspend fun remove(access: DriveGrant.Access, file: DriveFile)
}

/** Another phone can replace a file between its listing and its read. The connection is fine. */
class DriveFileMissingException : IOException()

/** The hiker's Google account has no storage left. Reads still work, and waiting alone never helps. */
class DriveStorageFullException : IOException()
