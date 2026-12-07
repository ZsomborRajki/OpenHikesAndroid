package app.openhikes.core.model

/**
 * Projected control state for the Android Quick Settings recording tile.
 *
 * Mirrors the single-authority rule shared with the Home Screen widget: both active and paused
 * recordings offer *Stop Hike*, idle offers *Start Hike*, and in-flight transitions wait cleanly.
 */
enum class HikeRecordingControlState {
    IDLE,
    RECORDING,
    PAUSED,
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

        fun fromPhase(phase: RecordingPhase, hasSession: Boolean): HikeRecordingControlState = when (phase) {
            RecordingPhase.IDLE -> IDLE
            RecordingPhase.WAITING_FOR_FIX,
            RecordingPhase.RECORDING -> RECORDING
            RecordingPhase.PAUSED -> PAUSED
            RecordingPhase.SAVING,
            RecordingPhase.RECOVERING -> BUSY
            RecordingPhase.FAILED -> if (hasSession) PAUSED else IDLE
        }
    }
}

/**
 * Result of toggling hike recording from a Quick Settings tile or background shortcut.
 */
sealed interface QuickSettingsToggleOutcome {
    data class StoppedSaved(val hikeId: HikeId) : QuickSettingsToggleOutcome

    data object StoppedEmpty : QuickSettingsToggleOutcome

    /**
     * Starting a `location` foreground service requires a visible foreground Activity on modern
     * Android even when fine location permission is already granted; the tile hands off via a
     * trusted non-exported trampoline Activity.
     */
    data object NeedsForegroundStart : QuickSettingsToggleOutcome

    data class NeedsWalkEndConfirmation(val walkTitle: String) : QuickSettingsToggleOutcome

    data object NeedsDiscardConfirmation : QuickSettingsToggleOutcome

    data object BusyFinishing : QuickSettingsToggleOutcome

    data class Failed(val message: String) : QuickSettingsToggleOutcome
}
