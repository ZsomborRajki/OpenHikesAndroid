package app.openhikes.core.network

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkDenialReason
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileSource
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Why a square could not be read. */
internal enum class SquareOutage {
    OFFLINE,

    /** Data Saver is on and the network is metered, so nothing was sent. */
    DATA_SAVER,

    /** The server asked to be left alone for a while. */
    RATE_LIMITED,
    UNAVAILABLE
}

/**
 * What a square the network policy holds back is told as. Battery Saver, heat, and a metered network
 * alone hold back prefetching only, and neither [SquareOutage.OFFLINE] nor [SquareOutage.DATA_SAVER]
 * would be true of them to a reader who joins such a prefetch.
 */
internal fun TileNetworkDenialReason.toSquareOutage(): SquareOutage = when (this) {
    TileNetworkDenialReason.OFFLINE -> SquareOutage.OFFLINE
    TileNetworkDenialReason.LOW_DATA_MODE -> SquareOutage.DATA_SAVER
    TileNetworkDenialReason.LOW_POWER_MODE,
    TileNetworkDenialReason.THERMAL,
    TileNetworkDenialReason.CELLULAR_SPECULATIVE -> SquareOutage.UNAVAILABLE
}

/** What became of one square asked of the tile server. */
internal sealed interface SquareAnswer<out T> {
    /** The square, which is its format's empty one for ground with nothing of the set on it. */
    data class Found<T>(val square: T) : SquareAnswer<T>

    /** The manifest lists no archive of the set that this build reads. */
    data object Uncovered : SquareAnswer<Nothing>

    /** No answer for the square at [url], the one it was last asked for, or would have been. */
    data class Failed(val outage: SquareOutage, val url: String) : SquareAnswer<Nothing>
}

/**
 * How one set's squares are written: [decode] answers `null` or throws for bytes that are not a square
 * this build reads. The [empty] square is always kept on disk as an empty file.
 */
