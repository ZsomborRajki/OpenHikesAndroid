package app.openhikes.core.model

/**
 * The networks among the routes that share one hiking-routes line, as a four-bit mask.
 *
 * A route whose network OpenStreetMap's hiking scheme does not have is a local one here, as
 * Waymarked Trails reads it.
 */
@JvmInline
value class RouteNetworkSet(val bits: Int) {
    val isEmpty: Boolean
        get() = bits == 0

    operator fun contains(network: RouteNetwork): Boolean = bits and of(network).bits != 0

    operator fun plus(other: RouteNetworkSet): RouteNetworkSet = RouteNetworkSet(bits or other.bits)

    fun isSupersetOf(other: RouteNetworkSet): Boolean = bits and other.bits == other.bits

    fun intersects(other: RouteNetworkSet): Boolean = bits and other.bits != 0

    companion object {
        val EMPTY = RouteNetworkSet(0)
        val LOCAL = RouteNetworkSet(1)
        val REGIONAL = RouteNetworkSet(2)
        val NATIONAL = RouteNetworkSet(4)
        val INTERNATIONAL = RouteNetworkSet(8)

        /** Every set a line can carry: at least one network. */
        val ALL_LINE_SETS: List<RouteNetworkSet> = (1..15).map(::RouteNetworkSet)

        fun of(network: RouteNetwork): RouteNetworkSet = when (network) {
            RouteNetwork.OTHER, RouteNetwork.LOCAL -> LOCAL
            RouteNetwork.REGIONAL -> REGIONAL
            RouteNetwork.NATIONAL -> NATIONAL
            RouteNetwork.INTERNATIONAL -> INTERNATIONAL
        }
    }
}

/**
 * One pass over a tile's hiking-routes lines: which lines it strokes and how.
 *
 * A line is stroked when every network of [all] is among its networks, at least one of [any] is
 * (where any is named), and none of [none] is. [color] is ARGB; [width] and [dash] (a dash and its
 * gap, empty for a solid line) are in the pixels of a 256-pixel map tile at the stroke's zoom.
 */
data class RouteStroke(
    val all: RouteNetworkSet,
    val color: Long,
    val width: Double,
    val any: RouteNetworkSet = RouteNetworkSet.EMPTY,
    val none: RouteNetworkSet = RouteNetworkSet.EMPTY,
    val dash: List<Double> = emptyList()
) {
    /** Whether the stroke hides what is under it: every one but a see-through shadow. */
    val isOpaque: Boolean
        get() = (color ushr ALPHA_SHIFT and OPAQUE_ALPHA) == OPAQUE_ALPHA

    fun draws(networks: RouteNetworkSet): Boolean = networks.isSupersetOf(all) &&
        (any.isEmpty || networks.intersects(any)) &&
        !networks.intersects(none)

    private companion object {
        const val ALPHA_SHIFT = 24
        const val OPAQUE_ALPHA = 0xFFL
    }
}

/**
 * Which routes get a sign at a zoom, and how close signs may stand, in 256-pixel tile pixels.
 */
data class WaymarkRule(
    val minimumNetwork: RouteNetwork,
    val spacing: Double,
    val repeatDistance: Double,
    val margin: Double
)

/**
 * How the hiking-routes layer looks at each slippy zoom: Waymarked Trails' map style, figure for
 * figure, as the iOS app draws it (`HikingRoutesStyle.swift`).
 *
 * | Zooms  | Lines                                         | Signs              |
 * |--------|-----------------------------------------------|--------------------|
 * | 7–8    | international and national, hairlines         | international      |
 * | 9      | the same, wider                               | national and up    |
 * | 10–11  | regional and up, and no local routes at all   | regional and up    |
 * | 12     | all, a local route a hairline on a pale band  | regional and up    |
 * | 13 on  | all, each network wider                       | every route's      |
 *
 * Routes that share a way are stacked rather than chosen between: the most important network
 * widest and underneath, each lesser one narrower on top. An international route along a national
 * one is a red edge on a blue line, and a regional route along a national one is orange dots on
 * it. The figures were read out of the style Waymarked Trails publishes under the GPL, which the
 * caption on Map Modes credits.
 *
 * Waymarked Trails drew them for a light page. Over a map drawn dark the same figures are laid on a
 * light casing ([OverDarkMap]), and over a light one nothing is added.
 */
