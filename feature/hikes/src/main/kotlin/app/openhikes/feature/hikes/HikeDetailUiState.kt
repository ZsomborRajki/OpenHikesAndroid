package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import app.openhikes.core.common.photos.HikeArchivePhotoAvailability
import app.openhikes.core.data.PreparedShareFile
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationChartShading
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineRouteSaving
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteSegment
import app.openhikes.core.model.RouteShape
import app.openhikes.core.model.TrailDifficultyBreakdown
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailSurfaceBreakdown
import app.openhikes.core.ui.components.JunctionWarningsAction
import app.openhikes.core.ui.components.SheetContextActions

/**
 * Tabs inside [HikeDetailScreen] separating route metadata from recorded walk history.
 */
enum class HikeDetailTab {
    DETAILS,
    HISTORY
}

/**
 * Offline country readiness for the currently opened hike on the OpenHikes vector map.
 */
@Immutable
data class HikeOfflineCoverageState(
    val isOpenHikesMap: Boolean = true,
    val crossed: List<OfflineCountry> = emptyList(),
    val missing: List<OfflineCountry> = emptyList(),
    val missingByteCounts: Map<String, Long> = emptyMap(),
    val activeDownload: OfflineCountryDownload? = null,
    val saving: OfflineRouteSaving = OfflineRouteSaving.UNSAVED,
    val includesDetail: Boolean = true,
    val includesElevation: Boolean = true,
    val showDialog: Boolean = false
) {
    val canOpenDialog: Boolean
        get() = activeDownload != null || missing.isNotEmpty()
}

/**
 * A share of the hike under way: the file being written as [preparing], then [ready] for the
 * route to hand to Android's share sheet.
 */
@Immutable
data class HikeShareState(val preparing: HikeExportFormat? = null, val ready: PreparedShareFile? = null) {
    val isBusy: Boolean
        get() = preparing != null || ready != null
}

/**
 * Coarse UI state for [HikeDetailScreen]. High-frequency chart scrub distance and per-fix
 * trail-walk progress live in separate state holders so updates never recompose the scroll tree.
 */
@Immutable
data class HikeDetailUiState(
    val hikeId: HikeId,
    val hike: Hike? = null,
    val profile: RouteProfile? = null,
    /** The colours the map draws the line in under *Color By*, which the chart repeats. */
    val chartShading: ElevationChartShading? = null,
    /** What kind of line it is, or `null` for one with no shape to name and until it has been read. */
    val shape: RouteShape? = null,
    val statistics: HikeRouteStatistics? = null,
    val routeSegments: List<RouteSegment> = emptyList(),
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val offlineCoverage: HikeOfflineCoverageState = HikeOfflineCoverageState(),
    val keptTiles: HikeKeptTilesState = HikeKeptTilesState(),
    val selectedTab: HikeDetailTab = HikeDetailTab.DETAILS,
    val walks: List<HikeWalk> = emptyList(),
    val walkSession: TrailWalkSessionState = TrailWalkSessionState(),
    val isRecordingActive: Boolean = false,
    val showEndWalkDialog: Boolean = false,
    val showEndWalkRefusedDialog: Boolean = false,
    val showStartWalkRefusedDialog: Boolean = false,
    val isLoaded: Boolean = false,
    /** This launch could not open the saved hikes, so what is not here is not gone. */
    val isLibraryUnavailable: Boolean = false,
    val driveSyncEnabled: Boolean = false,
    val isRenaming: Boolean = false,
    val titleDraft: String = "",
    val showDeleteDialog: Boolean = false,
    val actionError: HikeDetailError? = null,
    /** How many times something the hiker asked for here has failed: tells the same error twice apart. */
    val failureCount: Int = 0,
    /** Switches whose latest change failed to save: each is back on what is stored. */
    val failedControlSaves: Set<HikeControl> = emptySet(),
    /**
     * What each switch shows, from one source: the value the hiker asked for while it is being saved,
     * until the save fails or the store catches up, else the value stored. The walk and the map follow
     * only the stored value. A switch missing here, before its stored value has been read, shows what
     * the hike, the settings or the walk say.
     */
    val shownControlValues: Map<HikeControl, Boolean> = emptyMap(),
    val archivePhotosPrompt: HikeArchivePhotosPrompt? = null,
    val gpxLimitPrompt: HikeGpxLimitPrompt? = null,
    val exportSuccess: Boolean = false,
    val isPreparingDocument: Boolean = false,
    val share: HikeShareState = HikeShareState(),
    val orderedPhotos: List<HikePhoto> = emptyList(),
    val anchoredPhotoCount: Int = 0,
    val canMatchPhotos: Boolean = false,
    val missingCommunityPhotoCount: Int = 0,
    val isRetryingCommunityPhotos: Boolean = false,
    val pendingOpenPhotoId: String? = null,
    val placeRows: List<TrailPlaceRow> = emptyList(),
    val showsPlacePins: Boolean = true,
    val canSearchPlaces: Boolean = false,
    val pendingOpenPlaceId: String? = null,
    val pendingAddPlaceCoordinate: GeoCoordinate? = null,
    val surfaceBreakdown: TrailSurfaceBreakdown? = hike?.surfaceBreakdown,
    val difficultyBreakdown: TrailDifficultyBreakdown? = hike?.difficultyBreakdown,
    val isReadingElevation: Boolean = false,
    val isSearchingCommonsPhotos: Boolean = false,
    /** The appearance of the map drawn, which decides how the Route Style row shows the line. */
    val mapChrome: MapChrome = MapChrome.LIGHT
) {
    val isWalkingThisHike: Boolean
        get() = walkSession.walkedHikeId == hikeId && walkSession.phase != null

    /** Whether the *Follow This Trail* switch shows on; see [shownControlValues]. */
    val isFollowTrailShownOn: Boolean
        get() = shownControlValues[HikeControl.FOLLOW_TRAIL] ?: hike?.autoFollowEnabled ?: true

    /**
     * The walk *Share Picture* is about: the hike's latest, since the picture a hiker wants on the
     * way home is of the walk just made. An earlier one is shared from its own summary, under History.
     */
    val latestWalkId: String?
        get() = walks.maxByOrNull { it.startedAtEpochMillis }?.id

    val isWalkingOtherHike: Boolean
        get() = walkSession.walkedHikeId != null && walkSession.walkedHikeId != hikeId && walkSession.phase != null
}

