package app.openhikes.wear.format

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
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

    private fun resources(locale: Locale): Resources {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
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
