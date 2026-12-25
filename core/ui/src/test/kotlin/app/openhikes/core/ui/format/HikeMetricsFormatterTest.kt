package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeMetricsFormatterTest {
    @Test
    fun aPhoneLanguageWithoutATranslationUsesEnglishDateWords() {
        val danish = Locale.forLanguageTag("da-DK")
        val date = HikeMetricsFormatter.formatDate(1_767_225_600_000L, danish, ZoneOffset.UTC)
        assertThat(date).contains("Jan")
        assertThat(HikeMetricsFormatter.formatDate(1_767_225_600_000L, Locale.FRANCE, ZoneOffset.UTC))
            .contains("janv")
    }

    @Test
    fun formatsMetricAndImperialDistancesElevationsSpeedsAndDurations() {
        assertThat(HikeMetricsFormatter.formatDistance(750.0, DistanceUnit.METRIC, Locale.US))
            .isEqualTo("750 m")
        assertThat(HikeMetricsFormatter.formatDistance(5400.0, DistanceUnit.METRIC, Locale.US))
            .isEqualTo("5.4 km")
        assertThat(HikeMetricsFormatter.formatDistance(5400.0, DistanceUnit.METRIC, Locale.GERMANY))
            .isEqualTo("5,4 km")
        assertThat(HikeMetricsFormatter.formatDistance(100.0, DistanceUnit.IMPERIAL, Locale.US))
            .isEqualTo("328 ft")
        assertThat(HikeMetricsFormatter.formatDistance(3218.688, DistanceUnit.IMPERIAL, Locale.US))
            .isEqualTo("2.0 mi")

        assertThat(HikeMetricsFormatter.formatElevation(500.0, DistanceUnit.METRIC, Locale.US))
            .isEqualTo("500 m")
        assertThat(HikeMetricsFormatter.formatSpokenElevation(500.0, DistanceUnit.METRIC, Locale.US))
            .isEqualTo("500 meters")
        assertThat(HikeMetricsFormatter.formatSpokenDistance(2000.0, DistanceUnit.METRIC, Locale.US))
            .isEqualTo("2.0 kilometers")
        assertThat(HikeMetricsFormatter.formatSpeed(1.5, DistanceUnit.METRIC, Locale.US))
            .isEqualTo("5.4 km/h")
        assertThat(HikeMetricsFormatter.formatSpokenSpeed(1.5, DistanceUnit.METRIC, Locale.US))
            .isEqualTo("5.4 kilometers per hour")
        assertThat(HikeMetricsFormatter.formatAccuracy(8.0, DistanceUnit.METRIC, Locale.US))
            .isEqualTo("±8 m")
        assertThat(HikeMetricsFormatter.formatCount(1250, Locale.US))
            .isEqualTo("1,250")

        assertThat(HikeMetricsFormatter.formatDuration(45.0)).isEqualTo("45s")
        assertThat(HikeMetricsFormatter.formatDuration(720.0)).isEqualTo("12m")
        assertThat(HikeMetricsFormatter.formatDuration(3600.0)).isEqualTo("1h")
        assertThat(HikeMetricsFormatter.formatDuration(5400.0)).isEqualTo("1h 30m")
        assertThat(HikeMetricsFormatter.formatSpokenDuration(5400.0)).isEqualTo("1 hour 30 minutes")
        assertThat(HikeMetricsFormatter.formatWalkTimeLeft(13_050.0)).isEqualTo("3h 38m")
        assertThat(HikeMetricsFormatter.formatWalkTimeLeft(45.0)).isEqualTo("1m")

        val dateText = HikeMetricsFormatter.formatDate(1_767_225_600_000L, Locale.US, ZoneOffset.UTC)
        assertThat(dateText).contains("2026")
    }

    @Test
    fun distanceDrawsAndSpeaksWholeMajorUnitsFromOneHundred() {
        val metric = DistanceUnit.METRIC
        val imperial = DistanceUnit.IMPERIAL
        val locale = Locale.US

        assertThat(HikeMetricsFormatter.formatDistance(99_950.0, metric, locale)).isEqualTo("100.0 km")
        assertThat(HikeMetricsFormatter.formatSpokenDistance(99_950.0, metric, locale)).isEqualTo("100.0 kilometers")
        assertThat(HikeMetricsFormatter.formatDistance(100_000.0, metric, locale)).isEqualTo("100 km")
        assertThat(HikeMetricsFormatter.formatSpokenDistance(100_000.0, metric, locale)).isEqualTo("100 kilometers")
        assertThat(HikeMetricsFormatter.formatDistance(123_400.0, metric, locale)).isEqualTo("123 km")
        assertThat(HikeMetricsFormatter.formatSpokenDistance(123_400.0, metric, locale)).isEqualTo("123 kilometers")

        assertThat(HikeMetricsFormatter.formatDistance(160_934.4, imperial, locale)).isEqualTo("100 mi")
        assertThat(HikeMetricsFormatter.formatSpokenDistance(160_934.4, imperial, locale)).isEqualTo("100 miles")
        assertThat(HikeMetricsFormatter.formatDistance(200_000.0, imperial, locale)).isEqualTo("124 mi")
        assertThat(HikeMetricsFormatter.formatSpokenDistance(200_000.0, imperial, locale)).isEqualTo("124 miles")
    }

    @Test
    fun aHeightThatRoundsToZeroHasNoMinusSignInAnyUnitOrLanguage() {
        val metric = DistanceUnit.METRIC
        val imperial = DistanceUnit.IMPERIAL
        val locale = Locale.US
        for (meters in listOf(-0.49, -0.4, -0.1, -0.0, 0.0, 0.4)) {
            assertThat(HikeMetricsFormatter.formatElevation(meters, metric, locale)).isEqualTo("0 m")
            assertThat(HikeMetricsFormatter.formatSpokenElevation(meters, metric, locale)).isEqualTo("0 meters")
        }
        // A foot is shorter than a meter, so fewer heights round to none.
        for (meters in listOf(-0.15, -0.1, -0.0, 0.0, 0.15)) {
            assertThat(HikeMetricsFormatter.formatElevation(meters, imperial, locale)).isEqualTo("0 ft")
            assertThat(HikeMetricsFormatter.formatSpokenElevation(meters, imperial, locale)).isEqualTo("0 feet")
        }
        // Finnish and Arabic are not shipped: English words, with the figure in the phone's own digits.
        val arabic = Locale.forLanguageTag("ar-EG")
        assertThat(HikeMetricsFormatter.formatElevation(-0.4, metric, Locale.GERMANY)).isEqualTo("0 m")
        assertThat(HikeMetricsFormatter.formatElevation(-0.4, metric, Locale.forLanguageTag("fi-FI"))).isEqualTo("0 m")
        assertThat(HikeMetricsFormatter.formatElevation(-0.4, metric, arabic))
            .isEqualTo(HikeMetricsFormatter.formatElevation(0.0, metric, arabic))

        // Below sea level by a meter or more, the sign is the height.
        assertThat(HikeMetricsFormatter.formatElevation(-0.6, metric, locale)).isEqualTo("-1 m")
        assertThat(HikeMetricsFormatter.formatElevation(-0.4, imperial, locale)).isEqualTo("-1 ft")
        assertThat(HikeMetricsFormatter.formatSpokenElevation(-430.0, metric, locale)).isEqualTo("-430 meters")
    }

    @Test
    fun unitsAndDurationsAreInTheHikersLanguageWithThePluralTheNumberTakes() {
        val russian = Locale.forLanguageTag("ru")
        assertThat(HikeMetricsFormatter.formatDistance(5400.0, DistanceUnit.METRIC, russian)).isEqualTo("5,4 км")
        assertThat(HikeMetricsFormatter.formatSpeed(1.5, DistanceUnit.METRIC, russian)).isEqualTo("5,4 км/ч")
        assertThat(HikeMetricsFormatter.formatSpokenElevation(1.0, DistanceUnit.METRIC, russian))
            .isEqualTo("1 метр")
        assertThat(HikeMetricsFormatter.formatSpokenElevation(5.0, DistanceUnit.METRIC, russian))
            .isEqualTo("5 метров")
        assertThat(HikeMetricsFormatter.formatDuration(5400.0, russian)).isEqualTo("1\u00A0ч 30\u00A0мин")
        assertThat(HikeMetricsFormatter.formatSpokenDuration(5460.0, russian)).isEqualTo("1 час 31 минута")
        assertThat(HikeMetricsFormatter.majorDistanceUnitLabel(DistanceUnit.METRIC, russian)).isEqualTo("км")

        val german = Locale.GERMANY
        assertThat(HikeMetricsFormatter.formatSpokenDistance(2000.0, DistanceUnit.METRIC, german))
            .isEqualTo("2,0 Kilometer")
        assertThat(HikeMetricsFormatter.formatSpokenDuration(60.0, german)).isEqualTo("1 Minute")
        assertThat(HikeMetricsFormatter.formatPercent(0.45, german)).isEqualTo("45\u00A0%")
        assertThat(HikeMetricsFormatter.formatPercent(0.45, Locale.forLanguageTag("tr"))).isEqualTo("%45")

        // English keeps its own plural for one.
        assertThat(HikeMetricsFormatter.formatSpokenElevation(1.0, DistanceUnit.METRIC, Locale.US)).isEqualTo("1 meter")
        assertThat(HikeMetricsFormatter.formatSpokenDuration(1.0, Locale.US)).isEqualTo("1 second")
    }

    @Test
    fun theCompactClockSetsHoursBesideMinutesInWordsEveryLanguageCanRead() {
        fun compact(seconds: Double, tag: String) =
            HikeMetricsFormatter.formatDuration(seconds, Locale.forLanguageTag(tag)).replace('\u00A0', ' ')

        // No conjunction between an hour and its minutes, where ICU's narrow list puts one.
        assertThat(compact(5400.0, "pl")).isEqualTo("1 h 30 min")
        assertThat(compact(5400.0, "hu")).isEqualTo("1 ó 30 p")
        assertThat(compact(5400.0, "pt-PT")).isEqualTo("1 h 30 min")
        // Ukrainian minutes and Turkish hours take ICU's short units, which stay words.
        assertThat(compact(5400.0, "uk")).isEqualTo("1 год 30 хв")
        assertThat(compact(720.0, "uk")).isEqualTo("12 хв")
        assertThat(compact(7500.0, "tr")).isEqualTo("2 sa. 5 dk.")
        assertThat(compact(45.0, "tr")).isEqualTo("45 sn.")
    }

    @Test
    fun durationDisplaySecondsUseRoundedSecondsBeforeTheFirstMinuteAndWholeMinutesAfter() {
        assertThat(HikeMetricsFormatter.durationDisplaySeconds(-2.0)).isEqualTo(0L)
        assertThat(HikeMetricsFormatter.durationDisplaySeconds(59.4)).isEqualTo(59L)
        assertThat(HikeMetricsFormatter.durationDisplaySeconds(59.6)).isEqualTo(60L)
        assertThat(HikeMetricsFormatter.durationDisplaySeconds(119.4)).isEqualTo(60L)
        assertThat(HikeMetricsFormatter.durationDisplaySeconds(119.6)).isEqualTo(120L)
        assertThat(HikeMetricsFormatter.durationDisplaySeconds(3_599.6)).isEqualTo(3_600L)
        assertThat(HikeMetricsFormatter.durationDisplaySeconds(3_659.4)).isEqualTo(3_600L)
        assertThat(HikeMetricsFormatter.durationDisplaySeconds(3_659.6)).isEqualTo(3_660L)
    }

    @Test
    fun timeSpentIsInWholeMinutesRoundedDownSoAClockThatStandsStillNeverReadsAhead() {
        assertThat(HikeMetricsFormatter.formatElapsed(0.0, Locale.US)).isEqualTo("0m")
        assertThat(HikeMetricsFormatter.formatElapsed(59.9, Locale.US)).isEqualTo("0m")
        assertThat(HikeMetricsFormatter.formatElapsed(2_399.0, Locale.US)).isEqualTo("39m")
        assertThat(HikeMetricsFormatter.formatElapsed(3_600.0, Locale.US)).isEqualTo("1h")
        assertThat(HikeMetricsFormatter.formatElapsed(3_959.0, Locale.US)).isEqualTo("1h 5m")
        assertThat(HikeMetricsFormatter.formatElapsed(-5.0, Locale.US)).isEqualTo("0m")
        assertThat(HikeMetricsFormatter.formatElapsed(Double.NaN, Locale.US)).isEqualTo("0m")
        assertThat(HikeMetricsFormatter.formatSpokenElapsed(3_959.0, Locale.US)).isEqualTo("1 hour 5 minutes")
        assertThat(HikeMetricsFormatter.formatElapsed(3_959.0, Locale.forLanguageTag("ru")))
            .isEqualTo("1\u00A0ч 5\u00A0мин")
    }

    @Test
    fun theChartsUnitLabelIsTheSymbolBesideAFigure() {
        assertThat(HikeMetricsFormatter.majorDistanceUnitLabel(DistanceUnit.METRIC, Locale.US)).isEqualTo("km")
        assertThat(HikeMetricsFormatter.majorDistanceUnitLabel(DistanceUnit.IMPERIAL, Locale.US)).isEqualTo("mi")
        assertThat(HikeMetricsFormatter.majorDistanceUnitLabel(DistanceUnit.IMPERIAL, Locale.GERMANY)).isEqualTo("mi")
    }

    @Test
    fun eachLanguageBuildsItsFormattersOnceAndAChangedLanguageGetsItsOwn() {
        assertThat(LocaleUnits.of(Locale.GERMANY)).isSameInstanceAs(LocaleUnits.of(Locale.GERMANY))
        assertThat(LocaleUnits.of(Locale.FRANCE)).isNotSameInstanceAs(LocaleUnits.of(Locale.GERMANY))
        assertThat(HikeMetricsFormatter.formatDuration(5400.0, Locale.US)).isEqualTo("1h 30m")
        assertThat(HikeMetricsFormatter.formatDuration(5400.0, Locale.forLanguageTag("ru")))
            .isEqualTo("1\u00A0ч 30\u00A0мин")
    }
}
