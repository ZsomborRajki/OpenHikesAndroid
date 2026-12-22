package app.openhikes.core.testing.android

import app.openhikes.core.location.RecordingServiceBridge
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory [RecordingServiceBridge] fake counting foreground-service start/stop requests.
 */
@Singleton
class FakeRecordingServiceBridge @Inject constructor() : RecordingServiceBridge {
    var ensureStartedCount: Int = 0
        private set

    var stopServiceCount: Int = 0
        private set

    var isServiceRunning: Boolean = false
        private set

    /** Runs in place of Android's answer to each start; it refuses one by throwing. */
    var onEnsureStarted: (suspend () -> Unit)? = null

    /** Runs as the service is stopped, such as its destruction. */
    var onStopService: (() -> Unit)? = null

    override suspend fun ensureStarted() {
        ensureStartedCount += 1
        onEnsureStarted?.invoke()
        isServiceRunning = true
    }

    override fun stopService() {
        stopServiceCount += 1
        isServiceRunning = false
        onStopService?.invoke()
    }
}
