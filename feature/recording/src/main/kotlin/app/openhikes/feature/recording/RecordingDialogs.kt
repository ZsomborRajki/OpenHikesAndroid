package app.openhikes.feature.recording

import androidx.compose.runtime.Composable
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.ui.components.MotionSensorsDisclosureDialog
import app.openhikes.core.ui.components.RecordingDiscardConfirmationDialog
import app.openhikes.core.ui.components.RecordingStopConfirmDiscardDialog
import app.openhikes.core.ui.components.RecordingStopSaveDialog

@Composable
internal fun RecordingDialogs(
    uiState: RecordingUiState,
    stopNameDraft: () -> String,
    onAction: (RecordingAction) -> Unit
) {
    when (uiState.stopDialogStep) {
        RecordingStopStep.ASK_NAME -> RecordingStopSaveDialog(
            nameDraft = stopNameDraft,
            onNameDraftChange = { onAction(RecordingAction.StopNameChanged(it)) },
            onSave = { onAction(RecordingAction.ConfirmStopSave) },
            onDiscard = { onAction(RecordingAction.ConfirmStopDiscard) },
            onKeepRecording = { onAction(RecordingAction.DismissStopDialog) }
        )
        RecordingStopStep.CONFIRM_DISCARD -> RecordingStopConfirmDiscardDialog(
            onConfirmDiscard = { onAction(RecordingAction.ConfirmStopDiscard) },
            onKeepRecording = { onAction(RecordingAction.DismissStopDialog) }
        )
        RecordingStopStep.END_EMPTY,
        null -> Unit
    }

    if (uiState.showDiscardDialog) {
        RecordingDiscardConfirmationDialog(
            onConfirmDiscard = { onAction(RecordingAction.ConfirmDiscard) },
            onKeepRecording = { onAction(RecordingAction.DismissDiscardDialog) }
        )
    }

    val kept = uiState.session.keptRecording
    if (kept != null && uiState.keptCard.showDiscardDialog) {
        KeptRecordingDiscardDialog(
            kept = kept,
            onConfirm = { onAction(RecordingAction.ConfirmDiscardKeptRecording) },
            onDismiss = { onAction(RecordingAction.DismissDiscardKeptRecording) }
        )
    }

    if (uiState.showMotionAccessDisclosure) {
        MotionSensorsDisclosureDialog(
            onContinue = { onAction(RecordingAction.MotionAccessContinue) },
            onNotNow = { onAction(RecordingAction.MotionAccessNotNow) },
            onDismiss = { onAction(RecordingAction.DismissMotionAccess) }
        )
    }
}
