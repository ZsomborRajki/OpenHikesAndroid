package app.openhikes.core.common.widget

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.widgetPosition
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
            polylineDistancesMeters = listOf(0.0, 8_000.0, 8_000.0),
            routeRevision = "23abb5",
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
                metersLeft = 4_800.0,
                direction = TrailWalkDirection.TOWARDS_START
            ),
            updatedAtEpochMillis = 1_750_000_010_000L
        )

        val encoded = WidgetSnapshotCodec.encodeTrail(original)
        assertThat(WidgetSnapshotCodec.decodeTrail(encoded)).isEqualTo(original)
        val unknownDirection = encoded.replace("towardsStart", "futureDirection")
        val unknown = checkNotNull(WidgetSnapshotCodec.decodeTrail(unknownDirection))
        assertThat(unknown.liveFix).isEqualTo(original.liveFix)
        assertThat(unknown.widgetPosition).isNull()
    }

    @Test
    fun longDecimatedTrailPayloadStaysCompactUnderSixteenKilobytes() {
        val longRoute = (0 until 20_000).map { step ->
            val offset = step * 1e-5
            RouteCoordinate(latitude = 47.63 + offset, longitude = 12.86 + offset)
        }
        val snapshot = SharedTrailSnapshot.fromHike(
            hike = Hike(
                id = HikeId("long-trail"),
                title = "Very long trail",
                distanceMeters = 0.0,
                dateEpochMillis = 1_750_000_000_000L,
                route = longRoute
            ),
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

    @Test
    fun theTrailStatsFiguresRoundTrip() {
        val trail = SharedTrailSnapshot(
            hikeId = HikeId("thumsee"),
            title = "Thumsee Loop",
            tintHex = "#34C759FF",
            totalDistanceMeters = 8_000.0,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            elevationProfileMeters = listOf(530.0, 610.5, 910.0, 700.0),
            elevationProfilePauseIndices = listOf(2),
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.ACTIVE,
                coveredFraction = 0.4,
                furthestDistanceMeters = 3_200.0,
                activeSeconds = 2_400.0,
                startedAtEpochMillis = 1_749_997_000_000L,
                ascentLeftMeters = 0.0
            ),
            updatedAtEpochMillis = 1_750_000_010_000L
        )
        val recording = SharedRecordingSnapshot(
            sessionId = "session-1",
            startedAtEpochMillis = 1_749_998_000_000L,
            distanceMeters = 3_420.0,
            pointCount = 185,
            polyline = listOf(GeoCoordinate(47.63, 12.86)),
            elapsedSeconds = 1_740.5,
            updatedAtEpochMillis = 1_750_000_000_000L
        )

        assertThat(WidgetSnapshotCodec.decodeTrail(WidgetSnapshotCodec.encodeTrail(trail))).isEqualTo(trail)
        assertThat(WidgetSnapshotCodec.decodeRecording(WidgetSnapshotCodec.encodeRecording(recording)))
            .isEqualTo(recording)
    }

    /**
     * A file in the format the app wrote before the Trail Stats figures, exactly as its encoder
     * wrote one: every field, nulls and all, and none of the new ones.
     */
    @Test
    fun aTrailFileWrittenBeforeTheTrailStatsFiguresStillDecodes() {
        val written = """
            {"schemaVersion":1,"hikeId":"thumsee","title":"Thumsee Loop","tintHex":"#34C759FF",
            "totalDistanceMeters":8000.0,"polyline":[{"lat":47.63,"lon":12.86},{"lat":47.64,"lon":12.87}],
            "pauseIndices":[],"elevationLowMeters":530.0,"elevationHighMeters":910.0,
            "elevationGainMeters":420.0,"elevationLossMeters":null,
            "liveFix":{"coordinate":{"lat":47.635,"lon":12.865},"distanceAlongRouteMeters":3100.0,
            "offRouteMeters":4.5,"timestampEpochMillis":1750000000000,"elevationMeters":680.0},
            "walk":{"state":"active","coveredFraction":0.4,"furthestDistanceMeters":3200.0,
            "activeSeconds":2400.0,"startedAtEpochMillis":1749997000000,"secondsLeft":3600.0,
            "metersLeft":null},"updatedAtEpochMillis":1750000010000}
        """.trimIndent().replace("\n", "")

        val decoded = checkNotNull(WidgetSnapshotCodec.decodeTrail(written))

        assertThat(decoded.title).isEqualTo("Thumsee Loop")
        assertThat(decoded.elevationGainMeters).isEqualTo(420.0)
        assertThat(decoded.elevationLossMeters).isNull()
        assertThat(decoded.liveFix?.elevationMeters).isEqualTo(680.0)
        assertThat(decoded.walk?.secondsLeft).isEqualTo(3_600.0)
        assertThat(decoded.elevationProfileMeters).isNull()
        assertThat(decoded.elevationProfilePauseIndices).isNull()
        assertThat(decoded.walk?.ascentLeftMeters).isNull()
        assertThat(decoded.widgetPosition).isNull()
        assertThat(decoded.walk?.direction).isNull()
        assertThat(decoded.polylineDistancesMeters).isNull()
        assertThat(decoded.routeRevision).isNull()
    }

    @Test
    fun aRecordingFileWrittenBeforeItCarriedItsClockStillDecodesAndCountsFromItsStart() {
        val written = """
            {"schemaVersion":1,"sessionId":"session-1","startedAtEpochMillis":1749998000000,
            "distanceMeters":3420.0,"pointCount":185,"polyline":[{"lat":47.63,"lon":12.86}],
            "pauseIndices":[],"elevationGainMeters":240.0,"averageSpeedMps":null,
            "isCapturingFixes":true,"updatedAtEpochMillis":1750000000000}
        """.trimIndent().replace("\n", "")

        val decoded = checkNotNull(WidgetSnapshotCodec.decodeRecording(written))

        assertThat(decoded.distanceMeters).isEqualTo(3_420.0)
        assertThat(decoded.elapsedSeconds).isNull()
        assertThat(decoded.recordedSeconds).isEqualTo(2_000.0)
    }

    @Test
    fun aProfileHeightThatIsNotANumberRejectsTheFileAndStrayPauseIndicesAreDropped() {
        val base = WidgetSnapshotCodec.encodeTrail(
            SharedTrailSnapshot(
                hikeId = HikeId("thumsee"),
                title = "Thumsee Loop",
                tintHex = "#34C759FF",
                totalDistanceMeters = 8_000.0,
                polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
                elevationProfileMeters = listOf(530.0, 610.0, 910.0),
                elevationProfilePauseIndices = listOf(1),
                updatedAtEpochMillis = 1_750_000_010_000L
            )
        )
        val overflowing = base.replace("[530.0,610.0,910.0]", "[530.0,1e999,910.0]")
        val strayPauses = base.replace(
            "\"elevationProfilePauseIndices\":[1]",
            "\"elevationProfilePauseIndices\":[0,2,2,7]"
        )
        val strayPausesOnly = base.replace(
            "\"elevationProfilePauseIndices\":[1]",
            "\"elevationProfilePauseIndices\":[0,7]"
        )

        assertThat(overflowing).isNotEqualTo(base)
        assertThat(WidgetSnapshotCodec.decodeTrail(overflowing)).isNull()
        assertThat(WidgetSnapshotCodec.decodeTrail(strayPauses)?.elevationProfilePauseIndices).containsExactly(2)
        assertThat(WidgetSnapshotCodec.decodeTrail(strayPausesOnly)?.elevationProfilePauseIndices).isNull()
        assertThat(WidgetSnapshotCodec.decodeTrail(base)?.elevationProfilePauseIndices).containsExactly(1)
    }
}
