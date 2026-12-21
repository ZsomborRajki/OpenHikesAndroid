package app.openhikes.core.model

/**
 * What prompted the phone to consider sending the watch a reading.
 */
enum class WatchMirrorTrigger {
    /** The recorder's coarse state moved: started, paused, resumed, stopped. */
    STATE_CHANGE,

    /** The publisher's periodic check while a recording runs. */
    TICK,

    /** The watch asked for the current reading: its app came on screen, or its tile was shown. */
    WATCH_REQUEST
}

/**
 * When the phone sends its recording to the watch, and when it stays quiet.
 *
 * - **A state change always goes**, at once. The ongoing activity and the tile need to know a hike
 *   started or paused even when nobody is looking at the watch.
 * - **Figures go only while the watch is looking**, at most every [UPDATE_FLOOR_MILLIS]. The watch
 *   looks by asking ([WatchMirrorTrigger.WATCH_REQUEST]), which opens a [WATCHING_LEASE_MILLIS]
 *   lease its app renews while on screen. A watch in a pocket costs a message per state change.
 * - **An unchanged walk goes again every [KEEPALIVE_MILLIS]**, so a watch can let go of a phone
 *   that stopped talking ([HeldPhoneRecording.isExpiredAt]).
 * - **Dedupe compares which recording a reading is of**, as well as what it shows. A recording
 *   stopped before its first fix and another started from the phone read the same; without the
 *   session the watch would keep counting the first one's clock.
 * - **A command forgets the baseline** ([afterCommand]). A reply can be lost while the watch stays
 *   in reach, so the next check sends the state again rather than trusting the reply arrived.
 */
data class WatchMirrorPublication(
    private val lastSent: WatchPhoneRecording? = null,
    private val lastSentSessionId: String? = null,
    private val lastSentAtMillis: Long? = null,
    private val watchingUntilMillis: Long? = null,
    private val mustResend: Boolean = false,
    private val recordingSinceLastIdlePush: Boolean = false
) {
    fun isWatching(nowMillis: Long): Boolean = watchingUntilMillis != null && nowMillis < watchingUntilMillis

    /** Remember an active recording even when its readings cannot reach the watch. */
    fun observed(reading: WatchPhoneRecording): WatchMirrorPublication =
        if (reading.isActive && !recordingSinceLastIdlePush) copy(recordingSinceLastIdlePush = true) else this

    /** Marks the first idle push after a recording so even a fresh watch process can act on its end. */
    fun marksRecordingEnd(reading: WatchPhoneRecording): Boolean = recordingSinceLastIdlePush && !reading.isActive

    fun shouldPublish(
        reading: WatchPhoneRecording,
        sessionId: String?,
        nowMillis: Long,
        trigger: WatchMirrorTrigger
    ): Boolean {
        val previous = lastSent
        val sentAt = lastSentAtMillis
        return when {
            trigger == WatchMirrorTrigger.WATCH_REQUEST || mustResend || marksRecordingEnd(reading) -> true
            // A phone idle since startup has no fresh state to push.
            previous == null || sentAt == null -> reading.isActive
            previous.state != reading.state || lastSentSessionId != sessionId -> true
            !reading.isActive -> false
            // The keepalive is owed whatever the figures do, or a walk that keeps gaining distance
            // with nobody looking would let the watch's last reading expire.
            trigger == WatchMirrorTrigger.TICK && nowMillis - sentAt >= KEEPALIVE_MILLIS -> true
            !previous.matchesFigures(reading) ->
                trigger == WatchMirrorTrigger.STATE_CHANGE ||
                    (isWatching(nowMillis) && nowMillis - sentAt >= UPDATE_FLOOR_MILLIS)
            else -> false
        }
    }

    fun published(reading: WatchPhoneRecording, sessionId: String?, nowMillis: Long): WatchMirrorPublication = copy(
        lastSent = reading,
        lastSentSessionId = sessionId,
        lastSentAtMillis = nowMillis,
        mustResend = false,
        recordingSinceLastIdlePush = reading.isActive
    )

    /** The watch asked: it is looking, and it gets the current reading whatever it last saw. */
    fun watchRequested(nowMillis: Long): WatchMirrorPublication = copy(
        watchingUntilMillis = nowMillis + WATCHING_LEASE_MILLIS,
        mustResend = true
    )

    fun afterCommand(): WatchMirrorPublication = copy(mustResend = true)

    companion object {
        /** The Live Update's floor, and the same argument: nothing on a walk changes faster. */
        const val UPDATE_FLOOR_MILLIS: Long = 20_000L

        const val KEEPALIVE_MILLIS: Long = 5 * 60_000L

        /** Renewed every [WATCH_REQUEST_INTERVAL_MILLIS] while the watch app is on screen. */
        const val WATCHING_LEASE_MILLIS: Long = 90_000L

        const val WATCH_REQUEST_INTERVAL_MILLIS: Long = 60_000L
    }
}
