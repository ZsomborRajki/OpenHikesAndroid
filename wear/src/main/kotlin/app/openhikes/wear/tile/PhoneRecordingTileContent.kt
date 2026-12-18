package app.openhikes.wear.tile

import android.content.res.Resources
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter

/**
 * The words on the tile, decided apart from how ProtoLayout draws them.
 *
 * The tile offers Pause or Resume and nothing more. Stop asks a question the hiker answers in the
 * app, so the tile's other way in is to open it.
 *
 * The [title] is one line, so it holds a word that fits a small watch in every language: the
 * hike's state, or the app's name above a sentence that says why there is no hike to show. The
 * tile is the "Hike on your phone" tile and its button says what it does on the phone, so no title
 * repeats "on your phone".
 */
data class PhoneRecordingTileContent(
    val title: String,
    val headline: String,
    val detail: String?,
    val primaryAction: WatchRecordingAction?,
    val primaryLabel: String,
    val primaryDescription: String,
    val isClockRunning: Boolean
) {
    companion object {
        fun from(
            resources: Resources,
            state: WatchPhoneLinkState,
            nowMonotonicMillis: Long
        ): PhoneRecordingTileContent {
            val openLabel = resources.getString(R.string.tile_open)
            return when (val display = state.display) {
                is WatchPhoneRecordingDisplay.Active -> active(resources, state, display, nowMonotonicMillis)
                WatchPhoneRecordingDisplay.Checking -> idle(
                    title = resources.getString(R.string.app_name),
                    headline = resources.getString(R.string.phone_checking),
                    openLabel = openLabel
                )
                WatchPhoneRecordingDisplay.OutOfReach -> idle(
                    title = resources.getString(R.string.app_name),
                    headline = resources.getString(R.string.phone_out_of_reach_body),
                    openLabel = openLabel
                )
                WatchPhoneRecordingDisplay.NotRecording -> idle(
                    title = resources.getString(R.string.app_name),
                    headline = resources.getString(R.string.phone_not_recording_body),
                    openLabel = openLabel
                )
            }
        }

        private fun idle(title: String, headline: String, openLabel: String) = PhoneRecordingTileContent(
            title = title,
            headline = headline,
            detail = null,
            primaryAction = null,
            primaryLabel = openLabel,
            primaryDescription = openLabel,
            isClockRunning = false
        )

        private fun active(
            resources: Resources,
            state: WatchPhoneLinkState,
            display: WatchPhoneRecordingDisplay.Active,
            nowMonotonicMillis: Long
        ): PhoneRecordingTileContent {
            val recording = display.recording
            val distance = WatchFigureFormatter.distance(resources, recording.distanceMeters, recording.distanceUnit)
            val trail = WatchFigureFormatter.trailLine(resources, recording)
            val refusal = state.wait.refusal?.let { WatchFigureFormatter.refusal(resources, it) }
            val pending = display.pendingAction
            val action = display.primaryAction.takeIf { pending == null }
            val label = when {
                pending == WatchRecordingAction.PAUSE -> R.string.action_pausing
                pending == WatchRecordingAction.RESUME -> R.string.action_resuming
                pending == WatchRecordingAction.STOP -> R.string.action_stopping
                display.isPaused -> R.string.action_resume
                else -> R.string.action_pause
            }
            return PhoneRecordingTileContent(
                title = resources.getString(
                    if (display.isPaused) R.string.tile_paused_title else R.string.tile_recording_title
                ),
                headline = WatchFigureFormatter.minutes(resources, display.held.elapsedSecondsAt(nowMonotonicMillis)),
                detail = refusal ?: listOfNotNull(distance, trail).joinToString(separator = " · "),
                primaryAction = action,
                primaryLabel = resources.getString(label),
                primaryDescription = resources.getString(
                    if (display.isPaused) R.string.action_resume_description else R.string.action_pause_description
                ),
                isClockRunning = !display.isPaused
            )
        }
    }
}