object HikingRoutesStyle {
    /** The strokes a tile at slippy [zoom] is drawn with, the bottom one first. */
    fun strokes(zoom: Int): List<RouteStroke> = when {
        zoom < WIDE_CONTINENT_ZOOM -> continentStrokes
        zoom == WIDE_CONTINENT_ZOOM -> wideContinentStrokes
        zoom < REGION_ZOOM -> countryStrokes
        zoom == REGION_ZOOM -> regionStrokes
        zoom < CLOSE_ZOOM -> localStrokes
        else -> closeStrokes
    }

    /**
     * Zoom ranges that share one list of [strokes], shallowest first, the last open-ended:
     * each is a separate set of map layers.
     */
    val strokeBands: List<IntRange> = listOf(
        RouteSquareLevel.MINIMUM_ZOOM until WIDE_CONTINENT_ZOOM,
        WIDE_CONTINENT_ZOOM..WIDE_CONTINENT_ZOOM,
        (WIDE_CONTINENT_ZOOM + 1) until REGION_ZOOM,
        REGION_ZOOM..REGION_ZOOM,
        LOCAL_ZOOM until CLOSE_ZOOM,
        CLOSE_ZOOM until Int.MAX_VALUE
    )

    /** The widest stroke at [zoom], in tile pixels: how far beside a tile a line that reaches into it can run. */
    fun widestStroke(zoom: Int): Double = strokes(zoom).maxOf { it.width }

    /**
     * Whether a line with [networks] is stroked at any zoom [level]'s squares are drawn at. A
     * square's local routes are not, from a country's view, and are not worth holding there.
     */
    fun isDrawn(networks: RouteNetworkSet, level: RouteSquareLevel): Boolean {
        val deeper = RouteSquareLevel.entries.getOrNull(level.ordinal + 1)
        val zooms = level.firstZoom until (deeper?.firstZoom ?: (level.firstZoom + 1))
        return zooms.any { zoom -> strokes(zoom).any { it.draws(networks) } }
    }

    /** Which signs stand at slippy [zoom]. */
    fun waymarkRule(zoom: Int): WaymarkRule = when {
        zoom < WIDE_CONTINENT_ZOOM -> continentRule
        zoom == WIDE_CONTINENT_ZOOM -> wideContinentRule
        zoom < LOCAL_ZOOM -> regionRule
        else -> localRule
    }

    /**
     * How far along a line a sign may be moved from where its spacing puts it, to stand clear of
     * another, and the step it is moved by, in tile pixels.
     */
    const val POSITION_TOLERANCE = 200.0
    const val POSITION_STEP = 8.0

    /** Zoom ranges that share one [waymarkRule], shallowest first, the last open-ended. */
    val waymarkBands: List<IntRange> = listOf(
        RouteSquareLevel.MINIMUM_ZOOM until WIDE_CONTINENT_ZOOM,
        WIDE_CONTINENT_ZOOM..WIDE_CONTINENT_ZOOM,
        (WIDE_CONTINENT_ZOOM + 1) until LOCAL_ZOOM,
        LOCAL_ZOOM until Int.MAX_VALUE
    )

    /** The ARGB color that frames a route's sign: its network's. */
    fun signFrame(network: RouteNetwork): Long = when (network) {
        RouteNetwork.INTERNATIONAL -> INTERNATIONAL_FRAME
        RouteNetwork.NATIONAL -> NATIONAL_FRAME
        RouteNetwork.REGIONAL -> REGIONAL_FRAME
        RouteNetwork.LOCAL, RouteNetwork.OTHER -> LOCAL_FRAME
    }

