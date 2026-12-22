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
    /** The start that waits for Android's answer about location. */
    val locationRequest: String? = null,
    /**
     * Offer Auto-Pause's motion sensors from the sheet's chip row: while a recording is under way
     * (its first fix in, so the location prompt is long answered) with Auto-Pause on, on a phone
     * with a step counter OpenHikes may not read yet, until the hiker has answered once. Nothing
     * is put up by itself: the chip waits for a tap.
     */
    val offerMotionAccess: Boolean = false,
    /** The in-app explanation of what the motion sensors read, shown before Android's prompt. */
    val showMotionAccessDisclosure: Boolean = false,
    /** The hiker chose Continue in the explanation: put up Android's physical activity prompt once. */
    val requestMotionAccess: Boolean = false,
    val places: List<TrailPoint> = emptyList(),
    val pendingOpenPlaceId: String? = null,
    val photos: List<HikePhoto> = emptyList(),
    val pendingOpenPhotoId: String? = null,
    val showAddPlaceTip: Boolean = false,
    /** The kept hike's card ([RecordingSessionState.keptRecording]): its share and discard. */
    val keptCard: KeptRecordingCardState = KeptRecordingCardState()
) {
    val activeHikeId: HikeId?
        get() = session.sessionId?.takeIf { session.isActive }?.let(::HikeId)

    /** The recording under way has a hike photos and places can join. */
    internal val takesKeepsakes: Boolean
        get() = activeHikeId != null && !session.libraryUnavailable

    internal val offersMotionSensors: Boolean
        get() = activeHikeId != null && offerMotionAccess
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

    /** The Motion Sensors chip was tapped: explain what is read before anything is asked. */
    data object OpenMotionAccess : RecordingAction

    /** The hiker chose Continue in the explanation; Android's prompt goes up next. */
    data object MotionAccessContinue : RecordingAction

    /** The hiker chose Not Now: the chip is not offered again, and recording goes on as it is. */
    data object MotionAccessNotNow : RecordingAction

    /** The explanation was closed without an answer (Back, or a tap outside). */
    data object DismissMotionAccess : RecordingAction

    /** Android's prompt is going up; it is not put up again. */
    data object MotionAccessPromptShown : RecordingAction

    /** The hiker answered Android's prompt. */
    data object MotionAccessAnswered : RecordingAction

    /** *Share GPX File* on the kept hike's card: the hike stays kept. */
    data object ShareKeptRecording : RecordingAction

    /** *Discard* on the kept hike's card: asks first. */
    data object RequestDiscardKeptRecording : RecordingAction

    /** The hiker confirmed deleting the kept hike from this device. */
    data object ConfirmDiscardKeptRecording : RecordingAction

    data object DismissDiscardKeptRecording : RecordingAction

    /** *Try again* on the card of a kept hike whose save failed: the save runs again. */
    data object TryAgainKeptRecording : RecordingAction
}

/**
 * Chip-row actions for the recording sheet, offered only while a hike is actually being recorded
 * so photos and places always have a hike to attach to. A recording on a launch that could not open
 * the hike library has none until a later launch saves it, so it offers neither.
 */
internal fun RecordingUiState.sheetContextActions(onAction: (RecordingAction) -> Unit): SheetContextActions =
    SheetContextActions(
        showPhotoActions = takesKeepsakes,
        onTakePhoto = { onAction(RecordingAction.TakePhoto) },
        onAddPhotosFromLibrary = { onAction(RecordingAction.AddPhotosFromLibrary) },
        showAddPlace = takesKeepsakes,
        onAddPlace = { onAction(RecordingAction.AddPlace) },
        showMotionSensors = offersMotionSensors,
        onMotionSensors = { onAction(RecordingAction.OpenMotionAccess) }
    )
