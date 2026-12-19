package app.openhikes.core.model

/**
 * Projected control state for the Android Quick Settings recording tile.
 *
 * Mirrors the single-authority rule shared with the Home Screen widget: both active and paused
 * recordings offer *Stop Hike*, idle offers *Start Hike*, and in-flight transitions wait cleanly.
 * A recording whose final save failed offers *Retry Save*: its draft and journal are kept, and the
 * retry (or an explicit discard) lives on the recording screen, so the tile opens it rather than
 * presenting the failed session as a paused hike to stop again.
 */
enum class HikeRecordingControlState {
    IDLE,
    RECORDING,
    PAUSED,
    SAVE_FAILED,
    BUSY;

    val offersStart: Boolean
        get() = this == IDLE

    val offersStop: Boolean
        get() = this == RECORDING || this == PAUSED

    companion object {
        fun fromSnapshot(snapshot: SharedRecordingSnapshot?): HikeRecordingControlState = when {
            snapshot == null -> IDLE
            snapshot.isCapturingFixes -> RECORDING
            else -> PAUSED
        }

        fun fromPhase(
            phase: RecordingPhase,
            hasSession: Boolean,
            canRetrySave: Boolean = false
        ): HikeRecordingControlState = when (phase) {
            RecordingPhase.IDLE -> IDLE
            RecordingPhase.WAITING_FOR_FIX,
            RecordingPhase.RECORDING -> RECORDING
            RecordingPhase.PAUSED -> PAUSED
            RecordingPhase.SAVING,
            RecordingPhase.RECOVERING -> BUSY
            RecordingPhase.FAILED -> when {
                !hasSession -> IDLE
                canRetrySave -> SAVE_FAILED
                else -> PAUSED
            }
        }
    }
}

/**
 * What the Quick Settings tile drew: its [controlState] and the recording it drew it for
 * ([sessionId], null when it drew none). A tap carries both, so a Stop drawn for one recording
 * never ends another that started while the tap waited for an unlock or for recovery.
 */
data class HikeRecordingTilePresentation(val controlState: HikeRecordingControlState, val sessionId: String? = null)

/**
 * Result of toggling hike recording from a Quick Settings tile or background shortcut.
 */
sealed interface QuickSettingsToggleOutcome {
    data class StoppedSaved(val hikeId: HikeId) : QuickSettingsToggleOutcome

    data object StoppedEmpty : QuickSettingsToggleOutcome

    /**
     * The recording stopped on a launch that could not open the hike library, so it was kept on the
     * device rather than saved, for the first launch that can save it. There is no hike yet: the
     * tile opens the recording screen, which says so, and the watch says it in its own words.
     */
    data object StoppedKept : QuickSettingsToggleOutcome

    /**
     * Starting a `location` foreground service requires a visible foreground Activity on modern
     * Android even when fine location permission is already granted; the tile hands off via a
     * trusted non-exported trampoline Activity.
     */
    data object NeedsForegroundStart : QuickSettingsToggleOutcome

    data class NeedsWalkEndConfirmation(val walkTitle: String) : QuickSettingsToggleOutcome

    data object NeedsDiscardConfirmation : QuickSettingsToggleOutcome

    /**
     * The recording's final save failed and its draft is kept for a retry; the tile opens the
     * recording screen, where the hiker can retry the save or discard the recording.
     */
    data object NeedsSaveRetry : QuickSettingsToggleOutcome

    /**
     * The hiker's discard could not delete the recording's journal or draft; the tile opens the
     * recording screen, where Try Again finishes the discard.
     */
    data object NeedsDiscardRetry : QuickSettingsToggleOutcome

    /**
     * A tap presented as Stop settled recovery (or ran after recovery) and found no active
     * recording: any stale stored snapshot was cleared and the tile refreshes to Start instead of
     * starting a new recording.
     */
    data object AlreadyStopped : QuickSettingsToggleOutcome

    data object BusyFinishing : QuickSettingsToggleOutcome

    /**
     * A stop asked for one recording found another: the one it was meant for has ended. Only a
     * caller that names the recording it means (a paired watch, or a tile tap on the Stop it drew
     * for one recording) is ever answered this.
     */
    data object RecordingChanged : QuickSettingsToggleOutcome

    data class Failed(val message: String) : QuickSettingsToggleOutcome
}
