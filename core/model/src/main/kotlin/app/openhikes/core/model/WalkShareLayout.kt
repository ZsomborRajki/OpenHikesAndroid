package app.openhikes.core.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The two draggable, resizable boxes on a walk's share card.
 */
@Serializable
enum class WalkShareWidget(val rawValue: String) {
    ROUTE("route"),
    STATS("stats")
}

/**
 * Stored fractional center and scale multiplier of a single share-card box.
 */
@Serializable
data class WalkShareWidgetPlacement(val center: WalkSharePoint, val scale: Double) {
    fun sanitized(): WalkShareWidgetPlacement {
        val safeX = if (center.x.isFinite()) center.x else DEFAULT_CENTER_COORD
        val safeY = if (center.y.isFinite()) center.y else DEFAULT_CENTER_COORD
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
 * Backing treatment for a share-card box: translucent dark card or bare over the photograph with shadow.
 */
@Serializable
enum class WalkShareBoxStyle(val rawValue: String) {
    BARE("bare"),
    CARD("card")
}

/**
 * Stroke color mode for the share card's route outline.
 */
@Serializable
enum class WalkShareLineColor(val rawValue: String) {
    TRAIL("trail"),
    WHITE("white")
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
 * Resolved center in canvas coordinates together with whether horizontal center-snapping engaged.
 */
data class WalkShareSnapTarget(val center: WalkSharePoint, val isSnapped: Boolean)

/**
 * Fractional placement, styling, line color, and selected metrics of a walk's share card,
 * persisted across cards and constrained so boxes stay fully on-card and clear of the wordmark.
 */
@Serializable
data class WalkShareLayout(
    val stats: WalkShareWidgetPlacement,
    val route: WalkShareWidgetPlacement,
    val statsStyle: WalkShareBoxStyle,
    val routeStyle: WalkShareBoxStyle,
    val lineColor: WalkShareLineColor,
    val shownStats: List<WalkShareStat>
) {
    fun placement(widget: WalkShareWidget): WalkShareWidgetPlacement = when (widget) {
        WalkShareWidget.STATS -> stats
        WalkShareWidget.ROUTE -> route
    }

    fun withPlacement(widget: WalkShareWidget, placement: WalkShareWidgetPlacement): WalkShareLayout = when (widget) {
        WalkShareWidget.STATS -> copy(stats = placement.sanitized())
        WalkShareWidget.ROUTE -> copy(route = placement.sanitized())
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
            stats = stats.sanitized(),
            route = route.sanitized(),
            shownStats = safeStats
        )
    }

    fun encodeJson(): String = json.encodeToString(this)

    companion object {
        const val REFERENCE_WIDTH = 402.0
        const val BACKING_OPACITY = 0.38
        const val SHADOW_OPACITY = 0.55
        const val WORDMARK_BAND = 0.08
        const val SNAP_DISTANCE = 10.0
        const val STEP_FRACTION = 0.05
        const val SCALE_STEP = 1.25

        private const val STANDARD_STATS_X = 0.5
        private const val STANDARD_STATS_Y = 0.27
        private const val STANDARD_ROUTE_X = 0.7
        private const val STANDARD_ROUTE_Y = 0.72
        private const val HALF_FACTOR = 2.0
        private const val GRID_THIRDS = 3

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        val Standard = WalkShareLayout(
            stats = WalkShareWidgetPlacement(
                center = WalkSharePoint(x = STANDARD_STATS_X, y = STANDARD_STATS_Y),
                scale = 1.0
            ),
            route = WalkShareWidgetPlacement(
                center = WalkSharePoint(x = STANDARD_ROUTE_X, y = STANDARD_ROUTE_Y),
                scale = 1.0
            ),
            statsStyle = WalkShareBoxStyle.CARD,
            routeStyle = WalkShareBoxStyle.BARE,
            lineColor = WalkShareLineColor.WHITE,
            shownStats = WalkShareStat.defaultShown
        )

        fun unit(canvas: WalkShareSize): Double = min(canvas.width, canvas.height) / REFERENCE_WIDTH

        /**
         * Scale multiplier (`<= 1.0`) needed so a box of [measuredBoxSize] fits wholly inside
         * [canvas]'s usable area (full width and height above the bottom wordmark band).
         */
        fun fitFactor(measuredBoxSize: WalkShareSize, canvas: WalkShareSize): Double {
            val usableHeight = canvas.height * (1.0 - WORDMARK_BAND)
            val validBox = measuredBoxSize.width > 0.0 && measuredBoxSize.height > 0.0
            val validCanvas = canvas.width > 0.0 && usableHeight > 0.0
            return if (validBox && validCanvas) {
                min(1.0, min(canvas.width / measuredBoxSize.width, usableHeight / measuredBoxSize.height))
            } else {
                1.0
            }
        }

        fun decodeJsonOrStandard(raw: String?): WalkShareLayout {
            if (raw.isNullOrBlank()) return Standard
            return runCatching { json.decodeFromString<WalkShareLayout>(raw).sanitized() }
                .getOrDefault(Standard)
        }

        /**
         * Clamps [proposed] so a box of [boxSize] lies wholly inside [canvas] and above the
         * reserved bottom wordmark band. An oversized box is centered on the available room.
         */
        fun clampedCenter(proposed: WalkSharePoint, boxSize: WalkShareSize, canvas: WalkShareSize): WalkSharePoint {
            val usableHeight = canvas.height * (1.0 - WORDMARK_BAND)
            return WalkSharePoint(
                x = clampAxis(proposed.x, half = boxSize.width / HALF_FACTOR, length = canvas.width),
                y = clampAxis(proposed.y, half = boxSize.height / HALF_FACTOR, length = usableHeight)
            )
        }

        /**
         * Pulls [center] onto the vertical middle line when within [snapDistance].
         */
        fun snapped(
            center: WalkSharePoint,
            canvas: WalkShareSize,
            snapDistance: Double = SNAP_DISTANCE
        ): WalkShareSnapTarget {
            val middle = canvas.width / HALF_FACTOR
            return if (abs(center.x - middle) <= snapDistance) {
                WalkShareSnapTarget(center = WalkSharePoint(x = middle, y = center.y), isSnapped = true)
            } else {
                WalkShareSnapTarget(center = center, isSnapped = false)
            }
        }

        /**
         * Computes the drawn center after dragging from stored fractional [center] by [translation].
         *
         * Dragging begins from the box's current clamped center so an oversized or grown box moves
         * immediately with the finger. At rest (`translation == Zero`) nothing snaps so editor and
         * export render identically.
         */
        fun target(
            center: WalkSharePoint,
            translation: WalkShareSize,
            boxSize: WalkShareSize,
            canvas: WalkShareSize,
            snapDistance: Double = SNAP_DISTANCE
        ): WalkShareSnapTarget {
            val stored = WalkSharePoint(x = center.x * canvas.width, y = center.y * canvas.height)
            val drawn = clampedCenter(stored, boxSize = boxSize, canvas = canvas)
            if (translation.width == 0.0 && translation.height == 0.0) {
                return WalkShareSnapTarget(center = drawn, isSnapped = false)
            }
            val proposed = WalkSharePoint(
                x = drawn.x + translation.width,
                y = drawn.y + translation.height
            )
            val snapped = snapped(proposed, canvas = canvas, snapDistance = snapDistance)
            return WalkShareSnapTarget(
                center = clampedCenter(snapped.center, boxSize = boxSize, canvas = canvas),
                isSnapped = snapped.isSnapped
            )
        }

        /**
         * Moves a box one accessibility step (`min(width, height) * STEP_FRACTION`) from its drawn
         * clamped position without engaging center snapping.
         */
        fun stepped(
            center: WalkSharePoint,
            step: WalkShareStep,
            boxSize: WalkShareSize,
            canvas: WalkShareSize
        ): WalkSharePoint {
            val stored = WalkSharePoint(x = center.x * canvas.width, y = center.y * canvas.height)
            val drawn = clampedCenter(stored, boxSize = boxSize, canvas = canvas)
            val distance = min(canvas.width, canvas.height) * STEP_FRACTION
            val moved = WalkSharePoint(
                x = drawn.x + step.direction.dx * distance,
                y = drawn.y + step.direction.dy * distance
            )
            return clampedCenter(moved, boxSize = boxSize, canvas = canvas)
        }

        /**
         * Places a box horizontally on the card's vertical middle at its current drawn height.
         */
        fun centered(center: WalkSharePoint, boxSize: WalkShareSize, canvas: WalkShareSize): WalkSharePoint {
            val stored = WalkSharePoint(x = center.x * canvas.width, y = center.y * canvas.height)
            val drawn = clampedCenter(stored, boxSize = boxSize, canvas = canvas)
            return clampedCenter(
                WalkSharePoint(x = canvas.width / HALF_FACTOR, y = drawn.y),
                boxSize = boxSize,
                canvas = canvas
            )
        }

        /**
         * Resolves which ninth of the usable card area [center] sits in for accessibility feedback.
         */
        fun region(center: WalkSharePoint, canvas: WalkShareSize): WalkShareRegion {
            if (canvas.width <= 0.0 || canvas.height <= 0.0) return WalkShareRegion.CENTER
            val usableHeight = canvas.height * (1.0 - WORDMARK_BAND)
            val row = thirdIndex(center.y, usableHeight)
            val col = thirdIndex(center.x, canvas.width)
            return WalkShareRegion.grid[row][col]
        }

        private fun clampAxis(value: Double, half: Double, length: Double): Double = if (half * HALF_FACTOR >= length) {
            length / HALF_FACTOR
        } else {
            min(max(value, half), length - half)
        }

        private fun thirdIndex(value: Double, length: Double): Int {
            if (length <= 0.0) return 1
            return (value / length * GRID_THIRDS).toInt().coerceIn(0, GRID_THIRDS - 1)
        }
    }
}
