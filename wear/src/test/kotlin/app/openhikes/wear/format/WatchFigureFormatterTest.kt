package app.openhikes.wear.format

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.WatchJunctionAhead
import app.openhikes.core.testing.declaredAppLocaleTags
import app.openhikes.wear.R
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.ZoneOffset
import java.util.Locale
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class WatchFigureFormatterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val defaultLocale: Locale = Locale.getDefault()

    @After
    fun restoreDefaultLocale() {
        Locale.setDefault(defaultLocale)
    }

    /**
     * A figure keeps its unit on its line: a narrow round screen wraps `in 140 m` between the
     * words, never between `140` and `m`.
     */
    @Test
    fun everyLanguageKeepsAFigureWithItsUnit() {
        for (tag in declaredAppLocaleTags()) {
            val resources = resources(Locale.forLanguageTag(tag))
            val figures = listOf(
                WatchFigureFormatter.distance(resources, 140.0, DistanceUnit.METRIC),
                WatchFigureFormatter.distance(resources, 5_230.0, DistanceUnit.METRIC),
                WatchFigureFormatter.distance(resources, 40.0, DistanceUnit.IMPERIAL),
                WatchFigureFormatter.distance(resources, 5_230.0, DistanceUnit.IMPERIAL),
                WatchFigureFormatter.minutes(resources, 600.0),
                WatchFigureFormatter.minutes(resources, 3_754.0),
                WatchFigureFormatter.climb(resources, 1_240.0, DistanceUnit.METRIC),
                WatchFigureFormatter.climb(resources, 1_240.0, DistanceUnit.IMPERIAL),
                WatchFigureFormatter.speed(resources, 1.4, DistanceUnit.METRIC),
                WatchFigureFormatter.speed(resources, 1.4, DistanceUnit.IMPERIAL)
            )
            for (figure in figures) {
                assertWithMessage("“$figure” in $tag").that(figure).doesNotContainMatch("\\d ")
                assertWithMessage("“$figure” in $tag").that(figure).containsMatch("\\d[\u00A0\u202F\u2060]")
            }
        }
    }

    @Test
    fun figuresFollowTheResourcesLanguageNotTheDefault() {
        Locale.setDefault(Locale.US)

        val french = resources(Locale.FRENCH)

        assertThat(french.figureLocale).isEqualTo(Locale.FRENCH)
        assertThat(WatchFigureFormatter.distance(french, 5_230.0, DistanceUnit.METRIC)).isEqualTo("5,2\u00A0km")
    }

    /** The phone's own rounding (`HikeMetricsFormatter`): a climb in whole meters or feet, a speed to a tenth. */
    @Test
    fun aClimbAndASpeedAreDrawnAndSpokenInTheHikersUnit() {
        val english = resources(Locale.US)
        val german = resources(Locale.GERMANY)

        assertThat(WatchFigureFormatter.climb(english, 1_240.4, DistanceUnit.METRIC)).isEqualTo("1,240\u00A0m")
        assertThat(WatchFigureFormatter.climb(english, 1_240.4, DistanceUnit.IMPERIAL)).isEqualTo("4,070\u00A0ft")
        assertThat(WatchFigureFormatter.climb(english, 0.0, DistanceUnit.METRIC)).isEqualTo("0\u00A0m")
        assertThat(WatchFigureFormatter.spokenClimb(english, 1_240.4, DistanceUnit.METRIC)).isEqualTo("1,240 meters")
        assertThat(WatchFigureFormatter.spokenClimb(english, 1_240.4, DistanceUnit.IMPERIAL)).isEqualTo("4,070 feet")
        assertThat(WatchFigureFormatter.speed(english, 1.4, DistanceUnit.METRIC)).isEqualTo("5.0\u00A0km/h")
        assertThat(WatchFigureFormatter.speed(english, 1.4, DistanceUnit.IMPERIAL)).isEqualTo("3.1\u00A0mph")
        assertThat(WatchFigureFormatter.spokenSpeed(english, 1.4, DistanceUnit.METRIC))
            .isEqualTo("5.0 kilometers per hour")
        assertThat(WatchFigureFormatter.spokenSpeed(english, 1.4, DistanceUnit.IMPERIAL))
            .isEqualTo("3.1 miles per hour")
        assertThat(WatchFigureFormatter.climb(german, 1_240.4, DistanceUnit.METRIC)).isEqualTo("1.240\u00A0m")
        assertThat(WatchFigureFormatter.spokenSpeed(german, 1.4, DistanceUnit.METRIC))
            .isEqualTo("5,0 Kilometer pro Stunde")
    }

    @Test
    fun aConfigurationWithoutLocalesFallsBackToTheDefault() {
        Locale.setDefault(Locale.GERMANY)
        val bare = Configuration().apply { setLocales(LocaleList.getEmptyLocaleList()) }

        assertThat(bare.figureLocale).isEqualTo(Locale.GERMANY)
    }

    /** When an interrupted walk last recorded: the time alone that day, the date too after it. */
    @Test
    fun aTimeOfDayCarriesTheDateOnlyOnceTheDayHasChanged() {
        val stoppedAt = 1_781_511_000_000L // 2026-06-15 08:10 UTC
        val laterThatDay = stoppedAt + 7_200_000L
        val nextMorning = stoppedAt + 86_400_000L

        val sameDay = WatchFigureFormatter.timeOfDay(stoppedAt, laterThatDay, ZoneOffset.UTC, Locale.GERMANY)
        val nextDay = WatchFigureFormatter.timeOfDay(stoppedAt, nextMorning, ZoneOffset.UTC, Locale.GERMANY)

        assertThat(sameDay).isEqualTo("08:10")
        assertThat(nextDay).isEqualTo("15.06.26, 08:10")
    }

    @Test
    fun timeOfDayHonorsExplicit12And24HourOverridesWhileStopwatchStaysElapsed() {
        val afternoon = 1_781_535_900_000L // 2026-06-15 15:05 UTC
        val laterThatDay = afternoon + 600_000L
        val nextDay = afternoon + 86_400_000L

        assertThat(WatchFigureFormatter.timeOfDay(afternoon, laterThatDay, ZoneOffset.UTC, Locale.US, is24Hour = true))
            .isEqualTo("15:05")
        assertThat(
            WatchFigureFormatter.timeOfDay(afternoon, laterThatDay, ZoneOffset.UTC, Locale.US, is24Hour = false)
                .replace('\u202F', ' ')
        ).isEqualTo("3:05 PM")
        assertThat(
            WatchFigureFormatter.timeOfDay(afternoon, laterThatDay, ZoneOffset.UTC, Locale.GERMANY, is24Hour = false)
                .replace('\u202F', ' ')
        ).isEqualTo("3:05 PM")
        assertThat(WatchFigureFormatter.timeOfDay(afternoon, nextDay, ZoneOffset.UTC, Locale.US, is24Hour = true))
            .contains("15:05")

        // Elapsed stopwatch stays elapsed duration, never 12/24-hour clock time.
        assertThat(WatchFigureFormatter.clock(54_305.0, Locale.US)).isEqualTo("15:05:05")
    }

    @Test
    fun aWatchLanguageWithoutATranslationLeavesNoWordOfItsOwnInATime() {
        val stoppedAt = 1_781_511_000_000L // 2026-06-15 08:10 UTC
        val nextMorning = stoppedAt + 86_400_000L
        val bulgarian = Locale.forLanguageTag("bg-BG")

        val stopped = WatchFigureFormatter.timeOfDay(stoppedAt, nextMorning, ZoneOffset.UTC, bulgarian, is24Hour = true)
        assertThat(stopped).contains("08:10")
        assertThat(stopped).doesNotContainMatch("\\p{IsCyrillic}")
        // Never 06/15/26: a Bulgarian reads the day first, and would misread it on another day.
        assertThat(stopped).contains("Jun 15, 2026")
    }

    /** What TalkBack reads is the figure the screen draws, in the phone's spoken words. */
    @Test
    fun aSpokenFigureIsTheDrawnOneSpelledOut() {
        val english = resources(Locale.US)

        assertThat(WatchFigureFormatter.spokenMinutes(english, 3_959.0)).isEqualTo("1 hour 5 minutes")
        assertThat(WatchFigureFormatter.minutes(english, 3_959.0)).isEqualTo("1\u00A0h 05\u00A0min")
        assertThat(WatchFigureFormatter.spokenMinutes(english, 3_600.0)).isEqualTo("1 hour")
        assertThat(WatchFigureFormatter.spokenMinutes(english, 59.0)).isEqualTo("0 minutes")
        assertThat(WatchFigureFormatter.spokenMinutes(english, 61.0)).isEqualTo("1 minute")
        assertThat(WatchFigureFormatter.spokenDistance(english, 5_449.0, DistanceUnit.METRIC))
            .isEqualTo("5.4 kilometers")
        assertThat(WatchFigureFormatter.distance(english, 5_449.0, DistanceUnit.METRIC)).isEqualTo("5.4\u00A0km")
        assertThat(WatchFigureFormatter.spokenDistance(english, 1.0, DistanceUnit.METRIC)).isEqualTo("1 meter")
        assertThat(WatchFigureFormatter.spokenDistance(english, 40.0, DistanceUnit.IMPERIAL)).isEqualTo("131 feet")
        assertThat(WatchFigureFormatter.spokenDistance(english, 5_230.0, DistanceUnit.IMPERIAL))
            .isEqualTo("3.2 miles")
    }

    @Test
    fun distanceDrawsAndSpeaksWholeMajorUnitsFromOneHundred() {
        val english = resources(Locale.US)
        val metric = DistanceUnit.METRIC
        val imperial = DistanceUnit.IMPERIAL
        val distances = listOf(
            Triple(99_950.0, metric, "100.0\u00A0km" to "100.0 kilometers"),
            Triple(100_000.0, metric, "100\u00A0km" to "100 kilometers"),
            Triple(123_400.0, metric, "123\u00A0km" to "123 kilometers"),
            Triple(160_934.4, imperial, "100\u00A0mi" to "100 miles"),
            Triple(200_000.0, imperial, "124\u00A0mi" to "124 miles")
        )
        for ((meters, unit, expected) in distances) {
            assertThat(WatchFigureFormatter.distance(english, meters, unit)).isEqualTo(expected.first)
            assertThat(WatchFigureFormatter.spokenDistance(english, meters, unit)).isEqualTo(expected.second)
        }
    }

    @Test
    fun anUnshippedLanguageKeepsItsDigitsAndPercentBesideEnglishWords() {
        val arabic = resources(Locale.forLanguageTag("ar-EG"))
        val locale = arabic.figureLocale
        val afternoon = 1_781_535_900_000L // 2026-06-15 15:05 UTC

        assertThat(arabic.getString(R.string.tile_open)).isEqualTo("Open")
        assertThat(WatchFigureFormatter.clock(3_754.0, locale)).isEqualTo("١:٠٢:٣٤")
        assertThat(WatchFigureFormatter.percent(0.25, locale)).isEqualTo("٢٥٪\u061C")
        assertThat(
            WatchFigureFormatter.timeOfDay(afternoon, afternoon, ZoneOffset.UTC, locale, is24Hour = false)
                .replace('\u202F', ' ')
                .replace('\u00A0', ' ')
        ).isEqualTo("٣:٠٥ PM")
    }

    @Test
    fun fallbackDistancesKeepTheConfiguredGrouping() {
        val bulgarian = resources(Locale.forLanguageTag("bg-BG"))
        assertThat(WatchFigureFormatter.distance(bulgarian, 1_234_000.0, DistanceUnit.METRIC))
            .isEqualTo("1234\u00A0km")
        assertThat(WatchFigureFormatter.spokenDistance(bulgarian, 1_234_000.0, DistanceUnit.METRIC))
            .isEqualTo("1234 kilometers")
    }

    /** Every language rounds its spoken figure as it draws it, and speaks a unit's name, not its symbol. */
    @Test
    fun everyLanguageSpeaksTheFigureItDraws() {
        for (tag in declaredAppLocaleTags()) {
            val locale = Locale.forLanguageTag(tag)
            val resources = resources(locale)
            for ((meters, unit) in listOf(140.0 to DistanceUnit.METRIC, 5_449.0 to DistanceUnit.METRIC)) {
                val drawn = WatchFigureFormatter.distance(resources, meters, unit)
                val spoken = WatchFigureFormatter.spokenDistance(resources, meters, unit)
                val figure = drawn.substringBefore('\u00A0')
                assertWithMessage("“$spoken” in $tag").that(spoken).contains(figure)
                assertWithMessage("“$spoken” in $tag").that(spoken).isNotEqualTo(drawn)
            }
            // ICU's long units, apart from the formatter's own.
            val wide = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE)
            val minutes = WatchFigureFormatter.spokenMinutes(resources, 3_959.0)
            assertWithMessage("“$minutes” in $tag").that(minutes).contains(wide.format(Measure(1, MeasureUnit.HOUR)))
            assertWithMessage("“$minutes” in $tag").that(minutes).contains(wide.format(Measure(5, MeasureUnit.MINUTE)))
        }
    }

    /** The same turn and figure, with the unit's name for its symbol; at the junction there is no figure. */
    @Test
    fun everyLanguageSpeaksTheJunctionItDraws() {
        val cue = JunctionCue(0, JunctionManeuver.TURN_LEFT, metersAhead = 40.0)
        val ahead = WatchJunctionAhead(JunctionManeuver.TURN_LEFT, 5_449.0)
        for (tag in declaredAppLocaleTags()) {
            val resources = resources(Locale.forLanguageTag(tag))
            for ((unit, figure) in listOf(DistanceUnit.METRIC to "40", DistanceUnit.IMPERIAL to "150")) {
                assertSameTurn(
                    drawn = WatchFigureFormatter.junctionCue(resources, cue, unit),
                    spoken = WatchFigureFormatter.spokenJunctionCue(resources, cue, unit),
                    figure = figure
                )
                assertSameTurn(
                    drawn = WatchFigureFormatter.junctionAhead(resources, ahead, unit),
                    spoken = WatchFigureFormatter.spokenJunctionAhead(resources, ahead, unit),
                    figure = WatchFigureFormatter.distance(resources, ahead.metersAhead, unit).substringBefore('\u00A0')
                )
                val here = cue.copy(metersAhead = null)
                assertThat(WatchFigureFormatter.spokenJunctionCue(resources, here, unit))
                    .isEqualTo(WatchFigureFormatter.junctionCue(resources, here, unit))
            }
        }
    }

    private fun assertSameTurn(drawn: String, spoken: String, figure: String) {
        assertThat(drawn).contains(figure)
        assertThat(spoken).contains(figure)
        assertThat(spoken).isNotEqualTo(drawn)
        assertThat(spoken).startsWith(drawn.substringBefore(figure))
    }

    /**
     * A unit's name is in the language of the words around it: the language the watch's strings
     * were taken from, the first of the hiker's languages the watch ships, and English where none
     * is, as the strings themselves fall back.
     */
    @Test
    fun aSpokenUnitIsInTheLanguageOfTheWatchsWords() {
        val korean = resources(LocaleList(Locale.KOREA))
        val koreanThenGerman = resources(LocaleList(Locale.KOREA, Locale.GERMANY))
        val japaneseThenGerman = resources(LocaleList(Locale.JAPAN, Locale.GERMANY))
        val portugal = resources(LocaleList(Locale.forLanguageTag("pt-PT")))

        assertThat(korean.getString(R.string.tile_open)).isEqualTo("Open")
        assertThat(WatchFigureFormatter.spokenMinutes(korean, 600.0)).isEqualTo("10 minutes")
        assertThat(WatchFigureFormatter.spokenDistance(korean, 5_449.0, DistanceUnit.METRIC))
            .isEqualTo("5.4 kilometers")
        assertThat(koreanThenGerman.getString(R.string.ongoing_recording_title))
            .isEqualTo("Aufzeichnung auf deinem Telefon")
        assertThat(WatchFigureFormatter.spokenMinutes(koreanThenGerman, 3_754.0)).isEqualTo("1 Stunde, 2 Minuten")
        assertThat(WatchFigureFormatter.spokenDistance(koreanThenGerman, 5_449.0, DistanceUnit.METRIC))
            .isEqualTo("5,4 Kilometer")
        assertThat(WatchFigureFormatter.distance(koreanThenGerman, 5_449.0, DistanceUnit.METRIC))
            .isEqualTo("5,4\u00A0km")
        assertThat(WatchFigureFormatter.spokenDistance(japaneseThenGerman, 5_449.0, DistanceUnit.METRIC))
            .isEqualTo("5.4 キロメートル")
        assertThat(WatchFigureFormatter.distance(japaneseThenGerman, 5_449.0, DistanceUnit.METRIC))
            .isEqualTo("5.4\u00A0km")
        assertThat(WatchFigureFormatter.minutes(japaneseThenGerman, 3_754.0)).isEqualTo("1\u2060時間\u200B02\u2060分")
        assertThat(WatchFigureFormatter.spokenDistance(portugal, 5_449.0, DistanceUnit.METRIC))
            .isEqualTo("5,4 quilómetros")
        assertThat(WatchFigureFormatter.spokenClimb(korean, 342.0, DistanceUnit.METRIC)).isEqualTo("342 meters")
        assertThat(WatchFigureFormatter.speed(korean, 1.4, DistanceUnit.METRIC)).isEqualTo("5.0\u00A0km/h")
    }

    /**
     * A figure half-way between the two it could round to is drawn and spoken as the same one, in
     * every language and unit. Half-way goes to the even neighbor.
     */
    @Test
    fun aHalfWayFigureIsDrawnAndSpokenAsOneValue() {
        val english = resources(Locale.US)
        val expected = mapOf(
            1_050.0 to ("1.0\u00A0km" to "1.0 kilometers"),
            1_150.0 to ("1.2\u00A0km" to "1.2 kilometers"),
            1_950.0 to ("2.0\u00A0km" to "2.0 kilometers"),
            9_950.0 to ("10.0\u00A0km" to "10.0 kilometers"),
            99_950.0 to ("100.0\u00A0km" to "100.0 kilometers"),
            140.5 to ("140\u00A0m" to "140 meters"),
            141.5 to ("142\u00A0m" to "142 meters")
        )
        for ((meters, figures) in expected) {
            assertWithMessage("$meters m").that(WatchFigureFormatter.distance(english, meters, DistanceUnit.METRIC))
                .isEqualTo(figures.first)
            assertWithMessage("$meters m")
                .that(WatchFigureFormatter.spokenDistance(english, meters, DistanceUnit.METRIC))
                .isEqualTo(figures.second)
        }
        val halfWays = expected.keys.map { it to DistanceUnit.METRIC } +
            listOf(1.05, 1.15, 1.95, 9.95, 99.95).map { it * METERS_PER_MILE to DistanceUnit.IMPERIAL } +
            listOf(140.5, 141.5, 527.5).map { it / FEET_PER_METER to DistanceUnit.IMPERIAL }
        for (tag in declaredAppLocaleTags()) {
            val resources = resources(Locale.forLanguageTag(tag))
            for ((meters, unit) in halfWays) {
                val drawn = WatchFigureFormatter.distance(resources, meters, unit).substringBefore('\u00A0')
                val spoken = WatchFigureFormatter.spokenDistance(resources, meters, unit)
                assertWithMessage("$meters m in $unit, $tag: “$spoken”").that(spoken).startsWith(drawn)
                assertWithMessage("$meters m in $unit, $tag: “$spoken”").that(spoken.drop(drawn.length))
                    .doesNotContainMatch("^\\d")
            }
        }
    }

    /** A clock half-way through a minute, or a second short of the hour, says the minute it draws. */
    @Test
    fun aMinuteNotYetOverIsNeitherDrawnNorSpoken() {
        val english = resources(Locale.US)

        for (seconds in listOf(3_570.0, 3_599.0)) {
            assertThat(WatchFigureFormatter.minutes(english, seconds)).isEqualTo("59\u00A0min")
            assertThat(WatchFigureFormatter.spokenMinutes(english, seconds)).isEqualTo("59 minutes")
        }
        assertThat(WatchFigureFormatter.minutes(english, 7_199.0)).isEqualTo("1\u00A0h 59\u00A0min")
        assertThat(WatchFigureFormatter.spokenMinutes(english, 7_199.0)).isEqualTo("1 hour 59 minutes")
        for (tag in declaredAppLocaleTags()) {
            val locale = Locale.forLanguageTag(tag)
            val resources = resources(locale)
            val wide = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE)
            for (seconds in listOf(3_570.0, 3_599.0)) {
                assertWithMessage("$seconds s in $tag").that(WatchFigureFormatter.minutes(resources, seconds))
                    .isEqualTo(resources.getString(R.string.elapsed_minutes, 59))
                assertWithMessage("$seconds s in $tag").that(WatchFigureFormatter.spokenMinutes(resources, seconds))
                    .isEqualTo(wide.format(Measure(59, MeasureUnit.MINUTE)))
            }
        }
    }

    private fun resources(locale: Locale): Resources = resources(LocaleList(locale))

    private fun resources(locales: LocaleList): Resources {
        val configuration = Configuration(context.resources.configuration).apply { setLocales(locales) }
        return context.createConfigurationContext(configuration).resources
    }

    private companion object {
        const val METERS_PER_MILE = 1609.344
        const val FEET_PER_METER = 3.280839895
    }
}
