package app.openhikes.core.model

/**
 * How a stopped [WatchWalk] crosses from the watch to the phone, over a link whose messages are
 * capped at about 100 KB, carry no retry, and may be lost or delivered twice.
 *
 * The watch keeps the walk's encoded bytes on disk, fixed from the moment it was saved, and names
 * them by the walk's id and the bytes' SHA-256 [digest]. It sends a [WatchWalkOffer], and the phone
 * answers with the [WatchWalkAnswer.Next] chunk it lacks: zero for a walk it has never seen, more
 * for one it was partway through receiving, so an interrupted transfer resumes where it stopped.
 * Each [WatchWalkChunk] is answered with the next one wanted. Once the phone holds every byte it
 * checks the digest (a mismatch starts the walk over), reads the walk, and stores it; only then
 * does it answer [WatchWalkAnswer.Stored], and only that answer lets the watch delete its copy.
 *
 * The phone never shows a walk it holds only part of, and keeps the hike under an id made of the
 * walk's id and digest, so a walk sent again after a lost answer, delivered twice, or sent while an
 * earlier send of it is still arriving ends as one hike.
 */
data class WatchWalkOffer(val walkId: String, val digest: String, val byteCount: Int, val chunkCount: Int) {
    val isConsistent: Boolean
        get() = WatchWalk.isValidId(walkId) &&
            WatchWalkTransfer.isValidDigest(digest) &&
            byteCount in 1..WatchWalkTransfer.MAX_WALK_BYTES &&
            chunkCount == WatchWalkTransfer.chunkCount(byteCount)
}

/**
 * Chunk [index] of the walk [walkId], whose [byteCount] bytes hash to [digest]. Each chunk names
 * the whole it belongs to, so the phone needs nothing but the chunk to place it.
 */
class WatchWalkChunk(val walkId: String, val digest: String, val byteCount: Int, val index: Int, val bytes: ByteArray) {
    val offer: WatchWalkOffer
        get() = WatchWalkOffer(walkId, digest, byteCount, WatchWalkTransfer.chunkCount(byteCount))

    /** Whether [bytes] are as long as chunk [index] of [byteCount] bytes must be. */
    val isConsistent: Boolean
        get() = offer.isConsistent &&
            index in 0 until offer.chunkCount &&
            bytes.size == WatchWalkTransfer.chunkSize(byteCount, index)
}

/** The phone's answer to an offer or a chunk of the walk [walkId] whose bytes hash to [digest]. */
sealed interface WatchWalkAnswer {
    val walkId: String
    val digest: String

    /** Send chunk [index] next. */
    data class Next(override val walkId: String, override val digest: String, val index: Int) : WatchWalkAnswer

    /** The walk is in the phone's library (or was, and the hiker deleted it): the watch may let it go. */
    data class Stored(override val walkId: String, override val digest: String) : WatchWalkAnswer

    /**
     * The phone could not store the walk now (its library could not be opened this launch, or a
     * save failed). The watch keeps it and tries again later.
     */
    data class Unavailable(override val walkId: String, override val digest: String) : WatchWalkAnswer

    /**
     * The phone read the whole walk and will not store it: it is not a walk the phone's app, at
     * [phoneVersion], can make a hike of. The watch keeps it, says so, and does not offer that
     * version of it again until something changed: the phone asks for walks from another version
     * of its app, the watch's app is updated, or the hiker asks to try again. The hiker can also
     * discard it.
     */
    data class Rejected(override val walkId: String, override val digest: String, val phoneVersion: Long = 0L) :
        WatchWalkAnswer
}

/**
 * The phone rejected the version [digest] of a walk ([WatchWalkAnswer.Rejected]) while its app was at
 * [phoneVersion] and the watch's at [watchVersion]: what the watch remembers, so it does not send
 * the same bytes to the same apps again. A null [phoneVersion] means the watch itself could
 * not make a valid offer for these bytes, so a change of phone version cannot help.
 */
data class WatchWalkRejection(val digest: String, val phoneVersion: Long?, val watchVersion: Long) {
    /** Whether the rejection still stands for [digest], with the watch's app at [watchVersion]. */
    fun holds(digest: String, watchVersion: Long): Boolean = digest == this.digest && watchVersion == this.watchVersion
}

object WatchWalkTransfer {
    /**
     * Raw bytes per chunk: Base64 makes them 64 KB, which with the message's envelope stays under
     * the link's 96 KB message budget and the Data Layer's 100 KB cap.
     */
    const val CHUNK_BYTES = 48 * 1024

    /** The largest encoded walk either side handles: ten times a long day's walk. */
    const val MAX_WALK_BYTES = 16 * 1024 * 1024

    private const val DIGEST_HEX_LENGTH = 64

    fun chunkCount(byteCount: Int): Int = (byteCount + CHUNK_BYTES - 1) / CHUNK_BYTES

    /** The length of chunk [index] of [byteCount] bytes: whole chunks, then what is left. */
    fun chunkSize(byteCount: Int, index: Int): Int = minOf(CHUNK_BYTES, byteCount - index * CHUNK_BYTES)

    fun isValidDigest(digest: String): Boolean =
        digest.length == DIGEST_HEX_LENGTH && digest.all { it in '0'..'9' || it in 'a'..'f' }
}

/**
 * When the watch next offers its waiting walks after a round that left some unsent: a minute after
 * the first failure, doubling to half an hour, the cadence the watch on iOS uses, for as long as the
 * watch app's process lives ([WatchWalkBackgroundRetry] outlives it). A phone that comes back in
 * reach, or asks, starts a round at once.
 */
object WatchWalkRetryPolicy {
    const val FIRST_DELAY_MILLIS = 60_000L
    const val MAX_DELAY_MILLIS = 30 * 60_000L

    fun delayMillis(failedRounds: Int): Long {
        var delay = FIRST_DELAY_MILLIS
        repeat((failedRounds - 1).coerceAtLeast(0)) {
            delay = (delay * 2).coerceAtMost(MAX_DELAY_MILLIS)
        }
        return delay
    }
}
