package app.openhikes.core.map

import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.round
import org.junit.Test
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position

class OpenHikesReliefContourSpecTest {
    private fun activeLabelBand(zoom: Double) = OpenHikesReliefContourSpec.labelZoomBands.singleOrNull {
        it.isVisibleAt(zoom)
    }

    @Test
    fun mapLibreTileSelectionMatchesContourLinesAndLabelsAtEveryFractionalAndOverzoomedZoom() {
        var step = 110 // 11.0 to 20.5 in 0.1 steps
        while (step <= 205) {
            val cameraZoom = step / 10.0
            val lineZoom = simulateMapLibreCustomGeometryZoom(
                cameraZoom = cameraZoom,
                minZoom = OpenHikesReliefContourSpec.CONTOURS_MIN_ZOOM,
                maxZoom = OpenHikesReliefContourSpec.CONTOURS_MAX_ZOOM
            )
            val activeBands = OpenHikesReliefContourSpec.labelZoomBands.filter { it.isVisibleAt(cameraZoom) }

            if (cameraZoom < OpenHikesReliefContourSpec.LABELS_MIN_ZOOM) {
                assertThat(activeBands).isEmpty()
            } else {
                assertThat(activeBands).hasSize(1)
                val band = activeBands.single()
                val labelZoom = simulateMapLibreRasterZoom(
                    cameraZoom = cameraZoom,
                    tileSize = OpenHikesReliefContourSpec.CONTOUR_TILE_SIZE,
                    minZoom = band.canonicalZoom,
                    maxZoom = band.canonicalZoom
                )
                assertThat(labelZoom).isEqualTo(lineZoom)
                assertThat(labelZoom).isEqualTo(OpenHikesReliefContourSpec.canonicalContourZoom(cameraZoom))

                val lineInterval = OpenHikesReliefContourSpec.interval(lineZoom!!, ReliefContours.Unit.METERS)
                val labelInterval = OpenHikesReliefContourSpec.interval(labelZoom!!, ReliefContours.Unit.METERS)
                assertThat(labelInterval).isEqualTo(lineInterval)
            }
            step += 1
        }
    }

    @Test
    fun zoom14ContoursAndLabelsNeverEmitZoom15FiftyMeterIndexContours() {
        val tile = TileAddress(z = 14, x = 8780, y = 5714)
        val side = 32
        val margin = 4
        val width = side + 2 * margin
        val values = FloatArray(width * width) { index ->
            val row = index / width
            1000f + row * 4f // crosses 1020, 1040, 1050, 1060, 1080, 1100, 1120
        }
        val heights = ReliefHeights(
            tile = tile,
            side = side,
            margin = margin,
            heights = values,
            broad = values.copyOf(),
            metersPerSample = FloatArray(width) { 10f }
        )

        val runs = OpenHikesReliefContourSpec.traceContours(heights, ReliefContours.Unit.METERS)
        val indexHeights = runs.filter { it.isIndex }.map { it.heightMeters }.toSet()

        assertThat(indexHeights).contains(1100.0)
        assertThat(indexHeights).doesNotContain(1050.0)
        assertThat(activeLabelBand(14.0)?.canonicalZoom).isEqualTo(14)
        assertThat(activeLabelBand(14.6)?.canonicalZoom).isEqualTo(14)
        assertThat(activeLabelBand(15.0)?.canonicalZoom).isEqualTo(15)
        assertThat(activeLabelBand(18.4)?.canonicalZoom)
            .isEqualTo(OpenHikesReliefContourSpec.CONTOURS_MAX_ZOOM)
    }

    @Test
    fun isTileVisibleInViewportChecksCanonicalZoomAndAntimeridianBounds() {
        val tile = TileCoordinate(zoomLevel = 14, x = 8780, y = 5714)
        val bounds = tile.bounds
        val overlappingViewport = BoundingBox(
            southwest = Position(bounds.southwest.longitude - 0.01, bounds.southwest.latitude - 0.01),
            northeast = Position(bounds.northeast.longitude + 0.01, bounds.northeast.latitude + 0.01)
        )
        val distantViewport = BoundingBox(
            southwest = Position(bounds.northeast.longitude + 1.0, bounds.northeast.latitude + 1.0),
            northeast = Position(bounds.northeast.longitude + 2.0, bounds.northeast.latitude + 2.0)
        )
        val wrappedViewport = BoundingBox(
            southwest = Position(bounds.southwest.longitude + 360.0 - 0.01, bounds.southwest.latitude - 0.01),
            northeast = Position(bounds.northeast.longitude + 360.0 + 0.01, bounds.northeast.latitude + 0.01)
        )

        assertThat(OpenHikesReliefContourSpec.isTileVisibleInViewport(tile, 14.7, overlappingViewport)).isTrue()
        assertThat(OpenHikesReliefContourSpec.isTileVisibleInViewport(tile, 15.0, overlappingViewport)).isFalse()
        assertThat(OpenHikesReliefContourSpec.isTileVisibleInViewport(tile, 14.2, distantViewport)).isFalse()
        assertThat(OpenHikesReliefContourSpec.isTileVisibleInViewport(tile, 14.2, wrappedViewport)).isTrue()
    }

    // Mirrors MapLibre Native src/mln/util/tile_cover.cpp coveringZoomLevel() for non-raster 512 px sources.
    private fun simulateMapLibreCustomGeometryZoom(cameraZoom: Double, minZoom: Int, maxZoom: Int): Int? {
        val ideal = floor(cameraZoom).toInt().coerceAtLeast(0)
        return if (ideal < minZoom) null else ideal.coerceAtMost(maxZoom)
    }

    // Mirrors MapLibre Native src/mln/util/tile_cover.cpp coveringZoomLevel() for raster tile sources.
    private fun simulateMapLibreRasterZoom(cameraZoom: Double, tileSize: Int, minZoom: Int, maxZoom: Int): Int? {
        val adjusted = cameraZoom + log2(512.0 / tileSize.toDouble())
        val ideal = round(adjusted).toInt().coerceAtLeast(0)
        return if (ideal < minZoom) null else ideal.coerceAtMost(maxZoom)
    }
}
