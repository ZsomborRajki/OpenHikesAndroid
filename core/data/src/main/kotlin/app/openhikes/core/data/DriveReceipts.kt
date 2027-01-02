@file:Suppress("TooManyFunctions") // One protocol: each step reads or writes the same receipts.

package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.sync.DriveHike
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
import app.openhikes.core.data.RoomDriveReconciler.Entry
import app.openhikes.core.database.dao.HikeRevisionDao
import app.openhikes.core.database.entity.DriveCheckpointEntity
import app.openhikes.core.model.DriveConnection
import java.security.MessageDigest

private const val MAX_RECEIPTS = 8

// Record the origin in the insert transaction. A later edit moves the revision but
// keeps this marker. Never replace a surviving portable history when only local storage failed.
internal suspend fun HikeRevisionDao.markArchiveImport(id: String, recovering: Boolean) {
    track(id)
    val row = checkNotNull(get(id))
    val previous = ReceiptLine.read(row.appliedRevision)
    if (recovering) {
        val receipts = previous.filterNot { it.isRecovered || it.isRestored || it.isPutBack }
        rememberSync(id, ReceiptLine.write(listOf(ReceiptLine.recovered(row.revision)) + receipts))
    } else if (previous.isEmpty()) {
        rememberSync(id, ReceiptLine.restored(row.revision).text)
    } else {
        // The hiker deleted the recovered copy and chose Backup again, possibly before
        // the next sync. Keep any agreements made since recovery ahead of the marker.
        val receipts = previous.filterNot { it.isPutBack }
        val history = receipts.map {
            // The import replaces even a photo-protected row. Keep its exact deletion
            // witness, but the old content digest no longer identifies an unchanged row.
            if (it.isRecovered) ReceiptLine.restoredAfterRecovery(row.revision) else it.withoutRetained()
        }
        // Without the last line a hike put back just as it was could not be told from one that never
        // went away. If an account last agreed on the hike itself, the hiker has deleted it here since:
        // a deletion that came from Drive leaves a receipt saying so, and that is enough for a restore.
        // The next agreement has a new revision, so the line no longer means that account, even if an
        // older build kept it.
        val marked = ReceiptLine.write(history + listOfNotNull(ReceiptLine.putBack(receipts)))
        if (marked != row.appliedRevision) rememberSync(id, marked)
    }
}

/**
 * What the history of a hike, see [ReceiptLine], says about one account. A switch to a
 * different Drive must not destroy the last agreement with this one, so the lines of others stay.
 */
internal class Receipts(history: String?, connection: DriveConnection, entry: Entry? = null, live: Boolean = false) {
    private val lines = ReceiptLine.read(history)
    private val marker = lines.firstOrNull { it.isRecovered }
    private val restore = lines.firstOrNull { it.isPutBack }
    private val beforeRestore = restore?.revisionsBefore.orEmpty()

    // The lines of this account. Only the first one counts.
    private val own = lines.filter { it.receipt?.run { owner == connection.fingerprint(token) } == true }
    private val checkpoint = entry?.saved
    val accountReceipt = own.firstOrNull()?.receipt?.let { Receipt(it.withoutUnsentRestore(checkpoint)) }

    /**
     * A damaged line could be what is missing for this account. Without it a deletion here would be
     * forgotten, or an edit published as a new hike, so the hike has to wait.
     */
    val unreadable = accountReceipt == null && lines.any { it.isDamaged }

    // A surviving receipt may describe the deletion of the very hike the archive
    // just inserted. Only receipts newer than the marker can establish a base.
    private val previous = accountReceipt.takeIf { lines.takeWhile { line -> line != marker }.any(own::contains) }

    // Sending a deletion keeps the earlier live receipt until Drive answers. A
    // subsequent import can match that old content exactly. Do not treat it as
    // unchanged or fork from it. Only a validated head can confirm the deletion.
    private val provisionalDeletion = when {
        !live -> null
        previous?.stored?.proposedDeletions != null -> previous.stored.proposedDeletions
        // Older builds stored the proposal only in the local checkpoint.
        previous?.stored?.deleted == false && checkpoint?.fileId == "" ->
            DriveVersion.decode(checkpoint.versionJson).takeIf { it.parts.isEmpty() }?.fingerprint()?.let(::setOf)
        else -> null
    }
    val agreed = previous.takeIf { provisionalDeletion == null }
    private val awaitingVerification = agreed == null && (marker != null || provisionalDeletion != null)
    val possiblyEvicted = previous == null && lines.count { it != marker && it != restore } >= MAX_RECEIPTS

