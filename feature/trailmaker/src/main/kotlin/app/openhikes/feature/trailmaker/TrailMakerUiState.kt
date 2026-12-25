package app.openhikes.feature.trailmaker

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteElevationSummary
import app.openhikes.core.model.TrailDraftRefusal
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailStopPlacementHint
import app.openhikes.core.model.TrailStopRecent
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailStopSearchResult
import app.openhikes.core.model.TrailTravelMode

/**
 * Which stop slot the stop search sheet was opened to fill or replace.
 */
@Immutable
sealed interface TrailStopSearchTarget {
    val landsOnAnEnd: Boolean

    data class Open(val role: TrailStopRole) : TrailStopSearchTarget {
        override val landsOnAnEnd: Boolean = true
    }

    data class Existing(val waypointId: String, val role: TrailStopRole) : TrailStopSearchTarget {
        override val landsOnAnEnd: Boolean = role != TrailStopRole.Start
    }

    data object NewStop : TrailStopSearchTarget {
        override val landsOnAnEnd: Boolean = true
    }
}

/**
 * Immutable row model rendered inside the Trail Maker stop list.
 */
@Immutable
data class TrailStopRowItem(
    val slotId: String,
    val position: Int,
    val isOpen: Boolean,
    val waypointId: String?,
    val role: TrailStopRole,
    val name: String,
    val distanceMeters: Double,
    val arrivingSnap: TrailLegSnap?,
    val pointNumber: Int?,
    val canMoveUp: Boolean,
    val canMoveDown: Boolean,
    val heightMeters: Double? = null
)

/**
 * *Back to Start* under a route long enough to be a loop: the row that closes it, and once it is
 * closed the row that stands for the way back. A fact about the route rather than a stop, so it is
 * no row of the reordering list.
 */
@Immutable
data class TrailReturnRowState(
    val isClosed: Boolean,
    val loopDistanceMeters: Double = 0.0,
    val wayBackSnap: TrailLegSnap? = null
)

/**
 * Immutable state for the active Stop Search sheet.
 */
@Immutable
data class TrailStopSearchUiState(
    val target: TrailStopSearchTarget,
    val query: String = "",
    val prefill: String = "",
    val results: List<TrailStopSearchResult> = emptyList(),
    val isSearching: Boolean = false,
    /** Why the last search has no places to show, or `null` while it has, or none was made. */
    val failure: MapSearchFailureReason? = null,
    val recents: List<TrailStopRecent> = emptyList(),
    val myLocationAvailable: Boolean = false,
    val myLocationDenied: Boolean = false
)

/**
 * Immutable state for the active Place Card sheet (for a dropped pin or a placed stop).
 */
@Immutable
data class TrailPlaceCardState(
    val isDroppedPin: Boolean,
    val waypointId: String?,
    val role: TrailStopRole?,
    /** The stop's or the found place's name; blank for a dropped pin nothing names. */
    val title: String,
    val offersClosingLoop: Boolean = false,
    val placementHint: TrailStopPlacementHint? = null,
    val nameForStop: String,
    val distanceAlongRouteMeters: Double?,
    val coordinate: GeoCoordinate,
    val address: String?,
    val preferredLegEnds: TrailLegEnds?,
    val heightMeters: Double? = null,
    /** The found place this card is about, or `null` for a dropped pin or a stop. */
    val placeId: String? = null,
    val placeSymbol: TrailPlaceSymbol? = null,
    /** The Commons photo this card is about, or `null`. */
    val photo: TrailPlaceCardPhoto? = null
) {
    val isFoundPlace: Boolean
        get() = placeId != null

    val isPhoto: Boolean
        get() = photo != null
}

/**
 * The Wikimedia Commons photo at the head of a photo's card: the picture, who took it and under
 * which license, and where it stands among the photos taken at the same spot, which the card pages
 * through.
 */
@Immutable
data class TrailPlaceCardPhoto(
    val photoId: String,
    val filePath: String?,
    val capturedAtEpochMillis: Long,
    val credit: CommonsPhotoCredit,
    val position: Int = 1,
    val count: Int = 1,
    val previousPhotoId: String? = null,
    val nextPhotoId: String? = null
)

/**
 * One spot *Search This Area* found photos at, as the Trail Maker sheet lists it, so TalkBack and
 * Switch Access reach every photo pin.
 */
@Immutable
data class TrailFoundPhotoRow(
    val groupId: String,
    val coverPhotoId: String,
    val coverFilePath: String?,
    val count: Int,
    val capturedAtEpochMillis: Long,
    /** Whether the line passes the spot now, and so whether Save keeps its photos with the trail. */
    val isOnTheLine: Boolean
)

/**
 * One place *Search This Area* found, as the Trail Maker sheet lists it: every pin on the map has a
 * row here too, so TalkBack and Switch Access reach each place and its *Add Stop*.
 */
