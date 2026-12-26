package app.openhikes.core.testing

import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveFiles
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.model.DriveAccount
import java.io.IOException

/** Immutable files with hooks for two overlapping snapshots and ambiguous upload outcomes. */
class FakeDriveFiles : DriveFiles {
    var account = DriveAccount("owner", "hiker@example.org")
    val records = linkedMapOf<DriveFile, ByteArray>()
    val removals = mutableListOf<DriveFile>()
    val reads = mutableListOf<DriveFile>()
    var lists = 0
    var uploads = 0
    var beforeCreate: suspend () -> Unit = {}
    var afterCreate: suspend (DriveFile) -> Unit = {}
    var afterRead: suspend (DriveFile) -> Unit = {}
    var beforeList: suspend () -> Unit = {}

    override suspend fun account(access: DriveGrant.Access) = account

    override suspend fun list(access: DriveGrant.Access): List<DriveFile> {
        lists++
        beforeList()
        return records.keys.toList()
    }

    override suspend fun read(access: DriveGrant.Access, file: DriveFile): ByteArray {
        reads += file
        val copy = records[file]?.copyOf() ?: throw IOException("File already removed")
        afterRead(file)
        return copy
    }

    override suspend fun create(access: DriveGrant.Access, hikeId: String, bytes: ByteArray): DriveFile {
        beforeCreate()
        val file = DriveFile("file-${++uploads}", hikeId)
        records[file] = bytes.copyOf()
        afterCreate(file)
        return file
    }

    override suspend fun remove(access: DriveGrant.Access, file: DriveFile) {
        removals += file
        records.remove(file)
    }
}
