package app.openhikes.core.common.widget

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailWidgetLineDecimator
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WidgetSnapshotCodecTest {
    @Test
    fun trailSnapshotWithWalkAndLiveFixRoundTripsCleanly() {
        val original = SharedTrailSnapshot(
            hikeId = HikeId("thumsee"),
            title = "Thumsee Loop",
            tintHex = "#34C759FF",
            totalDistanceMeters = 8_000.0,
            polyline = listOf(
                GeoCoordinate(47.63, 12.86),
                GeoCoordinate(47.64, 12.87),
                GeoCoordinate(47.65, 12.88)
            ),
            pauseIndices = listOf(2),
            elevationLowMeters = 530.0,
            elevationHighMeters = 910.0,
            elevationGainMeters = 420.0,
            elevationLossMeters = 415.0,
            liveFix = SharedTrailSnapshot.LiveFix(
                coordinate = GeoCoordinate(47.635, 12.865),
                distanceAlongRouteMeters = 3_100.0,
                offRouteMeters = 4.5,
                timestampEpochMillis = 1_750_000_000_000L,
                elevationMeters = 680.0
            ),
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.PAUSED,
                coveredFraction = 0.4,
                furthestDistanceMeters = 3_200.0,
                activeSeconds = 2_400.0,
                startedAtEpochMillis = 1_749_997_000_000L,
                secondsLeft = 3_600.0,
                metersLeft = 4_800.0
            ),
            updatedAtEpochMillis = 1_750_000_010_000L
        )

        val encoded = WidgetSnapshotCodec.encodeTrail(original)
        assertThat(WidgetSnapshotCodec.decodeTrail(encoded)).isEqualTo(original)
    }

    @Test
    fun longDecimatedTrailPayloadStaysCompactUnderSixteenKilobytes() {
        val longRoute = (0 until 20_000).map { step ->
            val offset = step * 1e-5
            RouteCoordinate(latitude = 47.63 + offset, longitude = 12.86 + offset)
        }
        val decimated = TrailWidgetLineDecimator.decimate(longRoute)
        val snapshot = SharedTrailSnapshot(
            hikeId = HikeId("long-trail"),
            title = "Very long trail",
            tintHex = "#34C759FF",
            totalDistanceMeters = 90_000.0,
            polyline = decimated.polyline,
            pauseIndices = decimated.pauseIndices,
            updatedAtEpochMillis = 1_750_000_000_000L
        )

        val encoded = WidgetSnapshotCodec.encodeTrail(snapshot)
        assertThat(encoded.toByteArray(Charsets.UTF_8).size).isLessThan(16_000)
        assertThat(WidgetSnapshotCodec.decodeTrail(encoded)).isEqualTo(snapshot)
    }

    @Test
    fun recordingAndWeatherSnapshotsRoundTripAndRejectCorruptOrFutureSchema() {
        val recording = SharedRecordingSnapshot(
            sessionId = "rec-9",
            startedAtEpochMillis = 1_750_000_000_000L,
            distanceMeters = 1_850.0,
            pointCount = 95,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.634, 12.864)),
            elevationGainMeters = 120.0,
            averageSpeedMps = 1.25,
            isCapturingFixes = true,
            updatedAtEpochMillis = 1_750_000_500_000L
        )
        assertThat(WidgetSnapshotCodec.decodeRecording(WidgetSnapshotCodec.encodeRecording(recording)))
            .isEqualTo(recording)

        val weather = checkNotNull(
            SharedWeatherReading.create(
                temperatureCelsius = 16.4,
                capturedAtEpochMillis = 1_750_000_000_000L,
                subject = SharedWeatherReading.Subject.Trail(HikeId("h-1"))
            )
        )
        assertThat(WidgetSnapshotCodec.decodeWeather(WidgetSnapshotCodec.encodeWeather(weather)))
            .isEqualTo(weather)

        val futureSchema = WidgetSnapshotCodec.encodeWeather(
            weather
        ).replace("\"schemaVersion\":1", "\"schemaVersion\":9")
        assertThat(WidgetSnapshotCodec.decodeWeather(futureSchema)).isNull()
        assertThat(WidgetSnapshotCodec.decodeTrail("{not json")).isNull()
    }
}
