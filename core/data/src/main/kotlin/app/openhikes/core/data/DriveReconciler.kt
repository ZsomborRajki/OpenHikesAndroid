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
import app.openhikes.core.common.sync.HikePart
import app.openhikes.core.common.sync.PartVersion
import app.openhikes.core.common.sync.bare
import app.openhikes.core.common.sync.derivedWriter
import app.openhikes.core.common.sync.driveContentDigest
import app.openhikes.core.common.sync.raisedTo
import app.openhikes.core.common.sync.restoredBeside
import app.openhikes.core.common.sync.sameLineAs
import app.openhikes.core.common.sync.succeeds
import app.openhikes.core.common.sync.withoutDerivedValues
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.dao.HikeRevisionDao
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

private const val RECOVERED = "recovered:"
private const val RESTORED = "restored:"
private const val RESTORED_AFTER_RECOVERY = RECOVERED + RESTORED

// Names the revisions that the receipts knew when the hiker put a deleted hike back. Older builds
// skip a line like this, as it has too few fields for a receipt, and carry it along.
private const val PUT_BACK = "back:"

// Goes before the ID of each file an unconfirmed deletion was sent as.
private const val SENT_AS = "^"
private val retainedState = Regex(":retained-[a-f0-9]+:")

// The revision of a receipt that says the hike was there, and that of its latest send.
private val agreementOnHike = Regex("^([^:]+):[^:]+:(?:live|pending)[^&]*(?:&([^#%~]+))?")

// Record the origin in the insert transaction. A later edit moves the revision but
// keeps this marker. Never replace a surviving portable history when only local storage failed.
internal suspend fun HikeRevisionDao.markArchiveImport(id: String, recovering: Boolean) {
    track(id)
    val row = checkNotNull(get(id))
    val previous = row.appliedRevision?.lines().orEmpty()
    if (recovering) {
        val receipts = previous.filterNot {
            it.startsWith(RECOVERED) || it.startsWith(RESTORED) || it.startsWith(PUT_BACK)
        }
        rememberSync(id, (listOf(RECOVERED + row.revision) + receipts).joinToString("\n"))
    } else if (previous.isEmpty()) {
        rememberSync(id, RESTORED + row.revision)
    } else {
        // The hiker deleted the recovered copy and chose Backup again, possibly before
        // the next sync. Keep any agreements made since recovery ahead of the marker.
        val receipts = previous.filterNot { it.startsWith(PUT_BACK) }
        val history = receipts.joinToString("\n", postfix = putBackLine(receipts)) {
            // The import replaces even a photo-protected row. Keep its exact deletion
            // witness, but the old content digest no longer identifies an unchanged row.
            if (it.startsWith(RECOVERED)) {
                RESTORED_AFTER_RECOVERY + row.revision
            } else {
                it.replace(retainedState, ":deleted:")
            }
        }
        if (history != row.appliedRevision) rememberSync(id, history)
    }
}

