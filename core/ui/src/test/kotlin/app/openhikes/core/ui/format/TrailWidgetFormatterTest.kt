package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailWidgetPolicy
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailWidgetFormatterTest {
    private val words = ResourceFormatterWords(RuntimeEnvironment.getApplication())

    private val now = 1_750_000_000_000L

    @Test
    fun idleTrailSpeechOmitsProgressStatusSoLengthIsNotSpokenTwice() {
        val snapshot = SharedTrailSnapshot(
            hikeId = HikeId("h1"),
            title = "Thumsee Loop",
            tintHex = "#34C759FF",
            totalDistanceMeters = 4_200.0,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            elevationGainMeters = 480.0,
            updatedAtEpochMillis = now
        )
        val metrics = TrailWidgetFormatter.formatMetrics(
            candidates = TrailWidgetPolicy.trailMetrics(snapshot, limit = 2),
            unit = DistanceUnit.METRIC,
            words = words,
            locale = Locale.US
        )
        val weather = checkNotNull(
            SharedWeatherReading.create(12.2, now, SharedWeatherReading.Subject.Trail(snapshot.hikeId))
        )

        assertThat(TrailWidgetFormatter.progressStatusText(snapshot, DistanceUnit.METRIC, words, Locale.US)).isNull()

        val spoken = TrailWidgetFormatter.trailAccessibilityDescription(
            snapshot = snapshot,
            metrics = metrics,
            weather = weather,
            unit = DistanceUnit.METRIC,
            words = words,
            locale = Locale.US
        )
        assertThat(spoken).isEqualTo("Thumsee Loop, Ascent 480 meters, Length 4.2 kilometers, 12 degrees Celsius")
    }

    @Test
    fun pausedWalkUsesCoverageAndDirectedRemainingDistanceInSpeech() {
        val snapshot = SharedTrailSnapshot(
            hikeId = HikeId("h1"),
            title = "Thumsee Loop",
            tintHex = "#34C759FF",
            totalDistanceMeters = 10_000.0,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            elevationGainMeters = 420.0,
            liveFix = SharedTrailSnapshot.LiveFix(
                coordinate = GeoCoordinate(47.635, 12.865),
                distanceAlongRouteMeters = 6_200.0,
                offRouteMeters = 4.0,
                timestampEpochMillis = now,
                elevationMeters = 750.0
            ),
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.PAUSED,
                coveredFraction = 0.5,
                furthestDistanceMeters = 8_000.0,
                activeSeconds = 1_800.0,
                startedAtEpochMillis = now - 1_800_000L,
                metersLeft = 6_200.0
            ),
            updatedAtEpochMillis = now
        )

        val status = TrailWidgetFormatter.progressStatusText(snapshot, DistanceUnit.METRIC, words, Locale.US)
        assertThat(status).isEqualTo("Paused · 50% hiked · 6.2 km left")
    }

    @Test
    fun recordingSpeechIncludesPausedTitlePointCountMetricsAndImperialWeatherWithoutDuplicatingDistance() {
        val snapshot = SharedRecordingSnapshot(
            sessionId = "rec-1",
            startedAtEpochMillis = now - 900_000L,
            distanceMeters = 1_609.344,
            pointCount = 120,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            elevationGainMeters = 100.0,
            averageSpeedMps = 1.34112,
            isCapturingFixes = false,
            updatedAtEpochMillis = now
        )
        val metrics = TrailWidgetFormatter.formatMetrics(
            candidates = TrailWidgetPolicy.recordingMetrics(snapshot, limit = 3),
            unit = DistanceUnit.IMPERIAL,
            words = words,
            locale = Locale.US
        )
        val weather = checkNotNull(
            SharedWeatherReading.create(10.0, now, SharedWeatherReading.Subject.Hiker)
        )

        val spoken = TrailWidgetFormatter.recordingAccessibilityDescription(
            snapshot = snapshot,
            metrics = metrics,
            weather = weather,
            unit = DistanceUnit.IMPERIAL,
            words = words,
            locale = Locale.US
        )
        assertThat(spoken).isEqualTo(
            "Recording Paused, 120 pts, Ascent 328 feet, Hiked 1.0 miles, " +
                "Average speed 3.0 miles per hour, 50 degrees Fahrenheit"
        )
    }

    @Test
    @Config(qualifiers = "ru")
    fun widgetPhrasesAreWholeSentencesInTheAppLanguageWithItsPlurals() {
        val russian = Locale.forLanguageTag("ru")
        val russianWords = ResourceFormatterWords(RuntimeEnvironment.getApplication())
        val snapshot = SharedTrailSnapshot(
            hikeId = HikeId("h1"),
            title = "Thumsee Loop",
            tintHex = "#34C759FF",
            totalDistanceMeters = 10_000.0,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            liveFix = SharedTrailSnapshot.LiveFix(
                coordinate = GeoCoordinate(47.635, 12.865),
                distanceAlongRouteMeters = 6_200.0,
                offRouteMeters = 4.0,
                timestampEpochMillis = now
            ),
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.PAUSED,
                coveredFraction = 0.5,
                furthestDistanceMeters = 8_000.0,
                activeSeconds = 1_800.0,
                startedAtEpochMillis = now - 1_800_000L,
                metersLeft = 6_200.0
            ),
            updatedAtEpochMillis = now
        )

        assertThat(TrailWidgetFormatter.progressStatusText(snapshot, DistanceUnit.METRIC, russianWords, russian))
            .isEqualTo("На паузе · Пройдено 50\u00A0% · осталось 6,2 км")
        assertThat(TrailWidgetFormatter.pointCountText(1, russianWords, russian)).isEqualTo("1 точка")
        assertThat(TrailWidgetFormatter.pointCountText(3, russianWords, russian)).isEqualTo("3 точки")
        assertThat(TrailWidgetFormatter.pointCountText(120, russianWords, russian)).isEqualTo("120 точек")
    }
}

