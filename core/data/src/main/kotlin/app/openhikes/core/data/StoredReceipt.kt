package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.common.sync.DriveVersion
import app.openhikes.core.common.sync.derivedWriter
import app.openhikes.core.common.sync.succeeds

private const val RECOVERED = "recovered:"
private const val RESTORED = "restored:"
private const val RESTORED_AFTER_RECOVERY = RECOVERED + RESTORED
private const val PUT_BACK = "back:"

private const val LIVE = "live2-"
private const val LEGACY_LIVE = "live-"
private const val RETAINED = "retained-"
private const val DELETED = "deleted"
private const val PENDING = "pending"

// Goes before the ID of each file an unconfirmed deletion was sent as.
private const val SENT_AS = '^'
private const val RECEIPT_FIELDS = 4
private const val MAX_PROPOSALS = 8
private const val MAX_SENDS = 8

private val retainedState = Regex(":$RETAINED[a-f0-9]+:")

// The revision of a receipt that says the hike was there, and that of its latest send.
private val agreementOnHike = Regex("^([^:]+):[^:]+:(?:live|pending)[^&]*(?:&([^#%~]+))?")

/**
 * One line of `hike_revisions.applied_revision`: a [StoredReceipt] or one of these marks, which
 * say where the copy on this phone came from. `REVISION` is a token of `hike_revisions.revision`.
 *
 * ```
 * recovered:REVISION             library recovery inserted the hike as REVISION
 * restored:REVISION              an ordinary import did, and there was no history
 * recovered:restored:REVISION    an ordinary import did, after the hiker deleted the recovered hike
 * back:REVISION,REVISION...      the revisions the receipts knew when the hiker put the hike back
 * ```
 *
 * The line of the latest sync comes first. Receipts before a `recovered:` mark are newer than the
 * recovery, those after it older. `back:` is always last. A line that is neither a mark nor a receipt
 * is carried along, as builds up to 0.1.3 do with `back:`. It means nothing unless it [isDamaged].
 */
internal class ReceiptLine(val text: String) {
    /** The revision of a receipt. */
    val token get() = text.substringBefore(':')
    val receipt = StoredReceipt.parse(text)
    val isRecovered get() = text.startsWith(RECOVERED)
    val isRestored get() = text.startsWith(RESTORED)
    val isRestoredAfterRecovery get() = text.startsWith(RESTORED_AFTER_RECOVERY)
    val isPutBack get() = text.startsWith(PUT_BACK)

    /** Only a receipt has counters, but this one has lost its account. No build writes such a line. */
    val isDamaged get() = ':' !in text.substringBefore('~').substringBefore('%') && ('%' in text || '@' in text)

    /** The revisions of a `back:` line. */
    val revisionsBefore get() = text.removePrefix(PUT_BACK).split(',').toSet()

    fun isRecoveryOf(revision: String) = text == RECOVERED + revision

    /** The same receipt without the content of a copy kept for its photos. */
    fun withoutRetained() = ReceiptLine(text.replace(retainedState, ":$DELETED:"))

    companion object {
        fun read(history: String?): List<ReceiptLine> = history?.lines().orEmpty().map(::ReceiptLine)

        fun write(lines: List<ReceiptLine>): String = lines.joinToString("\n") { it.text }

        /** The revision of the first line, without reading the others. */
        fun latestToken(history: String): String = history.substringBefore(':')

        /** A cheap check that rules out [StoredReceipt.legacyLive] for most hikes. */
        fun mayBeLegacyLive(history: String): Boolean = ":$LEGACY_LIVE" in history

        fun recovered(revision: String) = ReceiptLine(RECOVERED + revision)

        fun restored(revision: String) = ReceiptLine(RESTORED + revision)

        fun restoredAfterRecovery(revision: String) = ReceiptLine(RESTORED_AFTER_RECOVERY + revision)

        /** Null if no receipt says that the hike was there. */
        fun putBack(receipts: List<ReceiptLine>): ReceiptLine? {
            val known = receipts.mapNotNull { agreementOnHike.find(it.text) }.flatMap { it.groupValues.drop(1) }
            if (known.isEmpty()) return null
            return ReceiptLine(PUT_BACK + known.filter { it.isNotEmpty() }.distinct().joinToString(","))
        }
    }
}

