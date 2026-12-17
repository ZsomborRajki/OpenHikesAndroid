package app.openhikes.core.model

/**
 * What a recording or a trail walk changing state feels like on the phone, named by the moment
 * rather than by the vibration.
 *
 * Each value answers a change the engine has confirmed, never the tap that asked for it: Start
 * waits on a session (and the first fix on GPS), Stop opens a question and saves seconds later,
 * and a write the store refuses leaves the walk as it was. A haptic written into a button would
 * fire on the tap; the hiker with the phone in a pocket is waiting for the answer.
 *
 * A recording's moments are read off its [RecordingPhase] by [forRecording], the way the iOS app
 * reads them off its recorder's phase, but by the engine as it writes each phase, and published as
 * an [ActivityHapticCue]: a collector of the published state can miss a phase passed through. A
 * walk's cues are chosen by the walk engine where each change is confirmed, because a walk's phase
 * moves before its foreground service is known to start, goes absent without saying whether the
 * walk was kept or dropped, and comes back when a walk is restored at launch, none of which a hiker
 * should feel.
 */
enum class ActivityHaptic {
    /** A recording or a walk started. */
    BEGAN,

    /** The recording accepted its first fix: the line is being drawn now. */
    TRACKING_BEGAN,

    /** It stopped being drawn, without ending: by hand, from a notification, or auto-pause. */
    PAUSED,

    /** …and started again. */
    RESUMED,

    /** It is stored and kept. */
    SAVED,

    /** It was thrown away at the hiker's asking, or was too short to keep. */
    DISCARDED,

    /** It could not be started, changed, kept or thrown away. */
    FAILED;

    companion object {
        /**
         * What a recording moving from [from] to [to] feels like, or `null` for nothing, which is the
         * common answer: recovery, acknowledging a failure, and every internal step of a save are
         * silent. A save is told apart from a discard by where it came from, since both end in
         * [RecordingPhase.IDLE] and only a save passes through [RecordingPhase.SAVING].
         */
        fun forRecording(from: RecordingPhase, to: RecordingPhase): ActivityHaptic? = when {
            from == to -> null
            // Answered first, so a failure out of any state, recovery included, is felt.
            to == RecordingPhase.FAILED -> FAILED
            // Nobody asked for a recovery; the recording screen says so in words.
            from == RecordingPhase.RECOVERING || to == RecordingPhase.RECOVERING -> null
            else -> forSettledRecording(from, to)
        }

        private fun forSettledRecording(from: RecordingPhase, to: RecordingPhase): ActivityHaptic? = when (to) {
            RecordingPhase.WAITING_FOR_FIX, RecordingPhase.RECORDING -> intoCapturing(from, to)
            RecordingPhase.PAUSED -> if (from.isCapturingFixes) PAUSED else null
            RecordingPhase.IDLE -> intoIdle(from)
            else -> null
        }

        private fun intoCapturing(from: RecordingPhase, to: RecordingPhase): ActivityHaptic? = when (from) {
            RecordingPhase.IDLE, RecordingPhase.FAILED -> BEGAN
            RecordingPhase.PAUSED -> RESUMED
            RecordingPhase.WAITING_FOR_FIX -> if (to == RecordingPhase.RECORDING) TRACKING_BEGAN else null
            else -> null
        }

        /** Only a save passes through [RecordingPhase.SAVING] on its way to [RecordingPhase.IDLE]. */
        private fun intoIdle(from: RecordingPhase): ActivityHaptic? = when (from) {
            RecordingPhase.SAVING -> SAVED
            RecordingPhase.WAITING_FOR_FIX, RecordingPhase.RECORDING, RecordingPhase.PAUSED -> DISCARDED
            else -> null
        }
    }
}

/**
 * A confirmed recording or walk change for the phone to feel, numbered by its engine so the same
 * cue read again (a later publish, a rotation, a return to the app) is never felt twice. [serial]
 * only grows within a process; a new process starts with no cue.
 */
data class ActivityHapticCue(val serial: Long, val haptic: ActivityHaptic)
