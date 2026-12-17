package app.openhikes.core.map

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.google.common.truth.Truth.assertThat
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OpenHikesTerrainLineStyleTest {
    private val densities = listOf(1f, 2f, 2.625f, 3.5f)

    /** Draws [painter] [widthDp] by [heightDp] at [density], as MapLibre is handed it. */
    private fun render(painter: Painter, widthDp: Float, heightDp: Float, density: Float): ImageBitmap {
        val bitmap = ImageBitmap((widthDp * density).roundToInt(), (heightDp * density).roundToInt())
        val size = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
        CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, Canvas(bitmap), size) {
            with(painter) { draw(size) }
        }
        return bitmap
    }

    private fun inkedRows(bitmap: ImageBitmap): List<Int> {
        val pixels = bitmap.toPixelMap()
        return (0 until bitmap.height).filter { y -> (0 until bitmap.width).any { x -> pixels[x, y].alpha > 0.1f } }
    }

    @Test
    fun everyToothStandsBelowItsLineInsideItsPicture() {
        for (look in CliffTeeth.entries) {
            val lineBottom = look.centerDp + look.lineDp / 2
            for ((x, y) in look.toothCorners) {
                assertThat(y).isAtLeast(lineBottom)
                assertThat(y).isAtMost(look.imageHeightDp)
                assertThat(x).isIn(com.google.common.collect.Range.closed(0f, look.spacingDp))
            }
            assertThat(look.toothCorners.maxOf { it.second }).isGreaterThan(lineBottom)
        }
    }

    @Test
    fun theDrawnTeethFallOnTheRightOfTheLineAtEveryScreenDensity() {
        // MapLibre lays a pattern's bottom on the right of the line's direction: OpenStreetMap's
        // lower side. Nothing may be inked above the line, at any density.
        for (look in CliffTeeth.entries) {
            for (density in densities) {
                val bitmap = render(CliffTeethPainter(look, Color.Black), look.spacingDp, look.imageHeightDp, density)
                val rows = inkedRows(bitmap)
                val lineTop = floor((look.centerDp - look.lineDp / 2) * density).toInt()
                val lineBottom = ceil((look.centerDp + look.lineDp / 2) * density).toInt()
                assertThat(rows.first()).isAtLeast(lineTop)
                assertThat(rows.last()).isGreaterThan(lineBottom)
            }
        }
    }

    @Test
    fun aRidgesDotsLieOnBothSidesOfItsLine() {
        for (look in RidgeDots.entries) {
            val middle = RidgeDots.IMAGE_HEIGHT_DP / 2
            assertThat(look.dots.any { it.second < middle }).isTrue()
            assertThat(look.dots.any { it.second > middle }).isTrue()
            for (density in densities) {
                val bitmap =
                    render(
                        RidgeDotsPainter(look, Color.Black),
                        RidgeDots.SPACING_DP,
                        RidgeDots.IMAGE_HEIGHT_DP,
                        density
                    )
                val rows = inkedRows(bitmap)
                assertThat(rows.first()).isLessThan(bitmap.height / 2)
                assertThat(rows.last()).isAtLeast(bitmap.height / 2)
            }
        }
        assertThat(RidgeDots.ARETE.hasSpine).isTrue()
        assertThat(RidgeDots.RIDGE.hasSpine).isFalse()
    }

    @Test
    fun aDeepCliffAndAnEmbankmentShareTheirLayersWidthButNotTheirShape() {
        // One layer draws both from zoom 15: MapLibre takes the picture's height as the line's width.
        assertThat(CliffTeeth.EMBANKMENT.imageHeightDp).isEqualTo(CliffTeeth.DEEP_CLIFF.imageHeightDp)
        assertThat(CliffTeeth.EMBANKMENT.spacingDp).isLessThan(CliffTeeth.DEEP_CLIFF.spacingDp)
        assertThat(CliffTeeth.EMBANKMENT.heightDp).isLessThan(CliffTeeth.DEEP_CLIFF.heightDp)
        assertThat(CliffTeeth.DEEP_CLIFF.heightDp).isGreaterThan(CliffTeeth.CLIFF.heightDp)
    }

    @Test
    fun dropsAndRidgesLieOverTheReliefAndUnderEverythingBuiltWalkedOrNamed() {
        val slots = OpenHikesVectorLayerSlot.entries
        val terrain = slots.indexOf(OpenHikesVectorLayerSlot.TERRAIN_LINES)
        assertThat(terrain).isGreaterThan(slots.indexOf(OpenHikesVectorLayerSlot.RELIEF))
        assertThat(terrain).isGreaterThan(slots.indexOf(OpenHikesVectorLayerSlot.WATER))
        for (above in listOf(
            OpenHikesVectorLayerSlot.BUILT,
            OpenHikesVectorLayerSlot.PATHS,
            OpenHikesVectorLayerSlot.LINE_LABELS,
            OpenHikesVectorLayerSlot.HIKING_ROUTES,
            OpenHikesVectorLayerSlot.NAME_LABELS
        )) {
            assertThat(terrain).isLessThan(slots.indexOf(above))
        }
        assertThat(OpenHikesTerrainLineStyle.LAYER_IDS).containsNoDuplicates()
        assertThat(OpenHikesTerrainLineStyle.LAYER_IDS).hasSize(4)
    }

    @Test
    fun everyPaletteDrawsDropsInNoColorOfAPathOrBorderAndRidgesQuieterThanCliffs() {
        for (id in OpenHikesVectorPaletteId.entries) {
            val palette = openHikesVectorPaletteFor(id)
            val taken = listOf(
                palette.footpath,
                palette.track,
                palette.cycleway,
                palette.bridleway,
                palette.footpathClosed,
                palette.trackClosed,
                palette.cyclewayClosed,
                palette.bridlewayClosed,
                palette.boundaries
            )
            for (drop in listOf(palette.cliff, palette.embankment, palette.ridge)) {
                assertThat(taken).doesNotContain(drop)
            }
            for (ground in listOf(palette.earth, palette.bareRock, palette.meadow)) {
                assertThat(contrast(palette.cliff, ground)).isAtLeast(MIN_CLIFF_CONTRAST)
                assertThat(contrast(palette.embankment, ground)).isAtLeast(MIN_CLIFF_CONTRAST)
                assertThat(contrast(palette.ridge, ground)).isAtLeast(MIN_RIDGE_CONTRAST)
                assertThat(contrast(palette.ridge, ground)).isLessThan(contrast(palette.cliff, ground))
            }
        }
    }

    private fun contrast(a: Color, b: Color): Float {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + LUMINANCE_OFFSET) / (dark + LUMINANCE_OFFSET)
    }

    private companion object {
        const val LUMINANCE_OFFSET = 0.05f
        const val MIN_CLIFF_CONTRAST = 2.5f
        const val MIN_RIDGE_CONTRAST = 1.8f
    }
}
