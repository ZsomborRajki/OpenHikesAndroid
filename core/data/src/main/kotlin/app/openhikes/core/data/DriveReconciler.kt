package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveFiles
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.common.sync.DriveHikeCodec
import app.openhikes.core.common.sync.DriveVersion
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.entity.DriveCheckpointEntity
import app.openhikes.core.database.entity.HikeRevisionEntity
import app.openhikes.core.database.entity.PendingDriveCheckpoint
import app.openhikes.core.model.DriveConnection
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun interface DriveReconciler {
    suspend fun sync(connection: DriveConnection, access: DriveGrant.Access)
}

/**
 * Pull and push in one pass. Checkpoints are per account. Most launches read only the small
 * local index and Drive's directory. Unchanged hikes cost no route reads and no file transfers.
 *
 * Publish a new immutable file before retiring any older one. If another phone has written
 * meanwhile, its new file is outside this listing and survives. If this process ends between
 * the two operations the next pass joins the files. A write whose response went missing may
 * have landed, so remember the local version before sending it, with no confirmed file ID.
 */
internal class RoomDriveReconciler @Inject constructor(
    databases: OpenHikesDatabases,
    private val library: DriveLibrary,
    private val files: DriveFiles,
    private val codec: DriveHikeCodec,
    @IoDispatcher private val io: CoroutineDispatcher,
    @DefaultDispatcher private val cpu: CoroutineDispatcher
) : DriveReconciler {
    private val device = databases.local
    private val checkpoints = device.driveCheckpointDao()
    private val revisions = databases.portable.hikeRevisionDao()

    override suspend fun sync(connection: DriveConnection, access: DriveGrant.Access) = withContext(io) {
        recoverPulls()
        val remote = files.list(access).groupBy { it.hikeId }
        val saved = checkpoints.forAccount(connection.account.id).associateBy { it.hikeId }
        val local = revisions.all().associateBy { it.hikeId }
        val pass = Pass(connection, access)
        var complete = true
        for (id in local.keys + remote.keys) {
            currentCoroutineContext().ensureActive()
            val entry = Entry(id, local[id], saved[id], remote[id].orEmpty())
            if (entry.needsSync()) {
                try {
                    pass.sync(entry)
                } catch (_: DriveHikeBusy) {
                    complete = false
                } catch (_: InvalidDriveHike) {
                    complete = false
                } catch (_: IllegalArgumentException) {
                    // A record failed validation. Neither discard it nor block other hikes.
                    complete = false
                }
            }
        }
        if (!complete) throw IOException("Some hikes still need sync")
    }

    // DriveSync serializes passes, including account switches. Finish any interrupted handoff
    // before comparing versions. Local edits move revision but leave appliedRevision intact.
    private suspend fun recoverPulls() {
        for ((pending) in checkpoints.pending()) {
            val applied = revisions.get(pending.hikeId)?.appliedRevision?.substringBefore(':') == pending.revision
            device.withTransaction {
                if (applied) checkpoints.save(pending)
                checkpoints.clear(pending.accountId, pending.hikeId)
            }
        }
    }

    private class Entry(
        val id: String,
        val local: HikeRevisionEntity?,
        val saved: DriveCheckpointEntity?,
        val remote: List<DriveFile>
    ) {
        fun needsSync(): Boolean = when {
            saved == null -> remote.isNotEmpty() || local?.deleted == false
            remote.singleOrNull()?.id != saved.fileId -> true
            local == null -> saved.revision.isNotEmpty()
            // A phone can first encounter a deletion without ever having the hike. Both
            // that checkpoint and a later, untracked restore have an empty token.
            else -> local.revision.isEmpty() || local.revision != saved.revision
        }
    }

    private inner class Pass(val connection: DriveConnection, val access: DriveGrant.Access) {
        suspend fun sync(entry: Entry) {
            val before = library.read(entry.id)
            val recovering = entry.saved == null &&
                (entry.remote.isNotEmpty() || !entry.local?.revision.isNullOrEmpty())
            val history = before.revision?.appliedRevision?.takeIf { recovering }?.let { Receipt(it, connection) }
            val known = if (recovering) null else convert { before.record(entry.saved) }
            val there = readVersions(entry, known, history)
            val here = if (recovering) convert { before.recover(history, there.values) } else known
            val all = there.values + listOfNotNull(here)
            if (all.isEmpty()) return
            val joined = convert { DriveHike.merge(all.distinctBy { it.version }) }
            // All readers keep the same file when an upload was repeated.
            val same = there.filterValues { it == joined }.keys.minByOrNull { it.id }
            val keep = same ?: publish(before, here, joined)
            currentCoroutineContext().ensureActive()
            if (before.hike == joined.hike) {
                revisions.rememberSync(before.id, receipt(before.token, joined))
                save(joined, before.token, keep.id)
            } else {
                val token = UUID.randomUUID().toString()
                val pending = DriveCheckpointEntity(
                    connection.account.id,
                    joined.id,
                    token,
                    keep.id,
                    joined.version.encode()
                )
                checkpoints.prepare(PendingDriveCheckpoint(pending))
                library.apply(before, joined.hike, token, receipt(token, joined))
                device.withTransaction {
                    checkpoints.save(pending)
                    checkpoints.clear(pending.accountId, pending.hikeId)
                }
            }
            for (file in entry.remote) {
                if (file != keep) files.remove(access, file)
            }
        }

        private fun receipt(token: String, record: DriveHike): String {
            val owner = connection.fingerprint(token)
            val state = if (record.hike == null) "deleted" else "live"
            return "$token:$owner:$state:${record.version.encode().digest()}"
        }

        // A healthy portable library may survive replacement of just the device-local database.
        // Never start the old writer at tick one. Reconstruct the base when we saw its file,
        // even if a newer file superseded it. An unchanged copy can simply take the remote heads.
        private fun LocalDriveHike.recover(history: Receipt?, remote: Collection<DriveHike>): DriveHike? {
            val agreed = history?.takeIf { it.matches }
            val ancestor = agreed?.ancestor

            // Even a matched ancestor can precede a write whose upload response was lost.
            fun fork() = "${connection.replica}.${UUID.randomUUID()}"
            return when {
                ancestor != null -> record(ancestor, agreed.token, fork())
                agreed?.token == token && (remote.isNotEmpty() || agreed.deleted) -> null
                hike == null || remote.any { it.hike == hike } -> null
                agreed == null && remote.isNotEmpty() && remote.all { it.hike == null } -> throw DriveHikeBusy()
                else -> DriveHike.changed(id, hike, null, fork())
            }
        }

        private fun LocalDriveHike.record(saved: DriveCheckpointEntity?): DriveHike? =
            record(saved?.let { DriveVersion.decode(it.versionJson) }, saved?.revision)

        private fun LocalDriveHike.record(
            base: DriveVersion?,
            lastRevision: String?,
            freshWriter: String? = null
        ): DriveHike? = when {
            // A missing library row is never enough to announce a deletion.
            hike == null && (base == null || revision?.deleted != true) -> null
            // A deletion kept locally for its photos remains deleted everywhere else.
            base != null && base.parts.isEmpty() && lastRevision == token ->
                DriveHike(DriveHike.FORMAT, id, base, null)
            else -> {
                val fork = freshWriter ?: base?.clock?.keys?.firstOrNull {
                    it.startsWith(connection.replica + ".")
                }
                DriveHike.changed(id, hike, base, fork ?: connection.replica)
            }
        }

        private suspend fun readVersions(
            entry: Entry,
            local: DriveHike?,
            recovery: Receipt?
        ): Map<DriveFile, DriveHike> {
            require(entry.remote.size <= MAX_CONCURRENT_FILES)
            val versions = linkedMapOf<DriveFile, DriveHike>()
            val reader = codec.Reader(entry.id, local) { recovery?.observe(it) }
            for (file in entry.remote.sortedBy { it.id }) {
                if (local != null && file.id == entry.saved?.fileId) {
                    // This immutable file is either our copy, or an ancestor of a local change.
                    if (local.version.encode() == entry.saved.versionJson) versions[file] = local
                } else {
                    val bytes = files.read(access, file)
                    convert { reader.add(file, bytes) }
                }
            }
            for (file in convert { reader.missing() }) {
                val bytes = files.read(access, file)
                convert { reader.restore(file, bytes) }
            }
            versions.putAll(reader.records())
            return versions
        }

        // A codec or merge failure belongs to one hike. Network and storage I/O failures
        // propagate to the coordinator, so we stop a pass that can't make progress.
        private suspend fun <T> convert(block: () -> T): T = withContext(cpu) {
            try {
                block()
            } catch (_: IOException) {
                throw InvalidDriveHike()
            }
        }

        private suspend fun publish(before: LocalDriveHike, here: DriveHike?, result: DriveHike): DriveFile {
            val bytes = convert { codec.encode(result) }
            if (here != null) save(here, before.token, "")
            return files.create(access, result.id, bytes)
        }

        private suspend fun save(hike: DriveHike, revision: String, fileId: String) {
            checkpoints.save(
                DriveCheckpointEntity(connection.account.id, hike.id, revision, fileId, hike.version.encode())
            )
        }
    }

    private class Receipt(value: String, connection: DriveConnection) {
        private val fields = value.split(':')
        val token = fields.first()
        val matches = fields.size == RECEIPT_FIELDS && fields[1] == connection.fingerprint(token)
        val deleted = fields.getOrNull(2) == "deleted"
        var ancestor: DriveVersion? = null
            private set

        fun observe(version: DriveVersion) {
            if (matches && version.encode().digest() == fields.last()) ancestor = version
        }
    }

    private class InvalidDriveHike : IOException()

    private companion object {
        const val MAX_CONCURRENT_FILES = 32
        const val RECEIPT_FIELDS = 4
    }
}

private fun DriveConnection.fingerprint(token: String) = "$token:$replica:${account.id}".digest()

private fun String.digest() = MessageDigest.getInstance("SHA-256").digest(encodeToByteArray()).toHexString()
