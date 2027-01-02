package app.openhikes.core.model

/**
 * Active recording or trail walk represented by the floating Map Activity Capsule whenever
 * its own screen is not currently on top of the navigation stack.
 */
sealed interface MapActivity {
    /** An active GPS recording session. Always outranks [Walk]. */
    data object Recording : MapActivity

    /** An active or paused trail-following walk along [hikeId]. */
    data class Walk(val hikeId: HikeId) : MapActivity
}

/**
 * Pause or resume toggle action offered by the Map Activity Capsule.
 */
enum class CapsulePauseControl {
    PAUSE,
    RESUME
}

/**
 * Coarse control configuration rendered by the Map Activity Capsule, changing only on phase
 * or navigation transitions — never per GPS fix or timer tick.
 *
 * Carries the rendered [recordingSessionId] or [walkKey] so delayed button taps are validated
 * against the exact session or walk the user saw before any controller mutation runs.
 */
data class MapActivityCapsuleControls(
    val activity: MapActivity,
    val offersStop: Boolean,
    val pause: CapsulePauseControl?,
    val recordingSessionId: String? = null,
    val walkKey: AskedWalkKey? = null
)

/**
 * Outcome of settling whether an active recording can save, needs discard confirmation, or ends
 * empty, bound to the exact [sessionId] evaluated under the recording engine lock. [typedName] is the
 * name the hiker typed at an earlier Stop that could not be written, for the name question to hold.
 */
data class SettledRecordingStop(val sessionId: String, val step: RecordingStopStep, val typedName: String? = null)

/**
 * Atomic outcome of trying to silently discard a session that was previously classified as
 * [RecordingStopStep.END_EMPTY], re-evaluated under the recording engine lock so a GPS fix or
 * keepsake added after settling can never be silently dropped.
 */
sealed interface EmptySessionDiscardResult {
    data object Discarded : EmptySessionDiscardResult

    data class NotEmpty(val currentStep: RecordingStopStep) : EmptySessionDiscardResult

    /** Nothing was discarded: the session changed or was busy. */
    data object StaleOrBusy : EmptySessionDiscardResult

    /**
     * The session was empty, but deleting its journal or draft failed; it now waits as
     * [RecordingFailure.Discard] until the discard is tried again.
     */
    data object CleanupFailed : EmptySessionDiscardResult
}

/**
 * Pure domain rules determining when the Map Activity Capsule is visible, which activity
 * owns it, and which controls are offered.
 */
object MapActivityCapsulePolicy {
    /**
     * Resolves which activity the capsule represents, or `null` when no activity is active or
     * the active activity’s own screen is already on top.
     *
     * Recording always outranks trail following on every surface.
     */
    fun resolveActivity(
        recordingActive: Boolean,
        recordingOnTop: Boolean,
        walkedHikeId: HikeId?,
        hikeOnTop: HikeId?
    ): MapActivity? = when {
        recordingActive -> if (recordingOnTop) null else MapActivity.Recording
        walkedHikeId == null || hikeOnTop == walkedHikeId -> null
        else -> MapActivity.Walk(walkedHikeId)
    }

    /**
     * Returns whether the capsule should offer Pause, Resume, or neither for a recording phase.
     *
     * While a newly started recording is still waiting for a location permission prompt and has
     * no backing session yet (`hasSession == false`), no Pause button is offered.
     */
    fun pauseControl(phase: RecordingPhase, hasSession: Boolean): CapsulePauseControl? = when (phase) {
        RecordingPhase.WAITING_FOR_FIX -> if (hasSession) CapsulePauseControl.PAUSE else null
        RecordingPhase.RECORDING -> CapsulePauseControl.PAUSE
        RecordingPhase.PAUSED -> CapsulePauseControl.RESUME
        RecordingPhase.IDLE,
        RecordingPhase.RECOVERING,
        RecordingPhase.SAVING,
        RecordingPhase.FAILED -> null
    }

