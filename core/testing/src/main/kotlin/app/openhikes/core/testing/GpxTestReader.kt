package app.openhikes.core.testing

import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxTrack

fun GpxParser.parseSingle(
    bytes: ByteArray,
    limits: GpxImportLimits = GpxImportLimits(),
    nowEpochMillis: Long = Long.MAX_VALUE
): GpxParseResult<GpxTrack> = when (val result = parseAll(bytes, limits, nowEpochMillis)) {
    is GpxParseResult.Failure -> result
    is GpxParseResult.Success -> {
        if (result.value.size == 1) {
            GpxParseResult.Success(result.value.first())
        } else {
            GpxParseResult.Failure(GpxImportFailure.MULTIPLE_TRACKS)
        }
    }
}
