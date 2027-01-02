@file:Suppress("TooManyFunctions") // One protocol: each step reads or writes the same receipts.

package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveFileMissingException
import app.openhikes.core.common.sync.DriveFiles
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.common.sync.DriveHikeCodec
import app.openhikes.core.common.sync.DriveStorageFullException
import app.openhikes.core.common.sync.DriveVersion
import app.openhikes.core.common.sync.driveContentDigest
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.entity.DriveCheckpointEntity
import app.openhikes.core.database.entity.HikeRevisionEntity
import app.openhikes.core.database.entity.PendingDriveCheckpoint
import app.openhikes.core.model.DriveConnection
import java.io.IOException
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
 *
 * A full Drive refuses uploads but still answers reads, so hikes that need only a download still
 * arrive, and so do uploads smaller than any it refused. The rest, a merge included, waits for a
 * later pass.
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
        val pass = Pass(connection, access)
        val first = round(pass)
        // Another phone replaced these files after the listing, or this one put back what was
        // missing. Look once more, never in a loop.
        val last = if (first.replaced.isEmpty()) first else round(pass, first.replaced)
        if (pass.storageFull) throw DriveStorageFullException()
        if (first.waiting || last.waiting || last.replaced.isNotEmpty()) throw IOException("Some hikes still need sync")
    }

    private class Round(val waiting: Boolean, val replaced: Set<String>)

    private suspend fun round(pass: Pass, only: Set<String>? = null): Round {
        val connection = pass.connection
        val access = pass.access
        val remote = files.list(access).groupBy { it.hikeId }
        val saved = checkpoints.forAccount(connection.account.id).associateBy { it.hikeId }
        val local = revisions.all().associateBy { it.hikeId }
        val witnessed = revisions.remoteDeletions().filter {
            Receipts(it.appliedRevision, connection).agreed?.stored?.deleted == true
        }.mapTo(hashSetOf()) { it.hikeId }
        val entries = (only ?: (local.keys + remote.keys))
            .map { Entry(it, local[it], saved[it], remote[it].orEmpty()) }
            .filter { it.needsSync(witnessed, connection) }
        pass.deletions = maxOf(pass.deletions, entries.count { it.deleted })
        var waiting = false
        val replaced = mutableSetOf<String>()
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            try {
                pass.sync(entry)
            } catch (_: DriveFileMissingException) {
                replaced += entry.id
            } catch (_: DriveStorageFullException) {
                waiting = true
            } catch (_: DriveHikeBusy) {
                waiting = true
            } catch (_: InvalidDriveHike) {
                waiting = true
            } catch (_: IllegalArgumentException) {
                // A record failed validation. Neither discard it nor block other hikes.
                waiting = true
            }
        }
        return Round(waiting, replaced)
    }

    // DriveSync serializes passes, including account switches. Finish any interrupted handoff
    // before comparing versions. Local edits move revision but leave appliedRevision intact.
    private suspend fun recoverPulls() {
        for ((pending) in checkpoints.pending()) {
            val applied =
                revisions.get(pending.hikeId)?.appliedRevision?.let(ReceiptLine::latestToken) == pending.revision
            device.withTransaction {
                if (applied) checkpoints.save(pending)
                checkpoints.clear(pending.accountId, pending.hikeId)
            }
        }
    }

    internal class Entry(
        val id: String,
        private val local: HikeRevisionEntity?,
        val saved: DriveCheckpointEntity?,
        val remote: List<DriveFile>
    ) {
        val deleted get() = local?.deleted == true

        fun needsSync(witnessed: Set<String>, connection: DriveConnection): Boolean = when {
            saved == null -> remote.isNotEmpty() ||
                local?.deleted == false ||
                Receipts(local?.appliedRevision, connection).agreed?.stored?.needsDeletionCheck == true
            remote.singleOrNull()?.id != saved.fileId -> true
            // Older builds saved only the empty checkpoint. Read the deletion once to
            // establish its portable receipt, checking the hike is still absent at commit.
            local == null -> saved.revision.isNotEmpty() || id !in witnessed
            // A phone can first encounter a deletion without ever having the hike. Both
            // that checkpoint and a later, untracked restore have an empty token.
            local.revision.isEmpty() || local.revision != saved.revision -> true
            else -> local.appliedRevision?.let(ReceiptLine::mayBeLegacyLive) == true &&
                Receipts(local.appliedRevision, connection).agreed?.stored?.legacyLive == true
        }
    }

    // A required checkpoint needs its file or a successor before accepting a pull.
    // Once the local revision has moved, only an exact match can settle a walk mismatch.
    // If the file of the required version is gone, [lost] is what this phone can still say it held.
    private class LocalVersion(
        val here: DriveHike?,
        val required: DriveVersion? = null,
        val mustMatch: ArchivedHike? = null,
        val lost: DriveHike? = null
    )

    private inner class Pass(val connection: DriveConnection, val access: DriveGrant.Access) {
        /** At most this many hikes deleted here still have to reach Drive. */
        var deletions = 0
        private val newIds = ArrayDeque<String>()
        private val returned = mutableSetOf<String>()

        // The smallest upload Drive refused for lack of room. Anything as large would only be refused
        // again. Anything smaller may fit, or one long hike would hold back all others in every pass.
        private var refusedSize: Int? = null
        val storageFull get() = refusedSize != null

        // One request covers every deletion of the pass, unless hikes are deleted while it runs.
        private suspend fun newId(): String {
            if (newIds.isEmpty()) newIds += files.newIds(access, deletions.coerceIn(1, MAX_NEW_IDS))
            return newIds.removeFirst()
        }

        suspend fun sync(entry: Entry) {
            val before = library.read(entry.id)
            val history = Receipts(before.revision?.appliedRevision, connection, entry, live = before.hike != null)
            if (history.unreadable) throw DriveHikeBusy()
            val recovering = history.requiresRecovery(entry, before)
            val known = if (recovering) null else convert { before.record(entry.saved, history) }
            val there = readVersions(entry, known, history.accountReceipt.takeIf { recovering })
            requireAgreed(entry, known, history, there.values)
            if (recovering && before.hike != null) lookForDeletion(entry.id, history, there.values)
            val mine = if (recovering) {
                convert { before.recover(history, there.values, entry.saved != null) }
            } else {
                convert { before.deleteDerived(entry.saved, there.values) } ?: known?.here
            }
            if (there.isEmpty() && mine == null) return
            val joined = convert { DriveHike.settle(there.values.toList(), mine, connection.replica) }
            // A deletion won over this phone's copy, so nothing of that copy is being sent.
            val here = mine.takeUnless { joined.hike == null && it?.hike != null }
            // All readers keep the same file when an upload was repeated.
            val same = there.filterValues { it == joined }.keys.minByOrNull { it.id }
            val keep = same ?: publish(before, entry.saved, here, joined, history)
            currentCoroutineContext().ensureActive()
            if (before.hike == joined.hike) {
                acknowledge(before, joined, history, keep.id)
            } else {
                replace(before, joined, history, keep.id)
            }
            for (file in entry.remote) {
                if (file != keep) files.remove(access, file)
            }
        }

        private suspend fun replace(before: LocalDriveHike, joined: DriveHike, history: Receipts, fileId: String) {
            val token = UUID.randomUUID().toString()
            val pending = DriveCheckpointEntity(
                connection.account.id,
                joined.id,
                token,
                fileId,
                joined.version.checkpoint()
            )
            checkpoints.prepare(PendingDriveCheckpoint(pending))
            val normal = history.update(receipt(token, joined))
            val retained = if (joined.hike == null) {
                val content = convert { checkNotNull(before.hike).driveContentDigest() }
                history.update(receipt(token, joined, content))
            } else {
                normal
            }
            library.apply(before, joined.hike, token) { if (it) retained else normal }
            device.withTransaction {
                checkpoints.save(pending)
                checkpoints.clear(pending.accountId, pending.hikeId)
            }
        }

        // A listing can be stale, but a read by ID is not.
        private suspend fun lookForDeletion(id: String, history: Receipts, remote: Collection<DriveHike>) {
            val sent = history.unconfirmedDeletion(remote) ?: return
            if (sent.none { it.isNotEmpty() && exists(DriveFile(it, id)) }) history.confirmUnsent(sent)
        }

        // [known] is null while recovering. Only a deletion can be made out from the checkpoint then.
        private suspend fun requireAgreed(
            entry: Entry,
            known: LocalVersion?,
            history: Receipts,
            remote: Collection<DriveHike>
        ) {
            val required = known?.required
            val missing = required != null && remote.none { it.version.coversJoin(required) }
            val lost = when {
                known == null -> history.lastDeletion(remote)
                missing -> known.lost
                else -> null
            }
            if (lost != null) putBack(entry, lost, remote)
            if (missing) throw DriveHikeBusy()
        }

        /**
         * Drive keeps a file of a hike until its successor is there. If the file that held [agreed]
         * is gone and no listed one has seen that version, the hiker probably deleted the app's
         * hidden data. Send the version again, and leave the rest to the second look at Drive.
         *
         * This concludes nothing about other hikes and forgets nothing, so that it is safe even
         * if it is wrong: whatever replaced the file has seen this version and supersedes it. It
         * is no news of this phone either, so if the reply is lost the next pass just looks again.
         */
        private suspend fun putBack(entry: Entry, agreed: DriveHike, remote: Collection<DriveHike>) {
            val file = entry.saved?.fileId.orEmpty()
            if (file.isEmpty() || remote.any { it.version.covers(agreed.version) }) return
            // Once per pass. Drive may not list the new file yet.
            if (entry.id in returned || exists(DriveFile(file, entry.id))) return
            returned += entry.id
            val bytes = convert { codec.encode(agreed) }
            requireRoom(bytes)
            upload(entry.id, bytes)
            throw DriveFileMissingException()
        }

        private suspend fun exists(file: DriveFile): Boolean = try {
            files.read(access, file)
            true
        } catch (_: DriveFileMissingException) {
            false
        }

        private suspend fun acknowledge(before: LocalDriveHike, joined: DriveHike, history: Receipts, fileId: String) {
            library.rememberSync(before) { history.update(receipt(it, joined)) }
            // A remote-only deletion has no local index entry until an actual insert.
            val remoteOnly = before.hike == null && before.revision?.deleted != true
            save(joined, if (remoteOnly) "" else before.token, fileId)
        }

        private fun receipt(token: String, record: DriveHike, retained: String? = null) =
            StoredReceipt.agreed(token, connection.fingerprint(token), record, retained)

        // Another phone on an older build can have published values it worked out for the hike this
        // one deletes. The hiker saw all there was to it. Delete that version in place of ours.
        private fun LocalDriveHike.deleteDerived(
            saved: DriveCheckpointEntity?,
            remote: Collection<DriveHike>
        ): DriveHike? {
            if (hike != null || revision?.deleted != true || saved == null) return null
            val agreed = DriveVersion.decode(saved.versionJson)
            return remote.singleOrNull()?.takeIf { it.onlyDerivedSince(agreed) }?.let { record(it.version, null) }
        }

        // A healthy portable library may survive replacement of just the device-local database.
        // Never start the old writer at tick one. Reconstruct the base when we saw its file,
        // even if a newer file superseded it. An unchanged copy can simply take the remote heads.
        private fun LocalDriveHike.recover(
            history: Receipts,
            remote: Collection<DriveHike>,
            staleCheckpoint: Boolean
        ): DriveHike? {
            val agreed = history.agreed

            // A retry can lose its own response and checkpoint. Keep the fork
            // reproducible for this revision, separate from its first upload.
            fun fork() = firstWriter(connection.replica, "recovery:$token")
            val advanced = agreed?.advancedContent
            return when {
                revision?.deleted == true && agreed?.hasDeletion == true ->
                    retryDeletion(history, agreed, remote, ::fork)
                // A peer replaced the exact write whose reply was lost. An
                // identical reimport still has a different local revision.
                advanced != null && hike?.driveContentDigest() == advanced -> {
                    if (token != agreed.stored.sentRevision) throw DriveHikeBusy()
                    null
                }
                else -> history.restoreOverDeletion(this, remote, ::fork)
                    ?: try {
                        recoverChange(history, remote, staleCheckpoint, ::fork)
                    } catch (busy: DriveHikeBusy) {
                        if (history.heldByPeer(this, remote)) null else throw busy
                    }
            }
        }

        private fun LocalDriveHike.recoverChange(
            history: Receipts,
            remote: Collection<DriveHike>,
            staleCheckpoint: Boolean,
            fork: () -> String
        ): DriveHike? {
            val agreed = history.agreed
            val ancestor = agreed?.baseFor(this, remote) { record(it, agreed.stored.token)?.version }
            val back = history.returnsOver(ancestor)
            val unchanged = !back && history.unchanged(this, remote)
            val restored = history.restore(this, remote, unchanged, fork)
            return when {
                unchanged -> null
                ancestor != null -> {
                    val edit = agreed.verifyEdit(ancestor, record(ancestor, agreed.stored.token, fork(), back), remote)
                    agreed.replay(edit, fork) { record(ancestor, agreed.stored.token, back = back)?.version }
                }
                restored != null -> restored
                // Values worked out since can be worked out again. They never hold up a pull.
                remote.isNotEmpty() && agreed?.onlyDerivedSince(hike) == true -> null
                hike == null -> {
                    // A pull would erase the unsent deletion. Without its exact base we
                    // cannot tell which live writes it saw, so preserve both sides.
                    if (revision?.deleted == true && history.pendingDeletion(remote)) throw DriveHikeBusy()
                    null
                }
                history.needsVerifiedPull(staleCheckpoint, remote) -> {
                    // A backup is not a concurrent writer. An old place, note or walk might
                    // have been removed deliberately. Pull only if no local value is lost.
                    history.verifyPull(hike, token, remote)
                    null
                }
                remote.any { it.hike == hike } && !DriveHike.isDeletion(remote) -> null
                // Without the older version, a fork would restamp every field and place.
                // Keep both copies when a previous agreement proves this is an edit.
                history.ambiguous(remote, hike) -> throw DriveHikeBusy()
                else -> DriveHike.changed(id, hike, null, firstWriter(connection.replica, token))
            }
        }

        // A stale listing can show the original hike or even an earlier deletion.
        // Never replace a proposal with a new fork. A failed checkpoint write or
        // another lost reply would then leave no proof for a peer’s later restore.
        private fun LocalDriveHike.retryDeletion(
            history: Receipts,
            agreed: Receipt,
            remote: Collection<DriveHike>,
            fork: () -> String
        ): DriveHike? {
            // A live join proves our deletion landed even when another writer advanced
            // past a tick it retired. This evidence applies only while the row is absent.
            if (agreed.stored.joins.any { it.confirmedBy(remote) }) return null
            // A create can fail before sending. Replay the exact local input even if
            // the competing edit already replaced the original agreement.
            return agreed.confirmedDeletion?.let { DriveHike(DriveHike.FORMAT, id, it, null) }
                ?: agreed.stored.joins.firstNotNullOfOrNull { it.replay(remote, connection.replica, fork()) }
                ?: replayDeletion(history, agreed, remote, fork)
        }

        private fun LocalDriveHike.replayDeletion(
            history: Receipts,
            agreed: Receipt,
            remote: Collection<DriveHike>,
            fork: () -> String
        ): DriveHike? {
            // A peer may have retired our latest write independently. Replay an
            // exact proposal if possible. Otherwise the surviving heads suffice,
            // without treating the peer’s deletion as one we sent.
            val witness = agreed.stored.proposedDeletions.orEmpty()
            val ancestor = if (agreed.retired) {
                agreed.replayBase
            } else {
                agreed.baseFor(this, remote) { record(it, agreed.stored.token)?.version }
            }
            val restored = if (agreed.retired) null else history.restore(this, remote, unchanged = false, fork)
            // Either the normal writer or a recovery fork may have sent it.
            // Older receipts kept only the join. Reconstruct that proof with
            // tombstones alone, then let the ordinary merge see every live head.
            val candidates = listOfNotNull(
                restored,
                record(ancestor, agreed.stored.token),
                record(ancestor, agreed.stored.token, fork())
            )
            val deletions = remote.filter { it.hike == null }
            return candidates.firstOrNull { it.matchesDeletion(agreed.stored.replayDeletions) }
                ?: candidates.firstOrNull { candidate ->
                    DriveHike.merge(deletions + candidate).matchesDeletion(witness)
                }
                ?: if (agreed.retired) null else throw DriveHikeBusy()
        }

        private fun LocalDriveHike.record(saved: DriveCheckpointEntity?, history: Receipts): LocalVersion {
            val base = saved?.let { DriveVersion.decode(it.versionJson) }
            val retained = if (base?.parts?.isEmpty() == true && hike != null && saved.revision != token) {
                if (history.possiblyEvicted) throw DriveHikeBusy()
                history.agreed
            } else {
                null
            }
            val reverted = retained != null && retained.stored.deleted && retained.unchanged(this)
            val candidate = record(base, if (reverted) token else saved?.revision, back = history.returnsOver(base))
            val agreed = history.agreed
            if (base != null && agreed != null && agreed.walksDiffer(base, candidate)) {
                // Older pulls upserted incoming walks but kept obsolete ones. Once the token
                // moves, an extra walk could be new local work. Neither publish nor drop it.
                return if (agreed.canRepair(base, token, saved.revision)) {
                    LocalVersion(null, base)
                } else {
                    LocalVersion(null, mustMatch = checkNotNull(hike))
                }
            }
            return localVersion(candidate, base)
        }

        private fun LocalDriveHike.localVersion(candidate: DriveHike?, base: DriveVersion?) = when {
            // A phone that only saw the deletion has no local write to merge.
            // Its checkpoint still rules out a listing of the original alone.
            candidate == null && base?.parts?.isEmpty() == true ->
                LocalVersion(null, base, lost = DriveHike(DriveHike.FORMAT, id, base, null))
            candidate?.version?.needsBranches == true ->
                LocalVersion(null, candidate.version, lost = candidate.withoutBranches())
            else -> LocalVersion(candidate)
        }

        private fun LocalDriveHike.record(
            base: DriveVersion?,
            lastRevision: String?,
            freshWriter: String? = null,
            back: Boolean = false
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
                DriveHike.changed(id, hike, base, fork ?: connection.replica, back)
            }
        }

        private suspend fun readVersions(
            entry: Entry,
            known: LocalVersion?,
            recovery: Receipt?
        ): Map<DriveFile, DriveHike> {
            require(entry.remote.size <= MAX_CONCURRENT_FILES)
            val local = known?.here
            val versions = linkedMapOf<DriveFile, DriveHike>()
            val reader = codec.Reader(entry.id, local, recovery?.let { it::observe })
            for (file in entry.remote.sortedBy { it.id }) {
                if (local != null && file.id == entry.saved?.fileId) {
                    // This immutable file is either our copy, or an ancestor of a local change.
                    if (local.version.checkpoint() == entry.saved.versionJson) versions[file] = local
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
            known?.mustMatch?.let { it.requireSameHead(versions.values) }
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

        private suspend fun publish(
            before: LocalDriveHike,
            saved: DriveCheckpointEntity?,
            here: DriveHike?,
            result: DriveHike,
            history: Receipts
        ): DriveFile {
            val bytes = convert { codec.encode(result) }
            // Before anything records an attempt: this upload is not even tried.
            requireRoom(bytes)
            // Only the outcome of a deletion matters later, if the hike is restored meanwhile.
            val fileId = if (here != null && here.hike == null) newId() else null
            if (here != null) {
                // Even a first upload can land without a reply, then be retired by another phone.
                // Keep the attempted local version through checkpoint loss without treating it as
                // an agreement. A merged upload may contain remote changes not yet applied here.
                library.rememberSync(before) { token ->
                    val proposal = if (here.hike == null) result.version else here.version
                    history.attempt(token, connection, proposal, here.version, fileId)?.let(history::update)
                }
                save(here, before.token, "")
            }
            return try {
                upload(result.id, bytes, fileId)
            } catch (refused: DriveStorageFullException) {
                if (here != null) forgetAttempt(before, saved)
                throw refused
            }
        }

        // Unlike a lost reply, a refusal says for sure that nothing arrived. Return to what was known
        // before this send. The checkpoint again names the last file this phone saw, which is needed
        // if the hiker makes room by deleting the app's hidden data.
        private suspend fun forgetAttempt(before: LocalDriveHike, saved: DriveCheckpointEntity?) {
            val receipts = before.revision?.appliedRevision
            if (saved == null || receipts == null) return
            try {
                library.rememberSync(before) { receipts }
            } catch (_: DriveHikeBusy) {
                // The hike has changed since. The attempt just stays on record.
                return
            }
            checkpoints.save(saved)
        }

        private fun requireRoom(bytes: ByteArray) {
            if (refusedSize?.let { bytes.size >= it } == true) throw DriveStorageFullException()
        }

        private suspend fun upload(hikeId: String, bytes: ByteArray, fileId: String? = null): DriveFile = try {
            files.create(access, hikeId, bytes, fileId)
        } catch (refused: DriveStorageFullException) {
            refusedSize = bytes.size
            throw refused
        }

        private suspend fun save(hike: DriveHike, revision: String, fileId: String) {
            checkpoints.save(
                DriveCheckpointEntity(connection.account.id, hike.id, revision, fileId, hike.version.checkpoint())
            )
        }
    }

    private class InvalidDriveHike : IOException()

    private companion object {
        const val MAX_CONCURRENT_FILES = 32
        const val MAX_NEW_IDS = 1_000
    }
}