enum class HikeDetailError {
    RENAME_FAILED,
    DELETE_FAILED,
    EXPORT_FAILED,
    EXPORT_EXPIRED,
    SHARE_FAILED,
    ARCHIVE_TOO_LARGE,
    KEPT_TILES_DELETE_FAILED,
    COMMUNITY_PHOTOS_RETRY_FAILED
}

/**
 * The hike leaving OpenHikes from the detail screen's *Share* menu, as a GPX file or with its
 * photographs.
 */
sealed interface HikeShareAction {
    val format: HikeExportFormat

    /** Hands the file to another app through Android's share sheet. */
    data class Share(override val format: HikeExportFormat) : HikeShareAction

    /** Saves the file wherever the hiker picks in the system's file picker. */
    data class SaveToFiles(override val format: HikeExportFormat) : HikeShareAction
}

/**
 * Whether an archive photo-availability prompt was opened from *Save Hike with Photos to Files*
 * or *Share Hike with Photos*.
 */
enum class HikeArchiveExportTarget {
    SAVE_TO_FILES,
    SHARE
}

/**
 * Confirmation shown when a photo archive cannot include every photograph on the hike: either some
 * originals are missing (partial export with explicit confirmation) or none are on the device
 * (offering standalone GPX instead of a GPX-only ZIP).
 */
@Immutable
data class HikeArchivePhotosPrompt(
    val target: HikeArchiveExportTarget,
    val availability: HikeArchivePhotoAvailability
) {
    val isPartial: Boolean
        get() = availability.hasIncludedPhotos
}

sealed interface HikeArchivePromptAction {
    data object Confirm : HikeArchivePromptAction
    data object Dismiss : HikeArchivePromptAction
}

sealed interface HikeOfflineAction {
    data object OpenDialog : HikeOfflineAction
    data object DismissDialog : HikeOfflineAction
    data class Download(val countryId: String) : HikeOfflineAction
    data class Retry(val countryId: String) : HikeOfflineAction
    data class Cancel(val countryId: String) : HikeOfflineAction

    /** Deletes the tiles *Auto-Save Tiles* kept for this hike, except those another hike keeps. */
    data object DeleteKeptTiles : HikeOfflineAction
}