    // The hiker deleted this hike and put it back since the last agreement with this account.
    // No phone has seen either. A restore over a known deletion has a proof of its own.
    private val restoredHere =
        live && agreed != null && !agreed.stored.deleted && agreed.stored.token in beforeRestore

    // Whether no send has carried that restore yet, as far as the receipt knows.
    private val restoreUnsent =
        restoredHere && agreed?.stored?.sentRevision.let { it == null || it in beforeRestore }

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
            restoredHere &&
                it.stored.live &&
                !it.observed &&
                (restoreUnsent || it.stored.sentRevision == local.token)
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
        val restoring = agreed?.stored?.deleted == true && before.hike != null
        val unverified = agreed == null && (!possiblyEvicted || entry.saved.revision.isEmpty())
        val retry = agreed?.stored?.retryBase != null || restoring
        retry || awaitingVerification || unverified
    }

    // An ordinary import may precede the first sync after upgrade. Only the exact
    // deletion this account already saw can stand in for its missing receipt.
    private fun legacyRestoreBase(entry: Entry): String? {
        val saved = entry.saved ?: return null
        val imported = lines.any { it.isRestored }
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
        agreed != null -> agreed.stored.run { retryBase ?: deletionFingerprint }?.let(::setOf)
        marker?.isRestoredAfterRecovery == true ->
            accountReceipt?.stored?.run { proposedDeletions ?: deletionFingerprint?.let(::setOf) }
        else -> entry?.let(::legacyRestoreBase)?.let(::setOf)
    }
    private var restoreParent = agreed?.stored?.parent ?: restoreBases?.singleOrNull()?.let { SentDeletion(it) }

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
        accountReceipt != null && accountReceipt.stored.firstAttempt == null -> false
        checkpoint == null -> accountReceipt != null
        else -> checkpoint.fileId.isEmpty() && checkpoint.revision.isNotEmpty()
    }

    fun unchanged(local: LocalDriveHike, remote: Collection<DriveHike>): Boolean {
        if (!hasFirstAttempt || remote.isEmpty()) {
            return agreed != null && (remote.isNotEmpty() || agreed.stored.deleted) && agreed.unchanged(local)
        }
        // A strict successor proves Drive accepted the exact tick even if a peer
        // removed its file. Never combine unrelated clocks to justify a pull.
        val clock = remote.first().version.clock
        val first = firstUpload(checkNotNull(local.hike), remote)
        // Older first-upload receipts carried only the version digest.
        if (first != null && agreed != null && agreed.stored.token != local.token) throw DriveHikeBusy()
        return first != null && clock.succeeds(first.version.clock) && remote.all { it.version.clock == clock }
    }

    private fun firstUpload(hike: ArchivedHike, remote: Collection<DriveHike>): DriveHike? {
        val saved = savedVersion(remote)
        if (checkpoint != null && saved == null) return null
        val pending = accountReceipt?.stored?.firstAttempt
        val writers = if (saved != null) {
            listOfNotNull(saved.clock.keys.singleOrNull())
        } else {
            listOf(replica, firstWriter(replica, checkNotNull(accountReceipt).stored.token))
        }
        return writers.asSequence().map { DriveHike.changed(hike.id, hike, null, it) }.firstOrNull {
            (saved == null || it.version == saved) && (pending == null || it.version.fingerprint() == pending)
        }
    }

    // Old content can match a stale listing exactly. Require a validated file that
    // covers the last known version before comparing content or minting a writer.
    private fun verifyWitness(remote: Collection<DriveHike>) {
        accountReceipt?.verifyLive(remote)
        if (agreed != null && !agreed.stored.deleted && agreed.stored.retryBase == null) return
        val saved = savedVersion(remote)
        val witness = accountReceipt?.stored?.run {
            proposedDeletions ?: (retryBase ?: deletionFingerprint)?.let(::setOf)
        }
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
        val witness = checkNotNull(agreed?.stored?.deletionFingerprint)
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
            restoreParent = SentDeletion(deletion.fingerprint(), unsent.orEmpty())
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
            agreed != null -> agreed.stored.parent?.files?.ifEmpty { null }
            provisionalDeletion != null || marker?.isRestoredAfterRecovery == true ->
                accountReceipt?.stored?.sentDeletions?.flatMap { it.sends } ?: listOf("")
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
        val witness = restoreBases.orEmpty() + accountReceipt?.stored?.replayDeletions.orEmpty()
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
        val witness = restoreBases ?: setOfNotNull(agreed?.stored?.retryBase)
        // A deletion joined with others before it was sent keeps its own ticks.
        val joined = accountReceipt?.stored?.takeIf { it.joins.isEmpty() }?.replayDeletions.orEmpty()
        val deletion = live.version.retiredVersion().takeIf { it.fingerprint() in witness }
            ?: savedVersion(remote)?.retiredVersion()
                ?.takeIf { it.fingerprint() in witness + joined && live.version.covers(it) }
        return (deletion ?: joinedDeletion(live))?.let { Undeleted(it, live) }
            ?: unsent?.let { unsentDeletion(remote) }
    }

    // The deletion met an edit it had not seen, so it was sent as a live join of the two.
    // A version that is that join, or has seen it, proves that it landed.
    private fun joinedDeletion(live: DriveHike): DriveVersion? = accountReceipt?.stored?.joins.orEmpty()
        .filter { it.confirmedBy(listOf(live)) }
        .firstNotNullOfOrNull { it.replay(listOf(live), replica, replica) }?.version

    /**
     * Another phone restored the same hike, or kept it, and its version has all that this copy
     * holds. The copy is published beside it if it can be, or a deletion that saw only that version
     * would undo this restore too. If it cannot, taking that version loses nothing, and waiting might
     * never end. Once this copy was sent and then edited, a value it lacks was removed here, so only
     * publishing will do. The same goes if that version is about to be deleted again.
     */
    fun heldByPeer(local: LocalDriveHike, remote: Collection<DriveHike>): Boolean {
        val hike = local.hike
        // Nobody has seen a deletion that never arrived, but a stale listing could still hide
        // a newer one. Publishing the restored copy over ours is safe either way.
        if (hike == null || unsent != null || agreed?.stored?.retained == true) return false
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
            agreed?.stored?.retryBase != null -> agreed.retryRestore(
                local,
                savedVersion(remote),
                remote,
                soleHead?.takeIf { it.isDeletionSeen(setOf(agreed.stored.retryBase), remote) },
                undeleted(remote),
                fork
            )
            restoreBases == null || (unchanged && agreed?.stored?.retained == true) -> {
                verifyWitness(remote)
                null
            }
            soleHead?.isDeletionSeen(restoreBases, remote) == true -> {
                // Bind the restore retry to this one verified parent alone.
                restoreParent = SentDeletion(soleHead.version.fingerprint())
                DriveHike.changed(local.id, local.hike, soleHead.version, fork())
            }
            agreed?.stored?.retained == true && live != null -> {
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
    ): StoredReceipt? {
        val live = agreed?.confirmedPending()
        val restoring = restoreParent?.takeIf { local.parts.isNotEmpty() }
        return when {
            // A read proved the pending write landed. Keep its original token and
            // live content as the base even if the next edit never reaches Drive.
            live != null -> live.withAttempt(version, local, token, fileId) ?: live
            // A failed tombstone upload must not displace the live write it retired.
            agreed != null && (restoring == null || agreed.stored.retained) ->
                agreed.stored.withAttempt(version, local, token, fileId)
            // A local checkpoint can outlive an evicted portable receipt.
            local.parts.isEmpty() ->
                StoredReceipt.sentDeletion(token, connection.fingerprint(token), version, local, fileId)
            // The upload may land without a reply, or fail before sending
            // and leave only the witnessed deletion. Retain both proofs.
            else ->
                StoredReceipt.sent(token, connection.fingerprint(token), version, restoring, agreed?.restoreOrigin)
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
        if (marker?.isRecoveryOf(token) != true || live == null || !live.includes(local)) throw DriveHikeBusy()
    }

    fun update(latest: StoredReceipt): String {
        val others = lines.filterNot { it in own || it == restore }.toMutableList()
        // The marker must outlive account switches, even after the oldest receipt expires.
        if (others.count { it != marker } >= MAX_RECEIPTS) {
            others.removeAt(others.indexOfLast { it != marker })
        }
        val receipts = listOf(ReceiptLine(latest.text)) + others
        val waiting = restore?.takeIf { receipts.any { line -> line.token in beforeRestore } }
        return ReceiptLine.write(receipts + listOfNotNull(waiting))
    }

    fun pendingDeletion(remote: Collection<DriveHike>): Boolean {
        if (agreed?.stored?.hasLiveAttempt == true) return true
        return (agreed?.stored?.deleted == false || possiblyEvicted) &&
            (remote.isEmpty() || remote.any { it.hike != null })
    }

    fun ambiguous(remote: Collection<DriveHike>, local: ArchivedHike) = if (remote.isEmpty()) {
        agreed?.stored?.legacyLive == true && !agreed.matchesContent(local)
    } else {
        agreed != null || possiblyEvicted || remote.all { it.hike == null }
    }
}

/**
 * Before a restore is sent, its receipt is written and then a checkpoint that names it. While the
 * [checkpoint] still names the file of a deletion, the app stopped in between and Drive never got
 * the restore. Forget it, or a copy edited since could neither repeat that attempt nor replace it.
 */
private fun StoredReceipt.withoutUnsentRestore(checkpoint: DriveCheckpointEntity?): StoredReceipt {
    val named = checkpoint?.takeIf { retryBase != null && it.fileId.isNotEmpty() } ?: return this
    val deletion = try {
        DriveVersion.decode(named.versionJson).takeIf { it.parts.isEmpty() }
    } catch (_: IllegalArgumentException) {
        null
    }
    return if (deletion == null) {
        this
    } else {
        StoredReceipt.agreed(token, owner, DriveHike(DriveHike.FORMAT, named.hikeId, deletion, null))
    }
}

/** A [stored] receipt, and what the files that this pass has read prove about it. */
internal class Receipt(val stored: StoredReceipt) {
    var confirmedDeletion: DriveVersion? = null
        private set
    var retired = false
        private set
    val hasDeletion get() = stored.proposedDeletions != null || retired
    var advancedContent: String? = null
        private set
    var restoreOrigin = stored.restoreOrigin
        private set
    private var ancestor: DriveVersion? = null
    private var attempted: DriveVersion? = null
    private var attemptedPlaces = emptyMap<String, String>()

    // The last acknowledged clock suffices only when no later send is outstanding.
    private val retirementClock = stored.sentClock ?: stored.agreedClock.takeIf { !stored.hasLiveAttempt }

    val replayBase: DriveVersion?
        get() = when {
            stored.proposedDeletions == null -> null
            stored.attempt != null -> attempted
            else -> ancestor
        }

    /** Whether a listed file still holds the agreement or the attempt. */
    val observed get() = ancestor != null || attempted != null

    fun isAttempt(version: DriveVersion): Boolean = version.fingerprint() == stored.attempt

    fun editedSinceRestore(hike: ArchivedHike): Boolean =
        stored.retryBase != null && (ancestor != null || stored.sentContent != hike.driveContentDigest())

    fun confirmedPending(): StoredReceipt? =
        ancestor?.takeIf { stored.pending && it.parts.isNotEmpty() }?.let(stored::confirmed)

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
        val proposal = if (local.revision?.deleted == true && stored.proposedDeletions != null) {
            saved?.takeIf { it.parts.isEmpty() && it.fingerprint() in stored.proposedDeletions }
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
        val checkpoint = saved?.takeIf { it.fingerprint() == stored.version }
        return when {
            local.hike == null && local.revision?.deleted != true -> null
            checkpoint != null &&
                (parent != null || undeleted != null || verifiedRestore(checkpoint, remote)) -> {
                val edit = DriveHike.changed(local.id, local.hike, checkpoint, fork())
                // Staging this edit replaces the provisional checkpoint. A peer can
                // have seen the original restore even if this new upload never lands.
                if (edit.version != checkpoint && restoreOrigin == null) {
                    restoreOrigin = checkpoint.restoreOrigin()
                }
                edit
            }
            parent != null && local.hike != null ->
                DriveHike.changed(local.id, local.hike, parent.version, fork())
                    .takeIf { it.version.fingerprint() == stored.version }
            undeleted != null && local.hike != null ->
                undeleted.restore(local.hike, fork()).takeIf { it.version.fingerprint() == stored.version }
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
        val pending = stored.attempt
        if (pending == null || candidate?.hike == null || candidate.version.fingerprint() == pending) {
            return candidate
        }
        val base = ancestor
        val previous = attempted ?: original()?.let { version ->
            version.takeIf { it.fingerprint() == pending }
                ?: base?.let { version.reconstruct(it, stored.sentContent, pending) }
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
        stored.deleted && local.hike != null -> null
        stored.attempt == null || local.revision?.deleted != true -> ancestor ?: attempted
        attempted != null -> attempted
        remote.any { it.hike != null && it.version.fingerprint() != stored.version } -> throw DriveHikeBusy()
        else -> ancestor?.let { base ->
            val proposal = next(base) ?: throw DriveHikeBusy()
            val sent = listOfNotNull(proposal, proposal.asOtherWriter(base))
                .firstOrNull { it.fingerprint() == stored.attemptClock } ?: throw DriveHikeBusy()
            base.copy(clock = sent.clock)
        }
    }

    fun walksDiffer(base: DriveVersion, candidate: DriveHike?) = stored.legacyLive &&
        candidate?.hike != null &&
        base.parts.isNotEmpty() &&
        base.parts[HikePart.WALKS]?.digest != candidate.version.parts[HikePart.WALKS]?.digest

    fun canRepair(base: DriveVersion, current: String, saved: String): Boolean =
        stored.token == current && stored.token == saved && base.fingerprint() == stored.version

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
    }.firstOrNull { stored.retains(deletion.copy(parts = it).contentDigest()) }

    fun verifyLive(remote: Collection<DriveHike>) {
        if (stored.deleted || stored.pending || stored.proposedDeletions != null) return
        if (ancestor != null) return
        // A digest-only receipt from an older build needs the exact file or a
        // validated branch. A newer receipt can also prove a strict successor.
        val clock = stored.agreedClock ?: throw DriveHikeBusy()
        if (remote.none { clock.succeededBy(it.version) }) throw DriveHikeBusy()
    }

    fun matchesContent(hike: ArchivedHike?): Boolean {
        val digest = hike?.driveContentDigest() ?: return false
        // Only a validated file or branch proves the attempt landed. If nothing
        // changed since then, let its successors (including deletions) resolve it
        // instead of publishing the same edit again from the older agreement.
        // Returning to the agreement can itself be a new edit, such as removing
        // the only place added in the interrupted upload.
        return digest == if (stored.attempt != null) attempted?.contentDigest() else stored.content
    }

    /** The content last agreed on, with nothing but values the app has worked out since. */
    fun onlyDerivedSince(hike: ArchivedHike?): Boolean = (stored.live || stored.retained) &&
        stored.attempt == null &&
        hike?.withoutDerivedValues().orEmpty().any(::matchesContent)

    // A copy kept for its photos gets such values when it is opened. It stays deleted elsewhere.
    fun unchanged(local: LocalDriveHike): Boolean = !stored.pending &&
        (!stored.deleted || stored.retained || local.hike == null) &&
        (
            stored.token == local.token ||
                matchesContent(local.hike) ||
                (stored.retained && onlyDerivedSince(local.hike))
            )

    fun observe(record: DriveHike) {
        val version = record.version.copy(branches = emptyList())
        if (stored.sentRevision != null && stored.sentClock?.succeededBy(version) == true) {
            advancedContent = stored.sentContent
        }
        if (confirmedDeletion == null) {
            // Require a single validated retirement, even if our own
            // tombstone was staged but never reached Drive.
            val deletion = version.retiredVersion()
            if (stored.proposedDeletions != null && deletion.fingerprint() in stored.proposedDeletions) {
                confirmedDeletion = deletion
            } else if (!retired && retirementClock?.succeededBy(deletion) == true) {
                retired = true
            }
        }
        when (version.fingerprint()) {
            stored.version -> ancestor = version
            stored.attempt -> {
                attempted = version
                attemptedPlaces = record.placeIdsByDigest()
            }
        }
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

private fun Map<String, Long>.tick(writer: String) = this + (writer to (this[writer] ?: 0L) + 1L)

internal fun DriveHike.matchesDeletion(witness: Set<String>) = hike == null && version.fingerprint() in witness

// Compare the entire hike after validation has removed superseded files. A separate
// concurrent edit, even one containing the same walks, cannot settle a legacy mismatch.
internal fun ArchivedHike.requireSameHead(remote: Collection<DriveHike>) {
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

// An already tracked hike needs a fresh writer. Scope the random revision to this
// replica so its pending receipt can reconstruct the fork without storing a writer ID.
internal fun firstWriter(replica: String, token: String) = "$replica." + "$replica:$token".digest()

internal fun DriveConnection.fingerprint(token: String) = "$token:${account.id}".digest()

internal fun String.digest() = MessageDigest.getInstance("SHA-256").digest(encodeToByteArray()).toHexString()
