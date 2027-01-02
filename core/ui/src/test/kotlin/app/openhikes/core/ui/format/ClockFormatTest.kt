package app.openhikes.core.ui.format

import android.content.Intent
import android.content.res.Configuration
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.MapNameLanguage
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.ui.components.PhotoPresentationFormatter
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClockFormatTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = RuntimeEnvironment.getApplication()
    private val words = ResourceFormatterWords(context)
    private val originalTime1224 = Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)

    @After
    fun restoreClockSetting() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, originalTime1224)
    }

    @Test
    fun androidBoundaryResolvesExplicitSystem12And24HourOverrides() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        assertThat(context.is24HourClock()).isTrue()

        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        assertThat(context.is24HourClock()).isFalse()
    }

    @Test
    fun usEnglishHonors24HourAnd12HourOverridesAcrossNoonMidnightAndAfternoon() {
        val zone = ZoneId.of("UTC")
        val midnight = ZonedDateTime.of(2026, 6, 15, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
        val noon = ZonedDateTime.of(2026, 6, 15, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val afternoon = ZonedDateTime.of(2026, 6, 15, 15, 5, 0, 0, zone).toInstant().toEpochMilli()

        assertThat(ClockFormat.formatHour(midnight, Locale.US, zone, is24Hour = true)).isEqualTo("00")
        assertThat(ClockFormat.formatHour(noon, Locale.US, zone, is24Hour = true)).isEqualTo("12")
        assertThat(ClockFormat.formatHour(afternoon, Locale.US, zone, is24Hour = true)).isEqualTo("15")
        assertThat(normalizeSpaces(ClockFormat.formatHour(midnight, Locale.US, zone, is24Hour = false)))
            .isEqualTo("12 AM")
        assertThat(normalizeSpaces(ClockFormat.formatHour(noon, Locale.US, zone, is24Hour = false)))
            .isEqualTo("12 PM")
        assertThat(normalizeSpaces(ClockFormat.formatHour(afternoon, Locale.US, zone, is24Hour = false)))
            .isEqualTo("3 PM")

        assertThat(HikeMetricsFormatter.formatTimeOfDay(midnight, Locale.US, zone, is24Hour = true)).isEqualTo("00:00")
        assertThat(HikeMetricsFormatter.formatTimeOfDay(noon, Locale.US, zone, is24Hour = true)).isEqualTo("12:00")
        assertThat(HikeMetricsFormatter.formatTimeOfDay(afternoon, Locale.US, zone, is24Hour = true)).isEqualTo("15:05")
        assertThat(normalizeSpaces(HikeMetricsFormatter.formatTimeOfDay(midnight, Locale.US, zone, is24Hour = false)))
            .isEqualTo("12:00 AM")
        assertThat(normalizeSpaces(HikeMetricsFormatter.formatTimeOfDay(noon, Locale.US, zone, is24Hour = false)))
            .isEqualTo("12:00 PM")
        assertThat(normalizeSpaces(HikeMetricsFormatter.formatTimeOfDay(afternoon, Locale.US, zone, is24Hour = false)))
            .isEqualTo("3:05 PM")

        assertThat(HikeMetricsFormatter.formatDateTime(afternoon, Locale.US, zone, is24Hour = true))
            .isEqualTo("Jun 15, 2026, 15:05")
        assertThat(normalizeSpaces(HikeMetricsFormatter.formatDateTime(afternoon, Locale.US, zone, is24Hour = false)))
            .isEqualTo("Jun 15, 2026, 3:05 PM")
    }

    @Test
    fun germanHonors12HourOverrideAnd24HourClockOnTheSameLocale() {
        val zone = ZoneId.of("UTC")
        val midnight = ZonedDateTime.of(2026, 6, 15, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
        val noon = ZonedDateTime.of(2026, 6, 15, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val afternoon = ZonedDateTime.of(2026, 6, 15, 15, 5, 0, 0, zone).toInstant().toEpochMilli()

        assertThat(HikeMetricsFormatter.formatTimeOfDay(midnight, Locale.GERMANY, zone, is24Hour = true))
            .isEqualTo("00:00")
        assertThat(HikeMetricsFormatter.formatTimeOfDay(noon, Locale.GERMANY, zone, is24Hour = true))
            .isEqualTo("12:00")
        assertThat(HikeMetricsFormatter.formatTimeOfDay(afternoon, Locale.GERMANY, zone, is24Hour = true))
            .isEqualTo("15:05")

        val german12Afternoon = normalizeSpaces(
            HikeMetricsFormatter.formatTimeOfDay(afternoon, Locale.GERMANY, zone, is24Hour = false)
        )
        val german12Midnight = normalizeSpaces(
            HikeMetricsFormatter.formatTimeOfDay(midnight, Locale.GERMANY, zone, is24Hour = false)
        )
        val german12Noon = normalizeSpaces(
            HikeMetricsFormatter.formatTimeOfDay(noon, Locale.GERMANY, zone, is24Hour = false)
        )
        assertThat(german12Afternoon).isEqualTo("3:05 PM")
        assertThat(german12Midnight).isEqualTo("12:00 AM")
        assertThat(german12Noon).isEqualTo("12:00 PM")

        val germanHour24 = ClockFormat.formatHour(afternoon, Locale.GERMANY, zone, is24Hour = true)
        val germanHour12 = normalizeSpaces(ClockFormat.formatHour(afternoon, Locale.GERMANY, zone, is24Hour = false))
        assertThat(germanHour24).contains("15")
        assertThat(germanHour12).contains("3")
        assertThat(germanHour12).doesNotContain("15")
    }

    @Test
    fun forecastClockKeepsForecastZoneIndependentFromReaderZoneAndClockChoice() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val losAngeles = ZoneId.of("America/Los_Angeles")
        // 15:00 in Tokyo is 23:00 the previous day in Los Angeles.
        val tokyoAfternoon = ZonedDateTime.of(2026, 6, 15, 15, 0, 0, 0, tokyo).toInstant().toEpochMilli()
        val tokyoSunrise = ZonedDateTime.of(2026, 6, 15, 5, 25, 0, 0, tokyo).toInstant().toEpochMilli()
        val tokyoSunset = ZonedDateTime.of(2026, 6, 15, 19, 0, 0, 0, tokyo).toInstant().toEpochMilli()

        val us24 = WeatherForecastClock(
            forecastZoneId = tokyo,
            locale = Locale.US,
            readerZoneId = losAngeles,
            is24Hour = true
        )
        val us12 = us24.copy(is24Hour = false)

        assertThat(us24.formatHour(tokyoAfternoon)).isEqualTo("15")
        assertThat(us24.formatTime(tokyoSunrise)).isEqualTo("05:25")
        assertThat(us24.formatTime(tokyoSunset)).isEqualTo("19:00")

        assertThat(normalizeSpaces(us12.formatHour(tokyoAfternoon))).isEqualTo("3 PM")
        assertThat(normalizeSpaces(us12.formatTime(tokyoSunrise))).isEqualTo("5:25 AM")
        assertThat(normalizeSpaces(us12.formatTime(tokyoSunset))).isEqualTo("7:00 PM")
    }

    @Test
    fun trailStatsArrivalHonors12And24HourChoiceWhileDurationStaysElapsed() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 6, 15, 14, 0, 0, 0, zone).toInstant().toEpochMilli()
        // 1h 40m left -> arrives at 15:40 UTC.
        val walkTrail = SharedTrailSnapshot(
            hikeId = HikeId("h1"),
            title = "Ridge Trail",
            tintHex = "#34C759FF",
            totalDistanceMeters = 10_000.0,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            liveFix = SharedTrailSnapshot.LiveFix(
                coordinate = GeoCoordinate(47.635, 12.865),
                distanceAlongRouteMeters = 5_000.0,
                offRouteMeters = 2.0,
                timestampEpochMillis = now
            ),
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.ACTIVE,
                coveredFraction = 0.5,
                activeSeconds = 3_600.0,
                startedAtEpochMillis = now - 3_600_000L,
                metersLeft = 5_000.0,
                secondsLeft = 6_000.0
            ),
            updatedAtEpochMillis = now
        )

        val stats24 = TrailWidgetFormatter.trailStats(
            snapshot = walkTrail,
            nowEpochMillis = now,
            unit = DistanceUnit.METRIC,
            words = words,
            locale = Locale.US,
            zoneId = zone,
            is24Hour = true
        )
        val stats12 = TrailWidgetFormatter.trailStats(
            snapshot = walkTrail,
            nowEpochMillis = now,
            unit = DistanceUnit.METRIC,
            words = words,
            locale = Locale.US,
            zoneId = zone,
            is24Hour = false
        )

        assertThat(stats24.detail).isEqualTo("5.0 km · arrive about 15:40")
        assertThat(stats24.spokenLead).contains("arrive about 15:40")
        assertThat(normalizeSpaces(stats12.detail.orEmpty())).isEqualTo("5.0 km · arrive about 3:40 PM")
        assertThat(stats12.spokenLead.map(::normalizeSpaces)).contains("arrive about 3:40 PM")

        // Duration heading stays a duration, never a clock time.
        assertThat(stats24.heading).isEqualTo("1h 40m left")
        assertThat(stats12.heading).isEqualTo("1h 40m left")
    }

    @Test
    fun recordingStartAndPhotoPinSpokenTimeHonor12And24HourChoice() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 6, 15, 14, 0, 0, 0, zone).toInstant().toEpochMilli()
        val recording = SharedRecordingSnapshot(
            sessionId = "rec-1",
            startedAtEpochMillis = ZonedDateTime.of(2026, 6, 15, 13, 15, 0, 0, zone).toInstant().toEpochMilli(),
            distanceMeters = 2_000.0,
            pointCount = 50,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            isCapturingFixes = true,
            updatedAtEpochMillis = now
        )
        val rec24 = TrailWidgetFormatter.recordingStats(
            recording,
            now,
            DistanceUnit.METRIC,
            words,
            Locale.US,
            zone,
            is24Hour = true
        )
        val rec12 = TrailWidgetFormatter.recordingStats(
            recording,
            now,
            DistanceUnit.METRIC,
            words,
            Locale.US,
            zone,
            is24Hour = false
        )
        assertThat(rec24.detail).isEqualTo("Started 13:15")
        assertThat(normalizeSpaces(rec12.detail.orEmpty())).isEqualTo("Started 1:15 PM")

        val photoAt = ZonedDateTime.of(2026, 6, 15, 15, 5, 0, 0, zone).toInstant().toEpochMilli()
        val place = GeoCoordinate(47.63, 12.86)
        val pin = PhotoMapPin(
            photo = HikePhoto(id = "p1", hikeId = HikeId("h1"), capturedAtEpochMillis = photoAt, coordinate = place),
            photoIds = listOf("p1"),
            coordinate = place
        )
        assertThat(PhotoPresentationFormatter.pinSpokenLabel(pin, words, zone, Locale.US, is24Hour = true))
            .isEqualTo("Photo taken Jun 15, 2026, 15:05")
        assertThat(
            normalizeSpaces(PhotoPresentationFormatter.pinSpokenLabel(pin, words, zone, Locale.US, is24Hour = false))
        ).isEqualTo("Photo taken Jun 15, 2026, 3:05 PM")
    }

    @Test
    fun allShippedLanguagesFormatHourTimeAndDateTimeForBoth12And24HourOverrides() {
        val zone = ZoneId.of("UTC")
        val afternoon = ZonedDateTime.of(2026, 6, 15, 15, 5, 0, 0, zone).toInstant().toEpochMilli()
        for (language in MapNameLanguage.APP_LANGUAGES) {
            val locale = Locale.forLanguageTag(language)
            for (is24Hour in listOf(true, false)) {
                val hour = ClockFormat.formatHour(afternoon, locale, zone, is24Hour)
                val time = ClockFormat.formatTimeOfDay(afternoon, locale, zone, is24Hour)
                val dateTime = ClockFormat.formatDateTime(afternoon, locale, zone, is24Hour)
                assertWithMessage("$language is24Hour=$is24Hour hour").that(hour).isNotEmpty()
                assertWithMessage("$language is24Hour=$is24Hour time").that(time).isNotEmpty()
                assertWithMessage("$language is24Hour=$is24Hour dateTime").that(dateTime).isNotEmpty()
                if (is24Hour) {
                    assertWithMessage("$language 24h time=$time").that(time).contains("15")
                } else {
                    assertWithMessage("$language 12h time=$time").that(time).doesNotContain("15")
                }
            }
        }
    }

    @Test
    fun aPhoneLanguageWithoutATranslationLeavesNoWordOfItsOwnInADate() {
        val zone = ZoneId.of("UTC")
        val morning = ZonedDateTime.of(2026, 6, 15, 9, 30, 0, 0, zone).toInstant().toEpochMilli()

        val korean = ClockFormat.formatDateTime(morning, Locale.forLanguageTag("ko-KR"), zone, is24Hour = true)
        assertThat(korean).contains("Jun")
        assertThat(korean).doesNotContainMatch("\\p{IsHangul}")
        assertThat(ClockFormat.formatHour(morning, Locale.forLanguageTag("ko-KR"), zone, is24Hour = true))
            .isEqualTo("09")
        assertThat(ClockFormat.formatDateTime(morning, Locale.forLanguageTag("fi-FI"), zone, is24Hour = true))
            .doesNotContain("klo")
    }

    @Test
    fun theObservedClockFollowsTheSettingAfterAnInPlaceConfigurationChange() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        val configuration = mutableStateOf(Configuration(context.resources.configuration))
        var observed: Boolean? = null
        composeRule.setContent {
            CompositionLocalProvider(LocalConfiguration provides configuration.value) {
                observed = rememberIs24HourClock()
            }
        }
        composeRule.runOnIdle { assertThat(observed).isFalse() }

        // The screen stays, with the same context and lifecycle, and only its configuration changes.
        composeRule.runOnIdle {
            configuration.value = Configuration(configuration.value).apply { fontScale = 1.5f }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
            context.sendBroadcast(Intent(Intent.ACTION_TIME_CHANGED))
        }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()

        composeRule.runOnIdle { assertThat(observed).isTrue() }
    }

    private fun normalizeSpaces(value: String): String = value.replace('\u202F', ' ').replace('\u00A0', ' ')
}
