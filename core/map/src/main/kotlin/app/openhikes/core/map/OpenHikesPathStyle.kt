package app.openhikes.core.map

import app.openhikes.core.common.vectortile.OpenHikesPathDash
import app.openhikes.core.common.vectortile.OpenHikesPathTileComposer
import org.maplibre.compose.expressions.value.LineCap

/**
 * How the OpenHikes map draws a path, by [OpenHikesPathDash] and [OpenHikesPathKind], after
 * OpenStreetMap Carto's figures (`roads.mss`) and iOS's `VectorTilePathStyle`: each pattern is one
 * line layer, its dashes in line widths as MapLibre measures them. A path is told apart by its
 * pattern and its width as well as its color, so it reads to a hiker who cannot tell the colors
 * apart, and on a phone in the sun:
 *
 * - a track is the widest, and the firmer it is the less broken its line, from solid for grade 1
 *   to dots for grade 5; a track of no grade is a dash and a dot;
 * - a footway or a cycleway is narrower, dashed where it is paved, dotted where it is not, and a
 *   dot and a dash where no surface is mapped;
 * - steps are short rungs across a wider line;
 * - a way closed to those it is for is narrower and faded, and only from zoom 15
 *   ([OpenHikesPathTileComposer.CLOSED_FIRST_ZOOM]), so it never crowds the open ones;
 * - from zoom 15 a pale band runs under every path, which keeps it readable through a wood or over
 *   shaded relief; a bridge's band is solid and cased in a dark edge from zoom 14, and a tunnel's
 *   path is faint inside a dashed edge.
 *
 * Unknown data stays neutral: a path with no `access` is drawn open, and one with no grade or
 * surface gets a pattern of its own rather than a firm or paved look.
 */
internal object OpenHikesPathStyle {
    const val PATHS_MIN_ZOOM = 13
    const val BAND_ZOOM = 15
    const val BRIDGE_CASING_ZOOM = 14
    const val CLOSED_WIDTH_SCALE = 0.7f
    const val BAND_PADDING_DP = 1f
    const val CASING_PADDING_DP = 0.8f
    const val TRACK_OPACITY = 0.85f
    const val TUNNEL_OPACITY = 0.5f
    val TUNNEL_CASING_DASH: List<Number> = listOf(1.0, 0.6)

    /** The zooms the widths below are given at; MapLibre draws a straight line between them. */
    val WIDTH_ZOOMS: List<Int> = listOf(13, 15, 17, 19)

    /** A footway's, a cycleway's and a bridleway's widths at [WIDTH_ZOOMS], in dp. */
    val PATH_WIDTHS: List<Float> = listOf(0.8f, 1.4f, 2.0f, 2.6f)

    /** A track's widths at [WIDTH_ZOOMS], in dp: the heaviest of the paths. */
    val TRACK_WIDTHS: List<Float> = listOf(1.0f, 2.0f, 2.6f, 3.2f)

    /** A flight of steps' widths at [WIDTH_ZOOMS], in dp: wide enough for its rungs to show. */
    val STEPS_WIDTHS: List<Float> = listOf(1.0f, 3.0f, 4.0f, 5.0f)

    /**
     * Dash and gap lengths in line widths for each pattern, empty for an unbroken line. A dash of
     * [DOT] with a round cap is a dot; a round cap adds half a width to each end of a dash.
     */
    val DASHES: Map<OpenHikesPathDash, List<Number>> = mapOf(
        OpenHikesPathDash.SOLID to emptyList(),
        OpenHikesPathDash.LONG_DASH to listOf(4.0, 2.5),
        OpenHikesPathDash.DASH to listOf(2.2, 2.8),
        OpenHikesPathDash.SHORT_DASH to listOf(0.8, 3.2),
        OpenHikesPathDash.DOTS to listOf(DOT, 2.6),
        OpenHikesPathDash.DASH_DOT to listOf(3.0, 2.6, DOT, 2.6),
        OpenHikesPathDash.FINE_DASH to listOf(1.6, 2.2),
        OpenHikesPathDash.DOT_DASH to listOf(DOT, 2.4, 1.6, 2.4),
        OpenHikesPathDash.STEPS to listOf(0.5, 0.4)
    )

    /** Steps end square, so their rungs stay apart; every other path's dashes are rounded. */
    fun cap(dash: OpenHikesPathDash): LineCap = if (dash == OpenHikesPathDash.STEPS) LineCap.Butt else LineCap.Round

    fun layerId(dash: OpenHikesPathDash): String = "openhikes-paths-${dash.key}"

    private const val DOT = 0.01
}