    /**
     * The hiking routes over a map drawn dark: today OpenHikes Dark and OpenHikes Terrain Dark,
     * which draw dark whatever the phone's theme, as every other map draws a light page whatever
     * it. The map drawn decides, never the phone, and a locked Pro style draws the free light map.
     *
     * **Why.** Waymarked Trails' international red, national blue and local purple are dark inks.
     * Over the dark map's ground (its land, woods, rock, ice and water) they reach about 1.0 to
     * 2.5:1, so only their hue sets them apart from it: lost to a hiker with low vision or color
     * blindness, and to anyone reading the map in sunlight. WCAG asks 3:1 of a graphic.
     *
     * **What.** A line whose outermost stroke is one of those inks is laid on a [CASING] stroke
     * [CASING_EDGE] wider than its widest stroke on each side, under every stroke of its zoom.
     *
     * - **The color, #D9D6D1,** is the warm light gray the dark map writes road names in. It
     *   clears 5.0:1 over the lightest dark ground a route crosses, a glacier on a slope Terrain
     *   Dark's relief lights (#4E595B: the highlight lightens the land, never the water drawn over
     *   it), 5.7:1 over water, and keeps every ink it carries at 3.4:1 or more, the bright red of
     *   zoom 12 the least. White would clear 8.3 and 5.0:1, but at half again the luminance it
     *   would be the brightest thing on a map made for the night, brighter than its place names
     *   (#EDEBE7, 7.0 and 4.2:1). A darker gray fails: #C8C8C8 leaves the bright red at 2.97:1.
     * - **The width, 1 tile pixel a side at every zoom** (a dp on the map), is the pale rim a
     *   route's sign wears, so a route and its sign share one edge. It is two device pixels or
     *   more on most phones, which smoothing does not thin into a gray blur. Being the same on
     *   every line it keeps the networks' widths in order and as far apart: from zoom 13 an
     *   international line is cased to 11, a national one to 8 and a local one to 4.5. On a
     *   continent's threads (1.3 and 2 wide at zooms 7 and 8) the casing is as wide as the ink or
     *   wider: there a route first has to be seen at all, and the ink still runs down its middle
     *   as wide as on a light map, so its color carries as far. The rim is not thinned there:
     *   half a tile pixel is one device pixel on a 2x screen, which smoothing can split into two
     *   half-lit ones, at 2.5:1 against water or a sunlit glacier.
     * - **Regional orange is not cased,** nor is the pale band a local route is drawn on at zoom
     *   12. Theirs are light inks that clear 3:1 over every dark ground already (3.6 and 3.1:1 at
     *   worst, over that sunlit glacier; 4.2 and 3.6:1 over water), and a light casing would bring
     *   their edge down to 1.0 to 1.6:1 against it: a crisp orange line would read as a wider,
     *   blurred cream one. Left as they are, the light inks meet the ground and the dark ones
     *   their casing, each at 3:1 or more.
     * - **Dashes.** The only dashed strokes are a regional route's dots along a national one,
     *   drawn on that national line: its casing lies under the solid blue, so no gap of a dash
     *   ever shows the casing through it.
     * - **No shadows.** The see-through shadows under local and regional lines from zoom 13
     *   lift a line off a light page. Over a dark one they are next to nothing (1.0 to 1.9:1),
     *   and a shadow would lie between a local line and its casing, dimming the casing where the
     *   purple meets it to under 3:1, so [strokes] leaves them out.
     */
    object OverDarkMap {
        /** The casing's ARGB color. */
        const val CASING: Long = 0xFFD9D6D1

        /** How far the casing reaches past a line's widest stroke on each side, in tile pixels. */
        const val CASING_EDGE = 1.0

        /** The strokes a tile at slippy [zoom] is drawn with over a dark map, the bottom one first. */
        fun strokes(zoom: Int): List<RouteStroke> = HikingRoutesStyle.strokes(zoom).filter { it.isOpaque }

        /**
         * How wide the casing under a line with [networks] is at slippy [zoom], in tile pixels, or
         * `null` where the line has none: where it is not drawn, or its outermost stroke (its
         * widest, the topmost of those) is a light ink.
         */
        fun casingWidth(networks: RouteNetworkSet, zoom: Int): Double? {
            val drawn = strokes(zoom).filter { it.draws(networks) }
            val widest = drawn.maxOfOrNull { it.width } ?: return null
            val outermost = drawn.last { it.width == widest }
            return if (outermost.color in darkInks) widest + 2 * CASING_EDGE else null
        }

