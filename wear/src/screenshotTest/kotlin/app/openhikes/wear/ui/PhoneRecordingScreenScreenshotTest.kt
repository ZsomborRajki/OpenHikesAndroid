package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchCommandWait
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

/** The phone would not pause: the note stands under the title, above the hike it is about. */
@PreviewTest
@WatchScreenPreviews
@Composable
fun PhoneRecordingRefusedPreview() {
    PhoneRecordingPreview(
        WatchScreenshotFixtures.phoneHike(WatchPhoneRecordingState.RECORDING)
            .copy(wait = WatchCommandWait(refusal = WatchCommandRefusal.PHONE_UNREACHABLE))
    )
}

@Composable
private fun PhoneRecordingPreview(state: WatchPhoneLinkState) {
    WatchScreenshotHost {
        PhoneRecordingScreen(
            state = state,
            distanceUnit = DistanceUnit.METRIC,
            onPress = { _, _ -> },
            onAcknowledgeRefusal = {},
            nowMonotonicMillis = { WatchScreenshotFixtures.NOW_MONOTONIC_MILLIS }
        )
    }
}
