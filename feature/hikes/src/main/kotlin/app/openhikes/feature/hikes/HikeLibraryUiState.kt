package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.HikeSearch
import app.openhikes.core.model.HikeSummary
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
    val importReport: GpxImportReport? = null,
    val trackChoice: GpxTrackChoiceState? = null,
    val actionError: String? = null,
    val pendingDeleteHike: HikeSummary? = null
)

/**
 * What a finished import has to say: how many hikes it made of how many tracks, and which of the
 * file's waypoints it left out. Only for an import that asked which tracks to keep, or left
 * something out; a plain one-track import's new row says it all.
 */
@Immutable
data class GpxImportReport(
    val importedCount: Int,
    val offeredTrackCount: Int,
    val waypointsOffTrack: Int = 0,
    val placesPastLimit: Int = 0,
    val photosLeftOut: Int = 0
) {
    companion object {
        fun of(result: GpxImportResult.Success): GpxImportReport? {
            val hasNews = result.offeredTrackCount > 1 ||
                result.waypointsOffTrack > 0 ||
                result.placesPastLimit > 0 ||
                result.photosLeftOut > 0
            return if (result.importedHikes.isNotEmpty() && hasNews) {
                GpxImportReport(
                    importedCount = result.importedHikes.size,
                    offeredTrackCount = result.offeredTrackCount,
                    waypointsOffTrack = result.waypointsOffTrack,
                    placesPastLimit = result.placesPastLimit,
                    photosLeftOut = result.photosLeftOut
                )
            } else {
                null
            }
        }
    }
}

internal fun filterHikes(hikes: List<HikeSummary>, searchQuery: String): List<HikeSummary> =
    if (searchQuery.isBlank()) hikes else HikeSearch.rankHikes(hikes = hikes, query = searchQuery)
