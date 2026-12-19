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
        for (tag in SHIPPED_LOCALES) {
            val resources = resources(Locale.forLanguageTag(tag))
            val figures = listOf(
                WatchFigureFormatter.distance(resources, 140.0, DistanceUnit.METRIC),
                WatchFigureFormatter.distance(resources, 5_230.0, DistanceUnit.METRIC),
                WatchFigureFormatter.distance(resources, 40.0, DistanceUnit.IMPERIAL),
                WatchFigureFormatter.distance(resources, 5_230.0, DistanceUnit.IMPERIAL),
                WatchFigureFormatter.minutes(resources, 600.0),
                WatchFigureFormatter.minutes(resources, 3_754.0)
            )
            for (figure in figures) {
                assertWithMessage("“$figure” in $tag").that(figure).doesNotContainMatch("\\d ")
                assertWithMessage("“$figure” in $tag").that(figure).containsMatch("\\d\u00A0")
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

    /** Every language rounds its spoken figure as it draws it, and speaks a unit's name, not its symbol. */
    @Test
    fun everyLanguageSpeaksTheFigureItDraws() {
        for (tag in SHIPPED_LOCALES) {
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

    /**
     * A unit's name is in the language of the words around it: the first of the hiker's languages
     * the watch's strings are in, and English where none is, as the strings themselves fall back.
     */
    @Test
    fun aSpokenUnitIsInTheLanguageOfTheWatchsWords() {
        val japanese = resources(LocaleList(Locale.JAPAN))
        val japaneseThenGerman = resources(LocaleList(Locale.JAPAN, Locale.GERMANY))
        val portugal = resources(LocaleList(Locale.forLanguageTag("pt-PT")))

        assertThat(japanese.getString(R.string.tile_open)).isEqualTo("Open")
        assertThat(WatchFigureFormatter.spokenMinutes(japanese, 600.0)).isEqualTo("10 minutes")
        assertThat(WatchFigureFormatter.spokenDistance(japanese, 5_449.0, DistanceUnit.METRIC))
            .isEqualTo("5.4 kilometers")
        assertThat(WatchFigureFormatter.spokenDistance(japaneseThenGerman, 5_449.0, DistanceUnit.METRIC))
            .isEqualTo("5,4 Kilometer")
        assertThat(WatchFigureFormatter.spokenDistance(portugal, 5_449.0, DistanceUnit.METRIC))
            .isEqualTo("5,4 quilómetros")
    }

    private fun resources(locale: Locale): Resources = resources(LocaleList(locale))

    private fun resources(locales: LocaleList): Resources {
        val configuration = Configuration(context.resources.configuration).apply { setLocales(locales) }
        return context.createConfigurationContext(configuration).resources
    }

    private companion object {
        /** `app/src/main/res/xml/locales_config.xml`, the languages the watch's strings ship in. */
        val SHIPPED_LOCALES = listOf(
            "en-US", "de", "fr", "es", "it", "ru", "pl", "uk", "ro", "nl", "hr", "tr", "el", "hu", "cs", "pt-BR",
            "pt-PT"
        )
    }
}
