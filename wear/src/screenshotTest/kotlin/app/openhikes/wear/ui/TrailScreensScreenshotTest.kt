package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.WatchScreenPreviews
import app.openhikes.wear.WatchScreenshotFixtures
import app.openhikes.wear.WatchScreenshotHost
import app.openhikes.wear.follow.ShownJunctionCue
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@WatchScreenPreviews
@Composable
fun WatchHomeFollowingPreview() {
    WatchScreenshotHost {
        WatchHomeScreen(
            phone = WatchPhoneRecordingDisplay.NotRecording,
            trails = listOf(WatchScreenshotFixtures.loopTrail, WatchScreenshotFixtures.ridgeTrail),
            following = WatchScreenshotFixtures.following(),
            onOpenPhone = {},
            onOpenFollow = {},
            onOpenTrail = {}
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
            isFollowing = false,
            needsPermission = false,
            onFollow = {},
            onOpenFollow = {},
            onRemove = {}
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
        TrailFollowScreen(state = state, onStop = {}, onDismissCue = {})
    }
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun TrailFollowJunctionCuePreview() {
    val cue = ShownJunctionCue(id = 1, cue = JunctionCue(junctionIndex = 0, JunctionManeuver.KEEP_LEFT, 140.0))
    WatchScreenshotHost {
        TrailFollowScreen(state = WatchScreenshotFixtures.following(cue = cue), onStop = {}, onDismissCue = {})
    }
}
