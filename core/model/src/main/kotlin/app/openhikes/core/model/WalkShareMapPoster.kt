package app.openhikes.core.model

import kotlin.math.min

/**
 * Where the trail falls on the share card's map picture: what a hike with no photographs is shared
 * over, and what the editor's picture strip offers first.
 *
 * The map is drawn to the card's own shape, with the trail fitted into the part of the card the
 * figures and the wordmark leave free ([trailFrame]). It is therefore never moved or zoomed under
 * the card, and the route box, which would draw the same line twice, stays off it. Drawn here as
 * the trail on the hike's own color, so *Map* always gives a card, with no signal and no map
 * provider.
 */
object WalkShareMapPoster {
    /** The part of the card the trail is fitted into, as shares of the card: clear of the figures. */
    const val TRAIL_TOP = 0.1
    const val TRAIL_SIDE = 0.12
    const val TRAIL_BOTTOM = 0.36

    /** How far the hike's color is shaded towards black at the picture's top and at its bottom. */
    const val TOP_SHADE = 0.3
    const val BOTTOM_SHADE = 0.72

    /** The line's width and its casing's, in [WalkShareLayout.REFERENCE_WIDTH] units of the card. */
    const val LINE_WIDTH = 4.5
    const val CASING_WIDTH = 1.5
    const val CASING_OPACITY = 0.25

    /** The outline the walk did not cover: thinner, and see-through. */
    const val FAINT_WIDTH_SHARE = 0.7
    const val FAINT_OPACITY = 0.55

    /** The marks' radius as a share of the line, and their ring's width as a share of the casing. */
    const val DOT_RADIUS_SHARE = 1.25
    const val DOT_RING_SHARE = 1.5

    private const val HALF = 2.0

    /** Where on a card of [size] the trail is fitted. */
    fun trailFrame(size: WalkShareSize): WalkShareRect = WalkShareRect(
        x = size.width * TRAIL_SIDE,
        y = size.height * TRAIL_TOP,
        width = size.width * (1.0 - HALF * TRAIL_SIDE),
        height = size.height * (1.0 - TRAIL_TOP - TRAIL_BOTTOM)
    )

    /**
     * The unit square the trail was fitted into ([WalkShareRouteShape]), as large as [trailFrame]
     * takes and centered in it.
     */
    fun trailSquare(size: WalkShareSize): WalkShareRect {
        val frame = trailFrame(size)
        val side = min(frame.width, frame.height)
        return WalkShareRect(x = frame.midX - side / HALF, y = frame.midY - side / HALF, width = side, height = side)
    }

    /** [lines] from the unit square onto a card of [size]: one line per walked run, none across a pause. */
    fun placed(lines: List<List<WalkSharePoint>>, size: WalkShareSize): List<List<WalkSharePoint>> {
        val square = trailSquare(size)
        return lines.map { line ->
            line.map { point ->
                WalkSharePoint(x = square.minX + point.x * square.width, y = square.minY + point.y * square.height)
            }
        }
    }
}