@Immutable
data class TrailFoundPlaceRow(
    val id: String,
    val name: String,
    val symbol: TrailPlaceSymbol?,
    /** Whether the line passes it now, and so whether Save keeps it with the trail. */
    val isOnTheLine: Boolean
)

/**
 * The maker's *Search This Area* section: the kinds asked for, what the last search said, and the
 * places it found that the map shows.
 */
@Immutable
data class TrailMakerPlacesState(
    val isAvailable: Boolean = false,
    val shownSymbols: Set<TrailPlaceSymbol> = TrailPointQuery.searchableSymbols.toSet(),
    val failedSymbols: Set<TrailPlaceSymbol> = emptySet(),
    val photoSaveFailed: Boolean = false,
    val isSearching: Boolean = false,
    val canSearchArea: Boolean = false,
    val notice: TrailPlaceSearchNotice? = null,
    val rows: List<TrailFoundPlaceRow> = emptyList(),
    /** Whether this launch can ask Commons, and so offers the *Photos* chip. */
    val photosAvailable: Boolean = false,
    val photosShown: Boolean = true,
    val photoRows: List<TrailFoundPhotoRow> = emptyList()
)

/**
 * Why Trail Maker could not load the stored draft on this device, keeping editing frozen so
 * nothing overwrites the unseen draft until the hiker retries, explicitly starts fresh, or leaves.
 */
enum class TrailDraftRestoreFailure {
    /** Storage refused to read the stored draft; retrying may succeed. */
    READ_FAILED,

    /** The stored draft could not be decoded; preserved untouched until the hiker decides. */
    MALFORMED
}

/**
 * Which way of leaving Trail Maker could not write the stored draft, so the hiker stays with the
 * drawing and Try Again finishes the same step.
 */
enum class TrailDraftCloseFailure {
    /** Keep for Later could not write the drawing, so reopening would show an older one. */
    KEEP_FOR_LATER,

    /** Keep for Later is unavailable because this launch is running on temporary storage. */
    KEEP_FOR_LATER_TEMPORARY,

    /** Discard could not clear the stored drawing, so it would come back next time. */
    DISCARD,

    /** The trail is in My Hikes, but its drawing could not be cleared from Trail Maker. */
    CLEAR_AFTER_SAVE
}

@Immutable
data class PendingTrailPlaceShare(val title: String, val body: String)

/**
 * Coarse UI state rendered by [TrailMakerScreen].
 */
@Immutable
data class TrailMakerUiState(
    val travelMode: TrailTravelMode = TrailTravelMode.HIKING,
    val rows: List<TrailStopRowItem> = emptyList(),
    val returnRow: TrailReturnRowState? = null,
    val distanceMeters: Double = 0.0,
    val travelTimeSeconds: Double? = null,
    val elevationSummary: RouteElevationSummary? = null,
    val isMeasuringElevation: Boolean = false,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val canBeSaved: Boolean = false,
    val isEmpty: Boolean = true,
    val canSnapToPaths: Boolean = false,
    val snapsToPaths: Boolean = true,
    val drawing: Boolean = false,
    val routeColoring: RouteColoring = RouteColoring.Default,
    val showsColoringSection: Boolean = false,
    val isElevationColoringAvailable: Boolean = false,
    val hasColoringSaveError: Boolean = false,
    val isRouting: Boolean = false,
    val hasRetryableLegs: Boolean = false,
    val worstLegSnap: TrailLegSnap? = null,
    val isRestoring: Boolean = false,
    val restoreFailure: TrailDraftRestoreFailure? = null,
    /** Start New Trail could not clear the unreadable drawing, which was left as it was. */
    val startFreshFailed: Boolean = false,
    val isTemporaryStorage: Boolean = false,
    /** Storage refused the latest change to the drawing, so leaving has to write it first. */
    val isDrawingUnstored: Boolean = false,
    val isSaving: Boolean = false,
    val isClosing: Boolean = false,
    val closeFailure: TrailDraftCloseFailure? = null,
    /** The trail is saved as this hike, for the screen to open and then say so. */
    val savedHikeId: HikeId? = null,
    /** Trail Maker is done without a hike to open: the screen closes and then says so. */
    val closeCompleted: Boolean = false,
    /**
     * A save or a close stopped with the drawing still here, and the screen has yet to show why: a
     * request that waited for it stays to see that. One made later leaves as Back does.
     */
    val hasUnseenStop: Boolean = false,
    val showCloseDialog: Boolean = false,
    val showNameDialog: Boolean = false,
    /** When the hiker began naming the trail: the time an unnamed one is saved under. */
    val namingStartedAtEpochMillis: Long? = null,
    val refusal: TrailDraftRefusal? = null,
    /**
     * A save stopped because part of the line follows no mapped path, which the hiker had not been
     * told: the worst of those legs as it was then. An offline area that lands meanwhile can give
     * the leg a path, which does not answer the question.
     */
    val savePathWarning: TrailLegSnap? = null,
    val placeCard: TrailPlaceCardState? = null,
    val pendingPlaceShare: PendingTrailPlaceShare? = null,
    val showPlaceShareFailure: Boolean = false,
    val activeTip: FirstRunTip? = null,
    /** A leg drawn without a path now follows one from an offline area that finished downloading. */
    val followsPathsFromOfflineMaps: Boolean = false,
    val places: TrailMakerPlacesState = TrailMakerPlacesState()
) {
    /**
     * A save or a close is under way, or done with the screen still to go. A save waiting for paths
     * would end with the screen, and a refusal would have nowhere to show, so Back waits for it.
     */
    val holdsBack: Boolean
        get() = isSaving || isClosing

    val isEditingEnabled: Boolean
        get() = !isRestoring && restoreFailure == null && !isSaving && !isClosing
}

