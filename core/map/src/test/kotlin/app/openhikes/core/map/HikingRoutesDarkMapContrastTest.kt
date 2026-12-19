package app.openhikes.core.map

import androidx.compose.ui.graphics.toArgb
import app.openhikes.core.model.HikingRoutesStyle
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ReliefShading
import app.openhikes.core.model.RouteNetworkSet
import app.openhikes.core.model.RouteStroke
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Test

/**
 * The hiking routes over every ground a map drawn dark paints, measured as WCAG 2 measures the
 * contrast of a graphic, from the colors' hex figures: each line's outer edge reaches 3:1 against
 * what lies beside it, the ground where it has no casing, and its casing where it has one, which
 * reaches 3:1 against the ground in turn. Which maps are dark is read from the map drawn, never the
 * phone's theme, as the lines' outline reads it (`MapLineOutlineTest`).
 */
class HikingRoutesDarkMapContrastTest {
    @Test
    fun onlyOpenHikesDarkAndTerrainDarkCaseTheRoutesWhicheverThemeThePhoneUses() {
        val overLight = HikingRoutesRenderPlan.linesOver(mapIsDark = false)
        for (style in MapStyleCatalog.all) {
            for (phoneIsDark in listOf(false, true)) {
                val mapIsDark = mapBackdropFor(style).chrome.resolveDarkTheme(systemDarkTheme = phoneIsDark)
                val message = "${style.id}, phone dark=$phoneIsDark"
                assertWithMessage(message).that(mapIsDark).isEqualTo(style.id in DARK_STYLE_IDS)
                val lines = HikingRoutesRenderPlan.linesOver(mapIsDark)
                assertWithMessage(message).that(lines.casings.isNotEmpty()).isEqualTo(mapIsDark)
                if (!mapIsDark) assertWithMessage(message).that(lines).isEqualTo(overLight)
            }
        }
    }

