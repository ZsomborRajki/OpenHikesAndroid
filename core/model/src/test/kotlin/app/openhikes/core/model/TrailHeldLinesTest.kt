package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which drawn lines are kept for a stop to be put into, taken out of, or moved back onto. */
class TrailHeldLinesTest {
    private val start = GeoCoordinate(47.0, 12.0)
    private val end = GeoCoordinate(47.006, 12.009)
    private val stroke = TrailStroke(listOf(start, GeoCoordinate(47.006, 12.0), end), 30.0)
    private val answer = TrailTrace(listOf(TrailTracePiece(stroke.coordinates, true)))
    private val line = TrailTracePlan(TrailDraftEngine(), stroke, answer).plan(emptyList())
    private val lines = TrailHeldLines().apply { hold(line) }

    @Test
    fun aLineIsForgottenOnceFewerThanTwoOfItsStopsAreLeft() {
        val hut = TrailWaypoint.at(GeoCoordinate(47.003, 12.0))

        lines.keepOnly(line.points + hut)
        assertThat(lines.has(line)).isTrue()

        lines.keepOnly(listOf(line.points.first(), hut))
        assertThat(lines.has(line)).isFalse()
    }

    @Test
    fun aLineIsKeptForAStopThatWasMovedAndMayBeMovedBack() {
        val (first, last) = line.points

        lines.keepOnly(listOf(first, TrailWaypoint.at(GeoCoordinate(47.02, 12.0), id = last.id)))

        assertThat(lines.has(line)).isTrue()
    }
}
