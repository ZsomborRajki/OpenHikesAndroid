package app.openhikes.core.testing

import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveFileMissingException
import app.openhikes.core.common.sync.DriveFiles
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.common.sync.DriveStorageFullException
import app.openhikes.core.model.DriveAccount

/** Immutable files with hooks for two overlapping snapshots and ambiguous upload outcomes. */
class FakeDriveFiles : DriveFiles {
    var account = DriveAccount("owner", "hiker@example.org")

    /** What a listing shows. A test that takes a file out of it makes the listing stale. */
    val records = linkedMapOf<DriveFile, ByteArray>()

    /** Every file Drive accepted and nobody removed, which a read by ID finds without a listing. */
    private val stored = mutableMapOf<DriveFile, ByteArray>()

    /** Still listed, but another phone has replaced them. */
    val gone = mutableSetOf<DriveFile>()
    val removals = mutableListOf<DriveFile>()
    val reads = mutableListOf<DriveFile>()

    /** The largest file the account still has storage for. Anything larger is one of [refusals]. */
    var room = Int.MAX_VALUE
    var refusals = 0
    var lists = 0
    var uploads = 0
    var idRequests = 0
    var beforeCreate: suspend () -> Unit = {}
    var afterCreate: suspend (DriveFile) -> Unit = {}
    var beforeRead: suspend (DriveFile) -> Unit = {}
    var afterRead: suspend (DriveFile) -> Unit = {}
    var beforeList: suspend () -> Unit = {}

    /** The hiker deleted the app's hidden data in Google Drive. No read finds a file any more. */
    fun wipe() {
        records.clear()
        stored.clear()
    }

    override suspend fun account(access: DriveGrant.Access) = account

    override suspend fun list(access: DriveGrant.Access): List<DriveFile> {
        lists++
        beforeList()
        return records.keys.toList()
    }

    override suspend fun read(access: DriveGrant.Access, file: DriveFile): ByteArray {
        reads += file
        beforeRead(file)
        val kept = (records[file] ?: stored[file]).takeUnless { file in gone }
        val copy = kept?.copyOf() ?: throw DriveFileMissingException()
        afterRead(file)
        return copy
    }

    override suspend fun newIds(access: DriveGrant.Access, count: Int): List<String> {
        val request = ++idRequests
        return List(count) { "reserved-$request-$it" }
    }

    override suspend fun create(access: DriveGrant.Access, hikeId: String, bytes: ByteArray, id: String?): DriveFile {
        beforeCreate()
        if (bytes.size > room) {
            refusals++
            throw DriveStorageFullException()
        }
        val file = DriveFile(id ?: "file-${uploads + 1}", hikeId)
        check(file !in stored) { "Drive accepts a file ID once" }
        uploads++
        records[file] = bytes.copyOf()
        stored[file] = bytes.copyOf()
        afterCreate(file)
        return file
    }

    override suspend fun remove(access: DriveGrant.Access, file: DriveFile) {
        removals += file
        records.remove(file)
        stored.remove(file)
    }
}
