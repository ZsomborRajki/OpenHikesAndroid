package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.wear.WatchScreenPreviews
import app.openhikes.wear.WatchScreenshotFixtures
import app.openhikes.wear.WatchScreenshotHost
import com.android.tools.screenshot.PreviewTest

@PreviewTest
@WatchScreenPreviews
@Composable
fun PhoneRecordingRecordingPreview() {
    PhoneRecordingPreview(WatchScreenshotFixtures.phoneHike(WatchPhoneRecordingState.RECORDING))
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun PhoneRecordingPausedPreview() {
    PhoneRecordingPreview(WatchScreenshotFixtures.phoneHike(WatchPhoneRecordingState.PAUSED))
}

@PreviewTest
@WatchScreenPreviews
@Composable
fun PhoneRecordingOutOfReachPreview() {
    PhoneRecordingPreview(WatchScreenshotFixtures.phoneOutOfReach)
}

@Composable
private fun PhoneRecordingPreview(state: WatchPhoneLinkState) {
    WatchScreenshotHost {
        PhoneRecordingScreen(
            state = state,
            onPress = { _, _ -> },
            onAcknowledgeRefusal = {},
            nowMonotonicMillis = { WatchScreenshotFixtures.NOW_MONOTONIC_MILLIS }
        )
    }
}
