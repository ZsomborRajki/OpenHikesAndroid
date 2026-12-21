package app.openhikes.core.map

import android.graphics.BitmapFactory
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OpenHikesReliefTileRendererTest {
    private val renderer = OpenHikesReliefTileRenderer()

    @Test
    fun renderShadingPngProduces256SquarePngTransparentOnFlatAndVisibleOnSlopes() {
        val flat = syntheticHeights(TileAddress(z = 14, x = 8780, y = 5714)) { _, _ -> 800f }
        val flatBytes = renderer.renderShadingPng(flat, MapReliefStyle.LIGHT)
        val flatBitmap = checkNotNull(BitmapFactory.decodeByteArray(flatBytes, 0, flatBytes.size))
        assertThat(flatBitmap.width).isEqualTo(OpenHikesReliefTileRenderer.SHADING_TILE_PX)
        assertThat(flatBitmap.height).isEqualTo(OpenHikesReliefTileRenderer.SHADING_TILE_PX)
        assertThat(flatBitmap.getPixel(128, 128) ushr 24).isEqualTo(0)

        val sloped = syntheticHeights(TileAddress(z = 14, x = 8780, y = 5714)) { col, row ->
            1000f + col * 8f + row * 8f
        }
        val lightBytes = renderer.renderShadingPng(sloped, MapReliefStyle.LIGHT)
        val darkBytes = renderer.renderShadingPng(sloped, MapReliefStyle.DARK)
        val lightBitmap = checkNotNull(BitmapFactory.decodeByteArray(lightBytes, 0, lightBytes.size))
        val darkBitmap = checkNotNull(BitmapFactory.decodeByteArray(darkBytes, 0, darkBytes.size))

        val lightAlpha = lightBitmap.getPixel(128, 128) ushr 24
        val darkAlpha = darkBitmap.getPixel(128, 128) ushr 24
        assertThat(lightAlpha).isGreaterThan(30)
        assertThat(darkAlpha).isGreaterThan(0)
        assertThat(darkAlpha).isLessThan(lightAlpha)
    }

    @Test
    fun renderContourLabelsPngRendersBothParitiesAndSkipsFlatOrLowZoomTiles() {
        val evenTile = TileAddress(z = 14, x = 8780, y = 5714) // even sum
        val oddTile = TileAddress(z = 14, x = 8781, y = 5714) // odd sum
        val lowZoomTile = TileAddress(z = 11, x = 1097, y = 714)

        val hillside = syntheticHeights(evenTile) { _, row -> 1200f - row * 12f }
        val flat = syntheticHeights(oddTile) { _, _ -> 800f }

        assertThat(
            renderer.renderContourLabelsPng(lowZoomTile, hillside, MapReliefStyle.LIGHT, ReliefContours.Unit.METERS)
        ).isNull()
        assertThat(
            renderer.renderContourLabelsPng(oddTile, flat, MapReliefStyle.LIGHT, ReliefContours.Unit.METERS)
        ).isNull()

        val metricPng = checkNotNull(
            renderer.renderContourLabelsPng(evenTile, hillside, MapReliefStyle.LIGHT, ReliefContours.Unit.METERS)
        )
        val metricBitmap = checkNotNull(BitmapFactory.decodeByteArray(metricPng, 0, metricPng.size))
        assertThat(metricBitmap.width).isEqualTo(OpenHikesReliefTileRenderer.LABEL_TILE_PX)
        assertThat(metricBitmap.height).isEqualTo(OpenHikesReliefTileRenderer.LABEL_TILE_PX)
        val drawnPixels = IntArray(metricBitmap.width * metricBitmap.height)
        metricBitmap.getPixels(drawnPixels, 0, metricBitmap.width, 0, 0, metricBitmap.width, metricBitmap.height)
        assertThat(drawnPixels.count { (it ushr 24) > 0 }).isGreaterThan(50)

        val otherSlope = syntheticHeights(oddTile) { _, row -> 1200f - row * 12f }
        val imperialDarkPng = checkNotNull(
            renderer.renderContourLabelsPng(oddTile, otherSlope, MapReliefStyle.DARK, ReliefContours.Unit.FEET)
        )
        val imperialBitmap = checkNotNull(BitmapFactory.decodeByteArray(imperialDarkPng, 0, imperialDarkPng.size))
        assertThat(imperialBitmap.width).isEqualTo(OpenHikesReliefTileRenderer.LABEL_TILE_PX)
    }

    private fun syntheticHeights(
        tile: TileAddress,
        side: Int = 64,
        margin: Int = 8,
        heightAt: (Int, Int) -> Float
    ): ReliefHeights {
        val width = side + 2 * margin
        val values = FloatArray(width * width)
        for (row in 0 until width) {
            for (col in 0 until width) {
                values[row * width + col] = heightAt(col, row)
            }
        }
        return ReliefHeights(
            tile = tile,
            side = side,
            margin = margin,
            heights = values,
            broad = values.copyOf(),
            metersPerSample = FloatArray(width) { 10f }
        )
    }
}
