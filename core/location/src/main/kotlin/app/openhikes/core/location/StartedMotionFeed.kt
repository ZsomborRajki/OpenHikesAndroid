package app.openhikes.core.location

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The recording's [MotionFeed], saying whether the recording has it started: the one signal its
 * sensors are read under.
 *
 * The recording starts the feed only once its foreground service is confirmed, on start, resume
 * and recovery, after it already says it is capturing; it stops the feed on pause, failure and at
 * the end. The step-count distance evidence ([RecordingDistanceEvidenceSource]) shares the feed's
 * counter registration and follows [isStarted] too, so the two register and release the counter
 * together, and a service that never starts leaves neither reading it.
 */
internal class StartedMotionFeed(private val feed: MotionFeed) : MotionFeed by feed {
    private val started = MutableStateFlow(false)
    val isStarted: StateFlow<Boolean> = started.asStateFlow()

    override fun start() {
        feed.start()
        started.value = true
    }

    override fun stop() {
        started.value = false
        feed.stop()
    }
}
