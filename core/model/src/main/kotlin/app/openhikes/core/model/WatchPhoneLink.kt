package app.openhikes.core.model

/**
 * Whether the watch can talk to OpenHikes on the phone.
 */
enum class WatchPhoneReach {
    /** Nothing asked yet: a cold start before the first check. */
    UNKNOWN,

    /** Asked the phone for its reading and waiting for it. */
    CHECKING,

    /** The phone answered, or stayed silent while in reach (nothing is recording there). */
    IN_REACH,

    /** No nearby phone with OpenHikes. */
    OUT_OF_REACH
}

/**
 * The watch's whole picture of the phone's recording: one reading at most, and the button waiting
 * on it. Every surface on the watch (its app, its tile, its ongoing activity) draws from this one
 * value, so they cannot disagree.
 */
data class WatchPhoneLinkState(
    val reach: WatchPhoneReach = WatchPhoneReach.UNKNOWN,
    val held: HeldPhoneRecording? = null,
    val wait: WatchCommandWait = WatchCommandWait()
) {
    val display: WatchPhoneRecordingDisplay
        get() {
            val current = held
            return when {
                current != null && current.recording.isActive ->
                    WatchPhoneRecordingDisplay.Active(held = current, pendingAction = wait.pendingAction)
                reach == WatchPhoneReach.OUT_OF_REACH -> WatchPhoneRecordingDisplay.OutOfReach
                current == null && reach != WatchPhoneReach.IN_REACH -> WatchPhoneRecordingDisplay.Checking
                else -> WatchPhoneRecordingDisplay.NotRecording
            }
        }

    /** The watch asked the phone for its reading. What it already holds stays until replaced. */
    fun checking(): WatchPhoneLinkState =
        if (reach == WatchPhoneReach.IN_REACH && held != null) this else copy(reach = WatchPhoneReach.CHECKING)

    /** A reading arrived from the phone, by push or as part of an answer. */
    fun received(reading: WatchPhoneRecording, atMonotonicMillis: Long): WatchPhoneLinkState {
        val current = held
        val kept = reading.reading(holding = current?.recording)
        val nextHeld = if (current != null && kept === current.recording) {
            current
        } else {
            val continued = current?.takeIf {
                it.recording.isActive &&
                    kept.isActive &&
                    kept.recordingToken != null &&
                    kept.recordingToken == it.recording.recordingToken
            }
            HeldPhoneRecording(
                recording = kept,
                receivedAtMonotonicMillis = atMonotonicMillis,
                heldSinceMonotonicMillis = continued?.heldSinceMonotonicMillis ?: atMonotonicMillis
            )
        }
        return copy(reach = WatchPhoneReach.IN_REACH, held = nextHeld)
    }

    fun answered(answer: WatchCommandAnswer, atMonotonicMillis: Long): WatchPhoneLinkState {
        val waited = copy(wait = wait.receive(answer))
        return when (answer) {
            is WatchCommandAnswer.Answered -> waited.received(answer.outcome.recording, atMonotonicMillis)
            is WatchCommandAnswer.Undelivered -> waited
        }
    }

    /**
     * The phone was asked and said nothing in time. A phone in reach with OpenHikes recording always
     * answers, because its recorder keeps the app's process alive; silence means nothing is running.
     */
    fun silent(): WatchPhoneLinkState =
        if (reach == WatchPhoneReach.CHECKING) copy(reach = WatchPhoneReach.IN_REACH) else this

    /** The phone went out of reach. An out-of-range reading is not a current one. */
    fun phoneLost(): WatchPhoneLinkState =
        WatchPhoneLinkState(reach = WatchPhoneReach.OUT_OF_REACH, held = null, wait = wait.phoneLost())

    /** Lets go of a reading the phone stopped renewing. */
    fun expiredAt(nowMonotonicMillis: Long): WatchPhoneLinkState =
        if (held?.isExpiredAt(nowMonotonicMillis) == true) copy(held = null) else this
}

/**
 * What a watch surface shows about the phone's recording.
 */
sealed interface WatchPhoneRecordingDisplay {
    data object Checking : WatchPhoneRecordingDisplay

    data object OutOfReach : WatchPhoneRecordingDisplay

    data object NotRecording : WatchPhoneRecordingDisplay

    data class Active(val held: HeldPhoneRecording, val pendingAction: WatchRecordingAction?) :
        WatchPhoneRecordingDisplay {
        val recording: WatchPhoneRecording
            get() = held.recording

        val isPaused: Boolean
            get() = recording.state == WatchPhoneRecordingState.PAUSED

        /** Pause while recording, Resume while paused. Stop is always the second button. */
        val primaryAction: WatchRecordingAction
            get() = if (isPaused) WatchRecordingAction.RESUME else WatchRecordingAction.PAUSE

        /** Every button waits while one press is in flight. */
        val acceptsPresses: Boolean
            get() = pendingAction == null
    }
}
