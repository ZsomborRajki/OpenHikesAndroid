package app.openhikes.feature.recording

import androidx.compose.runtime.Immutable
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.components.SheetContextActions

/**
 * Coarse UI state for live recording chrome and dialogs.
 *
 * High-frequency per-fix [app.openhikes.core.model.RecordingStatsSnapshot] and 1 Hz duration
 * reads are isolated outside this state class so leaf composables recompose without redrawing
 * the entire recording sheet.
 */
@Immutable
data class RecordingUiState(
    val session: RecordingSessionState = RecordingSessionState(),
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val keepScreenAwake: Boolean = false,
    val isSimulatedLocationEnabled: Boolean = false,
    val stopDialogStep: RecordingStopStep? = null,
    val offeredTitle: String = "",
    val stopNameDraft: String = "",
    val showDiscardDialog: Boolean = false,
    val savedHikeId: HikeId? = null,
    val discardCompleted: Boolean = false,
    val discardedHikeId: HikeId? = null,
    val requestLocationPermission: Boolean = false,
    /**
     * Ask once for the physical activity permission Auto-Pause's motion sensors need: true while
     * a recording runs with Auto-Pause on, on a phone with a step counter OpenHikes may not read
     * yet, and the hiker has not been asked before.
     */
    val askForMotionAccess: Boolean = false,
    val places: List<TrailPoint> = emptyList(),
    val pendingOpenPlaceId: String? = null,
    val photos: List<HikePhoto> = emptyList(),
    val pendingOpenPhotoId: String? = null,
    val showAddPlaceTip: Boolean = false
) {
    val activeHikeId: HikeId?
        get() = session.sessionId?.takeIf { session.isActive }?.let(::HikeId)
}

/**
 * User actions dispatched from [RecordingScreen] into [RecordingViewModel].
 */
sealed interface RecordingAction {
    data object Start : RecordingAction
    data class PermissionResult(val grantedFine: Boolean) : RecordingAction
    data object Pause : RecordingAction
    data object Resume : RecordingAction
    data object Stop : RecordingAction
    data class StopNameChanged(val value: String) : RecordingAction
    data object ConfirmStopSave : RecordingAction
    data object ConfirmStopDiscard : RecordingAction
    data object DismissStopDialog : RecordingAction
    data object RequestDiscard : RecordingAction
    data object ConfirmDiscard : RecordingAction
    data object DismissDiscardDialog : RecordingAction
    data object RetrySave : RecordingAction
    data object TryAgain : RecordingAction
    data object DismissFailure : RecordingAction
    data object DismissRecoveryNotice : RecordingAction
    data object DismissAddPlaceTip : RecordingAction
    data object TakePhoto : RecordingAction
    data object AddPhotosFromLibrary : RecordingAction

    /** Start placing a new place at the hiker's latest position, from the sheet's action row. */
    data object AddPlace : RecordingAction

    /** The system prompt for motion sensor access is going up; it is not put up again. */
    data object MotionAccessAsked : RecordingAction

    /** The hiker answered the motion sensor prompt. */
    data object MotionAccessAnswered : RecordingAction
}

/**
 * Chip-row actions for the recording sheet, offered only while a hike is actually being recorded
 * so photos and places always have a hike to attach to.
 */
internal fun RecordingUiState.sheetContextActions(onAction: (RecordingAction) -> Unit): SheetContextActions {
    val isRecordingHike = activeHikeId != null
    return SheetContextActions(
        showPhotoActions = isRecordingHike,
        onTakePhoto = { onAction(RecordingAction.TakePhoto) },
        onAddPhotosFromLibrary = { onAction(RecordingAction.AddPhotosFromLibrary) },
        showAddPlace = isRecordingHike,
        onAddPlace = { onAction(RecordingAction.AddPlace) }
    )
}
