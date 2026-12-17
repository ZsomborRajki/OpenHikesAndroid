package app.openhikes.core.data

import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChooser

/**
 * Imports a document picked in OpenHikes or handed over by another app: a hike archive (`.zip`)
 * through [archiveImportStore], anything else as GPX through [gpxImportStore], which asks the
 * chooser which tracks of a file holding several to keep.
 */
internal class GpxDocumentImporter(
    private val gpxFileSource: GpxFileSource,
    private val gpxImportStore: GpxImportStore,
    private val archiveImportStore: HikeArchiveImportStore
) {
    suspend fun import(uriString: String, chooser: GpxTrackChooser): GpxImportResult =
        if (archiveImportStore.isArchive(gpxFileSource, uriString)) {
            archiveImportStore.restore(gpxFileSource, uriString)
        } else {
            gpxFileSource.read(uriString)?.let { payload ->
                gpxImportStore.importFile(payload.bytes, payload.fileName, chooser)
            }
                ?: GpxImportResult.Failure(GpxImportFailure.UNREADABLE)
        }

    suspend fun displayName(uriString: String): String? = gpxFileSource.displayName(uriString)

    /** Like [import]; with [requireGpxFileName], a document not named `*.gpx` is refused unread. */
    suspend fun importIncoming(
        uriString: String,
        requireGpxFileName: Boolean,
        chooser: GpxTrackChooser
    ): GpxImportResult {
        val isNamedGpx = !requireGpxFileName ||
            gpxFileSource.displayName(uriString)?.endsWith(".gpx", ignoreCase = true) == true
        return if (isNamedGpx) import(uriString, chooser) else GpxImportResult.Failure(GpxImportFailure.UNREADABLE)
    }
}
