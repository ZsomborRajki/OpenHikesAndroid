package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.Test

class TrailWidgetMapTest {
    private val card = WalkShareSize(300.0, 155.0)
    private val frame = WalkShareRect(30.0, 32.0, 240.0, 74.0)

    @Test
    fun theFirstFixHasAMapAndTheDotIsCenteredClearOfTheRecordingClock() {
        val fix = GeoCoordinate(47.0, 11.0)
        val points = listOf(fix)
        val view = checkNotNull(TrailWidgetProjection.mapView(points, fix, card, frame))
        val pixels = WalkShareSize(600.0, 310.0)
        val line = checkNotNull(TrailWidgetProjection.onMap(view, points, emptyList(), fix, null, pixels))

        assertThat(view.zoom.isFinite()).isTrue()
        assertThat(line.liveFixPoint?.x).isWithin(1e-6).of(frame.midX * 2)
        assertThat(line.liveFixPoint?.y).isWithin(1e-6).of(frame.midY * 2)
        assertThat(line.walkedRuns).isEmpty()
    }

    @Test
    fun theLineAndTheTwoDirectionsMeetOnTheMapEvenAcrossTheDateLineAndAPause() {
        val points = listOf(
            GeoCoordinate(73.0, 179.99),
            GeoCoordinate(73.01, -179.99),
            GeoCoordinate(73.02, -179.98),
            GeoCoordinate(73.03, -179.97)
        )
        val bend = GeoCoordinate(73.005, 179.95)
        val view = checkNotNull(TrailWidgetProjection.mapView(points, bend, card, frame))
        val position = TrailWidgetPosition(TrailWalkDirection.TOWARDS_START, 5.0, listOf(0.0, 10.0, 10.0, 20.0))
        val pixels = WalkShareSize(750.0, 387.0)
        val line = checkNotNull(TrailWidgetProjection.onMap(view, points, listOf(2), bend, position, pixels))

        assertThat(abs(view.center.longitude)).isGreaterThan(179.0)
        assertThat(view.project(points.last()).y).isWithin(1e-6).of(frame.minY)
        assertThat(view.project(points.first()).y).isWithin(1e-6).of(frame.maxY)
        assertThat(line.start.x).isLessThan(line.end.x)
        assertThat(line.walkedRuns.map { it.size }).containsExactly(2, 2)
        assertThat(line.pausedStretches.single()).containsExactly(line.walkedRuns[0].last(), line.walkedRuns[1].first())
        val dot = checkNotNull(line.liveFixPoint)
        assertThat(dot.x).isWithin(1e-6).of(view.project(bend).x * 750 / card.width)
        assertThat(dot.y).isWithin(1e-6).of(view.project(bend).y * 387 / card.height)
        val directed = checkNotNull(line.directedRuns)
        assertThat(directed.ahead.single().last()).isEqualTo(dot)
        assertThat(directed.behind.first().first()).isEqualTo(dot)
    }

    @Test
    fun noMapForAnEmptyRecordingOrWhenTheMapCannotFit() {
        val point = GeoCoordinate(47.0, 11.0)
        assertThat(TrailWidgetProjection.mapView(emptyList(), null, card, frame)).isNull()
        assertThat(TrailWidgetProjection.mapView(listOf(point), null, card, frame.copy(height = 0.0))).isNull()
        assertThat(TrailWidgetProjection.mapView(listOf(GeoCoordinate(89.0, 0.0)), null, card, frame)).isNull()
    }
}
