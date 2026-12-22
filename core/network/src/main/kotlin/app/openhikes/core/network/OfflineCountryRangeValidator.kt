package app.openhikes.core.network

import java.io.IOException
import java.net.HttpURLConnection
import okhttp3.Response

internal data class OfflineTransferRequest(
    val fileName: String,
    val expectedTotalBytes: Long,
    val resumeOffset: Long,
    val requestedBytes: Long,
    val requestedRange: Boolean
)

internal data class OfflineTransferPlan(val append: Boolean, val initialWritten: Long, val bytesLimit: Long)

internal data class ByteContentRange(val firstByte: Long, val lastByte: Long, val totalLength: Long) {
    val length: Long
        get() = lastByte - firstByte + 1L
}

private const val HEADER_CONTENT_LENGTH = "Content-Length"
private const val HEADER_CONTENT_RANGE = "Content-Range"
private const val HEADER_RETRY_AFTER = "Retry-After"
private const val GROUP_FIRST_BYTE = 1
private const val GROUP_LAST_BYTE = 2
private const val GROUP_TOTAL_LENGTH = 3
private val BYTE_CONTENT_RANGE_PATTERN = Regex("^bytes (\\d+)-(\\d+)/(\\d+)$", RegexOption.IGNORE_CASE)
private val SERVER_ERROR_CODES = 500..599

internal fun resolveOfflineTransferPlan(response: Response, request: OfflineTransferRequest): OfflineTransferPlan {
    if (response.code in SERVER_ERROR_CODES) {
        throw OfflineConnectionException(
            message = "Server error ${response.code} for ${request.fileName}",
            isServerError = true,
            retryAfter = response.header(HEADER_RETRY_AFTER)
        )
    }
    return if (request.requestedRange) {
        resolveRangedTransferPlan(response, request)
    } else {
        resolveUnrangedTransferPlan(response, request)
    }
}

private fun requireTransfer(condition: Boolean, lazyMessage: () -> String) {
    if (!condition) {
        throw IOException(lazyMessage())
    }
}

private fun resolveUnrangedTransferPlan(response: Response, request: OfflineTransferRequest): OfflineTransferPlan {
    requireTransfer(response.code == HttpURLConnection.HTTP_OK) {
        "Unexpected download status ${response.code} for ${request.fileName}"
    }
    val contentLength = parseSingleContentLength(response, request.fileName)
    requireTransfer(contentLength == null || contentLength == request.expectedTotalBytes) {
        "Unexpected Content-Length $contentLength for ${request.fileName} (expected ${request.expectedTotalBytes})"
    }
    return OfflineTransferPlan(
        append = false,
        initialWritten = 0L,
        bytesLimit = request.expectedTotalBytes
    )
}

private fun resolveRangedTransferPlan(response: Response, request: OfflineTransferRequest): OfflineTransferPlan {
    requireTransfer(response.code == HttpURLConnection.HTTP_PARTIAL) {
        "Expected HTTP 206 Partial Content for ranged request on ${request.fileName}, got ${response.code}"
    }
    val contentRange = parseSingleByteContentRange(response, request.fileName)
    requireTransfer(contentRange.firstByte == request.resumeOffset) {
        "Unexpected Content-Range start ${contentRange.firstByte} for ${request.fileName} " +
            "(expected ${request.resumeOffset})"
    }
    requireTransfer(contentRange.totalLength == request.expectedTotalBytes) {
        "Unexpected Content-Range total ${contentRange.totalLength} for ${request.fileName} " +
            "(expected ${request.expectedTotalBytes})"
    }
    val contentLength = parseSingleContentLength(response, request.fileName)
    requireTransfer(contentLength == null || contentLength == contentRange.length) {
        "Unexpected Content-Length $contentLength for ${request.fileName} (expected ${contentRange.length})"
    }
    return OfflineTransferPlan(
        append = request.resumeOffset > 0L,
        initialWritten = request.resumeOffset,
        bytesLimit = minOf(request.requestedBytes, contentRange.length)
    )
}

private fun parseSingleByteContentRange(response: Response, fileName: String): ByteContentRange {
    val headers = response.headers(HEADER_CONTENT_RANGE)
    requireTransfer(headers.size == 1) {
        "Missing or duplicate Content-Range header for $fileName"
    }
    val raw = headers.single().trim()
    val match = BYTE_CONTENT_RANGE_PATTERN.matchEntire(raw)
        ?: throw IOException("Invalid Content-Range '$raw' for $fileName")
    val firstByte = match.groupValues[GROUP_FIRST_BYTE].toLongOrNull()
    val lastByte = match.groupValues[GROUP_LAST_BYTE].toLongOrNull()
    val totalLength = match.groupValues[GROUP_TOTAL_LENGTH].toLongOrNull()
    val valid = firstByte != null &&
        lastByte != null &&
        totalLength != null &&
        firstByte >= 0L &&
        lastByte >= firstByte &&
        totalLength > 0L &&
        lastByte < totalLength
    requireTransfer(valid) {
        "Invalid Content-Range bounds '$raw' for $fileName"
    }
    return ByteContentRange(
        firstByte = requireNotNull(firstByte),
        lastByte = requireNotNull(lastByte),
        totalLength = requireNotNull(totalLength)
    )
}

private fun parseSingleContentLength(response: Response, fileName: String): Long? {
    val headers = response.headers(HEADER_CONTENT_LENGTH)
    if (headers.isEmpty()) return null
    requireTransfer(headers.size == 1) {
        "Duplicate Content-Length header for $fileName"
    }
    val raw = headers.single().trim()
    val length = raw.toLongOrNull()
    requireTransfer(length != null && length >= 0L) {
        "Invalid Content-Length '$raw' for $fileName"
    }
    return length
}
