package app.openhikes.core.model

/**
 * Whether the watch can talk to OpenHikes on the phone.
 */
enum class WatchPhoneReach {
    /** Nothing asked yet: a cold start before the first check. */
    UNKNOWN,

    /** Asked the phone for its reading, with no answer to go by until it comes. */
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
 *
 * Asked again, the phone's last answer stays on screen until the next one replaces it, so
 * [display] alone does not say that an ask is out: [isAwaitingAnswer] does, for whoever must not act
 * on an answer about to be replaced, above all a Start on the watch.
 */
data class WatchPhoneLinkState(
    val reach: WatchPhoneReach = WatchPhoneReach.UNKNOWN,
    val held: HeldPhoneRecording? = null,
    val wait: WatchCommandWait = WatchCommandWait(),
    /** An ask is out that neither the phone nor its silence has answered yet. */
    val isAwaitingAnswer: Boolean = false,
    /** When the phone, or its silence, last answered, on the watch's own monotonic clock. */
    val answeredAtMonotonicMillis: Long? = null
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

    /**
     * Whether there is an answer to go by. "Out of reach" stands until a phone is found. What the
     * phone, or its silence, said counts for as long as a reading of its is believed
     * ([HeldPhoneRecording.EXPIRY_MILLIS]): this morning's "not recording" says nothing of now.
     */
    fun isSettledAt(nowMonotonicMillis: Long): Boolean = when (reach) {
        WatchPhoneReach.OUT_OF_REACH -> true
        WatchPhoneReach.IN_REACH ->
            answeredAtMonotonicMillis != null &&
                nowMonotonicMillis - answeredAtMonotonicMillis < HeldPhoneRecording.EXPIRY_MILLIS
        WatchPhoneReach.UNKNOWN, WatchPhoneReach.CHECKING -> false
    }

    /**
     * The watch asks the phone for its reading. A settled answer ([isSettledAt]) stays until the new
     * one replaces it.
     */
    fun checking(atMonotonicMillis: Long): WatchPhoneLinkState {
        val current = expiredAt(atMonotonicMillis)
        return current.copy(
            reach = if (current.isSettledAt(atMonotonicMillis)) current.reach else WatchPhoneReach.CHECKING,
            isAwaitingAnswer = true
        )
    }

    /**
     * The link took the ask, so a phone is in reach. That alone replaces "out of reach"; what it
     * records is for its answer to say.
     */
    fun phoneFound(): WatchPhoneLinkState = if (reach == WatchPhoneReach.OUT_OF_REACH) {
        copy(reach = WatchPhoneReach.CHECKING, isAwaitingAnswer = true)
    } else {
        this
    }

    /**
     * A reading arrived from the phone, by push or as part of an answer. Any that is not older than
     * the one held says what the phone does now, and so answers an ask that is out.
     */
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
        val isCurrent = kept === reading
        return copy(
            reach = WatchPhoneReach.IN_REACH,
            held = nextHeld,
            isAwaitingAnswer = isAwaitingAnswer && !isCurrent,
            answeredAtMonotonicMillis = if (isCurrent) atMonotonicMillis else answeredAtMonotonicMillis
        )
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
     * A hike held is still shown until its reading expires.
     */
    fun silent(atMonotonicMillis: Long): WatchPhoneLinkState = if (isAwaitingAnswer) {
        copy(
            reach = WatchPhoneReach.IN_REACH,
            isAwaitingAnswer = false,
            answeredAtMonotonicMillis = atMonotonicMillis
        )
    } else {
        this
    }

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