/**
 * What one account and this phone last agreed on for a hike, and what the phone has sent since
 * without an answer. Only this file reads or writes the text. Phones in use hold texts of this
 * build, of 0.1.3 and of older ones, so every form here has to keep its meaning.
 *
 * ```
 * TOKEN:OWNER:STATE:EVIDENCE[%COUNTERS][~DELETION,DELETION...]
 * ```
 *
 * `TOKEN` is the revision of the hike that was agreed on or, if `pending`, sent. `OWNER` is a hash of
 * it and the account. `STATE` and `EVIDENCE` are one of these, where `VERSION` is a fingerprint and
 * `CONTENT` a content digest of a [DriveVersion]:
 *
 * ```
 * live2-CONTENT|COUNTERS   VERSION    Both had this hike.
 * live-CONTENT             VERSION    The same by an older build, which could keep walks Drive lacked.
 * deleted                  VERSION    Both had this deletion.
 * retained-CONTENT         VERSION    The same, but the phone keeps its copy for the photos in it.
 * pending                  VERSION[.PARENT]!CONTENT[#ORIGIN]
 *                                     Nothing is agreed. VERSION was sent: a first upload or, with
 *                                     PARENT, a restore over that deletion. ORIGIN is the restore as
 *                                     first sent, if the hiker has edited it since. All evidence is
 *                                     empty if only a deletion was sent.
 * pending|COUNTERS         VERSION    A first upload without an answer, before the attempt below.
 * ```
 *
 * After any state but `pending`, the evidence goes on with the latest send that had no answer:
 * `.ATTEMPT!CONTENT&REVISION#CLOCK`. They are its version, content, revision, and the fingerprint of
 * its clock alone. Older builds left out the last ones or all but the first.
 *
 * - `COUNTERS` are `WRITER=TICK,WRITER=TICK...`, each writer hashed with `OWNER`. Those after `%` belong
 *   to the latest send, those in the state to the agreement.
 * - `DELETION` and `PARENT` are a [SentDeletion]. All those sent since the agreement and the
 *   latest edit are listed.
 * - `ORIGIN` is `VERSION|COUNTERS`, each writer hashed with that `VERSION`.
 *
 * This is one class and not one per state, because the text is lenient and most properties hold in
 * several states. Anything else a field may contain is kept, and never read as more than is here.
 */