internal class SquareFormat<T : Any>(val empty: T, private val decode: (ByteArray) -> T?) {
    /**
     * The square in [bytes], from the server or from disk, or `null` when this build cannot read it.
     * Running out of memory says nothing about the square, so an [Error] is not taken for that.
     */
    fun read(bytes: ByteArray): T? = when {
        bytes.isEmpty() -> empty
        else -> try {
            decode(bytes)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Whether a [square] kept as [bytes] is an empty one written out in full, as versions that took a
     * 404 for empty ground kept both that and a 204. It is due to be asked for again.
     */
    fun isUnconfirmedEmpty(square: T, bytes: ByteArray): Boolean = bytes.isNotEmpty() && square == empty
}

/**
 * One set of pre-built squares on the tile server: elevation, places, hiking routes, path graph, or
 * trail cells (`SquareArchiveServer.swift` on iOS). Each set's data source has one of these, and adds
 * only its own format, cache, and lifetimes.
 *
 * What the server's answers mean, for every set:
 *
 * - **200** is the square. An empty 200 is read as a 204: no square the build writes is empty.
 * - **204** is ground with nothing on it, and is kept like any square. Every archive listed is built
 *   from the whole planet, and the server answers 204 for each place in it that has no square.
 * - **410** is an archive retired since the manifest was read. The manifest is read again (at most once
 *   a minute, [VectorTileArchivesManager.movedFrom]) and the square asked of the archive it names now.
 *   A square that failed in an archive replaced meanwhile is asked of the new one too, once.
 * - **429**, and a **503** that says for how long, hold every request of the set until its
 *   `Retry-After`, which [RetryAfterParser] bounds.
 * - **Anything else is a square that could not be read**, a 404 included: the server has none for
 *   ground it knows, so it is a fault, such as a bad deployment. Nothing is kept, so a square already
 *   on the phone stays there, and the square is asked for again later.
 *
 * **When a failed square is asked for again.** Nothing here asks by itself: each request is one a data
 * source was asked for. A square whose answer would only be repeated (a 404 or another 4xx, a retired
 * archive with no successor, bytes this build cannot read) is left alone for [FAILED_RETRY_MILLIS],
 * however often the map or a recording asks for it. One that failed in a way that may pass, a server
 * error or a dropped connection, is asked for again when the next reader wants it, since that is often
 * a hiker tapping *Try Again*, unless [leavesEveryFailure]: for the hiking-routes layer, whose tiles ask
 * again with no tap. A square is left alone under its URL, so a new archive is asked for it at once.
 *
 * [TileNetworkPolicy] is asked right before each request, the one after a 410 included, and at most
 * [CONCURRENT_REQUESTS] are out at once; those waiting are dropped when a 429 lands. A request counts
 * until its square is decoded and kept, so no more downloaded squares than that ever wait in memory.
 *
 * Requests block: call [square] on the IO dispatcher. A square is decoded with a permit of [decodeGate],
 * with which a set whose squares are large bounds how many are at once.
 */
internal class SquareArchiveServer(
    private val httpClient: OkHttpClient,
    private val archivesManager: VectorTileArchivesManager,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    private val leavesEveryFailure: Boolean = false,
    private val decodeGate: Semaphore = Semaphore(Int.MAX_VALUE)
) {
    private val requestGate = Semaphore(CONCURRENT_REQUESTS)

    /** By [OpenHikesClock.monotonicMillis], as [LeftAlone] is, so a clock set back prolongs neither. */
    private val heldUntilMillis = AtomicLong(Long.MIN_VALUE)
    private val leftAlone = ConcurrentHashMap<String, LeftAlone>()

    /** How long the server is still left alone, as it asked; 0 when it may be asked for squares. */
    fun pauseRemainingMillis(): Long {
        val until = heldUntilMillis.get()
        val now = clock.monotonicMillis()
        return if (until > now) until - now else 0L
    }

    /**
     * What asking for the square [urlIn] names would be answered now with no request sent, or `null`
     * when one may be sent. Given an archive's own URL, it answers for the set as a whole.
     */
    fun refusal(purpose: TileNetworkPurpose, urlIn: (VectorTileSource) -> String?): SquareAnswer<Nothing>? {
        val url = archivesManager.activeSource.value?.let(urlIn) ?: return SquareAnswer.Uncovered
        return refusal(url, purpose)
    }

    /**
     * The square whose URL in a manifest's archives is [urlIn], from the server. [keep] is handed the
     * bytes to keep on disk, for a square that was read or for empty ground, and is not called for a
     * failure nor once the caller is cancelled.
     *
     * An archive replaced while its square was being read is as good as retired, whatever it answered:
     * a reader that joined this fetch after the change would otherwise be told of the old one's fault.
     */
    suspend fun <T : Any> square(
        format: SquareFormat<T>,
        purpose: TileNetworkPurpose,
        keep: (ByteArray) -> Unit,
        urlIn: (VectorTileSource) -> String?
    ): SquareAnswer<T> {
        val source = archivesManager.activeSource.value
        val url = source?.let(urlIn) ?: return SquareAnswer.Uncovered
        val first = ask(url, format, purpose, keep)
        if (first == null) archivesManager.movedFrom(source)
        val nextUrl = archivesManager.activeSource.value?.let(urlIn)
        return when {
            first is SquareAnswer.Found -> first
            nextUrl == null || nextUrl == url ->
                first ?: refusal(url, purpose) ?: leaveAlone(url, SquareAnswer.Uncovered)
            else -> ask(nextUrl, format, purpose, keep) ?: leaveAlone(nextUrl, unavailable(nextUrl))
        }
    }

    /**
     * What the shared fetches that [startFetches] starts or joins answer for each of [squares]. Those
     * that failed before another of them found the archive replaced are fetched once more, so a batch is
     * not left short of squares the new archive has; no square is asked of one archive twice.
     */
    suspend fun <K, T> readAll(
        squares: List<K>,
        urlIn: (VectorTileSource, K) -> String?,
        startFetches: (Collection<K>) -> Map<K, Deferred<SquareAnswer<T>>>
    ): Map<K, SquareAnswer<T>> {
        val answers = startFetches(squares).mapValues { (_, fetch) -> fetch.await() }
        val source = archivesManager.activeSource.value
        val behind = answers.filter { (square, answer) ->
            val url = source?.let { urlIn(it, square) }
            answer is SquareAnswer.Failed && url != null && url != answer.url
        }
        return if (behind.isEmpty()) {
            answers
        } else {
            answers + startFetches(behind.keys).mapValues { (_, fetch) -> fetch.await() }
        }
    }

    /** The answer for the square at [url], or `null` when its archive is retired. */
    private suspend fun <T : Any> ask(
        url: String,
        format: SquareFormat<T>,
        purpose: TileNetworkPurpose,
        keep: (ByteArray) -> Unit
    ): SquareAnswer<T>? {
        refusal(url, purpose)?.let { return it }
        return requestGate.withPermit {
            val reply = refusal(url, purpose)?.let(Reply::Refused) ?: request(url, purpose)
            currentCoroutineContext().ensureActive()
            when (reply) {
                is Reply.Body -> read(reply.bytes, format, keep) ?: leaveAlone(url, unavailable(url))
                Reply.Retired -> null
                is Reply.Refused -> reply.answer
            }
        }
    }

    private suspend fun <T : Any> read(
        bytes: ByteArray,
        format: SquareFormat<T>,
        keep: (ByteArray) -> Unit
    ): SquareAnswer.Found<T>? {
        val square = decodeGate.withPermit { format.read(bytes) } ?: return null
        // Decoding a dense square takes a while, and nothing is kept for a caller that ended meanwhile.
        currentCoroutineContext().ensureActive()
        keep(if (square == format.empty) ByteArray(0) else bytes)
        return SquareAnswer.Found(square)
    }

    private fun request(url: String, purpose: TileNetworkPurpose): Reply = try {
        httpClient.newCall(Request.Builder().url(url).get().build()).execute().use { reply(url, it) }
    } catch (_: IOException) {
        policyRefusal(url, purpose)?.let(Reply::Refused) ?: failed(url, mayPass = true)
    }

    private fun reply(url: String, response: Response): Reply = when (response.code) {
        HttpURLConnection.HTTP_OK ->
            response.body.boundedBytes(MAXIMUM_SQUARE_BYTES)?.let(Reply::Body) ?: failed(url, mayPass = false)
        HttpURLConnection.HTTP_NO_CONTENT -> Reply.Body(ByteArray(0))
        HttpURLConnection.HTTP_GONE -> Reply.Retired
        else -> failure(url, response)
    }

    private fun failure(url: String, response: Response): Reply {
        val retryAfter = RetryAfterParser.parseDelayMillis(
            statusCode = response.code,
            headerValue = response.header(RETRY_AFTER_HEADER),
            nowEpochMillis = clock.nowEpochMillis()
        )
        val isRateLimited = response.code == RetryAfterParser.HTTP_TOO_MANY_REQUESTS
        val holdMillis = retryAfter ?: DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS.takeIf { isRateLimited }
        if (holdMillis != null) heldUntilMillis.accumulateAndGet(clock.monotonicMillis() + holdMillis, ::maxOf)
        return if (isRateLimited) {
            Reply.Refused(SquareAnswer.Failed(SquareOutage.RATE_LIMITED, url))
        } else {
            failed(url, mayPass = response.code >= HttpURLConnection.HTTP_INTERNAL_ERROR)
        }
    }

    private fun failed(url: String, mayPass: Boolean): Reply =
        Reply.Refused(if (mayPass && !leavesEveryFailure) unavailable(url) else leaveAlone(url, unavailable(url)))

    private fun policyRefusal(url: String, purpose: TileNetworkPurpose): SquareAnswer.Failed? =
        tileNetworkPolicy.decide(purpose).denialReason?.let { SquareAnswer.Failed(it.toSquareOutage(), url) }

    private fun unavailable(url: String) = SquareAnswer.Failed(SquareOutage.UNAVAILABLE, url)

    private fun leaveAlone(url: String, answer: SquareAnswer<Nothing>): SquareAnswer<Nothing> {
        val now = clock.monotonicMillis()
        leftAlone.values.removeIf { it.untilMillis <= now }
        leftAlone[url] = LeftAlone(untilMillis = now + FAILED_RETRY_MILLIS, answer = answer)
        return answer
    }

    private fun refusal(url: String, purpose: TileNetworkPurpose): SquareAnswer<Nothing>? {
        val refused = policyRefusal(url, purpose)
        return when {
            refused != null -> refused
            pauseRemainingMillis() > 0L -> SquareAnswer.Failed(SquareOutage.RATE_LIMITED, url)
            else -> leftAlone[url]?.takeIf { clock.monotonicMillis() < it.untilMillis }?.answer
        }
    }

    /** A square not to be asked for until [untilMillis], and what it is answered with meanwhile. */
    private class LeftAlone(val untilMillis: Long, val answer: SquareAnswer<Nothing>)

    private sealed interface Reply {
        class Body(val bytes: ByteArray) : Reply

        data object Retired : Reply

        class Refused(val answer: SquareAnswer<Nothing>) : Reply
    }

    companion object {
        const val FAILED_RETRY_MILLIS = 60_000L
        const val DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS = 60_000L

        /** The largest square measured, a path square over Paris, is 1.7 MB. */
        const val MAXIMUM_SQUARE_BYTES = 16L * 1024L * 1024L
        const val CONCURRENT_REQUESTS = 8
        private const val RETRY_AFTER_HEADER = "Retry-After"
    }
}