// Without this line a hike put back just as it was could not be told from one that never went away.
// If an account last agreed on the hike itself, the hiker has deleted it here since: a deletion that
// came from Drive leaves a receipt saying so, and that is enough for a restore. The next agreement
// has a new revision, so the line no longer means that account, even if an older build kept it.
private fun putBackLine(receipts: List<String>): String {
    val known = receipts.mapNotNull(agreementOnHike::find).flatMap { it.groupValues.drop(1) }
    return if (known.isEmpty()) "" else "\n" + PUT_BACK + known.filter { it.isNotEmpty() }.distinct().joinToString(",")
}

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
            Receipts(it.appliedRevision, connection).agreed?.deleted == true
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
            val applied = revisions.get(pending.hikeId)?.appliedRevision?.substringBefore(':') == pending.revision
            device.withTransaction {
                if (applied) checkpoints.save(pending)
                checkpoints.clear(pending.accountId, pending.hikeId)
            }
        }
    }

    private class Entry(
        val id: String,
        private val local: HikeRevisionEntity?,
        val saved: DriveCheckpointEntity?,
        val remote: List<DriveFile>
    ) {
        val deleted get() = local?.deleted == true

        fun needsSync(witnessed: Set<String>, connection: DriveConnection): Boolean = when {
            saved == null -> remote.isNotEmpty() ||
                local?.deleted == false ||
                Receipts(local?.appliedRevision, connection).agreed?.needsDeletionCheck == true
            remote.singleOrNull()?.id != saved.fileId -> true
            // Older builds saved only the empty checkpoint. Read the deletion once to
            // establish its portable receipt, checking the hike is still absent at commit.
            local == null -> saved.revision.isNotEmpty() || id !in witnessed
            // A phone can first encounter a deletion without ever having the hike. Both
            // that checkpoint and a later, untracked restore have an empty token.
            local.revision.isEmpty() || local.revision != saved.revision -> true
            else -> local.appliedRevision?.contains(":live-") == true &&
                Receipts(local.appliedRevision, connection).agreed?.legacyLive == true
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

        private fun receipt(token: String, record: DriveHike, retained: String? = null): String {
            val owner = connection.fingerprint(token)
            val state = when {
                retained != null -> "retained-$retained"
                record.hike == null -> "deleted"
                else -> record.version.liveState(owner)
            }
            return "$token:$owner:$state:${record.version.fingerprint()}"
        }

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
                    if (token != agreed.sentRevision) throw DriveHikeBusy()
                    null
                }
                history.restoredByPeer(this, remote) -> null
                else -> history.restoreOverDeletion(this, remote, ::fork)
                    ?: recoverChange(history, remote, staleCheckpoint, ::fork)
            }
        }

        private fun LocalDriveHike.recoverChange(
            history: Receipts,
            remote: Collection<DriveHike>,
            staleCheckpoint: Boolean,
            fork: () -> String
        ): DriveHike? {
            val agreed = history.agreed
            val ancestor = agreed?.baseFor(this, remote) { record(it, agreed.token)?.version }
            val back = history.returnsOver(ancestor)
            val unchanged = !back && history.unchanged(this, remote)
            val restored = history.restore(this, remote, unchanged, fork)
            return when {
                unchanged -> null
                ancestor != null -> {
                    val edit = agreed.verifyEdit(ancestor, record(ancestor, agreed.token, fork(), back), remote)
                    agreed.replay(edit, fork) { record(ancestor, agreed.token, back = back)?.version }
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
            if (agreed.joins.any { it.confirmedBy(remote) }) return null
            // A create can fail before sending. Replay the exact local input even if
            // the competing edit already replaced the original agreement.
            return agreed.confirmedDeletion?.let { DriveHike(DriveHike.FORMAT, id, it, null) }
                ?: agreed.joins.firstNotNullOfOrNull { it.replay(remote, connection.replica, fork()) }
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
            val witness = agreed.proposedDeletions.orEmpty()
            val ancestor = if (agreed.retired) {
                agreed.replayBase
            } else {
                agreed.baseFor(this, remote) { record(it, agreed.token)?.version }
            }
            val restored = if (agreed.retired) null else history.restore(this, remote, unchanged = false, fork)
            // Either the normal writer or a recovery fork may have sent it.
            // Older receipts kept only the join. Reconstruct that proof with
            // tombstones alone, then let the ordinary merge see every live head.
            val candidates = listOfNotNull(
                restored,
                record(ancestor, agreed.token),
                record(ancestor, agreed.token, fork())
            )
            val deletions = remote.filter { it.hike == null }
            return candidates.firstOrNull { it.matchesDeletion(agreed.replayDeletions) }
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
            val reverted = retained != null && retained.deleted && retained.unchanged(this)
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

    /**
     * A switch to a different Drive must not destroy the last agreement with this one.
     * Each line contains only tokens, digests, state and the file IDs of an unconfirmed
     * deletion. A single receipt from an older build is already a one-line history. Keep
     * the latest first for [recoverPulls].
     */
    private class Receipts(value: String?, connection: DriveConnection, entry: Entry? = null, live: Boolean = false) {
        private val entries = value?.lines().orEmpty().map { Receipt(it, connection) }
        private val marker = entries.firstOrNull { it.value.startsWith(RECOVERED) }
        private val restore = entries.firstOrNull { it.value.startsWith(PUT_BACK) }
        private val beforeRestore = restore?.value?.removePrefix(PUT_BACK)?.split(',').orEmpty().toSet()

        // A surviving receipt may describe the deletion of the very hike the archive
        // just inserted. Only receipts newer than the marker can establish a base.
        private val previous = entries.takeWhile { it != marker }.firstOrNull { it.matches }
        private val checkpoint = entry?.saved

        // Sending a deletion keeps the earlier live receipt until Drive answers. A
        // subsequent import can match that old content exactly. Do not treat it as
        // unchanged or fork from it. Only a validated head can confirm the deletion.
        private val provisionalDeletion = when {
            !live -> null
            previous?.proposedDeletions != null -> previous.proposedDeletions
            // Older builds stored the proposal only in the local checkpoint.
            previous?.deleted == false && checkpoint?.fileId == "" ->
                DriveVersion.decode(checkpoint.versionJson).takeIf { it.parts.isEmpty() }?.fingerprint()?.let(::setOf)
            else -> null
        }
        val agreed = previous.takeIf { provisionalDeletion == null }
        private val awaitingVerification = agreed == null && (marker != null || provisionalDeletion != null)
        val possiblyEvicted = previous == null && entries.count { it != marker && it != restore } >= MAX_RECEIPTS

        val accountReceipt = entries.firstOrNull { it.matches }

        // The hiker deleted this hike and put it back since the last agreement with this account.
        // No phone has seen either. A restore over a known deletion has a proof of its own.
        private val restoredHere = live && agreed != null && !agreed.deleted && agreed.token in beforeRestore

        // Whether no send has carried that restore yet, as far as the receipt knows.
        private val restoreUnsent = restoredHere && agreed?.sentRevision.let { it == null || it in beforeRestore }

        /** Whether the next version over [base] has to say that the hike is back. */
        fun returnsOver(base: DriveVersion?): Boolean =
            restoredHere && base != null && (restoreUnsent || agreed?.isAttempt(base) != true)

        /**
         * After checkpoint loss, when Drive lists another phone's deletion and nothing this phone agreed
         * on or sent. The deletion saw that agreement and cannot have seen the restore, so the restored
         * copy replaces it. A send that could have arrived and been deleted there has to be the very
         * one this would repeat.
         */
        fun restoreOverDeletion(local: LocalDriveHike, remote: Collection<DriveHike>, fork: () -> String): DriveHike? {
            val agreement = agreed?.takeIf {
                restoredHere && it.live && !it.observed && (restoreUnsent || it.sentRevision == local.token)
            }
            if (agreement == null || remote.isEmpty() || !DriveHike.isDeletion(remote)) return null
            agreement.verifyLive(remote)
            val deletion = DriveVersion(DriveHike.merge(remote.toList()).version.clock, emptyMap())
            return DriveHike.changed(local.id, local.hike, deletion, fork())
        }

        // The pass index only selects work. An import can finish while another hike
        // is syncing, so decide from the same snapshot that supplied these receipts.
        fun requiresRecovery(entry: Entry, before: LocalDriveHike): Boolean = if (entry.saved == null) {
            entry.remote.isNotEmpty() || before.wasTracked
        } else {
            // Older recoveries could keep a checkpoint without the matching library.
            // An empty token alone cannot distinguish an ordinary import after
            // a deletion from a replacement library containing an older copy.
            // An unconfirmed restore checkpoint only identifies our attempt. Recheck
            // the deletion or find the attempted version on Drive before continuing.
            val restoring = agreed?.deleted == true && before.hike != null
            val unverified = agreed == null && (!possiblyEvicted || entry.saved.revision.isEmpty())
            val retry = agreed?.retryBase != null || restoring
            retry || awaitingVerification || unverified
        }

        // An ordinary import may precede the first sync after upgrade. Only the exact
        // deletion this account already saw can stand in for its missing receipt.
        private fun legacyRestoreBase(entry: Entry): String? {
            val saved = entry.saved ?: return null
            val imported = entries.any { it.value.startsWith(RESTORED) }
            val deletion = if (imported && saved.revision.isEmpty()) {
                DriveVersion.decode(saved.versionJson).takeIf { it.parts.isEmpty() }
            } else {
                null
            }
            // Deduplication may have kept another immutable copy. Require confirmation
            // here and check the exact surviving version in restore.
            if (deletion != null && saved.fileId.isBlank()) throw DriveHikeBusy()
            return deletion?.fingerprint()
        }

        // A restore can advance only the deletion that this account saw. Retain that
        // witness through a failed upload, including a restore by an upgrading phone.
        private val restoreBases = when {
            !live -> null
            provisionalDeletion != null -> provisionalDeletion
            agreed != null -> (agreed.retryBase ?: agreed.deletionFingerprint)?.let(::setOf)
            marker?.value?.startsWith(RESTORED_AFTER_RECOVERY) == true ->
                accountReceipt?.proposedDeletions ?: accountReceipt?.deletionFingerprint?.let(::setOf)
            else -> entry?.let(::legacyRestoreBase)?.let(::setOf)
        }
        private var restoreParent = agreed?.retryParent ?: restoreBases?.singleOrNull()

        // Each file the deletion was sent as, once Drive answered that it has none of them.
        private var unsent: List<String>? = null

        private fun savedVersion(remote: Collection<DriveHike>): DriveVersion? = try {
            checkpoint?.let { DriveVersion.decode(it.versionJson) }
        } catch (_: IllegalArgumentException) {
            // Recovery preserves unreadable checkpoints until a verified pull.
            if (remote.isEmpty()) throw DriveHikeBusy()
            null
        }

        /** What the last file this phone saw of the hike said, if that was a deletion. */
        fun lastDeletion(remote: Collection<DriveHike>): DriveHike? {
            val saved = checkpoint?.takeIf { it.fileId.isNotEmpty() } ?: return null
            val version = savedVersion(remote)?.takeIf { it.parts.isEmpty() }
            return version?.let { DriveHike(DriveHike.FORMAT, saved.hikeId, it, null) }
        }

        // A missing reply can hide a successful create and a peer's subsequent deletion.
        // Replay only the identical first tick. A different writer would be concurrent
        // with that deletion. A receipt can identify a plain or revision-based writer.
        private val replica = connection.replica
        private val hasFirstAttempt = when {
            !live -> false
            accountReceipt != null && accountReceipt.firstAttempt == null -> false
            checkpoint == null -> accountReceipt != null
            else -> checkpoint.fileId.isEmpty() && checkpoint.revision.isNotEmpty()
        }

        fun unchanged(local: LocalDriveHike, remote: Collection<DriveHike>): Boolean {
            if (!hasFirstAttempt || remote.isEmpty()) {
                return agreed != null && (remote.isNotEmpty() || agreed.deleted) && agreed.unchanged(local)
            }
            // A strict successor proves Drive accepted the exact tick even if a peer
            // removed its file. Never combine unrelated clocks to justify a pull.
            val clock = remote.first().version.clock
            val first = firstUpload(checkNotNull(local.hike), remote)
            // Older first-upload receipts carried only the version digest.
            if (first != null && agreed != null && agreed.token != local.token) throw DriveHikeBusy()
            return first != null && clock.succeeds(first.version.clock) && remote.all { it.version.clock == clock }
        }

        private fun firstUpload(hike: ArchivedHike, remote: Collection<DriveHike>): DriveHike? {
            val saved = savedVersion(remote)
            if (checkpoint != null && saved == null) return null
            val pending = accountReceipt?.firstAttempt
            val writers = if (saved != null) {
                listOfNotNull(saved.clock.keys.singleOrNull())
            } else {
                listOf(replica, firstWriter(replica, checkNotNull(accountReceipt).token))
            }
            return writers.asSequence().map { DriveHike.changed(hike.id, hike, null, it) }.firstOrNull {
                (saved == null || it.version == saved) && (pending == null || it.version.fingerprint() == pending)
            }
        }

        // Old content can match a stale listing exactly. Require a validated file that
        // covers the last known version before comparing content or minting a writer.
        private fun verifyWitness(remote: Collection<DriveHike>) {
            accountReceipt?.verifyLive(remote)
            if (agreed != null && !agreed.deleted && agreed.retryBase == null) return
            val saved = savedVersion(remote)
            val witness = accountReceipt?.proposedDeletions
                ?: (accountReceipt?.retryBase ?: accountReceipt?.deletionFingerprint)?.let(::setOf)
            if (witness != null) {
                if (remote.none { it.version.coversDeletion(witness, saved) }) throw DriveHikeBusy()
            } else if (saved != null && remote.none { it.version.covers(saved) }) {
                throw DriveHikeBusy()
            }
        }

        private fun DriveVersion.coversDeletion(witness: Set<String>, saved: DriveVersion?): Boolean =
            retiredVersion().fingerprint() in witness ||
                (saved != null && saved.fingerprint() in witness && covers(saved))

        // A retained row can be edited concurrently with a live writer. Fork only
        // from the deletion we actually saw, never from that writer or a later deletion.
        private fun retainedBase(remote: Collection<DriveHike>, live: DriveVersion): DriveVersion {
            val witness = checkNotNull(agreed?.deletionFingerprint)
            val deletions = remote.filter { it.hike == null }
            val saved = savedVersion(remote)?.takeIf { it.parts.isEmpty() }
            val base = when {
                deletions.isNotEmpty() -> deletions.singleOrNull()?.version
                saved != null && saved.fingerprint() == witness && live.covers(saved) -> saved
                else -> DriveVersion(live.clock.filterKeys { it in live.retired }, emptyMap())
            }
            return base?.takeIf { it.fingerprint() == witness } ?: throw DriveHikeBusy()
        }

        /** The deletion a restore undoes, and the version another phone published over it. */
        inner class Undeleted(val deletion: DriveVersion, val live: DriveHike) {
            fun restore(hike: ArchivedHike, fork: String): DriveHike {
                val files = unsent.orEmpty().joinToString("") { SENT_AS + it }
                restoreParent = deletion.fingerprint() + files
                // The deletion saw all there is in Drive, so the restored copy replaces it.
                if (deletion.covers(live.version)) return DriveHike.changed(hike.id, hike, deletion, fork)
                return restoredBeside(hike, deletion, live, fork) ?: throw DriveHikeBusy()
            }
        }

        /**
         * The files an unconfirmed deletion was sent as, if only that is in doubt: empty strings for
         * sends by an older build, which kept no ID. Null if the restore has other proof, or if the
         * listing could be older than the deletion and hide what came after it.
         */
        fun unconfirmedDeletion(remote: Collection<DriveHike>): List<String>? {
            val sent = when {
                agreed != null -> agreed.unsentFiles
                provisionalDeletion != null || marker?.value?.startsWith(RESTORED_AFTER_RECOVERY) == true ->
                    if (accountReceipt?.proposedDeletions == null) listOf("") else accountReceipt.sentFiles
                else -> null
            }
            return sent?.takeIf { undeleted(remote) == null && unsentDeletion(remote) != null }
        }

        fun confirmUnsent(files: List<String>) {
            unsent = files
        }

        // Rebuild the deletion from the version it was about to retire, which has to be listed,
        // alone or with edits by other phones. Only our own writes may be missing: the deletion
        // covers each of them, whether or not it arrived.
        private fun unsentDeletion(remote: Collection<DriveHike>): Undeleted? {
            val live = remote.singleOrNull()?.takeIf { it.hike != null } ?: return null
            // A deletion joined with a live edit was sent as that join. Undo our part of it.
            val witness = restoreBases.orEmpty() + accountReceipt?.replayDeletions.orEmpty()
            val writers = listOf(replica) + live.version.clock.keys.filter { it.startsWith("$replica.") }
            val rebuilt = listOfNotNull(
                live.version,
                accountReceipt?.replayBase,
                savedVersion(remote)
            ).flatMap { base ->
                writers.flatMap { writer ->
                    val deletion = base.clock.tick(writer)
                    listOf(deletion, deletion.tick(derivedWriter(replica)))
                }
            }.map { DriveVersion(it, emptyMap()) }
            val sent = (listOfNotNull(savedVersion(remote)?.retiredVersion()) + rebuilt)
                .filter { it.fingerprint() in witness }
            val deletion = sent.firstOrNull { it.covers(live.version) } ?: sent.firstOrNull()
            val seen = deletion?.clock?.all { (writer, tick) ->
                val own = writer.removePrefix(derivedWriter("")).startsWith(replica)
                own || (live.version.clock[writer] ?: 0L) >= tick
            }
            return deletion?.takeIf { seen == true && !live.version.covers(it) }?.let { Undeleted(it, live) }
        }

        // A live version that retired exactly the deletion we saw, or covers our record of
        // it, proves that deletion landed and was undone since. There is no newer one to wait for.
        private fun undeleted(remote: Collection<DriveHike>): Undeleted? {
            val live = remote.singleOrNull()?.takeIf { it.hike != null } ?: return null
            val witness = restoreBases ?: setOfNotNull(agreed?.retryBase)
            // A deletion joined with others before it was sent keeps its own ticks.
            val joined = accountReceipt?.takeIf { it.joins.isEmpty() }?.replayDeletions.orEmpty()
            val deletion = live.version.retiredVersion().takeIf { it.fingerprint() in witness }
                ?: savedVersion(remote)?.retiredVersion()
                    ?.takeIf { it.fingerprint() in witness + joined && live.version.covers(it) }
            return (deletion ?: joinedDeletion(live))?.let { Undeleted(it, live) }
                ?: unsent?.let { unsentDeletion(remote) }
        }

        // The deletion met an edit it had not seen, so it was sent as a live join of the two.
        // A version that is that join, or has seen it, proves that it landed.
        private fun joinedDeletion(live: DriveHike): DriveVersion? = accountReceipt?.joins.orEmpty()
            .filter { it.confirmedBy(listOf(live)) }
            .firstNotNullOfOrNull { it.replay(listOf(live), replica, replica) }?.version

        /**
         * Another phone restored the same hike, or kept it, and its version has all that this copy
         * holds. Take that version instead of publishing the copy beside it. Once this copy was
         * sent and then edited, a value it lacks was removed here, so it has to be published. So has
         * a copy whose only counterpart is about to be deleted again, or the restore would be undone.
         */
        fun restoredByPeer(local: LocalDriveHike, remote: Collection<DriveHike>): Boolean {
            val hike = local.hike
            // Nobody has seen a deletion that never arrived, but a stale listing could still hide
            // a newer one. Publishing the restored copy over ours is safe either way.
            if (hike == null || unsent != null || agreed?.retained == true) return false
            return agreed?.editedSinceRestore(hike) != true &&
                undeleted(remote)?.live?.hike?.holds(hike) == true &&
                !DriveHike.isDeletion(remote)
        }

        fun restore(
            local: LocalDriveHike,
            remote: Collection<DriveHike>,
            unchanged: Boolean,
            fork: () -> String
        ): DriveHike? {
            // Only a deliberate restore can advance the exact, sole surviving head.
            // A validated attempt can instead supply a live ancestor for a retry.
            val soleHead = remote.singleOrNull()
            val live = remote.singleOrNull { it.hike != null }
            val restored = when {
                hasFirstAttempt && remote.isEmpty() -> firstUpload(checkNotNull(local.hike), remote)
                    ?: throw DriveHikeBusy()
                agreed?.retryBase != null -> agreed.retryRestore(
                    local,
                    savedVersion(remote),
                    remote,
                    soleHead?.takeIf { it.isDeletionSeen(setOf(agreed.retryBase), remote) },
                    undeleted(remote),
                    fork
                )
                restoreBases == null || (unchanged && agreed?.retained == true) -> {
                    verifyWitness(remote)
                    null
                }
                soleHead?.isDeletionSeen(restoreBases, remote) == true -> {
                    // Bind the restore retry to this one verified parent alone.
                    restoreParent = soleHead.version.fingerprint()
                    DriveHike.changed(local.id, local.hike, soleHead.version, fork())
                }
                agreed?.retained == true && live != null -> {
                    agreed.concurrentEdit(checkNotNull(local.hike), retainedBase(remote, live.version), live, fork())
                }
                else -> undeleted(remote)?.restore(checkNotNull(local.hike), fork()) ?: throw DriveHikeBusy()
            } ?: return null
            return agreed?.replay(restored, fork) { savedVersion(remote) } ?: restored
        }

        // Another phone can publish the deletion we saw again, only to cover values it had worked out.
        // That is no newer deletion to wait for.
        private fun DriveHike.isDeletionSeen(witness: Set<String>, remote: Collection<DriveHike>): Boolean {
            if (hike != null || matchesDeletion(witness)) return hike == null
            val seen = savedVersion(remote)?.retiredVersion()?.takeIf { it.fingerprint() in witness }
            return seen != null && version.addsOnlyDerivedValuesTo(seen)
        }

        fun attempt(
            token: String,
            connection: DriveConnection,
            version: DriveVersion,
            local: DriveVersion,
            fileId: String?
        ): String? {
            val live = agreed?.confirmedPending()
            val restoring = restoreParent?.takeIf { local.parts.isNotEmpty() }
            return when {
                // A read proved the pending write landed. Keep its original token and
                // live content as the base even if the next edit never reaches Drive.
                live != null -> Receipt(live, connection).withAttempt(version, local, token, fileId) ?: live
                // A failed tombstone upload must not displace the live write it retired.
                agreed != null && (restoring == null || agreed.retained) ->
                    agreed.withAttempt(version, local, token, fileId)
                // A local checkpoint can outlive an evicted portable receipt.
                local.parts.isEmpty() -> {
                    val owner = connection.fingerprint(token)
                    "$token:$owner:pending:~${LiveJoin.proposal(version, local, owner)}$SENT_AS${fileId.orEmpty()}"
                }
                else -> {
                    // The upload may land without a reply, or fail before sending
                    // and leave only the witnessed deletion. Retain both proofs.
                    val witness = restoring?.let { ".$it" }.orEmpty() + "!${version.contentDigest()}"
                    val origin = agreed?.restoreOrigin?.let { "#$it" }.orEmpty()
                    val owner = connection.fingerprint(token)
                    "$token:$owner:pending:${version.fingerprint()}$witness$origin%${version.encodedClock(owner)}"
                }
            }
        }

        fun needsVerifiedPull(staleCheckpoint: Boolean, remote: Collection<DriveHike>) =
            remote.isNotEmpty() && (awaitingVerification || (staleCheckpoint && agreed == null))

        fun verifyPull(local: ArchivedHike, token: String, remote: Collection<DriveHike>) {
            // Different app versions can encode the same compaction twice. Let merge verify
            // those encodings, but never combine independent writers to justify a recovery.
            val clock = remote.first().version.clock
            if (remote.any { it.version.clock != clock }) throw DriveHikeBusy()
            val live = if (DriveHike.isDeletion(remote)) null else DriveHike.merge(remote.toList()).hike
            if (local == live) return
            // A missing value may be an offline deletion. Only a recovery marker matching
            // this revision proves the restored copy has not been edited since the import.
            if (marker?.value != RECOVERED + token || live == null || !live.includes(local)) throw DriveHikeBusy()
        }

        fun update(latest: String): String {
            val others = entries.filterNot { it.matches || it == restore }.toMutableList()
            // The marker must outlive account switches, even after the oldest receipt expires.
            if (others.count { it != marker } >= MAX_RECEIPTS) {
                others.removeAt(others.indexOfLast { it != marker })
            }
            val receipts = listOf(latest) + others.map { it.value }
            val waiting = restore?.takeIf { receipts.any { line -> line.substringBefore(':') in beforeRestore } }
            return (receipts + listOfNotNull(waiting?.value)).joinToString("\n")
        }

        fun pendingDeletion(remote: Collection<DriveHike>): Boolean {
            if (agreed?.hasLiveAttempt == true) return true
            return (agreed?.deleted == false || possiblyEvicted) && (remote.isEmpty() || remote.any { it.hike != null })
        }

        fun ambiguous(remote: Collection<DriveHike>, local: ArchivedHike) = if (remote.isEmpty()) {
            agreed?.legacyLive == true && !agreed.matchesContent(local)
        } else {
            agreed != null || possiblyEvicted || remote.all { it.hike == null }
        }
    }

    private class Receipt(val value: String, connection: DriveConnection) {
        // Preserve the live agreement and any attempted edit while the hike is absent.
        // On reimport the proposal can only identify a deletion to verify on Drive.
        private val prior = value.substringBefore('~')
        private val fields = prior.substringBefore('%').split(':')

        // Only a published join can confirm a restore. Its local component can
        // prove a replay even if later heads hide the original sibling deletions.
        // Each ends with the ID of every file it was sent as. An older build kept none.
        private val sends = value.substringAfter('~', "").ifEmpty { null }?.split(',')
            ?.associateBy { it.substringBefore(SENT_AS).substringBefore('+') }
        private val proposals = sends?.mapValues { it.value.substringBefore(SENT_AS) }

        // An empty set still blocks reimport. A live join is no parent for a restore, and its
        // unpublished local input is one only once the join has been seen on Drive.
        val proposedDeletions = proposals?.filterValues { '@' !in it }?.keys
        val joins = proposals.orEmpty().values.filter { '@' in it }.map { LiveJoin(fields[1], it) }
        val sentFiles: List<String>? = sends?.values?.flatMap { it.sentFiles().ifEmpty { listOf("") } }
        val replayDeletions = proposals.orEmpty().values.flatMap { it.substringBefore('@').split('+') }.toSet()
        var confirmedDeletion: DriveVersion? = null
            private set
        var retired = false
            private set
        val hasDeletion get() = proposedDeletions != null || retired
        private val sentClock = prior.substringAfter('%', "").ifEmpty { null }?.let { ReceiptClock(fields[1], it) }
        val token = fields.first()
        val matches = fields.size == RECEIPT_FIELDS && fields[1] == connection.fingerprint(token)
        private val state = fields.getOrNull(2).orEmpty()
        val legacyLive = state.startsWith("live-")
        val live = state.startsWith("live")
        val retained = state.startsWith("retained-")
        val deleted = state == "deleted" || retained
        private val expected = fields.last().substringBefore('!').substringBefore('.')
        private val extra = fields.last().substringBefore('!').substringAfter('.', "").ifEmpty { null }
        private val content = fields.last().substringAfter('!', "").substringBefore('#')
        private val attemptContent = content.substringBefore('&').ifEmpty { null }
        val sentRevision = content.substringAfter('&', "").ifEmpty { token.takeIf { state == "pending" } }
        var advancedContent: String? = null
            private set
        private val proof = fields.last().substringAfter('#', "").ifEmpty { null }
        private val attemptClock = proof.takeUnless { state == "pending" }
        var restoreOrigin = proof.takeIf { state == "pending" }
            private set
        val deletionFingerprint = expected.takeIf { deleted }
        val retryParent = extra.takeIf { state == "pending" }
        val retryBase = retryParent?.substringBefore(SENT_AS)
        val unsentFiles = retryParent?.takeIf { SENT_AS in it }?.sentFiles()
        val firstAttempt = expected.takeIf { state == "pending" && retryBase == null && proposedDeletions == null }
        private val attempt = extra.takeUnless { state == "pending" }
        val hasLiveAttempt = attempt != null || state == "pending"
        val needsDeletionCheck = !deleted || attempt != null || proposedDeletions != null
        private var ancestor: DriveVersion? = null
        private var attempted: DriveVersion? = null
        private var attemptedPlaces = emptyMap<String, String>()

        // The last acknowledged clock suffices only when no later send is outstanding.
        private val retirementClock = sentClock ?: state.substringAfter('|', "")
            .takeIf { it.isNotEmpty() && !hasLiveAttempt }?.let { ReceiptClock(fields[1], it) }

        val replayBase: DriveVersion?
            get() = when {
                proposedDeletions == null -> null
                attempt != null -> attempted
                else -> ancestor
            }

        /** Whether a listed file still holds the agreement or the attempt. */
        val observed get() = ancestor != null || attempted != null

        fun isAttempt(version: DriveVersion): Boolean = version.fingerprint() == attempt

        fun editedSinceRestore(hike: ArchivedHike): Boolean =
            retryBase != null && (ancestor != null || attemptContent != hike.driveContentDigest())

        fun confirmedPending(): String? {
            val base = ancestor
            if (state != "pending" || base == null || base.parts.isEmpty()) return null
            return "$token:${fields[1]}:${base.liveState(fields[1])}:$expected${value.removePrefix(prior)}"
        }

        fun withAttempt(version: DriveVersion, local: DriveVersion, revision: String, fileId: String?): String? {
            val digest = version.fingerprint()
            return when {
                local.parts.isEmpty() -> {
                    // The next join may never reach Drive. Do not lose an earlier
                    // deletion a peer could already have restored.
                    val sent = sends.orEmpty().toMutableMap()
                    val earlier = sent[digest]?.let { if (SENT_AS in it) it else it + SENT_AS }
                    val proposal = earlier ?: LiveJoin.proposal(version, local, fields[1])
                    // After too many failed sends, give up telling whether any of them arrived.
                    sent[digest] = if (proposal.sentFiles().size < MAX_SENDS) {
                        proposal + SENT_AS + fileId.orEmpty()
                    } else {
                        proposal.substringBefore(SENT_AS) + SENT_AS
                    }
                    if (sent.size > MAX_PROPOSALS) throw DriveHikeBusy()
                    "$prior~${sent.values.joinToString(",")}"
                }
                digest == expected || digest == attempt -> null
                else -> {
                    // A provisional first checkpoint can advance before the first
                    // reply arrives. Keep its identity and clock as the replay base,
                    // separately from the latest edit that a deletion must retire.
                    val base = if (state == "pending") "pending|${prior.substringAfter('%', "")}" else state
                    val clock = DriveVersion(version.clock, emptyMap()).fingerprint()
                    val counters = version.encodedClock(fields[1])
                    "$token:${fields[1]}:$base:$expected.$digest!${version.contentDigest()}&$revision#$clock%$counters"
                }
            }
        }

        // A provisional checkpoint proves which stamps we wrote, not that Drive
        // accepted them. Require the exact parent or a successor that saw the attempt.
        // A later rename inherits its places. A local deletion must retire it too.
        fun retryRestore(
            local: LocalDriveHike,
            saved: DriveVersion?,
            remote: Collection<DriveHike>,
            parent: DriveHike?,
            undeleted: Receipts.Undeleted?,
            fork: () -> String
        ): DriveHike? {
            if (ancestor != null) return null
            val proposal = if (local.revision?.deleted == true && proposedDeletions != null) {
                saved?.takeIf { it.parts.isEmpty() && it.fingerprint() in proposedDeletions }
                    ?.takeIf { deletion -> parent != null || remote.any { it.version.covers(deletion) } }
                    ?.let { DriveHike(DriveHike.FORMAT, local.id, it, null) }
            } else {
                null
            }
            return proposal ?: retryFromParent(local, saved, remote, parent, undeleted, fork)
        }

        private fun retryFromParent(
            local: LocalDriveHike,
            saved: DriveVersion?,
            remote: Collection<DriveHike>,
            parent: DriveHike?,
            undeleted: Receipts.Undeleted?,
            fork: () -> String
        ): DriveHike {
            val checkpoint = saved?.takeIf { it.fingerprint() == expected }
            return when {
                local.hike == null && local.revision?.deleted != true -> null
                checkpoint != null &&
                    (parent != null || undeleted != null || verifiedRestore(checkpoint, remote)) -> {
                    val edit = DriveHike.changed(local.id, local.hike, checkpoint, fork())
                    // Staging this edit replaces the provisional checkpoint. A peer can
                    // have seen the original restore even if this new upload never lands.
                    if (edit.version != checkpoint && restoreOrigin == null) {
                        restoreOrigin = "$expected|${checkpoint.encodedClock(expected)}"
                    }
                    edit
                }
                parent != null && local.hike != null ->
                    DriveHike.changed(local.id, local.hike, parent.version, fork())
                        .takeIf { it.version.fingerprint() == expected }
                undeleted != null && local.hike != null ->
                    undeleted.restore(local.hike, fork()).takeIf { it.version.fingerprint() == expected }
                else -> null
            } ?: throw DriveHikeBusy()
        }

        private fun verifiedRestore(checkpoint: DriveVersion, remote: Collection<DriveHike>): Boolean {
            val origin = restoreOrigin
            return remote.any { it.version.covers(checkpoint) } ||
                (origin != null && remote.coversOrigin(origin))
        }

        // A parent-only listing can hide an accepted write and a peer's subsequent
        // removal. Rebuild that exact attempt before stamping any further changes.
        fun replay(candidate: DriveHike?, fork: () -> String, original: () -> DriveVersion?): DriveHike? {
            val pending = attempt
            if (pending == null || candidate?.hike == null || candidate.version.fingerprint() == pending) {
                return candidate
            }
            val base = ancestor
            val previous = attempted ?: original()?.let { version ->
                version.takeIf { it.fingerprint() == pending }
                    ?: base?.let { version.reconstruct(it, attemptContent, pending) }
            } ?: throw DriveHikeBusy()
            // If two edits replaced the same note, retain both competing writes
            // when the new fork carries none of the attempt's other changes.
            return if (base != null && previous.competingPlaces(base, candidate, attemptedPlaces)) {
                candidate
            } else {
                DriveHike.changed(candidate.id, candidate.hike, previous, fork())
            }
        }

        // A deletion saw the attempted local write even if Drive never answered.
        // On a listing of the agreement alone, prove the exact next clock before
        // retiring it. The previous fields are unavailable and never published.
        fun baseFor(
            local: LocalDriveHike,
            remote: Collection<DriveHike>,
            next: (DriveVersion) -> DriveVersion?
        ): DriveVersion? = when {
            deleted && local.hike != null -> null
            attempt == null || local.revision?.deleted != true -> ancestor ?: attempted
            attempted != null -> attempted
            remote.any { it.hike != null && it.version.fingerprint() != expected } -> throw DriveHikeBusy()
            else -> ancestor?.let { base ->
                val proposal = next(base) ?: throw DriveHikeBusy()
                val sent = listOfNotNull(proposal, proposal.asOtherWriter(base))
                    .firstOrNull { it.fingerprint() == attemptClock } ?: throw DriveHikeBusy()
                base.copy(clock = sent.clock)
            }
        }

        fun walksDiffer(base: DriveVersion, candidate: DriveHike?) = legacyLive &&
            candidate?.hike != null &&
            base.parts.isNotEmpty() &&
            base.parts[HikePart.WALKS]?.digest != candidate.version.parts[HikePart.WALKS]?.digest

        fun canRepair(base: DriveVersion, current: String, saved: String): Boolean =
            token == current && token == saved && base.fingerprint() == expected

        fun verifyEdit(base: DriveVersion, candidate: DriveHike?, remote: Collection<DriveHike>): DriveHike? {
            if (!walksDiffer(base, candidate)) return candidate
            checkNotNull(candidate?.hike).requireSameHead(remote)
            return null
        }

        // A deletion has no field stamps. Giving every retained field the new
        // tick could undo a concurrent rename. Identify the old values by checking
        // only precomputed part digests against the retained receipt. If neither
        // side still has an old value, leave both edits untouched for retry.
        fun concurrentEdit(hike: ArchivedHike, deletion: DriveVersion, remote: DriveHike, writer: String): DriveHike {
            val live = checkNotNull(remote.hike)
            val local = DriveHike.changed(hike.id, hike, deletion, writer).version.parts
            val other = remote.version.parts
            val differing = local.keys.filter { local.getValue(it).digest != other.getValue(it).digest }
            require(HikePart.PLACES !in differing && (HikePart.TRAIL !in differing || hike.sameLineAs(live)))
            val base = oldValues(hike, deletion, other.filterKeys { it in differing }, writer)
                ?: throw DriveHikeBusy()
            if (HikePart.WALKS in differing) {
                // The normal walk union is safe for additions, never removals.
                if (base[HikePart.WALKS] == local[HikePart.WALKS]) {
                    require(live.walks.toHashSet().containsAll(hike.walks))
                } else {
                    require(hike.walks.toHashSet().containsAll(live.walks))
                }
            }
            // The line is the same on both sides, and values worked out for it are no edit. The live one wins.
            val edited = local.keys.filter { it != HikePart.TRAIL && local[it] != base[it] }
            // The other phone has stamped its copy since the deletion, perhaps more than once.
            val outranked = edited.filter { it in differing }.maxOfOrNull { other.getValue(it).order } ?: 0L
            val edit = DriveHike.changed(hike.id, hike, deletion.raisedTo(outranked, writer), writer)
            // The retained receipt proves the value but not its old order. Give
            // unchanged fields the lowest priority, letting live edits win.
            val parts = edit.version.parts.mapValues { (part, stamp) ->
                if (part in edited) {
                    stamp
                } else {
                    require(part == HikePart.TRAIL || part !in differing || other.getValue(part).order > 1L)
                    stamp.copy(order = 1L)
                }
            }
            return edit.copy(version = edit.version.copy(parts = parts))
        }

        // At most 32 combinations of five fields for each of the eight ways the line can have looked
        // before this phone opened its copy. Only those hash the route, and mostly the first one fits.
        private fun oldValues(
            hike: ArchivedHike,
            deletion: DriveVersion,
            other: Map<HikePart, PartVersion>,
            writer: String
        ): Map<HikePart, PartVersion>? = (sequenceOf(hike) + hike.withoutDerivedValues()).flatMap { before ->
            val parts = DriveHike.changed(hike.id, before, deletion, writer).version.parts
            other.entries.fold(listOf(parts)) { options, (part, stamp) ->
                options + options.map { it + (part to stamp) }
            }
        }.firstOrNull { deletion.copy(parts = it).contentDigest() == state.substringAfter('-') }

        fun verifyLive(remote: Collection<DriveHike>) {
            if (deleted || state == "pending" || proposedDeletions != null) return
            if (ancestor != null) return
            // A digest-only receipt from an older build needs the exact file or a
            // validated branch. A newer receipt can also prove a strict successor.
            val encoded = state.substringAfter('|', "")
            if (encoded.isEmpty() || !remote.succeedsClock(fields[1], encoded)) throw DriveHikeBusy()
        }

        fun matchesContent(hike: ArchivedHike?): Boolean {
            val digest = hike?.driveContentDigest() ?: return false
            // Only a validated file or branch proves the attempt landed. If nothing
            // changed since then, let its successors (including deletions) resolve it
            // instead of publishing the same edit again from the older agreement.
            // Returning to the agreement can itself be a new edit, such as removing
            // the only place added in the interrupted upload.
            return if (attempt != null) {
                digest == attempted?.contentDigest()
            } else {
                digest == state.substringAfter('-').substringBefore('|')
            }
        }

        /** The content last agreed on, with nothing but values the app has worked out since. */
        fun onlyDerivedSince(hike: ArchivedHike?): Boolean = (live || retained) &&
            attempt == null &&
            hike?.withoutDerivedValues().orEmpty().any(::matchesContent)

        // A copy kept for its photos gets such values when it is opened. It stays deleted elsewhere.
        fun unchanged(local: LocalDriveHike): Boolean = state != "pending" &&
            (state != "deleted" || local.hike == null) &&
            (token == local.token || matchesContent(local.hike) || (retained && onlyDerivedSince(local.hike)))

        fun observe(record: DriveHike) {
            val version = record.version.copy(branches = emptyList())
            if (sentRevision != null && sentClock?.succeededBy(version) == true) {
                advancedContent = attemptContent
            }
            if (confirmedDeletion == null) {
                // Require a single validated retirement, even if our own
                // tombstone was staged but never reached Drive.
                val deletion = version.retiredVersion()
                if (proposedDeletions != null && deletion.fingerprint() in proposedDeletions) {
                    confirmedDeletion = deletion
                } else if (!retired && retirementClock?.succeededBy(deletion) == true) {
                    retired = true
                }
            }
            when (version.fingerprint()) {
                expected -> ancestor = version
                attempt -> {
                    attempted = version
                    attemptedPlaces = record.placeIdsByDigest()
                }
            }
        }
    }

    private class InvalidDriveHike : IOException()

    private companion object {
        const val MAX_CONCURRENT_FILES = 32
        const val RECEIPT_FIELDS = 4
        const val MAX_RECEIPTS = 8
        const val MAX_PROPOSALS = 8
        const val MAX_SENDS = 8
        const val MAX_NEW_IDS = 1_000
    }
}

// A later edit may have changed another part since the interrupted send.
// Try at most 64 combinations of the six precomputed digests per stamp, and accept only
// the complete fingerprint, including writer, counters and place marks.
private fun DriveVersion.reconstruct(base: DriveVersion, content: String?, pending: String): DriveVersion? {
    if (base.parts.isEmpty()) return null
    // Older builds stamped derived heights and breakdowns like an edit of the line. An
    // upload they attempted can only be recognized and repeated with that same stamp.
    val trail = parts[HikePart.TRAIL]?.takeIf { it.digest != base.parts[HikePart.TRAIL]?.digest }
    val older = trail?.let { parts + (HikePart.TRAIL to it.copy(order = clock.values.sum())) }
    // The attempt can have been derived values alone and the local change an edit, or the reverse.
    return listOfNotNull(this, asOtherWriter(base)).flatMap { write ->
        listOfNotNull(parts, older).map { write.copy(parts = it) }
    }.firstNotNullOfOrNull { it.withContent(base, content) { version -> version.fingerprint() == pending } }
}

private fun DriveVersion.withContent(
    base: DriveVersion,
    content: String?,
    matches: (DriveVersion) -> Boolean
): DriveVersion? {
    val differing = parts.keys.filter { parts[it] != base.parts[it] }
    val options = differing.fold(listOf(parts)) { choices, part ->
        choices + choices.map { it + (part to base.parts.getValue(part)) }
    }
    // The first receipts of an attempt kept no content, only the version itself.
    return options.singleOrNull {
        if (content == null) it == parts else copy(parts = it).contentDigest() == content
    }?.let {
        copy(parts = it, places = if (it[HikePart.PLACES] == parts[HikePart.PLACES]) places else base.places)
    }?.takeIf(matches)
}

// A fork would keep every attempted write alive. Only preserve alternatives when
// all of those writes were places edited again under the same IDs. A removal,
// including a removal mixed with edits to other places, must see the attempt.
private fun DriveVersion.competingPlaces(
    base: DriveVersion,
    edit: DriveHike,
    attemptedPlaces: Map<String, String>
): Boolean {
    val previous = places.keys - base.places.keys
    val otherChanges = parts.any { (part, stamp) -> part != HikePart.PLACES && stamp != base.parts[part] }
    if (otherChanges || previous.isEmpty() || previous.any { it in edit.version.places }) return false
    val current = edit.placeIdsByDigest().filterKeys { it !in base.places }.values.toSet()
    return previous.all { attemptedPlaces[it] in current }
}

// A tombstone retires its whole clock. A later restore by a fresh writer
// can prove the same deletion from the counters it explicitly retired.
// Never assemble a witness from different files or a subset of those counters.
private fun DriveVersion.retiredVersion() =
    if (parts.isEmpty()) this else DriveVersion(clock.filterKeys { it in retired }, emptyMap())

private fun String.sentFiles() = split(SENT_AS).drop(1)

private fun Map<String, Long>.tick(writer: String) = this + (writer to (this[writer] ?: 0L) + 1L)

private fun DriveHike.matchesDeletion(witness: Set<String>) = hike == null && version.fingerprint() in witness

// Compare the entire hike after validation has removed superseded files. A separate
// concurrent edit, even one containing the same walks, cannot settle a legacy mismatch.
private fun ArchivedHike.requireSameHead(remote: Collection<DriveHike>) {
    val clock = remote.firstOrNull()?.version?.clock ?: throw DriveHikeBusy()
    if (remote.any { it.version.clock != clock || it.hike != this }) throw DriveHikeBusy()
}

private fun ArchivedHike.includes(local: ArchivedHike): Boolean {
    val saved = local.places.toHashSet()
    return local.copy(customName = local.customName ?: customName, places = places, walks = walks) == this &&
        places.filter { it in saved } == local.places &&
        walks.toHashSet().containsAll(local.walks)
}

// Values the app worked out are no reason to call the two different.
private fun ArchivedHike.holds(local: ArchivedHike) = bare().includes(local.bare())

// Keep the bounded vector comparable without copying writer identifiers to portable storage.
private fun DriveVersion.receiptClock(owner: String) = clock.mapKeys { (writer, _) -> "$owner:$writer".digest() }

private fun DriveVersion.encodedClock(owner: String) =
    receiptClock(owner).entries.joinToString(",") { (writer, tick) -> "$writer=$tick" }

private fun DriveVersion.liveState(owner: String) = "live2-${contentDigest()}|${encodedClock(owner)}"

private class ReceiptClock(private val owner: String, encoded: String) {
    private val clock by lazy {
        encoded.split(',').associate {
            val tick = it.substringAfter('=').toLong()
            require(tick > 0)
            it.substringBefore('=') to tick
        }
    }

    fun succeededBy(version: DriveVersion) = version.receiptClock(owner).succeeds(clock)

    fun deletion(writers: Set<String>): DriveVersion? {
        val names = writers.associateBy { "$owner:$it".digest() }
        if (!names.keys.containsAll(clock.keys)) return null
        return DriveVersion(clock.mapKeys { names.getValue(it.key) }, emptyMap())
    }
}

// A tombstone proposal is the published digest, optionally followed by +local.
// A live join adds the two bounded, hashed clocks. Only the exact join or a
// strict successor in a single validated file can settle it without replay.
private class LiveJoin(owner: String, encoded: String) {
    private val digest = encoded.substringBefore('+')
    private val local = encoded.substringAfter('+').substringBefore('@')
    private val ticks = encoded.substringAfter('@').split(';')
    private val publishedClock = ReceiptClock(owner, ticks.joinToString(",") { it.substringBefore('/') })
    private val localClock = ReceiptClock(
        owner,
        ticks.filter { '/' in it }.joinToString(",") { it.substringBefore('=') + "=" + it.substringAfter('/') }
    )

    fun confirmedBy(remote: Collection<DriveHike>) = remote.any {
        it.version.fingerprint() == digest || publishedClock.succeededBy(it.version)
    }

    fun replay(remote: Collection<DriveHike>, replica: String, fork: String): DriveHike? =
        remote.firstNotNullOfOrNull { record ->
            // Recover names only from this head and our own writers. Never infer
            // counters from the head, which may contain a genuine newer edit.
            val own = listOf(replica, fork).flatMap { listOf(it, derivedWriter(it)) }
            localClock.deletion(record.version.clock.keys + own)
                ?.takeIf { it.fingerprint() == local }
                ?.let { DriveHike(DriveHike.FORMAT, record.id, it, null) }
        }

    companion object {
        fun proposal(version: DriveVersion, local: DriveVersion, owner: String): String {
            val digest = version.fingerprint()
            if (local == version) return digest
            val joined = "$digest+${local.fingerprint()}"
            return if (version.parts.isEmpty()) joined else "$joined@${clocks(version, local, owner)}"
        }

        private fun clocks(version: DriveVersion, local: DriveVersion, owner: String): String {
            // Store each hashed writer once across both clocks, even at the
            // maximum number of proposals per account and accounts per hike.
            val deletion = local.receiptClock(owner)
            return version.receiptClock(owner).entries.joinToString(";") { (writer, tick) ->
                "$writer=$tick" + deletion[writer]?.let { "/$it" }.orEmpty()
            }
        }
    }
}

private fun Collection<DriveHike>.succeedsClock(owner: String, encoded: String): Boolean {
    val clock = ReceiptClock(owner, encoded)
    return any { clock.succeededBy(it.version) }
}

// The original restore fingerprint scopes its hashed counters across edits,
// each of which can change the token and therefore the account fingerprint.
private fun Collection<DriveHike>.coversOrigin(origin: String): Boolean {
    val digest = origin.substringBefore('|')
    return any { it.version.fingerprint() == digest } || succeedsClock(digest, origin.substringAfter('|'))
}

// An already tracked hike needs a fresh writer. Scope the random revision to this
// replica so its pending receipt can reconstruct the fork without storing a writer ID.
private fun firstWriter(replica: String, token: String) = "$replica." + "$replica:$token".digest()

private fun DriveConnection.fingerprint(token: String) = "$token:${account.id}".digest()

private fun String.digest() = MessageDigest.getInstance("SHA-256").digest(encodeToByteArray()).toHexString()
