package app.openhikes.core.common.sync

import app.openhikes.core.model.DriveAccount

/** A list entry is an immutable revision. Concurrent writers can both add one for the same hike. */
data class DriveFile(val id: String, val hikeId: String)

/** Access to the app's hidden Drive folder, scoped to a single short-lived grant. */
interface DriveFiles {
    suspend fun account(access: DriveGrant.Access): DriveAccount
    suspend fun list(access: DriveGrant.Access): List<DriveFile>
    suspend fun read(access: DriveGrant.Access, file: DriveFile): ByteArray
    suspend fun create(access: DriveGrant.Access, hikeId: String, bytes: ByteArray): DriveFile
    suspend fun remove(access: DriveGrant.Access, file: DriveFile)
}
