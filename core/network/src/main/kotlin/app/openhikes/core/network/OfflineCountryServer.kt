package app.openhikes.core.network

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.OfflineCountriesLaunchScenarios
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineCountryManifest
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Outcome of streaming a single country archive transfer with optional byte-slice budgeting
 * and cooperative policy/cancellation interruption.
 */
enum class OfflineFileTransferStatus {
    COMPLETE,
    PARTIAL_SLICE,
    INTERRUPTED
}

/**
 * A transfer that ended for a reason that can pass by itself, so the same request is worth sending
 * again: no answer came, the connection broke off, or the server answered `5xx` ([isServerError]).
 * [retryAfter] is that answer's `Retry-After` header. What was written before it stays in the
 * partial file.
 *
 * Every other [IOException] from [OfflineCountryServer.downloadFile] is final, because the same
 * request would end the same way: a refusal, an ignored or wrong range, a body that ended without
 * adding a byte, or a disk that takes no more.
 */
class OfflineConnectionException(
    message: String,
    cause: IOException? = null,
    val isServerError: Boolean = false,
    val retryAfter: String? = null
) : IOException(message, cause)

/**
 * Network seam for fetching `countries/manifest.json` and downloading country `.pmtiles` archives
 * with HTTP `Range` resume support.
 */
interface OfflineCountryServer {
    suspend fun fetchManifest(): OfflineCountryManifest

    fun fileUrl(file: OfflineCountryFile): String

    /**
     * Streams [file] into [destinationFile], resuming from [partialFile] when present, honoring
     * optional [maxBytesToTransfer] slice bounds and [shouldContinue] cooperative stop checks, and
     * reporting cumulative bytes written via [onProgress]. Throws [OfflineConnectionException] where
     * trying again can help, and any other [IOException] where it cannot. What a write to disk throws
     * is passed on as it came, because its cause says whether the phone is full.
     */
    suspend fun downloadFile(
        file: OfflineCountryFile,
        partialFile: File,
        destinationFile: File,
        maxBytesToTransfer: Long? = null,
        shouldContinue: () -> Boolean = { true },
        onProgress: (Long) -> Unit
    ): OfflineFileTransferStatus
}

