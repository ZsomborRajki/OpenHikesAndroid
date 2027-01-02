package app.openhikes.core.ui.format

import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WeatherForecastClockTest {
    @Test
    fun aPhoneLanguageWithoutATranslationUsesEnglishWeekdays() {
        val danish = clock("da-DK")
        assertThat(danish.formatWeekday(SATURDAY, isToday = false)).isEqualTo("Sat")
        assertThat(danish.formatSpokenWeekday(SATURDAY, isToday = false)).isEqualTo("Saturday")
    }

    @Test
    fun aLanguageTheAppShipsNamesItsOwnWeekdays() {
        val french = clock("fr-FR")
        assertThat(french.formatWeekday(SATURDAY, isToday = false)).isEqualTo("sam.")
        assertThat(french.formatSpokenWeekday(SATURDAY, isToday = false)).isEqualTo("samedi")
        assertThat(french.formatWeekday(SATURDAY, isToday = true, todayLabel = "Auj.")).isEqualTo("Auj.")
    }

    private fun clock(languageTag: String) =
        WeatherForecastClock(forecastZoneId = ZoneOffset.UTC, locale = Locale.forLanguageTag(languageTag))

    private companion object {
        const val SATURDAY = 1_781_343_000_000L // 2026-06-13 09:30 UTC
    }
}
