package app.openhikes.core.model

import kotlin.math.max
import kotlin.math.min

/**
 * The darkening under the share card's figures when they are drawn straight onto the picture: a
 * gradient from the card's top or bottom edge when the figures are near one, faded to nothing a
 * little past them, and a band across the card behind figures that are near neither.
 *
 * It is at its darkest across the whole of the figures and fades only outside them. A ramp that ran
 * through the box would leave the name at its top on a fifth of the darkness, grey on white over
 * snow or a pale sky. At its darkest it brings even a white picture down to [LEGIBLE_GROUND].
 *
 * It replaces a heavy shadow under each letter, which could not carry white text over a pale sky.
 * The editor and the export draw it from the same [stops], so the picture sent is darkened exactly
 * as the editor shows.
 *
 * @property band the area it covers, in the card's units: the card's full width, and as tall as it
 *   takes to fade to nothing past the figures.
 * @property figures the figures, in the card's units: where it is darkest throughout.
 */
data class WalkShareScrim(val edge: Edge, val band: WalkShareRect, val figures: WalkShareRect) {
    enum class Edge {
        /** Darkest along the card's bottom edge. */
        BOTTOM,

        /** Along neither edge: a band across the card, darkest behind the figures. */
        MIDDLE,

        /** Darkest along the card's top edge. */
        TOP
    }

    /** One point of the gradient from the band's top ([location] 0) to its bottom (1). */
    data class Stop(val location: Double, val alpha: Double)

    /**
     * The gradient's stops from the band's top to its bottom: the ramp up over the band above the
     * figures, darkest across them, and the ramp down over the band below. A scrim from an edge is
     * darkest from that edge to the figures too.
     */
    fun stops(): List<Stop> {
        if (band.height <= 0.0) return emptyList()
        fun location(y: Double): Double = ((y - band.minY) / band.height).coerceIn(0.0, 1.0)
        val top = location(figures.minY)
        val bottom = location(figures.maxY)
        val rampUp = RAMP.map { (at, share) -> Stop(location = at * top, alpha = share * STRENGTH) }
        val rampDown = RAMP.reversed().map { (at, share) ->
            Stop(location = bottom + (1.0 - at) * (1.0 - bottom), alpha = share * STRENGTH)
        }
        return when (edge) {
            Edge.BOTTOM -> rampUp + Stop(location = 1.0, alpha = STRENGTH)
            Edge.TOP -> listOf(Stop(location = 0.0, alpha = STRENGTH)) + rampDown
            Edge.MIDDLE -> rampUp + rampDown
        }
    }

    companion object {
        /** How far past the figures it reaches before it is gone, as a share of their height. */
        const val FEATHER = 0.9

        /**
         * The brightest the picture may be under the white figures, as the grey of the same
         * luminance, 0 for black to 1 for white. Over it the smallest of them, the figure captions,
         * stand at 4.5:1, which is what WCAG asks of small text.
         */
        const val LEGIBLE_GROUND = 0.38

        /** How dark it is where it is darkest: dark enough for white figures on white. */
        const val STRENGTH = 1.0 - LEGIBLE_GROUND

        /**
         * How near an edge of the card the figures have to be, as a share of its height, for the
         * darkening to come from that edge.
         */
        const val REACH = 0.2

        private const val EARLY_LOCATION = 0.3
        private const val EARLY_SHARE = 0.2
        private const val LATE_LOCATION = 0.65
        private const val LATE_SHARE = 0.62

        /**
         * Eased rather than a straight ramp, which shows its far end as a line across a plain sky:
         * where along the way each point is, and how much of the darkness it has.
         */
        private val RAMP: List<Pair<Double, Double>> = listOf(
            0.0 to 0.0,
            EARLY_LOCATION to EARLY_SHARE,
            LATE_LOCATION to LATE_SHARE,
            1.0 to 1.0
        )

        /**
         * The scrim for figures drawn at [box] on a card of [canvas]: from the bottom edge for
         * figures near the bottom, from the top for figures near the top, and a band of its own for
         * figures in the middle of the picture, which a gradient from an edge would have to darken
         * half the photograph to reach.
         */
        fun under(box: WalkShareRect, canvas: WalkShareSize): WalkShareScrim {
            val fade = box.height * FEATHER
            val above = max(0.0, box.minY - fade)
            val below = min(canvas.height, box.maxY + fade)
            return when {
                canvas.height - box.maxY <= canvas.height * REACH -> WalkShareScrim(
                    edge = Edge.BOTTOM,
                    band = WalkShareRect(x = 0.0, y = above, width = canvas.width, height = canvas.height - above),
                    figures = box
                )
                box.minY <= canvas.height * REACH -> WalkShareScrim(
                    edge = Edge.TOP,
                    band = WalkShareRect(x = 0.0, y = 0.0, width = canvas.width, height = below),
                    figures = box
                )
                else -> WalkShareScrim(
                    edge = Edge.MIDDLE,
                    band = WalkShareRect(x = 0.0, y = above, width = canvas.width, height = below - above),
                    figures = box
                )
            }
        }
    }
}
