package app.openhikes.core.common.watch

/**
 * Whether an automatic round can send while neither device records. The round lets the watch ask
 * the phone if it has no reading, then checks the result and local recorder after peer discovery,
 * immediately before each message. Rounds the hiker or the phone asked for bypass these checks.
 */
fun interface WatchWalkRecordingCheck {
    suspend fun refreshIfUnknown() = Unit

    fun mayBeRecording(): Boolean
}
