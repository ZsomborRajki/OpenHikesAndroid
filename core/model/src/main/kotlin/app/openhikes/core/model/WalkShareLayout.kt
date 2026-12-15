package app.openhikes.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

/**
 * The two draggable, resizable boxes on a walk's share card.
 */
@Serializable
enum class WalkShareWidget(val rawValue: String) {
    ROUTE("route"),
    STATS("stats")
}

/**
 * Where one box sits and how big it is.
 *
 * [center] is a fraction of the card's width and height. A box held against a margin stores 0 or
 * 1 on that axis, which no box can reach, and is drawn pulled back to the margin at whatever size it
 * is then (see [WalkShareLayout.Companion.clampedCenter]). So a longer trail name, a figure switched
 * on, or the card backing never pulls it off the edge it was put against.
 */
@Serializable
data class WalkShareWidgetPlacement(val center: WalkSharePoint, val scale: Double) {
    fun sanitized(): WalkShareWidgetPlacement {
        val safeX = if (center.x.isFinite()) center.x.coerceIn(0.0, 1.0) else DEFAULT_CENTER_COORD
        val safeY = if (center.y.isFinite()) center.y.coerceIn(0.0, 1.0) else DEFAULT_CENTER_COORD
        return WalkShareWidgetPlacement(
            center = WalkSharePoint(x = safeX, y = safeY),
            scale = clampedScale(scale)
        )
    }

    companion object {
        const val MIN_SCALE = 0.6
        const val MAX_SCALE = 2.2
        private const val DEFAULT_CENTER_COORD = 0.5

        fun clampedScale(value: Double): Double = if (value.isFinite()) {
            value.coerceIn(MIN_SCALE, MAX_SCALE)
        } else {
            1.0
        }
    }
}

/**
 * Backing treatment for a share-card box: a translucent dark card, or straight on the picture.
 */
@Serializable
enum class WalkShareBoxStyle(val rawValue: String) {
    BARE("bare"),
    CARD("card")
}

/**
 * The color the route is drawn in.
 */
@Serializable
enum class WalkShareLineColor(val rawValue: String) {
    /** For a picture too bright for white: snow, or a pale sky. */
    BLACK("black"),

    /** The hike's own tint, the color it is drawn in on the map. */
    TRAIL("trail"),
    WHITE("white");

    companion object {
        /** The order the editor offers them in. */
        val pickerOrder: List<WalkShareLineColor> = listOf(WHITE, TRAIL, BLACK)
    }
}

/**
 * Directional step for TalkBack/accessibility positioning of a box or the photograph.
 */
enum class WalkShareStep(val direction: WalkShareVector) {
    UP(WalkShareVector(dx = 0.0, dy = -1.0)),
    DOWN(WalkShareVector(dx = 0.0, dy = 1.0)),
    LEFT(WalkShareVector(dx = -1.0, dy = 0.0)),
    RIGHT(WalkShareVector(dx = 1.0, dy = 0.0))
}

/**
 * Ninth of the usable card area announced after an accessibility positioning step.
 */
enum class WalkShareRegion {
    TOP_LEFT,
    TOP,
    TOP_RIGHT,
    LEFT,
    CENTER,
    RIGHT,
    BOTTOM_LEFT,
    BOTTOM,
    BOTTOM_RIGHT;

    companion object {
        val grid: List<List<WalkShareRegion>> = listOf(
            listOf(TOP_LEFT, TOP, TOP_RIGHT),
            listOf(LEFT, CENTER, RIGHT),
            listOf(BOTTOM_LEFT, BOTTOM, BOTTOM_RIGHT)
        )
    }
}

/**
 * Where the boxes sit on a card of one shape. Each shape keeps its own, because boxes that sit
 * well on a story's tall card overlap on a square.
 */
@Serializable
data class WalkShareArrangement(val stats: WalkShareWidgetPlacement, val route: WalkShareWidgetPlacement) {
    fun placement(widget: WalkShareWidget): WalkShareWidgetPlacement = when (widget) {
        WalkShareWidget.STATS -> stats
        WalkShareWidget.ROUTE -> route
    }

    fun withPlacement(widget: WalkShareWidget, placement: WalkShareWidgetPlacement): WalkShareArrangement =
        when (widget) {
            WalkShareWidget.STATS -> copy(stats = placement.sanitized())
            WalkShareWidget.ROUTE -> copy(route = placement.sanitized())
        }

