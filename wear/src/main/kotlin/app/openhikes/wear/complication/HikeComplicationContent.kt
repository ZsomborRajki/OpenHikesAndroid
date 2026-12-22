package app.openhikes.wear.complication

import android.content.res.Resources
import androidx.annotation.DrawableRes
import app.openhikes.core.model.WatchGlance
import app.openhikes.core.model.WatchGlancePhase
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter
import app.openhikes.wear.format.figureLocale
import app.openhikes.wear.ui.MainActivity

/**
 * The words and the icon of the watch face complication for one [WatchGlance], decided apart from how
 * the platform's types carry them ([HikeComplicationData]).
 *
 * A round slot has room for the icon and about seven characters, so [short] is the distance alone and
 * the icon tells the state: recording, paused, following (the distance is what is left then), or a
 * hike that waits. A wide slot has a [title] for the state, in the tile's words, and [text] for the
 * figures, with the hike's [clock] after them. [percentWalked] fills the ring of a ranged slot, which
 * stays empty for a hike with no end to measure against.
 *
 * [spoken] is what TalkBack reads: the state in full words and the distance with its unit spelled out,
 * as on the tile. [opens] is the extra that opens the app on the matching screen, or `null` for the
 * app as it is.
 */
internal data class HikeComplicationContent(
    @param:DrawableRes val icon: Int,
    val short: String,
    val title: String,
    val text: String,
    val spoken: String,
    val opens: String?,
    val clock: Clock? = null,
    val percentWalked: Float? = null
) {
    /** Time hiking, [elapsedMillis] now and counting on while [isRunning]. */
    data class Clock(val elapsedMillis: Long, val isRunning: Boolean)

    companion object {
        fun from(resources: Resources, glance: WatchGlance): HikeComplicationContent = when (glance) {
            WatchGlance.Idle -> idle(resources)
            is WatchGlance.Recording -> recording(resources, glance)
            is WatchGlance.Following -> following(resources, glance)
            is WatchGlance.Waiting -> waiting(resources, glance)
        }

        private fun idle(resources: Resources): HikeComplicationContent {
            val app = resources.getString(R.string.app_name)
            return HikeComplicationContent(
                icon = R.drawable.ic_complication_hike_24,
                short = resources.getString(R.string.complication_idle_short),
                title = app,
                text = resources.getString(R.string.complication_idle_long),
                spoken = app,
                opens = null
            )
        }

        private fun recording(resources: Resources, glance: WatchGlance.Recording): HikeComplicationContent {
            val words = RecordingWords.of(glance.phase, glance.isOnPhone)
            val distance = WatchFigureFormatter.spokenDistance(resources, glance.distanceMeters, glance.distanceUnit)
            return HikeComplicationContent(
                icon = words.icon,
                short = WatchFigureFormatter.compactDistance(resources, glance.distanceMeters, glance.distanceUnit),
                title = resources.getString(words.title),
                text = WatchFigureFormatter.distance(resources, glance.distanceMeters, glance.distanceUnit),
                spoken = (words.spoken.map(resources::getString) + distance).joinToString(SPOKEN_SEPARATOR),
                opens = if (glance.isOnPhone) MainActivity.EXTRA_OPEN_PHONE else MainActivity.EXTRA_OPEN_RECORD,
                clock = Clock(glance.elapsedMillis, isRunning = glance.phase.isClockRunning)
            )
        }

        private fun following(resources: Resources, glance: WatchGlance.Following): HikeComplicationContent {
            val title = resources.getString(R.string.following_label)
            val left = WatchFigureFormatter.distance(resources, glance.metersLeft, glance.distanceUnit)
            val spokenLeft = WatchFigureFormatter.spokenDistance(resources, glance.metersLeft, glance.distanceUnit)
            val walked = WatchFigureFormatter.percent(glance.coveredFraction, resources.figureLocale)
            return HikeComplicationContent(
                icon = R.drawable.ic_complication_following_24,
                short = WatchFigureFormatter.compactDistance(resources, glance.metersLeft, glance.distanceUnit),
                title = title,
                text = resources.getString(R.string.follow_left, left) + SEPARATOR + walked,
                spoken = listOf(
                    title,
                    resources.getString(R.string.follow_left, spokenLeft),
                    resources.getString(R.string.follow_walked, walked)
                ).joinToString(SPOKEN_SEPARATOR),
                opens = MainActivity.EXTRA_OPEN_FOLLOW,
                percentWalked = (glance.coveredFraction * PERCENT).toFloat().coerceIn(0f, PERCENT)
            )
        }

        private fun waiting(resources: Resources, glance: WatchGlance.Waiting): HikeComplicationContent {
            val app = resources.getString(R.string.app_name)
            val text = resources.getString(
                if (glance.isUnsaved) R.string.record_unsaved_title else R.string.record_interrupted_title
            )
            val meters = glance.distanceMeters
            return HikeComplicationContent(
                icon = R.drawable.ic_complication_waiting_24,
                short = meters?.let { WatchFigureFormatter.compactDistance(resources, it, glance.distanceUnit) }
                    ?: resources.getString(R.string.complication_idle_short),
                title = app,
                text = text,
                spoken = listOfNotNull(
                    app,
                    text,
                    meters?.let { WatchFigureFormatter.spokenDistance(resources, it, glance.distanceUnit) }
                ).joinToString(SPOKEN_SEPARATOR),
                opens = MainActivity.EXTRA_OPEN_RECORD
            )
        }

        const val SEPARATOR = " · "
        const val SPOKEN_SEPARATOR = ", "
        private const val PERCENT = 100f
    }
}

/** The icon and the tile's words for a recording in each phase, on either device. */
private data class RecordingWords(val icon: Int, val title: Int, val spoken: List<Int>) {
    companion object {
        fun of(phase: WatchGlancePhase, isOnPhone: Boolean): RecordingWords = when (phase) {
            WatchGlancePhase.RECORDING -> RecordingWords(
                icon = R.drawable.ic_complication_recording_24,
                title = if (isOnPhone) R.string.tile_recording_title else R.string.tile_watch_recording_title,
                spoken = listOf(if (isOnPhone) R.string.ongoing_recording_title else R.string.watch_recording_title)
            )
            WatchGlancePhase.PAUSED -> RecordingWords(
                icon = R.drawable.ic_complication_paused_24,
                title = if (isOnPhone) R.string.tile_paused_title else R.string.tile_watch_paused_title,
                spoken = listOf(if (isOnPhone) R.string.ongoing_paused_title else R.string.watch_paused_title)
            )
            // The watch's own alone; its words do not name the watch, so TalkBack hears that too.
            WatchGlancePhase.AUTO_PAUSED -> RecordingWords(
                icon = R.drawable.ic_complication_paused_24,
                title = R.string.tile_watch_auto_paused_title,
                spoken = listOf(R.string.watch_auto_paused_title, R.string.record_on_this_watch)
            )
        }
    }
}
