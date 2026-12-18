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
import app.openhikes.core.data.AndroidHikeTitleWords
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkOffer
import dagger.hilt.android.qualifiers.ApplicationContext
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
 * declares the listener for [WatchLinkPaths.WALK_OFFER] and [WatchLinkPaths.WALK_CHUNK] alone), and
 * hands them here. One message is handled at a time, so two sends of one walk racing each other
 * take turns, and the hike is stored under the id the watch gave the walk, inside the transaction
 * that checks it is not there yet. However often a walk arrives, it is one hike.
 *
 * The answer that lets the watch delete its copy ([WatchWalkAnswer.Stored]) is sent only once the
 * hike is in the library, or was and the hiker deleted it ([WatchWalkInbox.hasStored]). On a launch
 * whose library could not be opened ([LibraryStorage]) nothing is stored, and the watch is told to
 * keep the walk and try later ([WatchWalkAnswer.Unavailable]). A walk that will never be a hike
 * here (one that does not read, or is too short) is [WatchWalkAnswer.Rejected]: the watch keeps it.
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
     * Asks every nearby watch to offer the walks it keeps for this phone, as the app starts: a watch
     * whose own app is asleep is woken by the ask. Not on a launch that could not store them.
     */
    fun start() {
        applicationScope.launch {
            if (!libraryStorage.isDurable()) return@launch
            val request = WatchWalkTransferCodec.encodeWalkRequest()
            link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY).forEach { watch ->
                link.send(watch, WatchLinkPaths.WALK_REQUEST, request)
            }
        }
    }

    /** Answers one offer or chunk; one at a time. */
    suspend fun handle(message: WearableMessage) {
        lock.withLock {
            if (!isNearby(message.sourceNodeId)) return
            val answer = when (message.path) {
                WatchLinkPaths.WALK_OFFER -> WatchWalkTransferCodec.decodeOffer(message.payload)?.let { answer(it) }
                WatchLinkPaths.WALK_CHUNK -> WatchWalkTransferCodec.decodeChunk(message.payload)?.let { answer(it) }
                else -> null
            } ?: return
            if (isNearby(message.sourceNodeId)) {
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

    /** The answer that needs no chunk: the library cannot store now, or it already has the walk. */
    private suspend fun settled(offer: WatchWalkOffer): WatchWalkAnswer? = when {
        !libraryStorage.isDurable() -> WatchWalkAnswer.Unavailable(offer.walkId, offer.digest)
        withContext(ioDispatcher) { inbox.hasStored(offer.walkId) } ->
            WatchWalkAnswer.Stored(offer.walkId, offer.digest)
        else -> null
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
        if (walk == null || prepared == null) {
            withContext(ioDispatcher) { inbox.discard(offer) }
            return WatchWalkAnswer.Rejected(offer.walkId, offer.digest)
        }
        val saved = hikeRepository.saveWatchWalk(
            hikeId = HikeId(walk.id),
            title = HikeTitle.watchRecording(walk.trailName, walk.startedAtEpochMillis, titleWords),
            startedAtEpochMillis = walk.startedAtEpochMillis,
            endedAtEpochMillis = walk.endedAtEpochMillis,
            prepared = prepared.prepared
        )
        return if (saved.isSuccess) {
            withContext(ioDispatcher) {
                // Without the note, a walk sent again after the hiker deleted its hike would come
                // back: the hike is kept either way, so the answer is the same.
                inbox.markStored(offer.walkId)
                inbox.discard(offer)
            }
            WatchWalkAnswer.Stored(offer.walkId, offer.digest)
        } else {
            WatchWalkAnswer.Unavailable(offer.walkId, offer.digest)
        }
    }

    private suspend fun isNearby(nodeId: String): Boolean = nodeId in link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)
}