/**
 * User intents emitted from [TrailMakerScreen] and its modal sheets/dialogs.
 */
sealed interface TrailMakerAction {
    data class SelectTravelMode(val mode: TrailTravelMode) : TrailMakerAction

    data object ToggleDrawing : TrailMakerAction

    data class ToggleSnapToPaths(val enabled: Boolean) : TrailMakerAction

    data class SelectRouteColoring(val coloring: RouteColoring) : TrailMakerAction

    data object RetryRefusedLegs : TrailMakerAction

    data class OpenStopSearch(val target: TrailStopSearchTarget) : TrailMakerAction

    data object CloseStopSearch : TrailMakerAction

    data class UpdateSearchQuery(val query: String) : TrailMakerAction

    data class PickSearchResult(val result: TrailStopSearchResult) : TrailMakerAction

    data class PickRecentStop(val recent: TrailStopRecent) : TrailMakerAction

    data object PickMyLocation : TrailMakerAction

    data class RemoveRecentStop(val id: String) : TrailMakerAction

    data class DeleteStop(val waypointId: String) : TrailMakerAction

    data class MoveStop(val waypointId: String, val delta: Int) : TrailMakerAction

    sealed interface PlaceShare : TrailMakerAction

    data object ClosePlaceCard : TrailMakerAction

    data class SharePlace(val title: String, val body: String) : PlaceShare

    data class PlaceShareSheetResult(val opened: Boolean) : PlaceShare

    data object DismissPlaceShareFailure : PlaceShare

    data object AddStopFromPlaceCard : TrailMakerAction

    /** *Search This Area*: the found places, their kinds, and opening one's card. */
    sealed interface Places : TrailMakerAction

    data class TogglePlaceKind(val symbol: TrailPlaceSymbol, val visible: Boolean) : Places

    data object RetryPlaceKindSaves : Places

    data object DismissPlaceKindSaveError : Places

    data class OpenFoundPlace(val placeId: String) : Places

    /** The *Photos* chip: whether *Search This Area* asks Wikimedia Commons too. */
    data class SetPhotosShown(val shown: Boolean) : Places

    /** Opens a found photo's card, or pages to another photo taken at the same spot. */
    data class OpenFoundPhoto(val photoId: String) : Places

    data object RemoveDroppedPin : TrailMakerAction

    data class RemoveStopFromPlaceCard(val waypointId: String) : TrailMakerAction

    /** Closing the route into a loop, or opening it again. */
    sealed interface Loop : TrailMakerAction

    data class SetReturnsToStart(val returns: Boolean) : Loop

    data object CloseLoopFromPlaceCard : Loop

    data object DismissCloseDialog : TrailMakerAction

    data object OpenSaveDialog : TrailMakerAction

    data class UpdateNameDraft(val value: String) : TrailMakerAction

    data object DismissNameDialog : TrailMakerAction

    data object DismissRefusal : TrailMakerAction

    /** An answer to [TrailMakerUiState.savePathWarning]. */
    sealed interface PathWarning : TrailMakerAction

    /** *Save Anyway*: the save goes on with the line as it is drawn. */
    data object SaveWithoutPath : PathWarning

    /** *Try Again*: the refused legs are asked for once more, and the save goes on from there. */
    data object RetryPathsAndSave : PathWarning

    /** *Show on Map*: back to the drawing, with the legs that follow no path framed. */
    data object ShowLegsWithoutPath : PathWarning

    data object DismissPathWarning : PathWarning

    data object DismissCloseFailure : TrailMakerAction

    data object RetryRestore : TrailMakerAction

    data object StartFreshAfterRestoreFailure : TrailMakerAction

    data class DismissTip(val tip: FirstRunTip) : TrailMakerAction
}
