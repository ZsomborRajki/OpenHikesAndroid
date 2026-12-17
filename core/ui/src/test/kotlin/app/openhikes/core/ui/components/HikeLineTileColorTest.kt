package app.openhikes.core.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.RouteTint
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeLineTileColorTest {
    private fun whiteContrastOn(color: Color): Float = 1.05f / (color.luminance() + 0.05f)

    private fun hex(value: String): Color = parseHexColorOrDefault(value, Color.Magenta)

    @Test
    fun everyColorASavedHikeIsDrawnInStaysAsItIs() {
        for (tintHex in RouteTint.palette) {
            assertThat(hex(tintHex).underWhiteLine()).isEqualTo(hex(tintHex))
        }
    }

    @Test
    fun everyHueACommunityListingCanCarryHoldsAWhiteLineAtThreeToOne() {
        // Listing tints are spread over the whole hue circle; these ids land on yellows and greens too.
        val tints = (0 until 400).map { index -> RouteTint.stableForKey(CommunityIdentity.curated(index + 1L)) }
        for (tintHex in tints) {
            val tile = hex(tintHex).underWhiteLine()
            assertThat(whiteContrastOn(tile)).isAtLeast(3f)
            // Darkened only as far as it has to be.
            assertThat(whiteContrastOn(tile)).isLessThan(maxOf(3.05f, whiteContrastOn(hex(tintHex)) + 0.01f))
        }
    }

    @Test
    fun aLightTintKeepsItsHueAndALightOrTranslucentFallbackIsMadeOpaqueAndDarkEnough() {
        val yellow = hex("#D9D94C").underWhiteLine()
        assertThat(whiteContrastOn(yellow)).isAtLeast(3f)
        assertThat(yellow.red).isWithin(1e-3f).of(yellow.green)
        assertThat(yellow.blue / yellow.red).isWithin(1e-2f).of(0x4C / 217f)

        // A dark theme's dynamic primary, should a tint ever fail to parse, and a see-through tint.
        assertThat(whiteContrastOn(hex("#D0BCFF").underWhiteLine())).isAtLeast(3f)
        val translucent = hex("#FFFFFF33").underWhiteLine()
        assertThat(translucent.alpha).isEqualTo(1f)
        assertThat(whiteContrastOn(translucent)).isAtLeast(3f)
    }
}
