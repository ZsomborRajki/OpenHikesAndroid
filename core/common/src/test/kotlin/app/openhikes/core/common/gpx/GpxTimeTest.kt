package app.openhikes.core.common.gpx

import app.openhikes.core.model.GpxTrack
import app.openhikes.core.testing.parseSingle
import com.google.common.truth.Truth.assertWithMessage
import java.time.Instant
import org.junit.Test

/** The ways of writing a `<time>` that are read. Which times are believed is `GpxParserTest`'s. */
class GpxTimeTest {
    @Test
    fun aTimeIsReadWithOrWithoutAColonInItsOffset() {
        val times = mapOf(
            "2026-06-12T10:00:00+02:00" to "2026-06-12T08:00:00Z",
            "2026-06-12T10:00:00+0200" to "2026-06-12T08:00:00Z",
            "2026-06-12T10:00:00+02" to "2026-06-12T08:00:00Z",
            "2026-06-12T10:00:00-0730" to "2026-06-12T17:30:00Z",
            "2026-06-12T10:00:00.5-0700" to "2026-06-12T17:00:00.500Z"
        )

        times.forEach { (written, instant) ->
            val track = trackTimed(written)
            val expected = Instant.parse(instant).toEpochMilli()
            assertWithMessage(written).that(track.route.first().timestampEpochMillis).isEqualTo(expected)
            assertWithMessage(written).that(track.startTimeEpochMillis).isEqualTo(expected)
        }
    }

    @Test
    fun aTimeThatIsNoTimeIsReadAsNone() {
        val noTimes = listOf("2026-06-12T10:00:00+02000", "2026-06-12T10:00:00+9999", "2026-06-12 +0200", "+0200")

        noTimes.forEach { written ->
            assertWithMessage(written).that(trackTimed(written).route.first().timestampEpochMillis).isNull()
        }
    }

    private fun trackTimed(time: String): GpxTrack {
        val file = """<gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1"><trk><trkseg>""" +
            """<trkpt lat="47.63" lon="12.86"><time>$time</time></trkpt><trkpt lat="47.64" lon="12.86"/>""" +
            "</trkseg></trk></gpx>"
        return (GpxParser.parseSingle(file.encodeToByteArray()) as GpxParseResult.Success).value
    }
}
