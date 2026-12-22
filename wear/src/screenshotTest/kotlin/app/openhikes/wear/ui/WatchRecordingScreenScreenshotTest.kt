package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.WatchScreenPreviews
import app.openhikes.wear.WatchScreenshotFixtures
import app.openhikes.wear.WatchScreenshotHost
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchStartRefusal
import app.openhikes.wear.record.WatchStopOutcome
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingRecordingPreview() {
    WatchRecordingPreview(WatchScreenshotFixtures.watchWalk())
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingPausedPreview() {
    WatchRecordingPreview(WatchScreenshotFixtures.watchWalk(isPaused = true))
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingAutoPausedPreview() {
    WatchRecordingPreview(WatchScreenshotFixtures.watchWalk(isPaused = true).copy(isAutoPaused = true))
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingPausedStorageFullPreview() {
    WatchRecordingPreview(WatchScreenshotFixtures.watchWalk(isPaused = true).copy(storageFull = true))
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingPausedLocationOffPreview() {
    WatchRecordingPreview(
        state = WatchScreenshotFixtures.watchWalk(isPaused = true).copy(locationUnavailable = true),
        isLocationOff = true
    )
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingStartLocationOffPreview() {
    WatchRecordingPreview(state = WatchRecordingState.Idle(WatchStartRefusal.LOCATION_OFF), isLocationOff = true)
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingIdleWaitingPreview() {
    WatchRecordingPreview(
        state = WatchRecordingState.Idle(),
        waiting = WaitingWalks(isLoaded = true, waitingIds = listOf("walk-0", "walk-1"))
    )
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingKeptPreview() {
    WatchRecordingPreview(
        state = WatchRecordingState.Stopped(WatchStopOutcome.Kept("walk-1", 5_230.0, DistanceUnit.METRIC)),
        waiting = WaitingWalks(isLoaded = true, waitingIds = listOf("walk-1"))
    )
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingInterruptedPreview() {
    WatchRecordingPreview(
        WatchRecordingState.Interrupted(
            distanceMeters = 5_230.0,
            distanceUnit = DistanceUnit.METRIC,
            stoppedAtEpochMillis = WatchScreenshotFixtures.NOW_EPOCH_MILLIS - TWO_HOURS_MILLIS
        )
    )
}

@Composable
private fun WatchRecordingPreview(
    state: WatchRecordingState,
    waiting: WaitingWalks = WaitingWalks(isLoaded = true),
    isLocationOff: Boolean = false
) {
    WatchScreenshotHost {
        WatchRecordingScreen(
            state = state,
            waiting = waiting,
            needsPermission = false,
            actions = WatchRecordingActions(),
            isLocationOff = isLocationOff,
            nowEpochMillis = { WatchScreenshotFixtures.NOW_EPOCH_MILLIS },
            zone = WatchScreenshotFixtures.zone,
            is24Hour = null
        )
    }
}

private const val TWO_HOURS_MILLIS = 7_200_000L
