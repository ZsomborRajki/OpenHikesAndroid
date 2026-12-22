package app.openhikes.core.network

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileSource
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Why a square could not be read. */
internal enum class SquareOutage {
    /** The phone is offline, or the network policy refuses the request. */
    OFFLINE,

    /** The server asked to be left alone for a while. */
    RATE_LIMITED,
    UNAVAILABLE
}

/** What became of one square asked of the tile server. */
internal sealed interface SquareAnswer<out T> {
    /** The square, which is its format's empty one for ground with nothing of the set on it. */
    data class Found<T>(val square: T) : SquareAnswer<T>

    /** The manifest lists no archive of the set that this build reads. */
    data object Uncovered : SquareAnswer<Nothing>

    data class Failed(val outage: SquareOutage) : SquareAnswer<Nothing>
}

/**
 * How one set's squares are written: [decode] answers `null` or throws for bytes that are not a square
 * this build reads, and [emptyBytes] is how the [empty] square is kept on disk.
 */
internal class SquareFormat<T : Any>(val empty: T, val emptyBytes: ByteArray, val decode: (ByteArray) -> T?)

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
 * [CONCURRENT_REQUESTS] are out at once; those waiting are dropped when a 429 lands.
 *
 * Requests block: call [square] on the IO dispatcher.
 */
internal class SquareArchiveServer(
    private val httpClient: OkHttpClient,
    private val archivesManager: VectorTileArchivesManager,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    private val leavesEveryFailure: Boolean = false
) {
    private val requestGate = Semaphore(CONCURRENT_REQUESTS)

    /** By [OpenHikesClock.monotonicMillis], as [LeftAlone] is, so a clock set back prolongs neither. */
    private val heldUntilMillis = AtomicLong(Long.MIN_VALUE)
    private val leftAlone = ConcurrentHashMap<String, LeftAlone>()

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
     */
    suspend fun <T : Any> square(
        format: SquareFormat<T>,
        purpose: TileNetworkPurpose,
        keep: (ByteArray) -> Unit,
        urlIn: (VectorTileSource) -> String?
    ): SquareAnswer<T> {
        val source = archivesManager.activeSource.value
        val url = source?.let(urlIn) ?: return SquareAnswer.Uncovered
        return ask(url, format, purpose, keep) ?: run {
            val moved = archivesManager.movedFrom(source)
            val nextUrl = if (moved) archivesManager.activeSource.value?.let(urlIn) else null
            if (nextUrl == null) {
                refusal(url, purpose) ?: leaveAlone(url, SquareAnswer.Uncovered)
            } else {
                ask(nextUrl, format, purpose, keep) ?: leaveAlone(nextUrl, UNAVAILABLE)
            }
        }
    }

    /** The answer for the square at [url], or `null` when its archive is retired. */
    private suspend fun <T : Any> ask(
        url: String,
        format: SquareFormat<T>,
        purpose: TileNetworkPurpose,
        keep: (ByteArray) -> Unit
    ): SquareAnswer<T>? {
        val reply = refusal(url, purpose)?.let(Reply::Refused)
            ?: requestGate.withPermit { refusal(url, purpose)?.let(Reply::Refused) ?: request(url, purpose) }
        currentCoroutineContext().ensureActive()
        return when (reply) {
            is Reply.Body -> read(reply.bytes, format, keep) ?: leaveAlone(url, UNAVAILABLE)
            Reply.Retired -> null
            is Reply.Refused -> reply.answer
        }
    }

    private fun <T : Any> read(
        bytes: ByteArray,
        format: SquareFormat<T>,
        keep: (ByteArray) -> Unit
    ): SquareAnswer.Found<T>? {
        val square = if (bytes.isEmpty()) format.empty else runCatching { format.decode(bytes) }.getOrNull()
        return square?.let {
            keep(if (bytes.isEmpty()) format.emptyBytes else bytes)
            SquareAnswer.Found(it)
        }
    }

    private fun request(url: String, purpose: TileNetworkPurpose): Reply = try {
        httpClient.newCall(Request.Builder().url(url).get().build()).execute().use { reply(url, it) }
    } catch (_: IOException) {
        if (tileNetworkPolicy.decide(purpose).isAllowed) failed(url, mayPass = true) else Reply.Refused(OFFLINE)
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
            Reply.Refused(RATE_LIMITED)
        } else {
            failed(url, mayPass = response.code >= HttpURLConnection.HTTP_INTERNAL_ERROR)
        }
    }

    private fun failed(url: String, mayPass: Boolean): Reply =
        Reply.Refused(if (mayPass && !leavesEveryFailure) UNAVAILABLE else leaveAlone(url, UNAVAILABLE))

    private fun leaveAlone(url: String, answer: SquareAnswer<Nothing>): SquareAnswer<Nothing> {
        val now = clock.monotonicMillis()
        leftAlone.values.removeIf { it.untilMillis <= now }
        leftAlone[url] = LeftAlone(untilMillis = now + FAILED_RETRY_MILLIS, answer = answer)
        return answer
    }

    private fun refusal(url: String, purpose: TileNetworkPurpose): SquareAnswer<Nothing>? {
        val now = clock.monotonicMillis()
        return when {
            !tileNetworkPolicy.decide(purpose).isAllowed -> OFFLINE
            now < heldUntilMillis.get() -> RATE_LIMITED
            else -> leftAlone[url]?.takeIf { now < it.untilMillis }?.answer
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
        private const val CONCURRENT_REQUESTS = 8
        private const val RETRY_AFTER_HEADER = "Retry-After"
        private val OFFLINE = SquareAnswer.Failed(SquareOutage.OFFLINE)
        private val RATE_LIMITED = SquareAnswer.Failed(SquareOutage.RATE_LIMITED)
        private val UNAVAILABLE = SquareAnswer.Failed(SquareOutage.UNAVAILABLE)
    }
}
