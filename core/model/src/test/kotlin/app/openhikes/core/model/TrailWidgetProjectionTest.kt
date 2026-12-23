package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailWidgetProjectionTest {
    @Test
    fun identicalStandingStillPointsCenterInCanvasRatherThanTopLeft() {
        val coord = GeoCoordinate(47.63, 12.86)
        val projected = checkNotNull(
            TrailWidgetProjection.project(
                polyline = listOf(coord, coord),
                liveFix = coord,
                widthPx = 200.0,
                heightPx = 100.0,
                insetPx = 16.0
            )
        )

        val point = projected.walkedRuns.single().first()
        assertThat(point.x).isWithin(1e-3).of(100.0)
        assertThat(point.y).isWithin(1e-3).of(50.0)
        assertThat(projected.liveFixPoint?.x).isWithin(1e-3).of(100.0)
        assertThat(projected.liveFixPoint?.y).isWithin(1e-3).of(50.0)
    }

    @Test
    fun antimeridianCrossingUnwrapsAcrossShortArcAndSplitsPausedStretch() {
        val polyline = listOf(
            GeoCoordinate(10.0, 179.99),
            GeoCoordinate(10.0, -179.99),
            GeoCoordinate(10.01, -179.98),
            GeoCoordinate(10.01, -179.97)
        )
        val projected = checkNotNull(
            TrailWidgetProjection.project(
                polyline = polyline,
                pauseIndices = listOf(2),
                liveFix = GeoCoordinate(10.0, 180.0),
                widthPx = 300.0,
                heightPx = 300.0,
                insetPx = 20.0
            )
        )

        assertThat(projected.walkedRuns).hasSize(2)
        assertThat(projected.pausedStretches).hasSize(1)
        val firstRun = projected.walkedRuns.first()
        // Moving east from 179.99 to -179.99 should increase screen x monotonically.
        assertThat(firstRun[1].x).isGreaterThan(firstRun[0].x)
        val fixX = checkNotNull(projected.liveFixPoint).x
        assertThat(fixX).isGreaterThan(firstRun[0].x)
        assertThat(fixX).isLessThan(firstRun[1].x)
    }

    @Test
    fun aLineKeepsItsOwnInsetsFromTheTopAndTheBottom() {
        val projected = checkNotNull(
            TrailWidgetProjection.project(
                polyline = listOf(GeoCoordinate(47.60, 12.86), GeoCoordinate(47.70, 12.86)),
                liveFix = null,
                widthPx = 200.0,
                heightPx = 100.0,
                insetPx = 10.0,
                insetTopPx = 15.0,
                insetBottomPx = 40.0
            )
        )

        val heights = projected.walkedRuns.single().map { it.y }
        assertThat(heights.min()).isWithin(1e-3).of(15.0)
        assertThat(heights.max()).isWithin(1e-3).of(60.0)
    }
}
