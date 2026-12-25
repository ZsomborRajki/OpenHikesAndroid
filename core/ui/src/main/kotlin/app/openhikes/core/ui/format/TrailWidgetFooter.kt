package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.model.arrivalStatedAt
import app.openhikes.core.model.isUnderWay
import app.openhikes.core.model.secondsLeftStatedAt
import java.time.ZoneId
import java.util.Locale

/**
 * The Trail widget's bottom line, drawn only while something is happening. A trail nobody is on has
 * none: the widget is a map, and an idle one keeps its lower edge.
 *
 * | Subject              | Leading                | Trailing                    |
 * |----------------------|------------------------|-----------------------------|
 * | A walk along a trail | time left, or distance | when it arrives             |
 * | A follow, no walk    | distance left          | nothing                     |
 * | A recording          | its clock              | the chip the header cut off |
 *
 * **The clock is the one thing here that moves.** The launcher ticks it between two redraws, at no
 * cost to the app. It is the session's clock, which a pause does not stop, as on the recording
 * screen: the glyph that leads the top line says the recording is paused. The widget's one spoken
 * summary is written when it is drawn, so it says when the clock started, which stays true. TalkBack
 * reads the time on the clock from the clock itself.
 *
 * **The arrival goes when it has passed**, and the time left with it, as on the Trail Stats widget:
 * the line then says the distance left, which claims nothing about the clock.
 *
 * **The trailing chip is the header's overflow.** The compact size's header has room for two of a
 * recording's three chips, and the third stands here, so every size shows them all.
 *
 * A value and not a view, as [TrailStatsPresentation] is.
 */
data class TrailWidgetFooter(
    val lead: Lead,
    /** A walk on hold, marked before [lead]. A recording says so in its top line instead. */
    val isPaused: Boolean = false,
    val arrival: Arrival? = null,
    /** A chip the header had no room for. */
    val metric: FormattedTrailWidgetMetric? = null,
    /**
     * What TalkBack hears for this line, leaving out the distance left, which the widget's status
     * already says, and [metric], which is spoken with the chips.
     */
    val spoken: List<String> = emptyList()
) {
    /** What the line leads with. */
    sealed interface Lead {
        /** A clock the launcher ticks on from [startEpochMillis]. */
        data class Clock(val startEpochMillis: Long) : Lead

        data class Words(val text: String) : Lead
    }

    /** When a walk arrives, in the two lengths the line may have room for. */
    data class Arrival(
        /** “arrive about 16:40”. */
        val words: String,
        /** “16:40”, beside a flag. */
        val time: String
    )

    companion object {
        /** `null` with nobody on the trail, and where a walk has nothing to say that the chips do not. */
        @Suppress("LongParameterList")
        fun ofTrail(
            snapshot: SharedTrailSnapshot,
            nowEpochMillis: Long,
            unit: DistanceUnit,
            words: TrailWidgetWords,
            locale: Locale = Locale.getDefault(),
            zoneId: ZoneId = ZoneId.systemDefault(),
            is24Hour: Boolean? = null
        ): TrailWidgetFooter? = when {
            !snapshot.isUnderWay -> null
            snapshot.walk?.state == SharedTrailSnapshot.Walk.State.FINISHED -> words.statsFinished().let { finished ->
                TrailWidgetFooter(lead = Lead.Words(finished), spoken = listOf(finished))
            }
            else -> wayAhead(
                snapshot = snapshot,
                nowEpochMillis = nowEpochMillis,
                words = words,
                format = TrailStatsFormat(unit, words, locale, zoneId, is24Hour)
            )
        }

        private fun wayAhead(
            snapshot: SharedTrailSnapshot,
            nowEpochMillis: Long,
            words: TrailWidgetWords,
            format: TrailStatsFormat
        ): TrailWidgetFooter? {
            val secondsLeft = snapshot.secondsLeftStatedAt(nowEpochMillis)
            val left = secondsLeft?.let(format::timeLeft)
                ?: snapshot.remainingDistanceMeters?.let(format::distance)
                ?: return null
            val arrival = snapshot.arrivalStatedAt(nowEpochMillis)?.let(format::timeOfDay)?.let { time ->
                Arrival(words = words.statsArrival(time), time = time)
            }
            return TrailWidgetFooter(
                lead = Lead.Words(words.statsLeft(left)),
                isPaused = snapshot.walk?.state == SharedTrailSnapshot.Walk.State.PAUSED,
                arrival = arrival,
                spoken = listOfNotNull(
                    secondsLeft?.let { words.statsLeft(format.spokenTimeLeft(it)) },
                    arrival?.words
                )
            )
        }

        /** [shown] is how many of the recording's chips the header draws. */
        @Suppress("LongParameterList")
        fun ofRecording(
            snapshot: SharedRecordingSnapshot,
            shown: Int,
            unit: DistanceUnit,
            words: TrailWidgetWords,
            locale: Locale = Locale.getDefault(),
            zoneId: ZoneId = ZoneId.systemDefault(),
            is24Hour: Boolean? = null
        ): TrailWidgetFooter {
            val start = snapshot.clockStartEpochMillis
            val overflow = TrailWidgetPolicy.recordingMetrics(snapshot, limit = shown + 1).drop(shown)
            val started = HikeMetricsFormatter.formatTimeOfDay(start, locale, zoneId, is24Hour)
            return TrailWidgetFooter(
                lead = Lead.Clock(start),
                metric = TrailWidgetFormatter.formatMetrics(overflow, unit, words, locale).firstOrNull(),
                spoken = listOf(words.statsStarted(started))
            )
        }
    }
}
