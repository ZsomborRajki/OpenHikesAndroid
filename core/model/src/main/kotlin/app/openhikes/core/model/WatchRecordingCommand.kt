package app.openhikes.core.model

/**
 * A button on the watch that drives the phone's recording.
 *
 * There is no Start. Android forbids starting a `location` foreground service from the background,
 * and the phone is in a pocket when the watch asks, so a hike is started on the phone, or recorded
 * on the watch alone (`WatchWalk`).
 */
enum class WatchRecordingAction(val wireKey: String) {
    PAUSE("pause"),
    RESUME("resume"),
    STOP("stop");

    companion object {
        fun fromWireKey(key: String): WatchRecordingAction? = entries.firstOrNull { it.wireKey == key }
    }
}

/**
 * One press, on its way to the phone. [id] tells one press from another, so an answer is matched
 * to the press that earned it and a late answer never ends a newer wait. [recordingToken] is the
 * [WatchPhoneRecording.recordingToken] of the reading the hiker pressed it on; the phone acts only
 * when that is still the recording it runs.
 */
data class WatchRecordingCommand(val id: String, val action: WatchRecordingAction, val recordingToken: String? = null) {
    companion object {
        const val SCHEMA_VERSION = 1
    }
}

/**
 * Why a press did not do what it said. Rendered by the watch in its own words.
 */
enum class WatchCommandRefusal(val wireKey: String?) {
    /** Nothing is recording on the phone, so there is nothing to pause, resume, or stop. */
    NO_ACTIVE_RECORDING("noActiveRecording"),

    /** The phone is saving or recovering a hike and cannot take a button yet. */
    BUSY_FINISHING("busyFinishing"),

    /**
     * The press was made on a recording the phone has since ended, or on a reading that named none:
     * acting on whatever runs now could stop a hike the hiker never saw on the wrist.
     */
    RECORDING_CHANGED("recordingChanged"),

    /**
     * The phone needs the hiker: a short hike with photos or places to confirm discarding, a
     * failed save, or a Resume that Android allows only with the app on screen. That conversation
     * belongs on the phone's screen, not the wrist.
     */
    FINISH_ON_PHONE("finishOnPhone"),

    /**
     * Stop ended the recording, but the phone could not open its saved hikes this launch, so it
     * keeps the hike on the phone and saves it at a launch that can: the press stopped without the
     * save the watch's Stop promised.
     *
     * It has no wire key of its own: it travels as [RECORDING_CHANGED] with a flag a watch from
     * before it ignores, so that watch says the hike ended on the phone, which is true
     * (`WatchLinkCodec.encodeOutcome`).
     */
    KEPT_UNSAVED(null),

    /**
     * The watch's own: no answer came back. Never sent by the phone, so it has no wire key, and it
     * says nothing about what the phone's recorder is doing.
     */
    PHONE_UNREACHABLE(null),

    /**
     * The watch's own: a tile button tapped after the tile's process was recreated, so the tap can
     * no longer be matched to what the tile showed. Never sent by the phone.
     */
    STALE_BUTTON(null);

    companion object {
        fun fromWireKey(key: String): WatchCommandRefusal? =
            entries.firstOrNull { it.wireKey != null && it.wireKey == key }
    }
}

/**
 * What the phone did about a command. Always carries the resulting reading, refused or not, so
 * every answer corrects the watch's screen and not only the ones that worked.
 */
data class WatchCommandOutcome(
    val commandId: String,
    val recording: WatchPhoneRecording,
    val refusal: WatchCommandRefusal? = null
) {
    companion object {
        const val SCHEMA_VERSION = 1
    }
}

/**
 * The end of a command's wait: the phone's answer, or the watch's failure to get one.
 *
 * Only the phone can say a recording stopped. A failure to hear back carries no reading, so a
 * dropped Pause never hides a hike that is still running on the phone.
 */
sealed interface WatchCommandAnswer {
    val commandId: String
    val refusal: WatchCommandRefusal?

    /** The reading to hold once this answer lands over [holding]. */
    fun reading(holding: WatchPhoneRecording?): WatchPhoneRecording?

    data class Answered(val outcome: WatchCommandOutcome) : WatchCommandAnswer {
        override val commandId: String
            get() = outcome.commandId

        override val refusal: WatchCommandRefusal?
            get() = outcome.refusal

        override fun reading(holding: WatchPhoneRecording?): WatchPhoneRecording =
            outcome.recording.reading(holding = holding)
    }

    data class Undelivered(override val commandId: String) : WatchCommandAnswer {
        override val refusal: WatchCommandRefusal
            get() = WatchCommandRefusal.PHONE_UNREACHABLE

        override fun reading(holding: WatchPhoneRecording?): WatchPhoneRecording? = holding
    }
}

/**
 * The button waiting for the phone's answer, and the refusal the hiker has not read yet.
 *
 * Every button is disabled while one press waits: the phone answers one command at a time, and a
 * Stop sent while a Pause is in flight would be issued against a state neither press saw.
 *
 * [refusedCommandId] is the press [refusal] answers, which tells the same refusal of two presses
 * apart; `null` for a refusal that answers none ([staleTap]).
 */
data class WatchCommandWait(
    val pending: WatchRecordingCommand? = null,
    val refusal: WatchCommandRefusal? = null,
    val refusedCommandId: String? = null
) {
    val pendingAction: WatchRecordingAction?
        get() = pending?.action

    /**
     * The hiker pressed [action]: returns the new wait and the command to send, or `null` while
     * another press is still waiting. Send the returned command unchanged; its id is what its
     * answer is matched on.
     */
    fun press(
        action: WatchRecordingAction,
        id: String,
        recordingToken: String?
    ): Pair<WatchCommandWait, WatchRecordingCommand>? {
        if (pending != null) return null
        val command = WatchRecordingCommand(id = id, action = action, recordingToken = recordingToken)
        return WatchCommandWait(pending = command, refusal = null) to command
    }

    /**
     * An answer arrived. Only the answer to the press still waiting ends the wait or says anything
     * to the hiker; any other is late and returns this wait unchanged.
     */
    fun receive(answer: WatchCommandAnswer): WatchCommandWait = if (pending != null && pending.id == answer.commandId) {
        WatchCommandWait(
            pending = null,
            refusal = answer.refusal,
            refusedCommandId = answer.commandId.takeIf { answer.refusal != null }
        )
    } else {
        this
    }

    /** The phone went out of reach: no answer worth waiting for is coming. */
    fun phoneLost(): WatchCommandWait = copy(pending = null)

    fun acknowledgeRefusal(): WatchCommandWait = copy(refusal = null, refusedCommandId = null)

    /** A tap that can no longer be matched to a press says so, unless a press is waiting. */
    fun staleTap(): WatchCommandWait =
        if (pending != null) this else WatchCommandWait(refusal = WatchCommandRefusal.STALE_BUTTON)
}
