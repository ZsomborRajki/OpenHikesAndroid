package app.openhikes.watch

import android.content.Context
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.HikeTitleWords
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.common.watch.isNearbyWatch
import app.openhikes.core.common.watch.sendToNearbyPeers
import app.openhikes.core.data.AndroidHikeTitleWords
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkOffer
import app.openhikes.watch.WatchWalkInbox.PendingStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Base64
import java.util.HexFormat
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The phone's half of a hike recorded on the watch alone: receives the walk in chunks
 * ([app.openhikes.core.model.WatchWalkTransfer]) and keeps it as an ordinary hike in My Hikes.
 *
 * Play services wakes OpenHikes for the walk's messages even when it is not running (the manifest
 * declares the listener for [WatchLinkPaths.WALK_OFFER] and [WatchLinkPaths.WALK_CHUNK]), and hands
 * them here. One message is handled at a time, so two sends of one walk racing each other
 * take turns, and the hike is stored under an id derived from the watch's walk id and the digest
 * of the bytes it sent ([hikeIdOf]), inside the transaction that checks it is not there yet.
 * However often one walk arrives, it is one hike.
 *
 * ## One version, one answer
 *
 * The answer that lets the watch delete its copy ([WatchWalkAnswer.Stored]) is sent only for the
 * version the phone has: the walk's id *and* its digest, once that hike is in the library, or was
 * and the hiker deleted it ([WatchWalkInbox.hasStored]). The watch never sends a walk its recorder
 * may still carry on ([app.openhikes.core.model.WatchQueueHold]), so one id has one version; should
 * a walk arrive again under its id with other bytes anyway, it is not that version: it is kept as a
 * hike of its own, so whatever it holds beyond the first is never answered *stored* and lost.
 * Either order ends with both, and nothing lost.
 *
 * ## Every crash point
 *
 * A save notes its intent first ([WatchWalkInbox.beginStoring]), writes the hike and a receipt
 * in one library transaction, then syncs the inbox note ([WatchWalkInbox.markStored]) before
 * answering. A retry or the next launch ([start]) can finish that note even after the hiker
 * deletes the hike. A transaction that never committed leaves no receipt, so the watch can
 * still send the hike. While the note cannot be written the watch keeps its copy.
 *
 * On a launch
 * whose library could not be opened ([LibraryStorage]) nothing is stored, and the watch is told to
 * keep the walk and try later ([WatchWalkAnswer.Unavailable]). A walk that will never be a hike
 * here (one that does not read, or is too short) is [WatchWalkAnswer.Rejected], naming this app's
 * version: the watch keeps it and offers it again only once this app or the watch's changed, or the
 * hiker asks it to.
 *
 * Arriving changes no recording on the phone, asks for no Play rating, and files nothing with
 * Health Connect, which holds only hikes recorded on this device. A message from a node that is not
 * nearby is not answered, as with the link's other messages.
 */
