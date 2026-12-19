package app.openhikes.feature.recording

import androidx.compose.runtime.Immutable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.PreparedShareFile
import app.openhikes.core.location.RecordingController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the kept hike's card is doing for the hiker: a share or a discard under way, and what failed. */
@Immutable
data class KeptRecordingCardState(
    val isSharing: Boolean = false,
    val showDiscardDialog: Boolean = false,
    val isDiscarding: Boolean = false,
    val problem: KeptRecordingProblem? = null,
    /** The GPX file written for sharing, waiting for the screen to hand it to Android's share sheet. */
    val pendingShare: PreparedShareFile? = null
) {
    val isBusy: Boolean
        get() = isSharing || isDiscarding || pendingShare != null
}

/** An action on the kept hike's card that did not go through; the hike is as it was. */
enum class KeptRecordingProblem {
    SHARE_FAILED,
    DISCARD_FAILED
}

/**
 * The kept hike's way out, from its card on the recording screen ([RecordingKeptCard]): *Share
 * GPX File* hands the file its save will make to another app and keeps the hike, *Discard* deletes
 * it from the device once the hiker confirms, and *Try again* runs the save again for a hike whose
 * save failed. A recording under way offers none of them: the card only stands where Start would.
 */
internal class KeptRecordingActions(
    private val recordingController: RecordingController,
    private val hikeRepository: HikeRepository,
    private val scope: CoroutineScope
) {
    private val mutableState = MutableStateFlow(KeptRecordingCardState())
    val state: StateFlow<KeptRecordingCardState> = mutableState.asStateFlow()

    /** Writes the kept hike's GPX file into the share cache; nothing of the library is read. */
    fun share() {
        if (mutableState.value.isBusy || recordingController.state.value.keptRecording?.summary == null) return
        mutableState.update { it.copy(isSharing = true, problem = null) }
        scope.launch {
            val exported = recordingController.exportKeptRecording().getOrNull()
            val prepared = exported?.let { hikeRepository.prepareGpxShareFile(it).getOrNull() }
            mutableState.update {
                it.copy(
                    isSharing = false,
                    pendingShare = prepared,
                    problem = if (prepared == null) KeptRecordingProblem.SHARE_FAILED else null
                )
            }
        }
    }

    /** The screen handed the file to the share sheet, or found none to take it. */
    fun onShareSheetOpened(opened: Boolean) {
        mutableState.update {
            it.copy(pendingShare = null, problem = if (opened) null else KeptRecordingProblem.SHARE_FAILED)
        }
    }

    fun requestDiscard() {
        if (mutableState.value.isBusy || recordingController.state.value.keptRecording == null) return
        mutableState.update { it.copy(showDiscardDialog = true, problem = null) }
    }

    fun dismissDiscard() {
        mutableState.update { it.copy(showDiscardDialog = false) }
    }

    /** Deletes the hike the dialog named, and nothing else: a hike kept since is not this one. */
    fun confirmDiscard() {
        val kept = recordingController.state.value.keptRecording
        val wasBusy = mutableState.value.isBusy
        mutableState.update { it.copy(showDiscardDialog = false) }
        if (kept == null || wasBusy) return
        mutableState.update { it.copy(isDiscarding = true, problem = null) }
        scope.launch {
            val discarded = recordingController.discardKeptRecording(kept.sessionId)
            val stillKept = recordingController.state.value.keptRecording == kept
            mutableState.update {
                it.copy(
                    isDiscarding = false,
                    problem = if (!discarded && stillKept) KeptRecordingProblem.DISCARD_FAILED else null
                )
            }
        }
    }

    /** Runs the kept hike's save again, as the next launch would: saved, the card goes. */
    fun tryAgain() {
        if (mutableState.value.isBusy) return
        mutableState.update { it.copy(problem = null) }
        scope.launch { recordingController.recoverOpenSession() }
    }
}