        private val darkInks = setOf(
            INTERNATIONAL,
            INTERNATIONAL_BRIGHT,
            INTERNATIONAL_DARK,
            NATIONAL,
            NATIONAL_BRIGHT,
            LOCAL
        )
    }

    private const val WIDE_CONTINENT_ZOOM = 9
    private const val REGION_ZOOM = 12
    private const val LOCAL_ZOOM = 13
    private const val CLOSE_ZOOM = 14

    private const val INTERNATIONAL = 0xFFB20303
    private const val INTERNATIONAL_BRIGHT = 0xFFE10404
    private const val INTERNATIONAL_DARK = 0xFFAE2929
    private const val NATIONAL = 0xFF152EEC
    private const val NATIONAL_BRIGHT = 0xFF2B43F8
    private const val REGIONAL = 0xFFFFA304
    private const val REGIONAL_LIGHT = 0xFFFFCC00
    private const val REGIONAL_PALE = 0xFFFDB23A
    private const val REGIONAL_SHADOW = 0x80A76F0F
    private const val LOCAL = 0xFF7D31C6
    private const val LOCAL_LIGHT = 0xFFAF64F8
    private const val LOCAL_BAND = 0xFFC19AE6
    private const val LOCAL_SHADOW = 0x80565256

    private const val INTERNATIONAL_FRAME = 0xFFB20303
    private const val NATIONAL_FRAME = 0xFF142EEB
    private const val REGIONAL_FRAME = 0xFFFCA305
    private const val LOCAL_FRAME = 0xFF8C00DB

    // Signs: one line's spacing, the same sign's distance, and the room around any sign, from a
    // continent's view inward.
    private val continentRule =
        WaymarkRule(RouteNetwork.INTERNATIONAL, spacing = 400.0, repeatDistance = 200.0, margin = 30.0)
    private val wideContinentRule =
        WaymarkRule(RouteNetwork.NATIONAL, spacing = 300.0, repeatDistance = 150.0, margin = 30.0)
    private val regionRule = WaymarkRule(RouteNetwork.REGIONAL, spacing = 150.0, repeatDistance = 100.0, margin = 10.0)
    private val localRule = WaymarkRule(RouteNetwork.LOCAL, spacing = 300.0, repeatDistance = 50.0, margin = 10.0)

    private const val HAIRLINE = 1.3
    private const val THIN = 1.5
    private const val SLIM = 2.0
    private const val LOCAL_WIDTH = 2.5
    private const val REGIONAL_WIDTH = 3.0
    private const val NATIONAL_WIDTH = 4.0
    private const val INTERNATIONAL_WIDTH = 5.0
    private const val WIDE_INTERNATIONAL = 5.5
    private const val CLOSE_WIDTH = 6.0
    private const val BRIGHT_INTERNATIONAL = 7.0
    private const val COUNTRY_INTERNATIONAL = 8.0
    private const val CLOSE_INTERNATIONAL = 9.0

    /** Dots along a wider line: a regional route on a national one. */
    private val DOTS = listOf(1.0, 7.0)
    private val CLOSE_DOTS = listOf(2.0, 10.0)

    private val localSet = RouteNetworkSet.LOCAL
    private val regionalSet = RouteNetworkSet.REGIONAL
    private val nationalSet = RouteNetworkSet.NATIONAL
    private val internationalSet = RouteNetworkSet.INTERNATIONAL
    private val withRegionalOrNational = regionalSet + nationalSet
    private val aboveLocal = regionalSet + nationalSet + internationalSet

    /** Zooms 7 and 8: threads across a continent. */
    private val continentStrokes = listOf(
        RouteStroke(all = nationalSet, color = NATIONAL, width = HAIRLINE),
        RouteStroke(all = internationalSet, color = INTERNATIONAL, width = SLIM)
    )