@Singleton
internal class HttpOfflineCountryServer @Inject constructor(
    @ManifestOkHttpClient private val manifestClient: OkHttpClient,
    @DownloadOkHttpClient private val downloadClient: OkHttpClient,
    @TileServerBaseUrl private val serverBaseUrl: String,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : OfflineCountryServer {
    override suspend fun fetchManifest(): OfflineCountryManifest = withContext(ioDispatcher) {
        val url = "${serverBaseUrl.trimEnd('/')}/$COUNTRIES_MANIFEST_PATH"
        val request = Request.Builder().url(url).get().build()
        manifestClient.executeCancellably(request) { response ->
            if (response.code != HttpURLConnection.HTTP_OK) {
                throw IOException("Unexpected country manifest status ${response.code}")
            }
            val raw = manifestClient.boundedBytes(response, MAX_MANIFEST_BYTES)?.decodeToString()
                ?: throw IOException("Offline country catalog too long")
            try {
                OfflineCountryManifestParser.parseCatalog(raw)
            } catch (ex: IllegalArgumentException) {
                throw IOException("Malformed offline country catalog", ex)
            }
        }
    }

    override fun fileUrl(file: OfflineCountryFile): String {
        require(file.hasSafeName) { "Refusing unsafe offline country file name: ${file.path}" }
        return "${serverBaseUrl.trimEnd('/')}/countries/${file.fileName}"
    }

    override suspend fun downloadFile(
        file: OfflineCountryFile,
        partialFile: File,
        destinationFile: File,
        maxBytesToTransfer: Long?,
        shouldContinue: () -> Boolean,
        onProgress: (Long) -> Unit
    ): OfflineFileTransferStatus = withContext(ioDispatcher) {
        val url = fileUrl(file)
        if (file.byteCount <= 0L) {
            throw IOException("Invalid advertised file size ${file.byteCount} for ${file.fileName}")
        }
        require(maxBytesToTransfer == null || maxBytesToTransfer > 0L) {
            "maxBytesToTransfer must be positive when provided: $maxBytesToTransfer"
        }
        partialFile.parentFile?.mkdirs()
        val existingBytes = if (partialFile.isFile) partialFile.length() else 0L
        if (existingBytes == file.byteCount) {
            // Every byte already arrived before the transfer stopped short of promoting it; the
            // caller's digest check, not another full download, decides whether it is whole.
            promotePartialFile(partialFile, destinationFile)
            return@withContext OfflineFileTransferStatus.COMPLETE
        }
        val resumeOffset = if (existingBytes in 1L until file.byteCount) existingBytes else 0L
        val remainingBytes = file.byteCount - resumeOffset
        val sliceBytes = maxBytesToTransfer?.takeIf { it < remainingBytes }
        val transferRequest = OfflineTransferRequest(
            fileName = file.fileName,
            expectedTotalBytes = file.byteCount,
            resumeOffset = resumeOffset,
            requestedBytes = sliceBytes ?: remainingBytes,
            requestedRange = resumeOffset > 0L || sliceBytes != null
        )

        val request = buildDownloadRequest(url, resumeOffset, sliceBytes)
        val call = downloadClient.newCall(request)
        call.executeOrConnectionError { response ->
            var keepConnection = false
            try {
                val plan = resolveOfflineTransferPlan(response, transferRequest)
                val outcome = streamResponseToFile(
                    StreamTransferContext(
                        response = response,
                        file = file,
                        partialFile = partialFile,
                        plan = plan,
                        shouldContinue = shouldContinue,
                        onProgress = onProgress
                    )
                )
                keepConnection = outcome.consumedWholeBody(response)
                // Promoted inside the cancellable scope: a cancel that lands after the last byte
                // still throws on the way out, and must not strand a whole file as a partial.
                if (outcome.status == OfflineFileTransferStatus.COMPLETE) {
                    promotePartialFile(partialFile, destinationFile)
                }
                outcome.status
            } finally {
                if (!keepConnection) call.cancel()
            }
        }
    }

    private fun buildDownloadRequest(url: String, resumeOffset: Long, sliceBytes: Long?): Request {
        val builder = Request.Builder().url(url).get()
        when {
            sliceBytes != null -> {
                val endInclusive = resumeOffset + sliceBytes - 1L
                builder.header(HEADER_RANGE, "bytes=$resumeOffset-$endInclusive")
            }

            resumeOffset > 0L -> builder.header(HEADER_RANGE, "bytes=$resumeOffset-")
        }
        return builder.build()
    }

    private class StreamTransferContext(
        val response: Response,
        val file: OfflineCountryFile,
        val partialFile: File,
        val plan: OfflineTransferPlan,
        val shouldContinue: () -> Boolean,
        val onProgress: (Long) -> Unit
    )

    private suspend fun streamResponseToFile(ctx: StreamTransferContext): StreamTransferOutcome {
        ctx.onProgress(ctx.plan.initialWritten)
        val outcome = copyStreamToPartial(ctx)
        val status = when {
            outcome.interrupted -> OfflineFileTransferStatus.INTERRUPTED
            outcome.bytesThisCall < ctx.plan.bytesLimit -> {
                val message = "Unexpected EOF after ${outcome.bytesThisCall} of ${ctx.plan.bytesLimit} bytes " +
                    "for ${ctx.file.fileName}"
                throw if (outcome.bytesThisCall > 0L) OfflineConnectionException(message) else IOException(message)
            }

            outcome.totalWritten == ctx.file.byteCount -> OfflineFileTransferStatus.COMPLETE
            else -> OfflineFileTransferStatus.PARTIAL_SLICE
        }
        return StreamTransferOutcome(status, outcome)
    }

    /**
     * Closing an HTTP/1.1 response that still has unread body bytes makes OkHttp drain them so the
     * connection can be reused, which would spend a hiker's data on bytes this transfer refused
     * (an ignored `Range`, an invalid `206`) or deliberately left unread (a `206` larger than the
     * slice, an interrupted transfer). Only a body read to its declared end keeps the connection;
     * every other response cancels its call first so closing it drops the socket instead.
     */
    private class StreamTransferOutcome(val status: OfflineFileTransferStatus, private val copy: StreamCopyOutcome) {
        fun consumedWholeBody(response: Response): Boolean {
            val declaredLength = response.body.contentLength()
            return copy.reachedEof || (declaredLength >= 0L && copy.bytesThisCall == declaredLength)
        }
    }

    private data class StreamCopyOutcome(
        val totalWritten: Long,
        val bytesThisCall: Long,
        val interrupted: Boolean,
        val reachedEof: Boolean
    )

    // The body is closed with the response, after downloadFile has decided whether to cancel the call.
    private suspend fun copyStreamToPartial(ctx: StreamTransferContext): StreamCopyOutcome {
        var output: FileOutputStream? = null
        try {
            return copyLoop(ctx.response.body.byteStream(), ctx) {
                output ?: FileOutputStream(ctx.partialFile, ctx.plan.append).also { output = it }
            }
        } finally {
            output?.use { it.flush() }
        }
    }

    private suspend fun copyLoop(
        input: InputStream,
        ctx: StreamTransferContext,
        openOutput: () -> OutputStream
    ): StreamCopyOutcome {
        var totalWritten = ctx.plan.initialWritten
        var bytesThisCall = 0L
        var interrupted = false
        var reachedEof = false
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        while (!interrupted && !reachedEof && bytesThisCall < ctx.plan.bytesLimit) {
            currentCoroutineContext().ensureActive()
            if (!ctx.shouldContinue()) {
                interrupted = true
            } else {
                val remaining = ctx.plan.bytesLimit - bytesThisCall
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val read = input.readOrConnectionError(buffer, toRead)
                if (read <= 0) {
                    reachedEof = true
                } else {
                    openOutput().write(buffer, 0, read)
                    totalWritten += read
                    bytesThisCall += read
                    ctx.onProgress(totalWritten)
                }
            }
        }
        return StreamCopyOutcome(
            totalWritten = totalWritten,
            bytesThisCall = bytesThisCall,
            interrupted = interrupted,
            reachedEof = reachedEof
        )
    }

    private fun promotePartialFile(partialFile: File, destinationFile: File) {
        destinationFile.parentFile?.mkdirs()
        if (destinationFile.exists()) {
            destinationFile.delete()
        }
        if (!partialFile.renameTo(destinationFile)) {
            partialFile.copyTo(destinationFile, overwrite = true)
            partialFile.delete()
        }
    }

    internal companion object {
        /** The list of 381 countries and regions, outlines included, took 4.1 MB unpacked in January 2027. */
        const val MAX_MANIFEST_BYTES = 32L * 1024 * 1024
        private const val COUNTRIES_MANIFEST_PATH = "countries/manifest.json"
        private const val HEADER_RANGE = "Range"
        private const val STREAM_BUFFER_BYTES = 64 * 1024
    }
}

/** Runs [block] on the answer to this call, or throws [OfflineConnectionException] when none came. */
private suspend fun <T> Call.executeOrConnectionError(block: suspend (Response) -> T): T {
    var answered = false
    return try {
        executeCancellably { response ->
            answered = true
            block(response)
        }
    } catch (ex: IOException) {
        throw if (answered) ex else OfflineConnectionException("No answer from the server", ex)
    }
}

/** Reads from the connection. Kept apart from the write to disk, whose failure is final. */
private fun InputStream.readOrConnectionError(buffer: ByteArray, length: Int): Int = try {
    read(buffer, 0, length)
} catch (ex: IOException) {
    throw OfflineConnectionException("The connection broke off", ex)
}

/**
 * UI tests get the bundled catalog even when they open Offline Maps without naming a scenario.
 * The catalog has its own HTTP client, so simulating offline tiles alone would still reach the server.
 * Explicit [OfflineCountriesLaunchScenarios] take precedence. Production uses [HttpOfflineCountryServer].
 */
@Singleton
internal class LaunchAwareOfflineCountryServer @Inject constructor(
    private val httpServer: HttpOfflineCountryServer,
    private val launchConfigHolder: LaunchConfigHolder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : OfflineCountryServer {
    override suspend fun fetchManifest(): OfflineCountryManifest = when (currentScenario()) {
        SCENARIO_SEEDED, SCENARIO_DOWNLOADED -> withContext(ioDispatcher) { loadSeededManifest() }
        SCENARIO_REFUSED, SCENARIO_NO_SIGNAL -> throw IOException("Simulated refused offline country catalog")
        null -> httpServer.fetchManifest()
        else -> throw IOException("Unknown offline country scenario")
    }

    override fun fileUrl(file: OfflineCountryFile): String {
        require(file.hasSafeName) { "Refusing unsafe offline country file name: ${file.path}" }
        return if (currentScenario() != null) {
            "https://offline-countries.invalid/countries/${file.fileName}"
        } else {
            httpServer.fileUrl(file)
        }
    }

    override suspend fun downloadFile(
        file: OfflineCountryFile,
        partialFile: File,
        destinationFile: File,
        maxBytesToTransfer: Long?,
        shouldContinue: () -> Boolean,
        onProgress: (Long) -> Unit
    ): OfflineFileTransferStatus {
        if (currentScenario() != null) {
            throw IOException("Downloads disabled for seeded UI test scenario '${currentScenario()}'")
        }
        return httpServer.downloadFile(
            file = file,
            partialFile = partialFile,
            destinationFile = destinationFile,
            maxBytesToTransfer = maxBytesToTransfer,
            shouldContinue = shouldContinue,
            onProgress = onProgress
        )
    }

    private fun currentScenario(): String? {
        val config = launchConfigHolder.current.value
        return config.offlineCountriesScenarioName ?: SCENARIO_SEEDED.takeIf { config.isUiTesting }
    }

    private fun loadSeededManifest(): OfflineCountryManifest {
        val stream = LaunchAwareOfflineCountryServer::class.java
            .getResourceAsStream(SEEDED_MANIFEST_RESOURCE)
            ?: throw IOException("Missing bundled offline countries seed fixture")
        val raw = stream.use { it.readBytes().decodeToString() }
        return OfflineCountryManifestParser.parseCatalog(raw)
    }

    companion object {
        const val SCENARIO_SEEDED = OfflineCountriesLaunchScenarios.SEEDED
        const val SCENARIO_DOWNLOADED = OfflineCountriesLaunchScenarios.DOWNLOADED
        const val SCENARIO_REFUSED = OfflineCountriesLaunchScenarios.REFUSED
        const val SCENARIO_NO_SIGNAL = OfflineCountriesLaunchScenarios.NO_SIGNAL
        private const val SEEDED_MANIFEST_RESOURCE = "/manifests/OfflineCountriesSeed.json"
    }
}
