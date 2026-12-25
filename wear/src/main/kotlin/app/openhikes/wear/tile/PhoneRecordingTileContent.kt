package app.openhikes.wear.tile

import android.content.res.Resources
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchGlanceOrder
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.record.WatchRecordingState

/**
 * The words on the tile, decided apart from how ProtoLayout draws them.
 *
 * The tile shows the hike this watch records, if it records one: the watch is the only place to
 * stop it, so it outranks the phone's there. Otherwise it shows the phone's while that records, and
 * else a walk of the watch's that waits on the hiker ([needsHiker]: interrupted when the app died,
 * not readable, or not saved), whose button opens the app on it, one tap from Continue and Save.
 * It offers Pause or Resume and nothing more. Stop asks a question the hiker answers in the app,
 * so the tile's other way in is to open it.
 *
 * The [title] is one line, so it holds a few words that fit a small watch in every language: which
 * device records and whether it is paused, that the watch's walk paused itself, or the app's name
 * above a sentence that says why there is no hike to show. The [detail] under the clock is the walk's
 * distance, or why a press did nothing, and the walk's [trail] follows it only where the whole line
 * fits the screen ([TileDetailLine]), which the layout knows and these words do not. [watchWalkId] names the
 * watch's own walk when the button acts on it.
 *
 * [spoken] is what TalkBack reads for all of it but the button, once and in the order it is drawn:
 * what records, in full words where the title has only room for a few (`Recording on your phone`
 * for `On phone`), the clock and the distance in the phone's spoken words (`1 hour 5 minutes,
 * 5.4 kilometers`), and the trail's name whole, whether or not the screen has room to draw it. The
 * tile's clock is a text fixed when the tile is drawn and drawn again each minute, never a clock
 * ProtoLayout ticks, so the spoken one, read from the same moment, says the minute it shows.
 */