@Singleton
class WatchWalkReceiver(
    private val link: WearableMessageLink,
    private val hikeRepository: HikeRepository,
    private val libraryStorage: LibraryStorage,
    private val inbox: WatchWalkInbox,
    private val titleWords: HikeTitleWords,
    private val appVersion: Long,
    private val ioDispatcher: CoroutineDispatcher,
    private val applicationScope: CoroutineScope
) : WearableLinkReceiver {
    @Inject
    constructor(
        link: WearableMessageLink,
        hikeRepository: HikeRepository,
        libraryStorage: LibraryStorage,
        inbox: WatchWalkInbox,
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @ApplicationScope applicationScope: CoroutineScope
    ) : this(
        link,
        hikeRepository,
        libraryStorage,
        inbox,
        AndroidHikeTitleWords(context),
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode,
        ioDispatcher,
        applicationScope
    )

    private val lock = Mutex()

    override fun receive(message: WearableMessage) {
        if (message.path == WatchLinkPaths.WALK_OFFER || message.path == WatchLinkPaths.WALK_CHUNK) {
            applicationScope.launch { handle(message) }
        }
    }

    override fun peerReachabilityChanged(capability: String, isNearbyReachable: Boolean) = Unit

    /**
     * Settles the saves a process that died left begun, then asks every nearby watch to offer the
     * walks it keeps for this phone, as the app starts: a watch whose own app is asleep is woken by
     * the ask. Neither on a launch that could not store them: its library is a stand-in, and an
     * intent settled against it would be taken for a hike never written.
     */
    fun start() {
        applicationScope.launch {
            if (!libraryStorage.isDurable()) return@launch
            lock.withLock {
                withContext(ioDispatcher) {
                    inbox.pruneStaging()
                    inbox.pendingStores()
                }.forEach { pending -> settle(pending) }
            }
            // Names this app's version: a walk an earlier version rejected is offered again.
            val request = WatchWalkTransferCodec.encodeWalkRequest(appVersion)
            link.sendToNearbyPeers(WatchLinkPaths.WATCH_CAPABILITY, WatchLinkPaths.WALK_REQUEST, request)
        }
    }

    /**
     * Finishes the note for a committed import and drops the intent for an uncommitted one.
     * Returns `false` when the library could not be asked or the note could not be written.
     */
    private suspend fun settle(pending: PendingStore): Boolean = when (wasStored(HikeId(pending.hikeId))) {
        true -> withContext(ioDispatcher) { inbox.markStored(pending.walkId, pending.digest) }
        false -> {
            withContext(ioDispatcher) { inbox.forgetStoring(pending.walkId, pending.digest) }
            true
        }
        null -> false
    }

    private suspend fun wasStored(hikeId: HikeId): Boolean? =
        runCatching { hikeRepository.hasStoredWatchWalk(hikeId) }.getOrNull()

    /** Answers one offer or chunk; one at a time. */
    suspend fun handle(message: WearableMessage) {
        lock.withLock {
            if (!link.isNearbyWatch(message.sourceNodeId)) return
            val answer = when (message.path) {
                WatchLinkPaths.WALK_OFFER -> WatchWalkTransferCodec.decodeOffer(message.payload)?.let { answer(it) }
                WatchLinkPaths.WALK_CHUNK -> WatchWalkTransferCodec.decodeChunk(message.payload)?.let { answer(it) }
                else -> null
            } ?: return
            if (link.isNearbyWatch(message.sourceNodeId)) {
                link.send(message.sourceNodeId, WatchLinkPaths.WALK_ANSWER, WatchWalkTransferCodec.encodeAnswer(answer))
            }
        }
    }

    private suspend fun answer(offer: WatchWalkOffer): WatchWalkAnswer = settled(offer) ?: run {
        val staged = withContext(ioDispatcher) { inbox.stagedChunks(offer) }
        if (staged == offer.chunkCount) store(offer) else WatchWalkAnswer.Next(offer.walkId, offer.digest, staged)
    }

    private suspend fun answer(chunk: WatchWalkChunk): WatchWalkAnswer = settled(chunk.offer) ?: run {
        val offer = chunk.offer
        val staged = withContext(ioDispatcher) { inbox.stagedChunks(offer) }
        // A chunk sent twice, or ahead of one that was lost, is not kept: the answer asks for the
        // one that is missing.
        val isNext = chunk.index == staged
        val appended = isNext && withContext(ioDispatcher) { inbox.append(chunk) }
        val have = if (appended) staged + 1 else staged
        when {
            have == offer.chunkCount -> store(offer)
            isNext && !appended -> WatchWalkAnswer.Unavailable(offer.walkId, offer.digest)
            else -> WatchWalkAnswer.Next(offer.walkId, offer.digest, have)
        }
    }

    /**
     * The answer that needs no chunk: the library cannot store now, or it already has this version
     * of the walk (noted, or committed and the note is written now).
     */
    private suspend fun settled(offer: WatchWalkOffer): WatchWalkAnswer? {
        val stored = WatchWalkAnswer.Stored(offer.walkId, offer.digest)
        val unavailable = WatchWalkAnswer.Unavailable(offer.walkId, offer.digest)
        return when {
            !libraryStorage.isDurable() -> unavailable
            withContext(ioDispatcher) { inbox.hasStored(offer.walkId, offer.digest) } -> {
                withContext(ioDispatcher) { inbox.discard(offer) }
                stored
            }
            else -> when (wasStored(offer)) {
                true -> if (withContext(ioDispatcher) { inbox.markStored(offer.walkId, offer.digest) }) {
                    stored
                } else {
                    unavailable
                }
                false -> null
                null -> unavailable
            }
        }
    }

    /**
     * A v12 import still waiting for its note can be retried before startup settles it.
     * Use the full digest from an intent or from the note that replaces it. Otherwise we have only
     * the old id, so preserve v12 deduplication for those hikes. Two legacy versions whose
     * first 16 digest characters match are then indistinguishable.
     */
    private suspend fun wasStored(offer: WatchWalkOffer): Boolean? {
        val current = wasStored(hikeIdOf(offer))
        if (current != false) return current
        val prefix = offer.digest.take(LEGACY_DIGEST_CHARACTERS)
        val legacy = "${offer.walkId}-$prefix"
        return when (val migrated = wasStored(HikeId(legacy))) {
            true -> withContext(ioDispatcher) {
                val intents = inbox.pendingStores().filter { it.hikeId == legacy }
                if (intents.isNotEmpty()) {
                    PendingStore(offer.walkId, offer.digest, legacy) in intents
                } else {
                    // The exact note was checked first. Any note with this prefix is another version.
                    inbox.hasStoredWithPrefix(offer.walkId, prefix)?.not()
                }
            }
            else -> migrated
        }
    }

    /** Reads the whole walk once every chunk is in, and keeps it as a hike. */
    private suspend fun store(offer: WatchWalkOffer): WatchWalkAnswer {
        val bytes = withContext(ioDispatcher) { inbox.read(offer) }
        return when {
            bytes == null -> WatchWalkAnswer.Unavailable(offer.walkId, offer.digest)
            WatchWalkCodec.digest(bytes) != offer.digest -> {
                // Damaged on the way or on disk: start the walk over rather than keep a wrong one.
                withContext(ioDispatcher) { inbox.discard(offer) }
                WatchWalkAnswer.Next(offer.walkId, offer.digest, 0)
            }
            else -> keep(offer, bytes)
        }
    }

    private suspend fun keep(offer: WatchWalkOffer, bytes: ByteArray): WatchWalkAnswer {
        val walk = WatchWalkCodec.decode(bytes)?.takeIf { it.id == offer.walkId }
        val prepared = walk?.let {
            RecordingPreparation.prepare(points = it.points, startedAtEpochMillis = it.startedAtEpochMillis)
        } as? RecordingPreparationResult.Success
        return if (walk == null || prepared == null) {
            withContext(ioDispatcher) { inbox.discard(offer) }
            WatchWalkAnswer.Rejected(offer.walkId, offer.digest, appVersion)
        } else {
            saveHike(offer, walk, prepared.prepared)
        }
    }

    /**
     * Saves [walk] as the hike of this version of it, behind an intent written first, and notes the
     * version stored: [WatchWalkAnswer.Stored] only once the note is written.
     */
    private suspend fun saveHike(offer: WatchWalkOffer, walk: WatchWalk, prepared: PreparedRecording): WatchWalkAnswer {
        val hikeId = hikeIdOf(offer)
        val begun = withContext(ioDispatcher) { inbox.beginStoring(offer.walkId, offer.digest, hikeId.value) }
        val noted = begun &&
            run {
                val saved = hikeRepository.saveWatchWalk(
                    hikeId = hikeId,
                    title = HikeTitle.watchRecording(walk.trailName, walk.startedAtEpochMillis, titleWords),
                    startedAtEpochMillis = walk.startedAtEpochMillis,
                    endedAtEpochMillis = walk.endedAtEpochMillis,
                    prepared = prepared
                )
                // Updating local state can fail after the library transaction committed.
                // Settle against the same receipt a restart would see.
                if (saved.isSuccess) {
                    withContext(ioDispatcher) { inbox.markStored(offer.walkId, offer.digest) }
                } else {
                    settle(PendingStore(offer.walkId, offer.digest, hikeId.value)) &&
                        withContext(ioDispatcher) { inbox.hasStored(offer.walkId, offer.digest) }
                }
            }
        return if (noted) {
            WatchWalkAnswer.Stored(offer.walkId, offer.digest)
        } else {
            WatchWalkAnswer.Unavailable(offer.walkId, offer.digest)
        }
    }

    companion object {
        private const val LEGACY_DIGEST_CHARACTERS = 16
        private const val MAX_HIKE_ID_LENGTH = 100

        /**
         * FileKeptTileStore allows 200 hex characters for an id, or 100 ASCII bytes. A UUID or
         * derived id fits beside a URL-safe encoding of the full digest. The final w distinguishes
         * these from legacy ids ending in hex. For unusually long walk ids, fingerprint the pair
         * as a whole. That form has no hyphen and cannot be a literal pair.
         */
        fun hikeIdOf(offer: WatchWalkOffer): HikeId {
            val digest = Base64.getUrlEncoder().withoutPadding().encodeToString(HexFormat.of().parseHex(offer.digest))
            val pair = "${offer.walkId}-${digest}w"
            return if (pair.length <= MAX_HIKE_ID_LENGTH) {
                HikeId(pair)
            } else {
                HikeId(WatchWalkCodec.digest(pair.encodeToByteArray()))
            }
        }
    }
}
