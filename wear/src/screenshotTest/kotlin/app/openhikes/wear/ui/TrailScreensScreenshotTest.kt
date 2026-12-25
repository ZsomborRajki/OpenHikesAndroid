package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.WatchScreenPreviews
import app.openhikes.wear.WatchScreenshotFixtures
import app.openhikes.wear.WatchScreenshotHost
import app.openhikes.wear.follow.ShownJunctionCue
import app.openhikes.wear.record.WatchRecordingState
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchHomeFollowingPreview() {
    WatchScreenshotHost {
        WatchHomeScreen(
            watch = WatchRecordingState.Idle(),
            distanceUnit = DistanceUnit.METRIC,
            waitingCount = 0,
            phone = WatchPhoneRecordingDisplay.NotRecording,
            trails = listOf(WatchScreenshotFixtures.loopTrail, WatchScreenshotFixtures.ridgeTrail),
            following = WatchScreenshotFixtures.following(),
            onOpenRecord = {},
            onOpenPhone = {},
            onOpenFollow = {},
            onOpenTrail = {}
        )
    }
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchHomeWatchRecordingPreview() {
    WatchScreenshotHost {
        WatchHomeScreen(
            watch = WatchScreenshotFixtures.watchWalk(),
            distanceUnit = DistanceUnit.METRIC,
            waitingCount = 0,
            phone = WatchPhoneRecordingDisplay.NotRecording,
            trails = listOf(WatchScreenshotFixtures.loopTrail, WatchScreenshotFixtures.ridgeTrail),
            following = null,
            onOpenRecord = {},
            onOpenPhone = {},
            onOpenFollow = {},
            onOpenTrail = {}
        )
    }
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchHomeStorageFullPreview() {
    WatchScreenshotHost {
        WatchHomeScreen(
            watch = WatchRecordingState.Idle(),
            distanceUnit = DistanceUnit.METRIC,
            waitingCount = 0,
            phone = WatchPhoneRecordingDisplay.NotRecording,
            trails = listOf(WatchScreenshotFixtures.loopTrail),
            following = null,
            onOpenRecord = {},
            onOpenPhone = {},
            onOpenFollow = {},
            onOpenTrail = {},
            isStorageFull = true
        )
    }
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailDetailPreview() {
    WatchScreenshotHost {
        TrailDetailScreen(
            trail = WatchScreenshotFixtures.ridgeTrail,
            distanceUnit = DistanceUnit.METRIC,
            isFollowing = false,
            needsPermission = false,
            serviceRefused = false,
            onFollow = {},
            onOpenFollow = {},
            onOpenMap = {},
            onRemove = {}
        )
    }
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailDetailLocationOffPreview() {
    WatchScreenshotHost {
        TrailDetailScreen(
            trail = WatchScreenshotFixtures.loopTrail,
            distanceUnit = DistanceUnit.METRIC,
            isFollowing = false,
            needsPermission = false,
            serviceRefused = false,
            onFollow = {},
            onOpenFollow = {},
            onOpenMap = {},
            onRemove = {},
            locationOff = true
        )
    }
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailFollowJunctionAheadPreview() {
    // The long name, so the heading's full wrap is pinned.
    val state = WatchScreenshotFixtures.following(WatchScreenshotFixtures.ridgeTrail)
    WatchScreenshotHost {
        TrailFollowScreen(
            state = state,
            position = hikerSeen(secondsAgo = 0),
            elapsedRealtimeMillis = WatchScreenshotFixtures::elapsedRealtimeMillis,
            distanceUnit = DistanceUnit.METRIC,
            onOpenMap = {},
            onStop = {},
            onDismissCue = {}
        )
    }
}

/** No fix for a minute: what is left and walked stands, the turn ahead does not. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailFollowLocationLostPreview() {
    WatchScreenshotHost {
        TrailFollowScreen(
            state = WatchScreenshotFixtures.following(),
            position = hikerSeen(secondsAgo = 60),
            elapsedRealtimeMillis = WatchScreenshotFixtures::elapsedRealtimeMillis,
            distanceUnit = DistanceUnit.METRIC,
            onOpenMap = {},
            onStop = {},
            onDismissCue = {}
        )
    }
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailFollowJunctionCuePreview() {
    val cue = ShownJunctionCue(id = 1, cue = JunctionCue(junctionIndex = 0, JunctionManeuver.KEEP_LEFT, 140.0))
    WatchScreenshotHost {
        TrailFollowScreen(
            state = WatchScreenshotFixtures.following(cue = cue),
            position = hikerSeen(secondsAgo = 0),
            elapsedRealtimeMillis = WatchScreenshotFixtures::elapsedRealtimeMillis,
            distanceUnit = DistanceUnit.METRIC,
            onOpenMap = {},
            onStop = {},
            onDismissCue = {}
        )
    }
}

@Composable
private fun hikerSeen(secondsAgo: Int): State<WatchFollowPosition?> = remember {
    mutableStateOf(WatchScreenshotFixtures.hiker(at = GeoCoordinate(47.69, 12.83), secondsAgo = secondsAgo))
}
