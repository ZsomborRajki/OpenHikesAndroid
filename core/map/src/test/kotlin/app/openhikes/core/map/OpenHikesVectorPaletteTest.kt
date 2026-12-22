package app.openhikes.core.map

import androidx.compose.ui.graphics.Color
import app.openhikes.core.model.OpenHikesVectorPaletteId
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.abs
import org.junit.Test

class OpenHikesVectorPaletteTest {
    @Test
    fun groundWithNoMapLooksLikeNeitherWaterNorLand() {
        for (id in OpenHikesVectorPaletteId.entries) {
            val palette = openHikesVectorPaletteFor(id)
            assertWithMessage("$id against water").that(difference(palette.empty, palette.water))
                .isAtLeast(CLEARLY_APART)
            assertWithMessage("$id against land").that(difference(palette.empty, palette.earth))
                .isAtLeast(CLEARLY_APART)
            // A gray: no hue of its own to be read as water, woods or a meadow.
            assertWithMessage("$id is gray").that(chroma(palette.empty)).isLessThan(ALMOST_GRAY)
        }
    }

    /** The largest difference in one channel, from 0 to 1. */
    private fun difference(first: Color, second: Color): Float = maxOf(
        abs(first.red - second.red),
        abs(first.green - second.green),
        abs(first.blue - second.blue)
    )

    private fun chroma(color: Color): Float =
        maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)

    private companion object {
        const val CLEARLY_APART = 0.06f
        const val ALMOST_GRAY = 0.04f
    }
}
