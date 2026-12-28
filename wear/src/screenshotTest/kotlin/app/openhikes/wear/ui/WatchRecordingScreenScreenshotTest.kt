package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.common.watch.WatchWalkVersion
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

/** The climb and the average speed under the buttons, as the hiker has scrolled to them. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingFiguresPreview() {
    WatchRecordingPreview(
        state = WatchScreenshotFixtures.watchWalk().copy(climbMeters = 1_342.0),
        listState = rememberScalingLazyListState(initialCenterItemIndex = CLIMB_ITEM)
    )
}

/** Before the watch can say either: a dash, never 0. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingFiguresMissingPreview() {
    WatchRecordingPreview(
        state = WatchScreenshotFixtures.watchWalk().copy(climbMeters = null, averageSpeedMps = null),
        listState = rememberScalingLazyListState(initialCenterItemIndex = CLIMB_ITEM)
    )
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
        state = WatchRecordingState.Stopped(WatchStopOutcome.Kept("walk-1", 5_230.0)),
        waiting = WaitingWalks(isLoaded = true, waitingIds = listOf("walk-1"))
    )
}

/** The longest sentence a Stop can end with: the phone could not take the hike. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingKeptRejectedPreview() {
    WatchRecordingPreview(
        state = WatchRecordingState.Stopped(WatchStopOutcome.Kept("walk-1", 5_230.0)),
        waiting = WaitingWalks(
            isLoaded = true,
            waitingIds = listOf("walk-1"),
            rejectedVersions = mapOf("walk-1" to WatchWalkVersion("walk-1", "walk-1"))
        )
    )
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchRecordingInterruptedPreview() {
    WatchRecordingPreview(
        WatchRecordingState.Interrupted(
            distanceMeters = 5_230.0,
            stoppedAtEpochMillis = WatchScreenshotFixtures.NOW_EPOCH_MILLIS - TWO_HOURS_MILLIS
        )
    )
}

@Composable
private fun WatchRecordingPreview(
    state: WatchRecordingState,
    waiting: WaitingWalks = WaitingWalks(isLoaded = true),
    isLocationOff: Boolean = false,
    listState: ScalingLazyListState = rememberWatchListState()
) {
    WatchScreenshotHost {
        WatchRecordingScreen(
            state = state,
            distanceUnit = DistanceUnit.METRIC,
            waiting = waiting,
            needsPermission = false,
            actions = WatchRecordingActions(),
            isLocationOff = isLocationOff,
            nowEpochMillis = { WatchScreenshotFixtures.NOW_EPOCH_MILLIS },
            zone = WatchScreenshotFixtures.zone,
            is24Hour = null,
            listState = listState
        )
    }
}

/** The climb's place in the list: after the header, the clock with the distance, and the buttons. */
private const val CLIMB_ITEM = 3

private const val TWO_HOURS_MILLIS = 7_200_000L
