package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RouteStyleTest {
    @Test
    fun paletteWrapsDeterministicallyAndStableForKeyProducesValidHex() {
        assertThat(RouteTint.forIndex(0)).isEqualTo(RouteTint.DEFAULT_HEX)
        assertThat(RouteTint.forIndex(-1)).isEqualTo(RouteTint.palette.last())
        assertThat(RouteTint.forIndex(RouteTint.palette.size)).isEqualTo(RouteTint.palette.first())
        assertThat(RouteTint.stableForKey("Thumsee")).matches("^#[0-9A-F]{6}$")
        assertThat(RouteTint.stableForKey("Thumsee")).isEqualTo(RouteTint.stableForKey("Thumsee"))
    }

    @Test
    fun borderVisibilityAndLinePatternDashLengthsMatchContract() {
        assertThat(RouteBorder.isVisible(RouteBorder.NONE_HEX)).isTrue()
        assertThat(RouteBorder.isVisible(RouteBorder.TRANSPARENT_HEX)).isFalse()
        assertThat(RouteBorder.isVisible(RouteBorder.WHITE_HEX)).isTrue()

        assertThat(RouteLinePattern.SOLID.dashLengths(3.0)).isEmpty()
        assertThat(RouteLinePattern.DASHED.dashLengths(4.0)).containsExactly(12.0, 10.0).inOrder()
        assertThat(RouteLinePattern.DOTTED.dashLengths(4.0)).containsExactly(0.1, 8.0).inOrder()
        assertThat(RouteLinePattern.ARROWHEADS.drawsLine).isFalse()
        assertThat(RouteLinePattern.ARROWHEADS.chevronsUseRouteTint).isTrue()
        assertThat(RouteLinePattern.fromStoredId("unknown")).isEqualTo(RouteLinePattern.Default)

        val update = RouteStyleUpdate(RouteTint.DEFAULT_HEX, RouteBorder.NONE_HEX, 99.0, RouteLinePattern.SOLID)
        assertThat(update.clampedWidthDp).isEqualTo(RouteStyleUpdate.MAX_ROUTE_WIDTH_DP)
    }

    @Test
    fun anUnpickedBorderFollowsTheMapAndAPickedOneStaysOnEveryMap() {
        assertThat(RouteBorder.resolvedBorderHex(RouteBorder.NONE_HEX, mapIsDark = false))
            .isEqualTo(RouteBorder.BLACK_HEX)
        assertThat(RouteBorder.resolvedBorderHex(RouteBorder.NONE_HEX, mapIsDark = true))
            .isEqualTo(RouteBorder.WHITE_HEX)

        for (picked in listOf(RouteBorder.BLACK_HEX, RouteBorder.WHITE_HEX, RouteBorder.CHARCOAL_HEX)) {
            assertThat(RouteBorder.resolvedBorderHex(picked, mapIsDark = false)).isEqualTo(picked)
            assertThat(RouteBorder.resolvedBorderHex(picked, mapIsDark = true)).isEqualTo(picked)
        }
        assertThat(RouteBorder.resolvedBorderHex(RouteBorder.TRANSPARENT_HEX, mapIsDark = true))
            .isEqualTo(RouteBorder.TRANSPARENT_HEX)
    }

    @Test
    fun aSixDigitBorderIsOpaqueWhateverItsLastDigits() {
        // A library backup may carry #RRGGBB; only an #RRGGBBAA with a zero alpha is faded out.
        assertThat(RouteBorder.isVisible("#000000")).isTrue()
        assertThat(RouteBorder.isVisible("#FFFF00")).isTrue()
        assertThat(RouteBorder.isVisible(" #ffff00 ")).isTrue()
        assertThat(RouteBorder.isVisible("#FFFF0000")).isFalse()
        assertThat(RouteBorder.isVisible("#ffff0000")).isFalse()
        assertThat(RouteBorder.isVisible("#FFFF00FF")).isTrue()

        assertThat(RouteBorder.matchingSwatch("#000000")).isEqualTo(RouteBorder.BLACK_HEX)
        assertThat(RouteBorder.matchingSwatch("#FFFF00")).isNull()
        assertThat(RouteBorder.resolvedBorderHex("#000000", mapIsDark = true)).isEqualTo("#000000")
    }

    @Test
    fun aBorderStoredAnotherWayIsTheSwatchItLooksLikeOnTheMap() {
        for (swatch in RouteBorder.borderSwatches) {
            assertThat(RouteBorder.matchingSwatch(swatch)).isEqualTo(swatch)
        }
        // A library backup keeps any valid hex, with or without its alpha, in either case.
        assertThat(RouteBorder.matchingSwatch("#FFFFFF")).isEqualTo(RouteBorder.WHITE_HEX)
        assertThat(RouteBorder.matchingSwatch("#2b302cff")).isEqualTo(RouteBorder.CHARCOAL_HEX)
        assertThat(RouteBorder.matchingSwatch(" #2B302C ")).isEqualTo(RouteBorder.CHARCOAL_HEX)
        assertThat(RouteBorder.matchingSwatch("#000000ff")).isEqualTo(RouteBorder.BLACK_HEX)
        assertThat(RouteBorder.matchingSwatch("   ")).isEqualTo(RouteBorder.NONE_HEX)
        // Faded out from any color, it draws no border, as the no border swatch does.
        assertThat(RouteBorder.matchingSwatch("#FF000000")).isEqualTo(RouteBorder.TRANSPARENT_HEX)
        // A color no swatch draws, as the iOS color well can pick.
        assertThat(RouteBorder.matchingSwatch("#3366CCFF")).isNull()
        assertThat(RouteBorder.matchingSwatch("#FFFFFF80")).isNull()
    }

    @Test
    fun chevronMetricsAndContrastShadeMatchLinePatternContract() {
        assertThat(RouteLinePattern.SOLID.chevronMetrics(4.0)).isNull()
        assertThat(RouteLinePattern.DASHED.chevronMetrics(4.0)).isNull()
        assertThat(RouteLinePattern.DOTTED.chevronMetrics(4.0)).isNull()

        val directional = RouteLinePattern.DIRECTIONAL.chevronMetrics(4.0)!!
        assertThat(directional.spacingDp).isEqualTo(55.0)
        assertThat(directional.halfLengthDp).isWithin(1e-6).of(4.4)
        assertThat(directional.halfWidthDp).isWithin(1e-6).of(4.0)
        assertThat(directional.strokeWidthDp).isWithin(1e-6).of(2.2)

        val arrowheads = RouteLinePattern.ARROWHEADS.chevronMetrics(4.0)!!
        assertThat(arrowheads.spacingDp).isEqualTo(38.0)
        assertThat(arrowheads.halfLengthDp).isGreaterThan(directional.halfLengthDp)
        assertThat(arrowheads.strokeWidthDp).isGreaterThan(directional.strokeWidthDp)

        assertThat(RouteChevronShade.contrastingGray(0.9f)).isWithin(1e-5f).of(0.15f)
        assertThat(RouteChevronShade.contrastingGray(0.2f)).isWithin(1e-5f).of(1.0f)
    }
}