    /** Zoom 9. */
    private val wideContinentStrokes = listOf(
        RouteStroke(all = internationalSet + nationalSet, color = INTERNATIONAL, width = WIDE_INTERNATIONAL),
        RouteStroke(all = internationalSet, none = nationalSet, color = INTERNATIONAL, width = NATIONAL_WIDTH),
        RouteStroke(all = nationalSet, color = NATIONAL, width = REGIONAL_WIDTH)
    )

    /** Zooms 10 and 11: a country's long routes, and none of its local ones. */
    private val countryStrokes = listOf(
        RouteStroke(
            all = internationalSet,
            any = withRegionalOrNational,
            color = INTERNATIONAL,
            width = COUNTRY_INTERNATIONAL
        ),
        RouteStroke(
            all = internationalSet,
            none = withRegionalOrNational,
            color = INTERNATIONAL,
            width = INTERNATIONAL_WIDTH
        ),
        RouteStroke(all = nationalSet, color = NATIONAL, width = NATIONAL_WIDTH),
        RouteStroke(all = regionalSet, none = nationalSet, color = REGIONAL, width = REGIONAL_WIDTH),
        RouteStroke(all = regionalSet + nationalSet, color = REGIONAL, width = REGIONAL_WIDTH, dash = DOTS)
    )

    /** Zoom 12: the local routes join in, a hairline on a pale band. */
    private val regionStrokes = listOf(
        RouteStroke(all = localSet, color = LOCAL_BAND, width = NATIONAL_WIDTH),
        RouteStroke(all = localSet, color = LOCAL, width = THIN),
        RouteStroke(all = internationalSet + regionalSet, color = INTERNATIONAL, width = CLOSE_WIDTH),
        RouteStroke(
            all = internationalSet,
            none = withRegionalOrNational,
            color = INTERNATIONAL,
            width = INTERNATIONAL_WIDTH
        ),
        RouteStroke(all = internationalSet + nationalSet, color = INTERNATIONAL_BRIGHT, width = BRIGHT_INTERNATIONAL),
        RouteStroke(all = nationalSet, color = NATIONAL, width = NATIONAL_WIDTH),
        RouteStroke(all = regionalSet, none = nationalSet, color = REGIONAL, width = REGIONAL_WIDTH),
        RouteStroke(all = regionalSet + nationalSet, color = REGIONAL, width = REGIONAL_WIDTH, dash = DOTS)
    )

    /** Zoom 13: every network at its full width. */
    private val localStrokes = listOf(
        RouteStroke(
            all = internationalSet,
            any = withRegionalOrNational,
            color = INTERNATIONAL,
            width = CLOSE_INTERNATIONAL
        ),
        RouteStroke(
            all = internationalSet,
            none = withRegionalOrNational,
            color = INTERNATIONAL_DARK,
            width = CLOSE_INTERNATIONAL
        ),
        RouteStroke(all = nationalSet, color = NATIONAL_BRIGHT, width = CLOSE_WIDTH),
        RouteStroke(
            all = regionalSet,
            none = internationalSet + nationalSet,
            color = REGIONAL_SHADOW,
            width = CLOSE_WIDTH
        ),
        RouteStroke(all = regionalSet + localSet, none = nationalSet, color = REGIONAL_LIGHT, width = CLOSE_WIDTH),
        RouteStroke(
            all = regionalSet,
            none = nationalSet + localSet,
            color = REGIONAL_PALE,
            width = INTERNATIONAL_WIDTH
        ),
        RouteStroke(
            all = regionalSet + nationalSet,
            color = REGIONAL_PALE,
            width = INTERNATIONAL_WIDTH,
            dash = CLOSE_DOTS
        ),
        RouteStroke(all = localSet, none = aboveLocal, color = LOCAL, width = LOCAL_WIDTH),
        RouteStroke(all = localSet, any = aboveLocal, color = LOCAL_LIGHT, width = SLIM)
    )

    /** Zoom 14 and deeper: the same over a shadow under each local route. */
    private val closeStrokes = listOf(RouteStroke(all = localSet, color = LOCAL_SHADOW, width = NATIONAL_WIDTH)) +
        localStrokes
}