    fun sanitized(): WalkShareArrangement = copy(stats = stats.sanitized(), route = route.sanitized())

    companion object {
        private const val PORTRAIT_ROUTE_SCALE = 0.9
        private const val SQUARE_ROUTE_SCALE = 0.8

        /**
         * The figures along the bottom, held against the left margin, and the route in the top right
         * corner: the two places a photograph's subject is least often in. Both are stored against
         * their margins, so the figures sit in the corner however long the trail's name is. The
         * route is drawn smaller on a shorter card, where at full size it would reach the figures.
         */
        fun standard(format: WalkShareFormat): WalkShareArrangement {
            val routeScale = when (format) {
                WalkShareFormat.STORY -> 1.0
                WalkShareFormat.PORTRAIT -> PORTRAIT_ROUTE_SCALE
                WalkShareFormat.SQUARE -> SQUARE_ROUTE_SCALE
            }
            return WalkShareArrangement(
                stats = WalkShareWidgetPlacement(center = WalkSharePoint(x = 0.0, y = 1.0), scale = 1.0),
                route = WalkShareWidgetPlacement(center = WalkSharePoint(x = 1.0, y = 0.0), scale = routeScale)
            )
        }
    }
}

/**
 * What a walk's share card is arranged as: its shape, where its boxes sit on a card of each shape,
 * what they look like, and which figures are printed.
 *
 * Positions are fractions of the card rather than dp, so one layout draws the same in the editor,
 * at the export's pixel size, and on the next device. The layout is remembered between cards, so a
 * hiker who likes the figures top-left finds them there on the next walk too. The rules that keep
 * the boxes on the card and line them up as they are dragged are in `WalkSharePlacement.kt`.
 */
