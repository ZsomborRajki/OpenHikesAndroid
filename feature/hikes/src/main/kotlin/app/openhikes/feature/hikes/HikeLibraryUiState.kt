package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.LeftOutPhotos
import app.openhikes.core.model.TrailWalkPhase

/**
 * Coarse UI state for the hike library screen.
 */
@Immutable
data class HikeLibraryUiState(
    val hikes: List<HikeSummary> = emptyList(),
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val sort: HikeListSort = HikeListSort.Default,
    val isCustomOrder: Boolean = false,
    val isReordering: Boolean = false,
    val activeHikeId: HikeId? = null,
    val recordingHikeId: HikeId? = null,
    val selectedHikeId: HikeId? = null,
    val walkedHikeId: HikeId? = null,
    val walkedPhase: TrailWalkPhase? = null,
    val isImporting: Boolean = false,
    val importError: GpxImportFailure? = null,
    /** How often *Import GPX* has opened no file picker since one last did or this was dismissed. */
    val importPickerFailures: Int = 0,
    val importReport: GpxImportReport? = null,
    val importProgress: GpxImportProgress? = null,
    val importSummary: GpxImportBatchSummary? = null,
    val trackChoice: GpxTrackChoiceState? = null,
    val actionError: String? = null,
    val pendingDeleteHike: HikeSummary? = null,
    /** Whether [pendingDeleteHike] has a link that deleting it stops. */
    val pendingDeleteHasLink: Boolean = false,
    val linkRemoval: LinkRemoval = LinkRemoval.NONE,
    /** Whether the library has been read. Until then, that no hike is here says nothing about it. */
    val isLoaded: Boolean = true,
    /** This launch could not open the saved hikes, so what is not here is not gone. */
    val isLibraryUnavailable: Boolean = false,
    val driveSyncEnabled: Boolean = false
) {
    enum class LinkRemoval { NONE, PENDING, RETRYING }

    /** How many hikes are saved, or null while that is not known or cannot be known. */
    val savedHikeCount: Int?
        get() = hikes.size.takeIf { isLoaded && !isLibraryUnavailable }

    /** Whether the page has only that the saved hikes could not be opened to show under its header. */
    val showsLibraryNotice: Boolean
        get() = isLibraryUnavailable && hikes.isEmpty()
}

/**
 * What a finished import has to say: how many hikes it made of how many tracks, and what it left
 * out that nothing had said before. Only for an import that asked which tracks to keep, or left
 * something out; a plain one-track import's new row says it all.
 *
 * A file of several tracks said what the caps would cut, and which waypoints lie on no track, in
 * its choice's note before the hiker confirmed it ([GpxTrackChoiceSheet]), so its outcome repeats
 * none of that. A file of one track imports without asking, so its outcome is the only place left
 * to say what [placesPastLimit] and [photoMarkersPastLimit] cut; [photosLeftOut], [unopenedPhotos], and
 * [tooLargePhotos], whose names are made fit to show, are a hike archive's, which never asks either.
 * Each count is one file's, so several files each keep theirs.
 */
@Immutable
data class GpxImportReport(
    val importedCount: Int,
    val offeredTrackCount: Int,
    val placesPastLimit: Int = 0,
    val photoMarkersPastLimit: Int = 0,
    val photosLeftOut: Int = 0,
    val unopenedPhotos: LeftOutPhotos = LeftOutPhotos(),
    val tooLargePhotos: LeftOutPhotos = LeftOutPhotos()
) {
    /** Whether it names files, which can take more room than a sentence does. */
    val namesPhotos: Boolean
        get() = unopenedPhotos.count > 0 || tooLargePhotos.count > 0

    /** Whether the import left out something the hiker has not been told about yet. */
    val leavesSomethingOut: Boolean
        get() = placesPastLimit > 0 || photoMarkersPastLimit > 0 || photosLeftOut > 0 || namesPhotos

    companion object {
        fun of(result: GpxImportResult.Success): GpxImportReport? {
            // Only a file of several tracks is asked about (GpxTrackPicker), and its choice said it all.
            val askedWhichTracks = result.offeredTrackCount > 1
            val report = GpxImportReport(
                importedCount = result.importedHikes.size,
                offeredTrackCount = result.offeredTrackCount,
                placesPastLimit = if (askedWhichTracks) 0 else result.placesPastLimit,
                photoMarkersPastLimit = if (askedWhichTracks) 0 else result.photoMarkersPastLimit,
                photosLeftOut = result.photosLeftOut,
                unopenedPhotos = result.unopenedPhotos.fitToShow(),
                tooLargePhotos = result.tooLargePhotos.fitToShow()
            )
            val hasNews = askedWhichTracks || report.leavesSomethingOut
            return report.takeIf { result.importedHikes.isNotEmpty() && hasNews }
        }

        private fun LeftOutPhotos.fitToShow() = copy(fileNames = fileNames.mapNotNull(::displayableFileName))
    }
}