    /** A style the map cannot draw for this hiker draws the free light map, and its routes as there. */
    @Test
    fun aDarkStyleLockedBehindProCasesNothingSinceTheFreeLightMapIsDrawnInItsPlace() {
        fun backdropFor(styleId: String, entitlement: ProEntitlement) = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = styleId),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
            entitlement = entitlement,
            mapProviderKeys = MapProviderKeys.Empty
        ).backdrop

        for (styleId in DARK_STYLE_IDS) {
            assertThat(backdropFor(styleId, ProEntitlement.ENTITLED).chrome).isEqualTo(MapChrome.DARK)
            val locked = backdropFor(styleId, ProEntitlement.NOT_ENTITLED)
            assertThat(locked).isEqualTo(mapBackdropFor(MapStyleCatalog.default))
            assertThat(locked.chrome.resolveDarkTheme(systemDarkTheme = true)).isFalse()
        }
        // The keyed Pro styles draw light pages, and without their key the free light map.
        val keyless = backdropFor(MapStyleId.STADIA_OUTDOORS, ProEntitlement.ENTITLED)
        assertThat(keyless).isEqualTo(mapBackdropFor(MapStyleCatalog.default))
    }

    @Test
    fun overEveryDarkGroundEachLinesEdgeAndItsCasingReachThreeToOne() {
        val casing = HikingRoutesStyle.OverDarkMap.CASING
        for (ground in darkGrounds()) {
            assertWithMessage("casing over ${hex(ground)}").that(contrast(casing, ground)).isAtLeast(MIN_CONTRAST)
        }
        for (zoom in slippyZooms()) {
            for (networks in RouteNetworkSet.ALL_LINE_SETS) {
                val outer = outermostStroke(networks, zoom) ?: continue
                val message = "zoom $zoom, networks ${networks.bits}, ${hex(outer.color)}"
                if (HikingRoutesStyle.OverDarkMap.casingWidth(networks, zoom) != null) {
                    assertWithMessage("$message in its casing")
                        .that(contrast(outer.color, casing))
                        .isAtLeast(MIN_CONTRAST)
                } else {
                    for (ground in darkGrounds()) {
                        assertWithMessage("$message over ${hex(ground)}")
                            .that(contrast(outer.color, ground))
                            .isAtLeast(MIN_CONTRAST)
                    }
                }
            }
        }
    }

    /**
     * Terrain Dark's sunlit slopes lighten the land under them, never the water drawn over them,
     * and a sunlit glacier is the lightest ground a route crosses: the figures the casing's KDoc
     * ([HikingRoutesStyle.OverDarkMap]) gives are measured over it.
     */
    @Test
    fun aSunlitGlacierIsTheLightestDarkGroundAndTheFiguresOverItHold() {
        val lightest = darkGrounds().maxBy(::luminance)
        assertThat(hex(lightest)).isEqualTo("#FF4E595B")
        assertThat(lightest).isIn(sunlitGrounds())
        assertThat(luminance(lightest)).isGreaterThan(darkPaletteGrounds().maxOf(::luminance))
        // The casing, regional orange, and a local route's pale band at camera zoom 11, the
        // nearest to the bar.
        assertThat(contrast(HikingRoutesStyle.OverDarkMap.CASING, lightest)).isWithin(FIGURE).of(4.99)
        assertThat(contrast(0xFFFFA304, lightest)).isWithin(FIGURE).of(3.61)
        assertThat(contrast(0xFFC19AE6, lightest)).isWithin(FIGURE).of(3.11)
    }

    /** The casing goes exactly where a line could not be told from the ground without it. */
    @Test
    fun aLineIsCasedExactlyWhereItsOwnEdgeFallsUnderThreeToOneOnSomeDarkGround() {
        val casedColors = mutableSetOf<Long>()
        for (zoom in slippyZooms()) {
            for (networks in RouteNetworkSet.ALL_LINE_SETS) {
                val outer = outermostStroke(networks, zoom) ?: continue
                val worst = darkGrounds().minOf { contrast(outer.color, it) }
                val isCased = HikingRoutesStyle.OverDarkMap.casingWidth(networks, zoom) != null
                assertWithMessage("zoom $zoom, networks ${networks.bits}, ${hex(outer.color)} at worst $worst")
                    .that(isCased)
                    .isEqualTo(worst < MIN_CONTRAST)
                if (isCased) casedColors += outer.color
            }
        }
        // International red, national blue and local purple; never regional orange.
        assertThat(casedColors.map(::hex)).containsExactly(
            "#FFB20303",
            "#FFE10404",
            "#FFAE2929",
            "#FF152EEC",
            "#FF2B43F8",
            "#FF7D31C6"
        )
        // The issue's figures: the three base inks reach about 1.0 to 2.5:1 over the dark palette.
        for (ink in listOf(0xFFB20303, 0xFF152EEC, 0xFF7D31C6)) {
            assertThat(darkPaletteGrounds().minOf { contrast(ink, it) }).isLessThan(1.3)
            assertThat(darkPaletteGrounds().maxOf { contrast(ink, it) }).isLessThan(2.5)
        }
    }

    /** The networks are still told apart by their own inks and widths, which the casing keeps. */
    @Test
    fun insideTheCasingEachNetworkKeepsItsInkAndTheWidestLinesStayTheWidest() {
        for (zoom in slippyZooms()) {
            val international = HikingRoutesStyle.OverDarkMap.casingWidth(RouteNetworkSet.INTERNATIONAL, zoom)
            val national = HikingRoutesStyle.OverDarkMap.casingWidth(RouteNetworkSet.NATIONAL, zoom)
            val local = HikingRoutesStyle.OverDarkMap.casingWidth(RouteNetworkSet.LOCAL, zoom)
            assertWithMessage("zoom $zoom").that(international).isGreaterThan(requireNotNull(national))
            if (local != null) assertWithMessage("zoom $zoom").that(national).isGreaterThan(local)
            for (networks in RouteNetworkSet.ALL_LINE_SETS) {
                val waymarked = HikingRoutesStyle.strokes(zoom).filter { it.isOpaque && it.draws(networks) }
                val overDark = HikingRoutesStyle.OverDarkMap.strokes(zoom).filter { it.draws(networks) }
                assertThat(overDark.map { it.color }).containsExactlyElementsIn(waymarked.map { it.color }).inOrder()
            }
        }
    }

    /** The stroke at a line's edge over a dark map: its widest, the topmost of those. */
    private fun outermostStroke(networks: RouteNetworkSet, zoom: Int): RouteStroke? {
        val drawn = HikingRoutesStyle.OverDarkMap.strokes(zoom).filter { it.draws(networks) }
        val widest = drawn.maxOfOrNull { it.width } ?: return null
        return drawn.last { it.width == widest }
    }

    /** One slippy zoom a stroke band: each band draws one look. */
    private fun slippyZooms(): List<Int> = HikingRoutesStyle.strokeBands.map { it.first }

    /**
     * Every ground a map drawn dark paints, as ARGB: its palette's; under a dark relief each land
     * ground on a slope facing the sun, at the strongest highlight the shading draws; and black,
     * the floor of the relief's shadows.
     */
    private fun darkGrounds(): Set<Long> = darkPaletteGrounds() + sunlitGrounds() + BLACK

    /**
     * Each land ground of a dark style with relief under its sunlit slopes' highlight, laid on as
     * MapLibre lays the relief's premultiplied raster on: the tint at its full strength (a slope's
     * shade is 1 at most, and its steepness only takes away), rounded to bytes as the tile is
     * written. Water is drawn over the relief, so it is never lit.
     */
    private fun sunlitGrounds(): Set<Long> = MapStyleCatalog.all
        .filter { mapBackdropFor(it).chrome == MapChrome.DARK }
        .flatMap { style ->
            val relief = style.reliefStyle ?: return@flatMap emptyList()
            val highlight = reliefShadingLook(relief).light
            val water = openHikesVectorPaletteFor(requireNotNull(style.vectorPalette)).water
            mapBackdropFor(style).ground.filter { it != water }.map { lit(it.toArgb().toLong() and ARGB, highlight) }
        }
        .toSet()

    private fun lit(ground: Long, highlight: ReliefShading.Tint): Long {
        val alpha = (highlight.strength * CHANNEL).roundToInt()
        fun channel(shift: Int, tint: Double): Long {
            val premultiplied = (tint * highlight.strength * CHANNEL).roundToInt()
            val under = (ground shr shift and CHANNEL) * (CHANNEL - alpha) / CHANNEL.toDouble()
            return (premultiplied + under).roundToInt().toLong().coerceAtMost(CHANNEL) shl shift
        }
        return (CHANNEL shl ALPHA_SHIFT) or channel(RED_SHIFT, highlight.red) or
            channel(GREEN_SHIFT, highlight.green) or channel(0, highlight.blue)
    }

    /** Each dark catalog style's land, woods, meadow, scrub, rock, ice, fields, built land and water. */
    private fun darkPaletteGrounds(): Set<Long> = MapStyleCatalog.all
        .map(::mapBackdropFor)
        .filter { it.chrome == MapChrome.DARK }
        .flatMap { backdrop -> backdrop.ground.map { it.toArgb().toLong() and ARGB } }
        .toSet()

    /** WCAG 2 contrast between two opaque ARGB colors. */
    private fun contrast(first: Long, second: Long): Double {
        val (lighter, darker) = listOf(luminance(first), luminance(second)).sortedDescending()
        return (lighter + LUMINANCE_OFFSET) / (darker + LUMINANCE_OFFSET)
    }

    /** WCAG 2 relative luminance of an opaque ARGB color. */
    private fun luminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val srgb = (argb shr shift and CHANNEL) / CHANNEL.toDouble()
            val isLinear = srgb <= SRGB_KNEE
            return if (isLinear) srgb / SRGB_LINEAR_SLOPE else ((srgb + SRGB_OFFSET) / SRGB_SCALE).pow(SRGB_GAMMA)
        }
        assertWithMessage("${hex(argb)} is opaque").that(argb ushr ALPHA_SHIFT).isEqualTo(CHANNEL)
        return RED_WEIGHT * channel(RED_SHIFT) + GREEN_WEIGHT * channel(GREEN_SHIFT) + BLUE_WEIGHT * channel(0)
    }

    private fun hex(argb: Long): String =
        "#" + argb.toString(radix = 16).uppercase().padStart(length = 8, padChar = '0')

    private companion object {
        val DARK_STYLE_IDS = setOf(MapStyleCatalog.openHikesDark.id, MapStyleCatalog.openHikesTerrainDark.id)
        const val MIN_CONTRAST = 3.0
        const val FIGURE = 0.005
        const val ARGB = 0xFFFFFFFFL
        const val BLACK = 0xFF000000L
        const val CHANNEL = 0xFFL
        const val ALPHA_SHIFT = 24
        const val RED_SHIFT = 16
        const val GREEN_SHIFT = 8
        const val RED_WEIGHT = 0.2126
        const val GREEN_WEIGHT = 0.7152
        const val BLUE_WEIGHT = 0.0722
        const val SRGB_KNEE = 0.04045
        const val SRGB_LINEAR_SLOPE = 12.92
        const val SRGB_OFFSET = 0.055
        const val SRGB_SCALE = 1.055
        const val SRGB_GAMMA = 2.4
        const val LUMINANCE_OFFSET = 0.05
    }
}
