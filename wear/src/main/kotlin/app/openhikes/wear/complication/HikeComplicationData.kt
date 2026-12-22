package app.openhikes.wear.complication

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountUpTimeReference
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText
import androidx.wear.watchface.complications.data.TimeDifferenceStyle
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.TimeInterval
import androidx.wear.watchface.complications.datasource.TimelineEntry
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchGlance
import app.openhikes.core.model.WatchGlancePhase
import app.openhikes.wear.R
import app.openhikes.wear.ui.MainActivity
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * A [WatchGlance] in the types a watch face takes: short text, long text, and a ranged value.
 *
 * **What outlives the app.** The face keeps what it was given, so nothing here needs the app again to
 * stay true. The clock of a running hike is a count up from a moment ([TimeDifferenceComplicationText]),
 * which the face draws by itself, to the minute as the tile does. A glance that has an end
 * ([WatchGlance.validForMillis]) is one entry of a timeline whose default is the way into the app, so
 * the face changes to that when the time comes. A face that knows no timelines shows the default alone:
 * the way into the app, rather than a hike that may have ended. The system may keep the last of it over a restart of
 * the watch: it still ends then, and the app, which that restart starts, replaces it
 * ([WatchComplicationSync]).
 *
 * **A tap** opens the app through [MainActivity]'s extras, as the tile does, in an immutable intent. It
 * never starts, pauses, or stops anything.
 */
internal class HikeComplicationData(private val context: Context) {
    private val resources = context.resources

    /** What [type]'s slot shows of [glance] from [now], the watch's wall clock. */
    fun timeline(type: ComplicationType, glance: WatchGlance, now: Instant): ComplicationDataTimeline {
        val data = data(type, glance, now) ?: NoDataComplicationData()
        val validFor = glance.validForMillis
        val idle = if (validFor == null) null else data(type, WatchGlance.Idle, now)
        if (validFor == null || idle == null) return ComplicationDataTimeline(data, emptyList())
        val validity = TimeInterval(now - START_SLACK, now.plusMillis(validFor))
        return ComplicationDataTimeline(idle, listOf(TimelineEntry(validity, data)))
    }

    /**
     * An example for the face's editor, which may keep it: a hike the watch records, and for a ring,
     * which a recording leaves empty, a trail partly walked.
     */
    fun preview(type: ComplicationType, unit: DistanceUnit): ComplicationData? {
        val glance = if (type == ComplicationType.RANGED_VALUE) {
            WatchGlance.Following(hikeId = "", metersLeft = 3_200.0, coveredFraction = 0.6, distanceUnit = unit)
        } else {
            WatchGlance.Recording(
                isOnPhone = false,
                phase = WatchGlancePhase.RECORDING,
                elapsedMillis = TimeUnit.MINUTES.toMillis(65),
                distanceMeters = 5_400.0,
                distanceUnit = unit,
                validForMillis = WatchGlance.UNDER_WAY_VALID_MILLIS
            )
        }
        return data(type, glance, now = PREVIEW_TIME, isClockStill = true)
    }

    private fun data(
        type: ComplicationType,
        glance: WatchGlance,
        now: Instant,
        isClockStill: Boolean = false
    ): ComplicationData? {
        val content = HikeComplicationContent.from(resources, glance)
        val icon = icon(content.icon)
        val tap = tap(content.opens)
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(
                text = plain(content.short),
                contentDescription = plain(content.spoken)
            )
                .setMonochromaticImage(icon)
                .setTapAction(tap)
                .build()
            ComplicationType.LONG_TEXT -> {
                val clock = content.clock?.let { if (isClockStill) it.copy(isRunning = false) else it }
                val label = content.spoken + HikeComplicationContent.SPOKEN_SEPARATOR +
                    resources.getString(R.string.time_hiking) + " "
                LongTextComplicationData.Builder(
                    withClock(content.text, content.text + HikeComplicationContent.SEPARATOR, clock, now),
                    withClock(content.spoken, label, clock, now)
                )
                    .setTitle(plain(content.title))
                    .setMonochromaticImage(icon)
                    .setTapAction(tap)
                    .build()
            }
            ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(
                value = content.percentWalked ?: 0f,
                min = 0f,
                max = PERCENT,
                contentDescription = plain(content.spoken)
            )
                .setValueType(
                    if (content.percentWalked == null) {
                        RangedValueComplicationData.TYPE_UNDEFINED
                    } else {
                        RangedValueComplicationData.TYPE_PERCENTAGE
                    }
                )
                .setText(plain(content.short))
                .setMonochromaticImage(icon)
                .setTapAction(tap)
                .build()
            else -> null
        }
    }

    /**
     * [without] a clock, or [before] followed by [clock]: one the face counts on by itself, or the
     * same figure standing still. The platform rounds a time up to the next minute and the app never
     * counts a minute not yet over, so the count begins just short of a minute late. It refuses a
     * beginning before 1970, which a watch whose clock is not set yet would ask for.
     */
    private fun withClock(
        without: String,
        before: String,
        clock: HikeComplicationContent.Clock?,
        now: Instant
    ): ComplicationText {
        if (clock == null) return plain(without)
        val from = maxOf(Instant.EPOCH, now.minusMillis(clock.elapsedMillis).plusMillis(ALMOST_A_MINUTE_MILLIS))
        val counting = TimeDifferenceComplicationText.Builder(TimeDifferenceStyle.STOPWATCH, CountUpTimeReference(from))
            .setMinimumTimeUnit(TimeUnit.MINUTES)
            .setText(before.replace("^", "^^") + "^1")
            .build()
        return if (clock.isRunning) counting else plain(counting.getTextAt(resources, now).toString())
    }

    /** The same outline when the face is dimmed, or it may show none then. */
    private fun icon(drawable: Int): MonochromaticImage {
        val icon = Icon.createWithResource(context, drawable)
        return MonochromaticImage.Builder(icon).setAmbientImage(icon).build()
    }

    private fun plain(text: String): ComplicationText = PlainComplicationText.Builder(text).build()

    /** A request code per screen: intents that differ in their extras alone are one to Android. */
    private fun tap(extra: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
        if (extra != null) intent.putExtra(extra, true)
        val requestCode = when (extra) {
            MainActivity.EXTRA_OPEN_PHONE -> REQUEST_OPEN_PHONE
            MainActivity.EXTRA_OPEN_RECORD -> REQUEST_OPEN_RECORD
            MainActivity.EXTRA_OPEN_FOLLOW -> REQUEST_OPEN_FOLLOW
            else -> REQUEST_OPEN_APP
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private companion object {
        const val PERCENT = 100f
        const val ALMOST_A_MINUTE_MILLIS = 59_999L

        /** Any time will do: a preview's clock stands still. */
        val PREVIEW_TIME: Instant = Instant.EPOCH + Duration.ofDays(1)

        /** So a face whose look at the clock comes a moment before this one still finds the entry. */
        val START_SLACK: Duration = Duration.ofMinutes(1)

        // Apart from those of the app's notifications, whose intents open the same activity.
        const val REQUEST_OPEN_APP = 10
        const val REQUEST_OPEN_PHONE = 11
        const val REQUEST_OPEN_RECORD = 12
        const val REQUEST_OPEN_FOLLOW = 13
    }
}
