package app.openhikes.core.common.watch

/**
 * Whether a hike is being recorded now on the watch or on its phone, as [WatchWalkSender] asks
 * before each message of a round nobody asked for: the background retry's attempts, the process's
 * own retries, and the phone coming back in reach. Rounds the hiker or the phone asked for do not
 * ask it. On the watch it may take a few seconds when the watch has not heard from the phone, which
 * it then asks; a fake in tests.
 */
fun interface WatchWalkRecordingCheck {
    suspend fun isRecording(): Boolean
}