internal data class StoredReceipt(
    val token: String,
    val owner: String,
    private val state: String,
    private val evidence: String,
    private val counters: String? = null,
    private val deletions: String? = null
) {
    val text: String
        get() = "$token:$owner:$state:$evidence" +
            counters?.let { "%$it" }.orEmpty() +
            deletions?.let { "~$it" }.orEmpty()

    val legacyLive = state.startsWith(LEGACY_LIVE)
    val live = state.startsWith("live")
    val retained = state.startsWith(RETAINED)
    val deleted = state == DELETED || retained

    /** Nothing is agreed, and nothing but [version] or a deletion was sent. */
    val pending = state == PENDING

    /** The content agreed on. */
    val content = state.substringAfter('-').substringBefore('|')
    val agreedClock = state.substringAfter('|', "").ifEmpty { null }?.let { ReceiptClock(owner, it) }

    private val versions = evidence.substringBefore('!')
    private val second = versions.substringAfter('.', "").ifEmpty { null }
    private val sent = evidence.substringAfter('!', "").substringBefore('#')
    private val proof = evidence.substringAfter('#', "").ifEmpty { null }

    /** The version agreed on, or the one sent if [pending]. */
    val version = versions.substringBefore('.')

    /** The version of the latest send over an agreement. */
    val attempt = second.takeUnless { pending }
    val attemptClock = proof.takeUnless { pending }

    /** The deletion that a [pending] restore undoes, with its files if Drive had none of them. */
    val parent = second?.takeIf { pending }?.let(SentDeletion::parse)
    val retryBase = parent?.proposal
    val restoreOrigin = proof.takeIf { pending }

    val sentContent = sent.substringBefore('&').ifEmpty { null }
    val sentRevision = sent.substringAfter('&', "").ifEmpty { token.takeIf { pending } }
    val sentClock = counters?.ifEmpty { null }?.let { ReceiptClock(owner, it) }

    /** The deletions sent since the agreement, or null. */
    val sentDeletions: List<SentDeletion>? = deletions?.ifEmpty { null }?.split(',')
        ?.map(SentDeletion::parse)?.associateBy { it.published }?.values?.toList()

    // An empty set still blocks reimport. A live join is no parent for a restore, and its
    // unpublished local input is one only once the join has been seen on Drive.
    val proposedDeletions = sentDeletions?.filterNot { it.isLiveJoin }?.map { it.published }?.toSet()

    // Only a published join can confirm a restore. Its local component can
    // prove a replay even if later heads hide the original sibling deletions.
    val joins = sentDeletions.orEmpty().filter { it.isLiveJoin }.map { LiveJoin(owner, it.proposal) }
    val replayDeletions = sentDeletions.orEmpty().flatMap { it.versions }.toSet()

    val deletionFingerprint = version.takeIf { deleted }
    val firstAttempt = version.takeIf { pending && parent == null && sentDeletions == null }
    val hasLiveAttempt = attempt != null || pending
    val needsDeletionCheck = !deleted || attempt != null || sentDeletions != null

    fun retains(content: String) = state == RETAINED + content

    /** The same once a read proved that the [pending] write landed as [version]. */
    fun confirmed(version: DriveVersion) =
        copy(state = version.liveState(owner), evidence = this.version, counters = null)

    /** Null if nothing has to be added. [version] is what is sent, and [local] this phone's part of it. */
    fun withAttempt(version: DriveVersion, local: DriveVersion, revision: String, fileId: String?): StoredReceipt? {
        val digest = version.fingerprint()
        return when {
            local.parts.isEmpty() -> withDeletion(version, local, fileId)
            digest == this.version || digest == attempt -> null
            else -> {
                // A provisional first checkpoint can advance before the first
                // reply arrives. Keep its identity and clock as the replay base,
                // separately from the latest edit that a deletion must retire.
                val base = if (pending) "$PENDING|${counters.orEmpty()}" else state
                val clock = DriveVersion(version.clock, emptyMap()).fingerprint()
                val attempted = "$digest!${version.contentDigest()}&$revision#$clock"
                StoredReceipt(token, owner, base, "${this.version}.$attempted", version.encodedClock(owner))
            }
        }
    }

    // The next join may never reach Drive. Do not lose an earlier
    // deletion a peer could already have restored.
    private fun withDeletion(version: DriveVersion, local: DriveVersion, fileId: String?): StoredReceipt {
        val digest = version.fingerprint()
        val sent = sentDeletions.orEmpty().associateBy { it.published }.toMutableMap()
        val earlier = sent[digest]
        val sends = earlier?.sends.orEmpty()
        // After too many failed sends, give up telling whether any of them arrived.
        val files = if (sends.size < MAX_SENDS) sends + fileId.orEmpty() else listOf("")
        sent[digest] = SentDeletion(earlier?.proposal ?: LiveJoin.proposal(version, local, owner), files)
        if (sent.size > MAX_PROPOSALS) throw DriveHikeBusy()
        return copy(deletions = sent.values.joinToString(",") { it.text })
    }

    companion object {
        /** Null if [line] is no receipt. Every other part of it is kept as it is. */
        fun parse(line: String): StoredReceipt? {
            val agreement = line.substringBefore('~')
            val fields = agreement.substringBefore('%').split(':')
            if (fields.size != RECEIPT_FIELDS) return null
            return StoredReceipt(
                token = fields[0],
                owner = fields[1],
                state = fields[2],
                evidence = fields[3],
                counters = agreement.after('%'),
                deletions = line.after('~')
            )
        }

        private fun String.after(separator: Char) = if (separator in this) substringAfter(separator) else null

        /** [retained] is the content of a deleted hike that stays on this phone for its photos. */
        fun agreed(token: String, owner: String, record: DriveHike, retained: String? = null): StoredReceipt {
            val state = when {
                retained != null -> RETAINED + retained
                record.hike == null -> DELETED
                else -> record.version.liveState(owner)
            }
            return StoredReceipt(token, owner, state, record.version.fingerprint())
        }

        fun sent(
            token: String,
            owner: String,
            version: DriveVersion,
            parent: SentDeletion? = null,
            origin: String? = null
        ): StoredReceipt {
            val evidence = version.fingerprint() +
                parent?.let { ".${it.text}" }.orEmpty() +
                "!${version.contentDigest()}" +
                origin?.let { "#$it" }.orEmpty()
            return StoredReceipt(token, owner, PENDING, evidence, version.encodedClock(owner))
        }

        fun sentDeletion(
            token: String,
            owner: String,
            version: DriveVersion,
            local: DriveVersion,
            fileId: String?
        ): StoredReceipt = StoredReceipt(token, owner, PENDING, "").withDeletion(version, local, fileId)
    }
}

