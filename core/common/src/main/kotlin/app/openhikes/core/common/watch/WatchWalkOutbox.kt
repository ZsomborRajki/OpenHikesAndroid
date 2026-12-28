package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryCount
import app.openhikes.core.model.WatchWalkTransfer
import java.io.IOException

/** A stopped walk the watch keeps until the phone has stored it. */
data class WaitingWalk(
    val walkId: String,
    val startedAtEpochMillis: Long,
    val byteCount: Long? = null,
    val entryKey: String = "$startedAtEpochMillis-$walkId"
) {
    /** Listing hint only. Check the actual payload before marking a walk as damaged. */
    val invalidSize: Boolean
        get() = byteCount != null && byteCount !in 1L..WatchWalkTransfer.MAX_WALK_BYTES.toLong()
}

/** The local entry and its contents. Two files may have both the same walk id and identical bytes. */
data class WatchWalkVersion(val entryKey: String, val digest: String)

/** Whether this exact file is still refused, including refusals the sender could not persist. */
fun interface WatchWalkRefusals {
    fun holds(version: WatchWalkVersion, marker: WatchWalkRejection?): Boolean

    companion object {
        val OnDisk = WatchWalkRefusals { version, marker -> marker?.digest == version.digest }
    }
}

/** The full file's digest, with its bytes only when small enough to transfer. */
class WatchWalkPayload(entryKey: String, val digest: String, val bytes: ByteArray?) {
    val version = WatchWalkVersion(entryKey, digest)

    constructor(entryKey: String, bytes: ByteArray) : this(
        entryKey,
        WatchWalkCodec.digest(bytes),
        bytes.takeIf { it.size <= WatchWalkTransfer.MAX_WALK_BYTES }
    )
}

/**
 * The stopped walks this watch keeps for its phone, each written whole before anything tries to
 * send it, and deleted only once the phone says it stored it or the hiker confirms a discard.
 * A marker's entryKey names the exact local file, defaulting to the current selection.
 * Blocking, and failing with [IOException], like the watch's recording journal.
 */
interface WatchWalkOutbox {
    /**
     * One entry per id, oldest first. Prefer a version free of [refusals] for transfer. Use
     * the same check for [readForTransfer] and [removeIfUnchanged], never for Save or recovery.
     */
    fun waiting(refusals: WatchWalkRefusals = WatchWalkRefusals.OnDisk): List<WaitingWalk>

    /**
     * The bytes to decode for recovery, empty for an oversized file, null when missing.
     * For transfer or version checks use [readForTransfer] so even an oversized file has its own digest.
     */
    fun read(walkId: String): ByteArray?

    /** Reads one version, bounding memory even when a damaged file exceeds the transfer limit. */
    fun readForTransfer(walkId: String, refusals: WatchWalkRefusals = WatchWalkRefusals.OnDisk): WatchWalkPayload?

    /**
     * Keeps [walk], whole or not at all, and returns the walk id it is waiting under.
     *
     * When an entry already waits under [walk]'s id:
     * - If it decodes as a valid walk covering [walk], its bytes stay untouched (idempotent retry).
     * - If its bytes are unreadable or [walk] covers it, it is replaced atomically with [walk].
     * - If it decodes as a valid walk with another id, that walk is preserved under its own id
     *   before [walk] takes its slot.
     * - If it decodes as a valid divergent walk under the same id, it stays untouched and [walk]
     *   is kept under a deterministic derived id so neither version is lost.
     */
    fun put(walk: WatchWalk): String

    /** Deletes the walk and what is remembered of it: its rejection and its count of attempts. */
    fun remove(walkId: String)

    /**
     * Removes only the named file with the same bytes as [version]. Check and deletion are one step
     * against [put], so the phone’s answer never deletes a replacement.
     * Answers whether it was removed.
     */
    fun removeIfUnchanged(
        walkId: String,
        version: WatchWalkVersion,
        refusals: WatchWalkRefusals = WatchWalkRefusals.OnDisk
    ): Boolean