    /**
     * Returns whether the capsule should offer Pause or Resume for an active walk phase.
     */
    fun pauseControl(phase: TrailWalkPhase?): CapsulePauseControl? = when (phase) {
        TrailWalkPhase.FOLLOWING -> CapsulePauseControl.PAUSE
        TrailWalkPhase.PAUSED -> CapsulePauseControl.RESUME
        null -> null
    }

    /**
     * Resolves the full capsule button configuration, or `null` when the capsule should stand down.
     */
    @Suppress("LongParameterList")
    fun resolveControls(
        recordingActive: Boolean,
        recordingOnTop: Boolean,
        recordingPhase: RecordingPhase,
        recordingStoppable: Boolean,
        recordingHasSession: Boolean,
        walkedHikeId: HikeId?,
        walkPhase: TrailWalkPhase?,
        hikeOnTop: HikeId?,
        recordingSessionId: String? = null,
        walkStartedAtEpochMillis: Long? = null
    ): MapActivityCapsuleControls? {
        val activeWalkId = if (walkPhase != null) walkedHikeId else null
        return when (val activity = resolveActivity(recordingActive, recordingOnTop, activeWalkId, hikeOnTop)) {
            null -> null
            MapActivity.Recording -> MapActivityCapsuleControls(
                activity = MapActivity.Recording,
                offersStop = recordingStoppable,
                pause = pauseControl(recordingPhase, recordingHasSession),
                recordingSessionId = recordingSessionId
            )
            is MapActivity.Walk -> MapActivityCapsuleControls(
                activity = activity,
                offersStop = true,
                pause = pauseControl(walkPhase),
                walkKey = walkStartedAtEpochMillis?.let { AskedWalkKey(activity.hikeId, it) }
            )
        }
    }
}

/**
 * Uniquely identifies an active walk instance so a delayed End confirmation cannot end a
 * different walk that started while the confirmation dialog was open.
 */
data class AskedWalkKey(val hikeId: HikeId, val startedAtEpochMillis: Long)

/**
 * Immutable state machine for the recording Stop / Name / Discard confirmation flow, pinning
 * [askedSessionId] so an answer given after that recording ended never affects a later session.
 */
data class RecordingStopPromptState(
    val step: RecordingStopStep? = null,
    val offeredTitle: String = "",
    val nameDraft: String = "",
    val isConfirmingDiscard: Boolean = false,
    val askedSessionId: String? = null
) {
    val isShowingAnyDialog: Boolean
        get() = step != null || isConfirmingDiscard

    /**
     * Returns `true` only while the currently active recording still matches the session for
     * which this prompt was raised.
     */
    fun isStillAskedFor(currentSessionId: String?): Boolean =
        askedSessionId != null && askedSessionId == currentSessionId

    /** Asks for a name, holding [typedName] when the hiker gave one before, or else [offeredTitle]. */
    fun openForName(sessionId: String?, offeredTitle: String, typedName: String? = null): RecordingStopPromptState =
        RecordingStopPromptState(
            step = RecordingStopStep.ASK_NAME,
            offeredTitle = offeredTitle,
            nameDraft = typedName ?: offeredTitle,
            isConfirmingDiscard = false,
            askedSessionId = sessionId
        )

    /**
     * This prompt while the recording under way can still take its answer, or none: the recording may be saved or
     * discarded elsewhere meanwhile. A discard can still be confirmed once a Stop has failed.
     */
    fun whileAnswerable(currentSessionId: String?, isStoppable: Boolean): RecordingStopPromptState {
        val asksName = step == RecordingStopStep.ASK_NAME
        val isOver = askedSessionId != null && (askedSessionId != currentSessionId || (asksName && !isStoppable))
        return if (isOver) dismiss() else this
    }

    fun openConfirmDiscardForShortRecording(sessionId: String?): RecordingStopPromptState = RecordingStopPromptState(
        step = RecordingStopStep.CONFIRM_DISCARD,
        offeredTitle = "",
        nameDraft = "",
        isConfirmingDiscard = false,
        askedSessionId = sessionId
    )

    /**
     * Transitions from the name dialog’s *Discard* action to the explicit discard confirmation
     * dialog while keeping [askedSessionId] anchored to the original recording.
     */
    fun discardInstead(): RecordingStopPromptState = copy(
        step = null,
        isConfirmingDiscard = true
    )

    fun updateNameDraft(draft: String): RecordingStopPromptState = copy(nameDraft = draft)

    fun dismiss(): RecordingStopPromptState = RecordingStopPromptState()
}