@Serializable
data class WalkShareLayout(
    val format: WalkShareFormat = WalkShareFormat.STORY,
    val story: WalkShareArrangement = WalkShareArrangement.standard(WalkShareFormat.STORY),
    val portrait: WalkShareArrangement = WalkShareArrangement.standard(WalkShareFormat.PORTRAIT),
    val square: WalkShareArrangement = WalkShareArrangement.standard(WalkShareFormat.SQUARE),
    val statsStyle: WalkShareBoxStyle = WalkShareBoxStyle.BARE,
    val routeStyle: WalkShareBoxStyle = WalkShareBoxStyle.BARE,
    val lineColor: WalkShareLineColor = WalkShareLineColor.WHITE,
    val shownStats: List<WalkShareStat> = WalkShareStat.defaultShown
) {
    /** The boxes as the card's current shape has them. */
    val arrangement: WalkShareArrangement
        get() = arrangement(format)

    val stats: WalkShareWidgetPlacement
        get() = arrangement.stats

    val route: WalkShareWidgetPlacement
        get() = arrangement.route

    fun arrangement(format: WalkShareFormat): WalkShareArrangement = when (format) {
        WalkShareFormat.STORY -> story
        WalkShareFormat.PORTRAIT -> portrait
        WalkShareFormat.SQUARE -> square
    }

    fun placement(widget: WalkShareWidget): WalkShareWidgetPlacement = arrangement.placement(widget)

    /** [placement] for [widget] on the card's current shape, leaving the other shapes as they were. */
    fun withPlacement(widget: WalkShareWidget, placement: WalkShareWidgetPlacement): WalkShareLayout {
        val moved = arrangement.withPlacement(widget, placement)
        return when (format) {
            WalkShareFormat.STORY -> copy(story = moved)
            WalkShareFormat.PORTRAIT -> copy(portrait = moved)
            WalkShareFormat.SQUARE -> copy(square = moved)
        }
    }

    fun style(widget: WalkShareWidget): WalkShareBoxStyle = when (widget) {
        WalkShareWidget.STATS -> statsStyle
        WalkShareWidget.ROUTE -> routeStyle
    }

    fun withStyle(widget: WalkShareWidget, style: WalkShareBoxStyle): WalkShareLayout = when (widget) {
        WalkShareWidget.STATS -> copy(statsStyle = style)
        WalkShareWidget.ROUTE -> copy(routeStyle = style)
    }

    /**
     * Switches [stat] on or off while keeping at least 1 and at most [WalkShareStat.MAXIMUM_SHOWN]
     * figures in [WalkShareStat.menuOrder].
     */
    fun toggling(stat: WalkShareStat): WalkShareLayout {
        val index = shownStats.indexOf(stat)
        return if (index >= 0) {
            if (shownStats.size <= 1) {
                this
            } else {
                copy(shownStats = shownStats.filterNot { it == stat })
            }
        } else {
            if (shownStats.size >= WalkShareStat.MAXIMUM_SHOWN) {
                this
            } else {
                val next = WalkShareStat.menuOrder.filter { it == stat || it in shownStats }
                copy(shownStats = next)
            }
        }
    }

    /**
     * Brings a deserialized or hand-edited layout back inside all invariant bounds.
     */
    fun sanitized(): WalkShareLayout {
        val deduped = shownStats.distinct().take(WalkShareStat.MAXIMUM_SHOWN)
        val safeStats = deduped.ifEmpty { WalkShareStat.defaultShown }
        return copy(
            story = story.sanitized(),
            portrait = portrait.sanitized(),
            square = square.sanitized(),
            shownStats = safeStats
        )
    }

    fun encodeJson(): String = json.encodeToString(this)

    companion object {
        const val REFERENCE_WIDTH = 402.0
        const val BACKING_OPACITY = 0.38

        /**
         * How dark the shadow under text drawn straight onto the picture is. Slight: the scrim under
         * the figures carries them, and this only keeps a letter's edge on a bright patch.
         */
        const val SHADOW_OPACITY = 0.35

        /** The strip along the bottom the OpenHikes wordmark keeps, as a share of the card's height. */
        const val WORDMARK_BAND = 0.08

        /** The margin every box keeps from the card's edges, as a fraction of the card's width. */
        const val EDGE_MARGIN = 0.045

        /** How close, in dp, a dragged box has to come to a line it can sit on to be pulled onto it. */
        const val SNAP_DISTANCE = 8.0
        const val STEP_FRACTION = 0.05
        const val SCALE_STEP = 1.25

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /**
         * A story, with the figures and the route straight on the picture: the card a hiker who
         * changes nothing sends.
         */
        val Standard = WalkShareLayout()

        fun unit(canvas: WalkShareSize): Double = minOf(canvas.width, canvas.height) / REFERENCE_WIDTH

        /**
         * The remembered layout, or [Standard] when there is none or it cannot be read: a layout is
         * a convenience, and one that fails to decode is worth less than starting over.
         *
         * A layout an earlier build wrote, before the card had a shape of its own, placed two boxes
         * on a card the shape of that phone's screen. Its figures, line color, and the two box
         * styles are the hiker's choices, which every shape honors, so they are kept; only where
         * the boxes sit starts from the new arrangement, which they were never placed on.
         */
        fun decodeJsonOrStandard(raw: String?): WalkShareLayout {
            if (raw.isNullOrBlank()) return Standard
            return runCatching {
                val element = json.parseToJsonElement(raw).jsonObject
                if (element.isEarlierLayout()) {
                    val earlier = json.decodeFromJsonElement<EarlierWalkShareLayout>(element)
                    Standard.copy(
                        shownStats = earlier.shownStats,
                        lineColor = earlier.lineColor,
                        statsStyle = earlier.statsStyle,
                        routeStyle = earlier.routeStyle
                    ).sanitized()
                } else {
                    json.decodeFromJsonElement<WalkShareLayout>(element).sanitized()
                }
            }.getOrDefault(Standard)
        }

        private fun JsonObject.isEarlierLayout(): Boolean = "format" !in this && "stats" in this
    }
}

/**
 * What a layout written before the card had a shape of its own still says that the new card can
 * use — see [WalkShareLayout.Companion.decodeJsonOrStandard].
 */
@Serializable
private data class EarlierWalkShareLayout(
    // That build's own defaults: a card under the figures, the route straight on the picture.
    val statsStyle: WalkShareBoxStyle = WalkShareBoxStyle.CARD,
    val routeStyle: WalkShareBoxStyle = WalkShareBoxStyle.BARE,
    val lineColor: WalkShareLineColor = WalkShareLineColor.WHITE,
    val shownStats: List<WalkShareStat> = WalkShareStat.defaultShown
)
