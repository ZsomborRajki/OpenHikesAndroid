package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.GpxImportLimits
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Raw GPX file bytes and display filename resolved from a document provider URI.
 */
data class GpxFilePayload(val fileName: String?, val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GpxFilePayload) return false
        return fileName == other.fileName && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = fileName?.hashCode() ?: 0
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

interface GpxFileSource {
    suspend fun read(uriString: String): GpxFilePayload?

    /** The document's display name, without reading its contents; `null` when it has none. */
    suspend fun displayName(uriString: String): String? = read(uriString)?.fileName

    /**
     * Hands the document at [uriString] to [consume] as one stream with no size cap of its own, for a
     * reader that bounds what it keeps (a hike archive's photos outgrow [read]'s GPX cap). Returns
     * `null` when the document cannot be opened. Replays [read] by default, so a source that only
     * knows whole files still works.
     */
    suspend fun <T> stream(uriString: String, consume: (InputStream) -> T): T? =
        read(uriString)?.let { payload -> consume(ByteArrayInputStream(payload.bytes)) }
}

interface GpxFileSink {
    suspend fun write(uriString: String, xml: String): Result<Unit>
}

interface BundledGpxFixtureSource {
    suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>?
}

/**
 * Reads documents through the platform's [android.content.ContentResolver], each in a
 * [DocumentCall], so an import the hiker stopped lets go of a provider that never answers.
 */
internal class AndroidGpxFileSource @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : GpxFileSource {
    /**
     * Where providers are waited for. A view of `Dispatchers.IO` has threads beyond its 64, so the
     * calls of providers that never answer add up here and leave the app's own reads and writes,
     * and [DocumentCall.abandon], theirs.
     */
    private val providerCalls = ioDispatcher.limitedParallelism(MAX_PROVIDER_CALLS)

    override suspend fun read(uriString: String): GpxFilePayload? = providerCall { call ->
        val uri = runCatching { uriString.toUri() }.getOrNull() ?: return@providerCall null
        val displayName = queryDisplayName(uri, call) ?: uri.lastPathSegment
        val bytes = readBoundedBytes(uri, GpxImportLimits.STANDARD_MAX_FILE_SIZE_BYTES + 1, call)
            ?: return@providerCall null
        GpxFilePayload(fileName = displayName, bytes = bytes)
    }

    override suspend fun displayName(uriString: String): String? = providerCall { call ->
        runCatching { uriString.toUri() }.getOrNull()?.let { queryDisplayName(it, call) }
    }

    override suspend fun <T> stream(uriString: String, consume: (InputStream) -> T): T? = providerCall { call ->
        runCatching { uriString.toUri() }.getOrNull()?.let { streamDocument(it, call, consume) }
    }

    private suspend fun <T> providerCall(call: (DocumentCall) -> T): T =
        documentCall(calls = providerCalls, cleanup = ioDispatcher, call = call)

    /** Opens [uri] as `ContentResolver.openInputStream` does, which takes no signal. */
    private fun <T> streamDocument(uri: Uri, call: DocumentCall, consume: (InputStream) -> T): T? {
        val input = runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r", call.signal)?.createInputStream()
        }.getOrNull()
        return input?.let { call.reading(it, consume) }
    }

    private fun queryDisplayName(uri: Uri, call: DocumentCall): String? = runCatching {
        val projection = arrayOf(OpenableColumns.DISPLAY_NAME)
        context.contentResolver.query(uri, projection, null, null, null, call.signal)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    }.getOrNull()

    private fun readBoundedBytes(uri: Uri, maxBytes: Int, call: DocumentCall): ByteArray? = runCatching {
        streamDocument(uri, call) { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            var total = 0
            while (total < maxBytes) {
                val toRead = minOf(buffer.size, maxBytes - total)
                val read = stream.read(buffer, 0, toRead)
                if (read <= 0) break
                output.write(buffer, 0, read)
                total += read
            }
            output.toByteArray()
        }
    }.getOrNull()

    private companion object {
        const val STREAM_BUFFER_SIZE = 8192

        /** Many, since each call that is never answered keeps its thread, but not without end. */
        const val MAX_PROVIDER_CALLS = 64
    }
}

internal class AndroidGpxFileSink @Inject constructor(
    @ApplicationContext context: Context,
    @IoDispatcher ioDispatcher: CoroutineDispatcher
) : GpxFileSink {
    private val documents = ExportDocumentWriter(context, ioDispatcher)

    override suspend fun write(uriString: String, xml: String): Result<Unit> =
        documents.write(uriString) { output -> output.write(xml.toByteArray(Charsets.UTF_8)) }
}

internal class AssetBundledGpxFixtureSource @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : BundledGpxFixtureSource {
    override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? = withContext(ioDispatcher) {
        val sanitized = fixtureName.trim()
        val hasUnsafePath = sanitized.contains("..") || sanitized.any { it == '/' || it == '\\' }
        if (sanitized.isEmpty() || hasUnsafePath) {
            return@withContext null
        }
        val fileName = "$sanitized.gpx"
        runCatching {
            context.assets.open("fixtures/$fileName").use { stream ->
                fileName to stream.readBytes()
            }
        }.getOrNull()
    }
}