/**
 * Immutable state machine for the trail-walk End confirmation and refusal alerts raised from
 * the Map Activity Capsule, pinning [askedWalk] against stale answers.
 */
data class WalkEndPromptState(
    val isAskingEnd: Boolean = false,
    val isEndRefused: Boolean = false,
    val refusedPhase: TrailWalkPhase? = null,
    val askedWalk: AskedWalkKey? = null
) {
    val isShowingAnyDialog: Boolean
        get() = isAskingEnd || isEndRefused || refusedPhase != null

    /**
     * Returns `true` only while the active walk still matches the trail and start timestamp for
     * which the End confirmation was opened.
     */
    fun isStillAskedFor(currentWalk: AskedWalkKey?): Boolean = askedWalk != null && askedWalk == currentWalk

    fun openAskEnd(walk: AskedWalkKey): WalkEndPromptState = copy(
        isAskingEnd = true,
        isEndRefused = false,
        askedWalk = walk
    )

    fun dismissAskEnd(): WalkEndPromptState = copy(
        isAskingEnd = false,
        askedWalk = null
    )

    fun showEndRefused(): WalkEndPromptState = copy(
        isAskingEnd = false,
        isEndRefused = true,
        askedWalk = null
    )

    fun dismissEndRefused(): WalkEndPromptState = copy(isEndRefused = false)

    fun showRefusedPhase(phase: TrailWalkPhase): WalkEndPromptState = copy(refusedPhase = phase)

    fun dismissRefusedPhase(): WalkEndPromptState = copy(refusedPhase = null)
}

/**
 * Navigation outcome of a recording or walk that ended from the Map Activity Capsule, or of a walk
 * that ended by itself on any screen.
 */
sealed interface ActivityEnding {
    /** A recording was saved into [hikeId] and should open its Hike Detail screen. */
    data class RecordingSaved(val hikeId: HikeId) : ActivityEnding

    /**
     * A recording stopped on a launch that could not open the hike library and was kept on the
     * device to be saved later. There is no hike to open yet: the Recording screen says so.
     */
    data object RecordingKept : ActivityEnding

    /** A recording draft was discarded; its draft-scoped screens and Recording screen should close. */
    data class RecordingDiscarded(val hikeId: HikeId?) : ActivityEnding

    /** A trail walk covered enough distance to be saved and should open its Walk Summary screen. */
    data class WalkKept(val hikeId: HikeId, val walkId: String) : ActivityEnding

    /** A walk that ended with no End tapped. Nobody asked for its summary, so it replaces no other screen. */
    sealed interface WalkEndedItself : ActivityEnding {
        val hikeId: HikeId
        val walkId: String
    }

    /** The walk reached its trail's end: its summary opens over My Hikes or the trail's own screen. */
    data class TrailFinished(override val hikeId: HikeId, override val walkId: String) : WalkEndedItself

    /** The trail's line changed under the walk: its summary opens over the trail's own screen only. */
    data class TrailRedrawn(override val hikeId: HikeId, override val walkId: String) : WalkEndedItself
}

/**
 * One-shot consumed navigation event carrying an [ActivityEnding] and monotonic [token].
 */
data class ActivityEndingEvent(val token: Long, val ending: ActivityEnding)
