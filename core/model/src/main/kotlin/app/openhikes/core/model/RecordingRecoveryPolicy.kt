package app.openhikes.core.model

/**
 * Whether a recording whose process ended goes on without asking the hiker, on the phone and on the
 * watch: it was running, not paused, and what it last recorded is no older than a break they would
 * not have noticed.
 */
object RecordingRecoveryPolicy {
    private const val RECENT_MILLIS = 300_000L

    fun goesOnByItself(isPaused: Boolean, lastRecordedAtEpochMillis: Long, nowEpochMillis: Long): Boolean =
        !isPaused && isRecent(lastRecordedAtEpochMillis, nowEpochMillis)

    fun isRecent(lastRecordedAtEpochMillis: Long, nowEpochMillis: Long): Boolean =
        nowEpochMillis - lastRecordedAtEpochMillis < RECENT_MILLIS
}