    /** What the watch remembers of rejecting [walkId], or `null`. */
    fun rejection(walkId: String, entryKey: String? = null): WatchWalkRejection?

    /** Remembers, across restarts, the rejection of [walkId]. */
    fun markRejected(walkId: String, rejection: WatchWalkRejection, entryKey: String? = null)

    /** Forgets matching rejections, including versions hidden behind another walk of the same id. */
    fun clearRejections(which: (WatchWalkRejection) -> Boolean)

    /**
     * The background attempts spent on [walkId] ([app.openhikes.core.model.WatchWalkBackgroundRetry]),
     * or `null` when none were written down.
     */
    fun retryCount(walkId: String, entryKey: String? = null): WatchWalkRetryCount?

    /** Writes down, whole or not at all and across restarts, the attempts spent on [walkId]. */
    fun markRetryCount(walkId: String, count: WatchWalkRetryCount, entryKey: String? = null)
}

/**
 * The id of a valid queued walk in this outbox that already covers [walk], replayed from its journal
 * ([WatchWalk.coversJournal]), or `null` when none does. Checks [walk]'s own id and any derived id
 * written for a divergent copy of [walk]. [allowingReplayGaps] when that journal lost records.
 *
 * Propagates [IOException] from listing or reading the outbox: a temporary storage error is not
 * proof that no covering walk is queued.
 */
fun WatchWalkOutbox.coveringWalkId(walk: WatchWalk, allowingReplayGaps: Boolean = false): String? = waiting()
    .asSequence()
    .map { it.walkId }
    .filter { WatchWalk.isSameOrDerivedId(it, walk.id) }
    .firstOrNull { candidateId ->
        val queued = read(candidateId)?.let(WatchWalkCodec::decode)
        queued != null &&
            queued.id == candidateId &&
            queued.coversJournal(walk, allowingReplayGaps)
    }

/**
 * Stores [walk] using [readExisting] and [writeWalk] according to [WatchWalkOutbox.put]'s
 * conflict rules, returning the walk id it is waiting under. When another entry occupies the
 * destination, [canReplace] refuses the overwrite and the same divergent-copy rules apply.
 */
fun putWatchWalk(
    walk: WatchWalk,
    readExisting: (walkId: String) -> ByteArray?,
    canReplace: (WatchWalk) -> Boolean = { true },
    writeWalk: (walk: WatchWalk, replacing: Boolean) -> Unit
): String {
    fun store(candidate: WatchWalk, visited: Set<String>): String {
        val existingBytes = readExisting(candidate.id)
        if (existingBytes == null) {
            writeWalk(candidate, false)
            return candidate.id
        }
        val existing = WatchWalkCodec.decode(existingBytes)
        return when {
            existing?.id == candidate.id && existing.covers(candidate) -> candidate.id
            !canReplace(candidate) -> storeDivergent(candidate, visited + candidate.id, ::store)
            existing == null -> {
                writeWalk(candidate, true)
                candidate.id
            }
            existing.id != candidate.id -> {
                if (existing.id in visited) {
                    storeDivergent(existing, visited + candidate.id, ::store)
                } else {
                    store(existing, visited + candidate.id)
                }
                writeWalk(candidate, true)
                candidate.id
            }
            candidate.covers(existing) -> {
                writeWalk(candidate, true)
                candidate.id
            }
            else -> storeDivergent(candidate, visited + candidate.id, ::store)
        }
    }

    return store(walk, emptySet())
}

private fun storeDivergent(
    candidate: WatchWalk,
    visited: Set<String>,
    store: (WatchWalk, Set<String>) -> String
): String {
    var attempt = 0
    while (true) {
        val altId = WatchWalkCodec.alternateId(candidate.id, candidate, attempt)
        if (altId !in visited) {
            val altWalk = candidate.copy(id = altId)
            val storedId = store(altWalk, visited + altId)
            if (storedId == altId) return altId
            // If altId itself collided with a different walk, store() already placed altWalk under
            // a further derived id and returned it.
            return storedId
        }
        attempt += 1
    }
}