data class PhoneRecordingTileContent(
    val title: String,
    val headline: String,
    val detail: String?,
    val primaryAction: WatchRecordingAction?,
    val primaryLabel: String,
    val primaryDescription: String,
    val isClockRunning: Boolean,
    val spoken: String,
    val trail: String? = null,
    val watchWalkId: String? = null,
    val phoneRecordingToken: String? = null,
    val opensWatchWalk: Boolean = watchWalkId != null
) {
    companion object {
        /**
         * What [WatchGlanceOrder] puts first, a phone reading too old to believe left out. A trail
         * followed on the watch is not on the tile.
         */
        fun from(
            resources: Resources,
            watch: WatchRecordingState,
            state: WatchPhoneLinkState,
            distanceUnit: DistanceUnit,
            nowMonotonicMillis: Long,
            nowEpochMillis: Long
        ): PhoneRecordingTileContent {
            val believed = state.expiredAt(nowMonotonicMillis)
            val phone = from(resources, believed, distanceUnit, nowMonotonicMillis)
            return WatchGlanceOrder.first(
                watchRecording = (watch as? WatchRecordingState.Active)
                    ?.let { fromWatch(resources, it, distanceUnit, nowEpochMillis) },
                phoneRecording = phone.takeIf { believed.display is WatchPhoneRecordingDisplay.Active },
                watchFollow = null,
                waitingHike = watch.takeIf { it.needsHiker }?.let { waitingOnHiker(resources, it, distanceUnit) }
            ) ?: phone
        }

        /** Whether [this] is a walk of the watch's that waits for the hiker to carry it on or end it. */
        val WatchRecordingState.needsHiker: Boolean
            get() = this is WatchRecordingState.Interrupted ||
                this is WatchRecordingState.Unreadable ||
                this is WatchRecordingState.Unsaved

        /** A walk of the watch's [watch] that waits on the hiker, opening the app on it. */
        fun waitingOnHiker(
            resources: Resources,
            watch: WatchRecordingState,
            distanceUnit: DistanceUnit
        ): PhoneRecordingTileContent {
            val openLabel = resources.getString(R.string.tile_open)
            val title = resources.getString(R.string.app_name)
            val headline = resources.getString(
                if (watch is WatchRecordingState.Unsaved) {
                    R.string.record_unsaved_title
                } else {
                    R.string.record_interrupted_title
                }
            )
            val walkedMeters = when (watch) {
                is WatchRecordingState.Interrupted -> watch.distanceMeters
                is WatchRecordingState.Unsaved -> watch.distanceMeters
                else -> null
            }
            return PhoneRecordingTileContent(
                title = title,
                headline = headline,
                detail = walkedMeters?.let { WatchFigureFormatter.distance(resources, it, distanceUnit) },
                primaryAction = null,
                primaryLabel = openLabel,
                primaryDescription = openLabel,
                isClockRunning = false,
                spoken = spokenParts(
                    title,
                    headline,
                    walkedMeters?.let { WatchFigureFormatter.spokenDistance(resources, it, distanceUnit) }
                ),
                opensWatchWalk = true
            )
        }

        fun fromWatch(
            resources: Resources,
            active: WatchRecordingState.Active,
            distanceUnit: DistanceUnit,
            nowEpochMillis: Long
        ): PhoneRecordingTileContent {
            val elapsedSeconds = active.clock.activeMillisAt(nowEpochMillis) / MILLIS_PER_SECOND
            // The app can ask for location, start the service, or say that the storage is full; the
            // tile can do none of them.
            val opensToResume = active.resumesInApp
            val primaryAction = when {
                opensToResume -> null
                active.isPaused -> WatchRecordingAction.RESUME
                else -> WatchRecordingAction.PAUSE
            }
            return PhoneRecordingTileContent(
                title = resources.getString(
                    when {
                        active.isAutoPaused -> R.string.tile_watch_auto_paused_title
                        active.isPaused -> R.string.tile_watch_paused_title
                        else -> R.string.tile_watch_recording_title
                    }
                ),
                headline = WatchFigureFormatter.minutes(resources, elapsedSeconds),
                detail = WatchFigureFormatter.distance(resources, active.distanceMeters, distanceUnit),
                trail = active.trailName,
                primaryAction = primaryAction,
                primaryLabel = resources.getString(
                    when {
                        opensToResume -> R.string.tile_open
                        active.isPaused -> R.string.action_resume
                        else -> R.string.action_pause
                    }
                ),
                primaryDescription = resources.getString(
                    when {
                        opensToResume -> R.string.tile_open
                        active.isPaused -> R.string.watch_action_resume_description
                        else -> R.string.watch_action_pause_description
                    }
                ),
                isClockRunning = !active.isPaused,
                spoken = spokenParts(
                    resources.getString(active.title),
                    // The other two name the watch themselves.
                    resources.getString(R.string.record_on_this_watch).takeIf { active.isAutoPaused },
                    WatchFigureFormatter.spokenMinutes(resources, elapsedSeconds),
                    WatchFigureFormatter.spokenDistance(resources, active.distanceMeters, distanceUnit),
                    active.trailName?.let(TileDetailLine::shownName)
                ),
                watchWalkId = active.walkId
            )
        }

        fun from(
            resources: Resources,
            state: WatchPhoneLinkState,
            distanceUnit: DistanceUnit,
            nowMonotonicMillis: Long
        ): PhoneRecordingTileContent {
            val openLabel = resources.getString(R.string.tile_open)
            return when (val display = state.display) {
                is WatchPhoneRecordingDisplay.Active -> active(
                    resources,
                    state,
                    display,
                    distanceUnit,
                    nowMonotonicMillis
                )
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
            isClockRunning = false,
            spoken = spokenParts(title, headline)
        )

        private fun active(
            resources: Resources,
            state: WatchPhoneLinkState,
            display: WatchPhoneRecordingDisplay.Active,
            distanceUnit: DistanceUnit,
            nowMonotonicMillis: Long
        ): PhoneRecordingTileContent {
            val recording = display.recording
            val meters = recording.distanceMeters
            val elapsedSeconds = display.held.elapsedSecondsAt(nowMonotonicMillis)
            val refusal = state.wait.refusal?.let { WatchFigureFormatter.refusal(resources, it) }
            // A refusal takes the whole line: it says why the press did nothing.
            val trail = WatchFigureFormatter.trailLine(resources, recording).takeIf { refusal == null }
            val pending = display.pendingAction
            val action = display.primaryAction.takeIf { pending == null }
            val label = resources.getString(
                when {
                    pending == WatchRecordingAction.PAUSE -> R.string.action_pausing
                    pending == WatchRecordingAction.RESUME -> R.string.action_resuming
                    pending == WatchRecordingAction.STOP -> R.string.action_stopping
                    display.isPaused -> R.string.action_resume
                    else -> R.string.action_pause
                }
            )
            return PhoneRecordingTileContent(
                title = resources.getString(
                    if (display.isPaused) R.string.tile_paused_title else R.string.tile_recording_title
                ),
                headline = WatchFigureFormatter.minutes(resources, elapsedSeconds),
                detail = refusal ?: WatchFigureFormatter.distance(resources, meters, distanceUnit),
                trail = trail,
                primaryAction = action,
                phoneRecordingToken = recording.recordingToken,
                primaryLabel = label,
                // While a press waits the button shows it, and opens the app rather than pressing
                // again: TalkBack hears the state it shows, then what it does (`Pausing…, Open`).
                primaryDescription = if (pending != null) {
                    spokenParts(label, resources.getString(R.string.tile_open))
                } else {
                    resources.getString(
                        if (display.isPaused) R.string.action_resume_description else R.string.action_pause_description
                    )
                },
                isClockRunning = !display.isPaused,
                spoken = spokenParts(
                    resources.getString(
                        if (display.isPaused) R.string.ongoing_paused_title else R.string.ongoing_recording_title
                    ),
                    WatchFigureFormatter.spokenMinutes(resources, elapsedSeconds),
                    refusal ?: WatchFigureFormatter.spokenDistance(resources, meters, distanceUnit),
                    trail?.let(TileDetailLine::shownName)
                )
            )
        }

        /** The parts TalkBack reads one after another, as the phone's widgets join theirs. */
        private fun spokenParts(vararg parts: String?): String =
            parts.filterNot { it.isNullOrBlank() }.joinToString(separator = SPOKEN_SEPARATOR)
    }
}

private const val MILLIS_PER_SECOND = 1000.0
private const val SPOKEN_SEPARATOR = ", "
