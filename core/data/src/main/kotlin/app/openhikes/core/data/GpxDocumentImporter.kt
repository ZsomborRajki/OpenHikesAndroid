package app.openhikes.core.data

import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult

/**
 * Imports a document picked in OpenHikes or handed over by another app: a hike archive (`.zip`)
 * through [archiveImportStore], anything else as GPX through [gpxImportStore].
 */
internal class GpxDocumentImporter(
    private val gpxFileSource: GpxFileSource,
    private val gpxImportStore: GpxImportStore,
    private val archiveImportStore: HikeArchiveImportStore
) {
    suspend fun import(uriString: String): GpxImportResult =
        if (archiveImportStore.isArchive(gpxFileSource, uriString)) {
            archiveImportStore.restore(gpxFileSource, uriString)
        } else {
            gpxFileSource.read(uriString)?.let { payload ->
                gpxImportStore.importBytes(payload.bytes, payload.fileName)
            }
                ?: GpxImportResult.Failure(GpxImportFailure.UNREADABLE)
        }

    /** Like [import]; with [requireGpxFileName], a document not named `*.gpx` is refused unread. */
    suspend fun importIncoming(uriString: String, requireGpxFileName: Boolean): GpxImportResult {
        val isNamedGpx = !requireGpxFileName ||
            gpxFileSource.displayName(uriString)?.endsWith(".gpx", ignoreCase = true) == true
        return if (isNamedGpx) import(uriString) else GpxImportResult.Failure(GpxImportFailure.UNREADABLE)
    }
}