/**
 * The map tiles *Auto-Save Tiles* kept around this hike: how many and what they take, whether the
 * map is keeping more as the hiker browses (the switch is on and the map shown keeps tiles), and
 * whether the hike holds as many as one hike may.
 */
@Immutable
data class HikeKeptTilesState(
    val tileCount: Int = 0,
    val bytes: Long = 0L,
    val isSaving: Boolean = false,
    val isAtCap: Boolean = false
) {
    /** The row shows while there is something kept to delete, or something being kept. */
    val isShown: Boolean
        get() = tileCount > 0 || isSaving
}

sealed interface HikeWalkAction {
    data object ToggleWalk : HikeWalkAction
    data class PermissionResult(val grantedFine: Boolean, val grantedCoarse: Boolean) : HikeWalkAction
    data object RequestEndWalk : HikeWalkAction
    data object ConfirmEndWalk : HikeWalkAction
    data object CancelEndWalk : HikeWalkAction
    data object DismissEndRefused : HikeWalkAction
    data object DismissStartRefused : HikeWalkAction
    data class SetAutoFollow(val enabled: Boolean) : HikeWalkAction
    data class SelectTab(val tab: HikeDetailTab) : HikeWalkAction
    data class OpenWalkSummary(val walkId: String) : HikeWalkAction

    /** *Share Picture*: the card of [walkId], the hike's latest walk. */
    data class OpenWalkShare(val walkId: String) : HikeWalkAction
    data object ToggleJunctionWarnings : HikeWalkAction
    data object RetryJunctionSpeech : HikeWalkAction
}

sealed interface HikePlaceAction {
    data class OpenPlace(val placeId: String) : HikePlaceAction
    data class SetShowPlacePins(val enabled: Boolean) : HikePlaceAction
    data object OpenPlacesAround : HikePlaceAction

    /** Start placing a new place where the map is looking, from the hike’s action row. */
    data object AddPlaceOnMap : HikePlaceAction
}

sealed interface HikePhotoAction {
    data class OpenPhoto(val photoId: String) : HikePhotoAction
    data object OpenPhotoDiscovery : HikePhotoAction
    data object TakePhoto : HikePhotoAction
    data object AddPhotosFromLibrary : HikePhotoAction

    /** Finish copying the Commons photos a community import of this hike still owes it. */
    data object RetryMissingCommunityPhotos : HikePhotoAction
}

/**
 * Chip-row actions for the hike sheet: photos and Add Place once the hike has loaded, and the
 * junction warnings toggle while this is the trail being followed.
 *
 * Built anew from each state, so its callbacks are [SendAction]s: they compare by value, the actions
 * of two states that offer the same chips are equal, and the header is left alone.
 */
internal fun HikeDetailUiState.sheetContextActions(
    onWalkAction: (HikeWalkAction) -> Unit,
    onPlaceAction: (HikePlaceAction) -> Unit,
    onPhotoAction: (HikePhotoAction) -> Unit
): SheetContextActions = SheetContextActions(
    showPhotoActions = hike != null,
    onTakePhoto = SendAction(onPhotoAction, HikePhotoAction.TakePhoto),
    onAddPhotosFromLibrary = SendAction(onPhotoAction, HikePhotoAction.AddPhotosFromLibrary),
    showAddPlace = hike != null,
    onAddPlace = SendAction(onPlaceAction, HikePlaceAction.AddPlaceOnMap),
    junctionWarnings = if (isWalkingThisHike && walkSession.isJunctionWarningsOffered) {
        JunctionWarningsAction(
            isEnabled = shownControlValues[HikeControl.JUNCTION_WARNINGS]
                ?: walkSession.isJunctionWarningsEnabled,
            onToggle = SendAction(onWalkAction, HikeWalkAction.ToggleJunctionWarnings),
            speechStatus = walkSession.junctionSpeechStatus,
            coverage = walkSession.junctionCoverage,
            onRetrySpeech = SendAction(onWalkAction, HikeWalkAction.RetryJunctionSpeech)
        )
    } else {
        null
    }
)

/** The choice to hand off a GPX whose encoded bytes or points exceed the import limit. */
enum class HikeGpxLimitPrompt { SAVE, SHARE }

/** Calls [send] with [action]; equal to another that sends the same action to the same place. */
private data class SendAction<A>(private val send: (A) -> Unit, private val action: A) : () -> Unit {
    override fun invoke() = send(action)
}
