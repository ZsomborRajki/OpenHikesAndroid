package app.openhikes.widget

import android.content.Context
import android.content.res.Configuration
import android.content.res.XmlResourceParser
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.openhikes.R
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.ui.format.ResourceFormatterWords
import app.openhikes.core.ui.format.TrailStatsPresentation
import app.openhikes.core.ui.format.TrailWidgetFormatter
import app.openhikes.widget.TrailStatsTextMeasure.Weight
import com.google.common.truth.Truth.assertWithMessage
import java.time.ZoneOffset
import java.util.Locale
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every shipped language's words through [TrailStatsLayout], at every size the widget is offered
 * in and at larger text, measured in the system's own font: whatever the layout draws fits where it
 * draws it, so the launcher never cuts a figure with an ellipsis. The goldens are English, so this
 * is where a long translation is held.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailStatsLayoutLocalesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val defaultLocale: Locale = Locale.getDefault()

    @After
    fun restoreLocale() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun nothingTheWidgetDrawsIsCutInAnyShippedLanguage() {
        val cuts = buildList {
            for (tag in shippedLocales()) {
                val locale = Locale.forLanguageTag(tag)
                Locale.setDefault(locale)
                val words = ResourceFormatterWords(localized(locale))
                // A cold morning: the widest reading, with its minus sign as the language writes it.
                val temperature = TrailWidgetFormatter.temperatureNarrow(COLD, TemperatureUnit.CELSIUS, locale)
                for ((subject, entry) in subjects()) {
                    val presentation = checkNotNull(
                        TrailStatsSubject.of(entry, DistanceUnit.METRIC, words, ZoneOffset.UTC)
                    ).presentation
                    for (size in SIZES) {
                        for (fontScale in FONT_SCALES) {
                            val layout = TrailStatsLayout.of(
                                size.width.value,
                                size.height.value,
                                fontScale,
                                presentation,
                                PaintTextMeasure,
                                temperature
                            )
                            cutsIn(presentation, layout, size, fontScale, temperature).forEach { cut ->
                                add("$tag, $subject, ${size.width.value}x${size.height.value}, x$fontScale: $cut")
                            }
                        }
                    }
                }
            }
        }

        assertWithMessage(cuts.joinToString(separator = "\n")).that(cuts).isEmpty()
    }

    @Test
    fun theHeadingIsSetAtItsFullSizeWhereItFits() {
        Locale.setDefault(Locale.US)
        val presentation = checkNotNull(
            TrailStatsSubject.of(
                TrailWidgetPreviewData.followedTrailEntry(),
                DistanceUnit.METRIC,
                ResourceFormatterWords(localized(Locale.US)),
                ZoneOffset.UTC
            )
        ).presentation
        val medium = TrailStatsGlanceWidget.MEDIUM_SIZE
        val large = TrailStatsGlanceWidget.LARGE_SIZE

        val mediumLayout = TrailStatsLayout.of(
            medium.width.value,
            medium.height.value,
            1f,
            presentation,
            PaintTextMeasure
        )
        val largeLayout = TrailStatsLayout.of(large.width.value, large.height.value, 1f, presentation, PaintTextMeasure)

        assertWithMessage("medium heading").that(mediumLayout.headingSp).isEqualTo(TrailStatsLayout.HEADING_SP)
        assertWithMessage("large heading").that(largeLayout.headingSp).isEqualTo(TrailStatsLayout.LARGE_HEADING_SP)
        assertWithMessage("heading lines").that(mediumLayout.headingLines).isEqualTo(1)
    }

    /** What the layout draws that is wider than the room it is drawn in. */
    private fun cutsIn(
        presentation: TrailStatsPresentation,
        layout: TrailStatsLayout,
        size: DpSize,
        fontScale: Float,
        temperature: String
    ): List<String> = buildList {
        fun width(text: String, sizeSp: Float, weight: Weight) =
            PaintTextMeasure.widthDp(text, sizeSp * fontScale, weight)
        val figures = layout.figuresWidthDp(size.width.value)

        val weatherSp = layout.weatherSp
        val weatherRoom = layout.panelWidthDp -
            2 * (TrailStatsLayout.WEATHER_INSET_DP + TrailStatsLayout.WEATHER_PADDING_H_DP)
        if (weatherSp == null) {
            add("temperature \"$temperature\" left off the panel")
        } else if (width(temperature, weatherSp, Weight.MEDIUM) > weatherRoom) {
            add("temperature \"$temperature\" at $weatherSp sp")
        }

        val headingLines = wrap(presentation.heading, figures) { width(it, layout.headingSp, Weight.BOLD) }
        if (headingLines == null || headingLines > layout.headingLines) {
            add("heading \"${presentation.heading}\" at ${layout.headingSp} sp in ${layout.headingLines} line(s)")
        }
        if (layout.showsDetail) {
            val detail = presentation.detail
            val detailWidth = if (detail != null) {
                width(detail, layout.detailSp, Weight.MEDIUM)
            } else {
                presentation.chips.size * (TrailStatsLayout.GLYPH_DP + TrailStatsLayout.GLYPH_SPACING_DP) +
                    (presentation.chips.size - 1) * TrailStatsLayout.CHIP_SPACING_DP +
                    presentation.chips.sumOf { width(it.value, layout.detailSp, Weight.MEDIUM).toDouble() }.toFloat()
            }
            if (detailWidth > figures) add("detail \"${detail ?: presentation.chips}\" at ${layout.detailSp} sp")
        }
        val lineRoom = figures - TrailStatsLayout.GLYPH_DP - TrailStatsLayout.GLYPH_SPACING_DP
        presentation.lines.take(layout.lineCount).forEach { line ->
            if (width(line.text, layout.lineSp, Weight.MEDIUM) > lineRoom) {
                add("line \"${line.text}\" at ${layout.lineSp} sp")
            }
        }
        val column = (size.width.value - 2 * TrailStatsLayout.MARGIN_DP) / layout.gridColumns
        presentation.grid.take(layout.gridCount).forEach { metric ->
            if (width(metric.value, layout.gridValueSp, Weight.BOLD) > column) {
                add("figure \"${metric.value}\" at ${layout.gridValueSp} sp in ${layout.gridColumns} columns")
            }
            if (width(metric.spokenLabel, layout.gridLabelSp, Weight.NORMAL) > column) {
                add("label \"${metric.spokenLabel}\" at ${layout.gridLabelSp} sp in ${layout.gridColumns} columns")
            }
        }
    }

    /** How many lines [text] takes broken at its spaces into [room], or `null` where a word alone is wider. */
    private fun wrap(text: String, room: Float, width: (String) -> Float): Int? {
        var lines = 1
        var current = ""
        for (word in text.split(' ')) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            when {
                width(candidate) <= room -> current = candidate
                width(word) > room -> return null
                else -> {
                    lines += 1
                    current = word
                }
            }
        }
        return lines
    }

    /** Every subject, with the longest figures a hike is likely to give them. */
    private fun subjects(): List<Pair<String, TrailWidgetEntry>> {
        val walk = TrailWidgetPreviewData.followedTrailEntry()
        val trail = checkNotNull(walk.trail)
        val longWalk = trail.copy(
            totalDistanceMeters = 48_600.0,
            walk = trail.walk?.copy(secondsLeft = LONG_SECONDS, metersLeft = 33_400.0, activeSeconds = LONG_SECONDS)
        )
        val recording = TrailWidgetPreviewData.activeRecordingEntry()
        val longRecording = checkNotNull(recording.recording).copy(
            elapsedSeconds = LONG_SECONDS,
            distanceMeters = 33_400.0,
            elevationGainMeters = 1_840.0
        )
        return listOf(
            "walk" to walk,
            "long walk" to walk.copy(trail = longWalk),
            "walk gone quiet" to walk.copy(
                dateEpochMillis = trail.updatedAtEpochMillis + TrailWidgetPolicy.WALK_LIVE_FOR_MILLIS
            ),
            "paused walk" to TrailWidgetPreviewData.pausedWalkEntry(),
            "finished walk" to walk.copy(
                trail = trail.copy(walk = trail.walk?.copy(state = SharedTrailSnapshot.Walk.State.FINISHED))
            ),
            "idle trail" to TrailWidgetPreviewData.idleTrailEntry(),
            "recording" to recording,
            "long recording" to recording.copy(
                dateEpochMillis = longRecording.updatedAtEpochMillis,
                recording = longRecording
            ),
            "paused recording" to TrailWidgetPreviewData.pausedRecordingEntry()
        )
    }

    private fun localized(locale: Locale): Context = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply { setLocale(locale) }
    )

    /** The languages `locales_config.xml` ships. */
    private fun shippedLocales(): List<String> = buildList {
        val parser = context.resources.getXml(R.xml.locales_config)
        while (parser.next() != XmlResourceParser.END_DOCUMENT) {
            if (parser.eventType == XmlResourceParser.START_TAG && parser.name == "locale") {
                add(checkNotNull(parser.getAttributeValue(ANDROID_NAMESPACE, "name")))
            }
        }
    }

    private companion object {
        const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"

        val COLD = checkNotNull(SharedWeatherReading.create(-12.0, 0L, SharedWeatherReading.Subject.Hiker))

        /** Ten hours and fifty-nine minutes: two figures of hours, the widest a heading's time gets. */
        const val LONG_SECONDS = 39_540.0

        /** The picker's two sizes, the narrowest the widget resizes to, and a typical phone's 4x2 and 4x4. */
        val SIZES = listOf(
            TrailStatsGlanceWidget.MEDIUM_SIZE,
            TrailStatsGlanceWidget.LARGE_SIZE,
            DpSize(250.dp, 110.dp),
            DpSize(250.dp, 250.dp),
            DpSize(338.dp, 176.dp),
            DpSize(338.dp, 368.dp)
        )
        val FONT_SCALES = listOf(1f, 1.3f, 2f)
    }
}