/**
 * A deletion, and each file it was sent as: `PUBLISHED[+LOCAL[@TICKS]][^FILE]...`.
 *
 * `PUBLISHED` is the fingerprint of what was sent, and `LOCAL` that of this phone's own deletion if the
 * two differ. `TICKS` follow if the join of both is a live hike, see [LiveJoin]. `FILE` is empty for a send
 * whose ID is not known. Builds up to 0.1.3 kept none, and there is no `^` at all.
 */
internal data class SentDeletion(val proposal: String, val files: List<String> = emptyList()) {
    val published = proposal.substringBefore('+')
    val isLiveJoin = '@' in proposal
    val versions get() = proposal.substringBefore('@').split('+')
    val text get() = proposal + files.joinToString("") { "$SENT_AS$it" }

    /** [files], with an empty ID for a send by a build that kept none. */
    val sends get() = files.ifEmpty { listOf("") }

    companion object {
        fun parse(text: String): SentDeletion = text.split(SENT_AS).let { SentDeletion(it.first(), it.drop(1)) }
    }
}

/**
 * A deletion that met an edit it had not seen was sent as a live join of the two. Its `TICKS` are both
 * clocks, `WRITER=PUBLISHED[/LOCAL];...`. Only the exact join or a strict successor in a single
 * validated file can settle it without replay.
 */
internal class LiveJoin(owner: String, proposal: String) {
    private val digest = proposal.substringBefore('+')
    private val local = proposal.substringAfter('+').substringBefore('@')
    private val ticks = proposal.substringAfter('@').split(';')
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

/** `COUNTERS`, which are read only when a version has to be compared with them. */
internal class ReceiptClock(private val owner: String, encoded: String) {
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

// Keep the bounded vector comparable without copying writer identifiers to portable storage.
private fun DriveVersion.receiptClock(owner: String) = clock.mapKeys { (writer, _) -> "$owner:$writer".digest() }

private fun DriveVersion.encodedClock(owner: String) =
    receiptClock(owner).entries.joinToString(",") { (writer, tick) -> "$writer=$tick" }

private fun DriveVersion.liveState(owner: String) = "$LIVE${contentDigest()}|${encodedClock(owner)}"

/** The `ORIGIN` of a restore first sent as this version. */
internal fun DriveVersion.restoreOrigin(): String = fingerprint().let { "$it|${encodedClock(it)}" }

// The original restore fingerprint scopes its hashed counters across edits,
// each of which can change the token and therefore the account fingerprint.
internal fun Collection<DriveHike>.coversOrigin(origin: String): Boolean {
    val digest = origin.substringBefore('|')
    val clock = ReceiptClock(digest, origin.substringAfter('|'))
    return any { it.version.fingerprint() == digest } || any { clock.succeededBy(it.version) }
}
