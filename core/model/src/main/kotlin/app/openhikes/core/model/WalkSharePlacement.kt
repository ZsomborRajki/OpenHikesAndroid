package app.openhikes.core.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// The rules that keep a share card's boxes on the card and line them up: inside the margins, clear
// of the wordmark, and pulled onto the lines a dragged box comes close to (the card's two middles,
// its margins, and the edges and middles of the other boxes).
//
// A box held against a margin is stored as against it (0 or 1 on that axis) rather than as the
// center it was drawn at, so it stays against the margin when its size changes. The clamp is what
// draws it there.

private const val HALF = 2.0
private const val GRID_THIRDS = 3
private const val CONTROLS_GAP = 12.0
private const val CONTROLS_MARGIN = 8.0

// In dp. Rounding can leave a box stepped away from a margin and back a hair short of it.
private const val STEP_TOLERANCE = 0.01

// In dp. A box as wide as the card can measure a hair under it, and the sideways drift of a drag
// straight up would take it to the other margin.
private const val LEAST_ROOM = 1.0

/**
 * The lines a dragged box is sitting on, which the editor draws while the finger is down, in the
 * card's dp.
 */
data class WalkShareGuides(val vertical: Double? = null, val horizontal: Double? = null) {
    val isEmpty: Boolean
        get() = vertical == null && horizontal == null

    companion object {
        val Empty = WalkShareGuides()
    }
}

/**
 * Where a box is drawn ([center], in the card's dp), the lines it sits on, and what it would be
 * stored as if let go there: [stored] is [center] over the card's size, except 0 or 1 on an axis the
 * box is held against a margin on, and what was stored before on one it has no room to move on.
 */
data class WalkShareTarget(val center: WalkSharePoint, val guides: WalkShareGuides, val stored: WalkSharePoint)

private data class AxisLine(val center: Double, val guide: Double?, val held: Double?)

private data class AxisSpan(val lower: Double, val middle: Double, val upper: Double)

/**
 * The part of a card of [canvas] a box may be in: inside the margins, and above the wordmark band.
 */
fun WalkShareLayout.Companion.safeFrame(canvas: WalkShareSize): WalkShareRect {
    val margin = canvas.width * EDGE_MARGIN
    return WalkShareRect(
        x = margin,
        y = margin,
        width = max(0.0, canvas.width - margin * HALF),
        height = max(0.0, canvas.height * (1.0 - WORDMARK_BAND) - margin)
    )
}

/**
 * The center a box of [boxSize] may have on [canvas] nearest to [proposed]: inside the margins and
 * clear of the wordmark band. A box too big to fit is centered on the room there is.
 */
fun WalkShareLayout.Companion.clampedCenter(
    proposed: WalkSharePoint,
    boxSize: WalkShareSize,
    canvas: WalkShareSize
): WalkSharePoint {
    val safe = safeFrame(canvas)
    return WalkSharePoint(
        x = clampAxis(proposed.x, half = boxSize.width / HALF, lower = safe.minX, upper = safe.maxX),
        y = clampAxis(proposed.y, half = boxSize.height / HALF, lower = safe.minY, upper = safe.maxY)
    )
}

/**
 * Where a box of [boxSize] whose stored center is [center] (a fraction of the card) is drawn, with
 * nothing moving it.
 */
fun WalkShareLayout.Companion.drawnCenter(
    center: WalkSharePoint,
    boxSize: WalkShareSize,
    canvas: WalkShareSize
): WalkSharePoint = clampedCenter(
    proposed = WalkSharePoint(x = center.x * canvas.width, y = center.y * canvas.height),
    boxSize = boxSize,
    canvas = canvas
)

/**
 * Where a box of [boxSize] whose stored center is [center] (a fraction of the card) is drawn after a
 * drag of [translation]: on the card, clear of the wordmark, and on any line it came close to.
 *
 * The drag starts from where the box is drawn, not from the stored center, which a box held against
 * a margin never reaches: starting from there would leave the box stuck at the edge until the finger
 * had covered the gap. At rest nothing snaps, so the editor draws exactly what the export does. An
 * axis the box has no room to move on keeps what it had stored.
 *
 * @param others the other boxes on the card, as drawn, which this one lines up with: edge to the
 *   same edge, middle to middle.
 */
fun WalkShareLayout.Companion.target(
    center: WalkSharePoint,
    translation: WalkShareSize,
    boxSize: WalkShareSize,
    canvas: WalkShareSize,
    others: List<WalkShareRect> = emptyList(),
    snapDistance: Double = SNAP_DISTANCE
): WalkShareTarget {
    val drawn = drawnCenter(center, boxSize, canvas)
    val atRest = translation.width == 0.0 && translation.height == 0.0
    if (atRest || canvas.width <= 0.0 || canvas.height <= 0.0) {
        return WalkShareTarget(center = drawn, guides = WalkShareGuides.Empty, stored = center)
    }
    val safe = safeFrame(canvas)
    val across = if (hasRoom(boxSize.width, safe.width)) {
        snappedAxis(
            proposed = drawn.x + translation.width,
            half = boxSize.width / HALF,
            room = AxisSpan(lower = safe.minX, middle = canvas.width / HALF, upper = safe.maxX),
            others = others.map { AxisSpan(it.minX, it.midX, it.maxX) },
            snapDistance = snapDistance
        )
    } else {
        AxisLine(center = drawn.x, guide = null, held = center.x)
    }
    val down = if (hasRoom(boxSize.height, safe.height)) {
        snappedAxis(
            proposed = drawn.y + translation.height,
            half = boxSize.height / HALF,
            room = AxisSpan(lower = safe.minY, middle = canvas.height / HALF, upper = safe.maxY),
            others = others.map { AxisSpan(it.minY, it.midY, it.maxY) },
            snapDistance = snapDistance
        )
    } else {
        AxisLine(center = drawn.y, guide = null, held = center.y)
    }
    return WalkShareTarget(
        center = WalkSharePoint(x = across.center, y = down.center),
        guides = WalkShareGuides(vertical = across.guide, horizontal = down.guide),
        stored = WalkSharePoint(
            x = across.held ?: (across.center / canvas.width),
            y = down.held ?: (down.center / canvas.height)
        )
    )
}

/**
 * The center to store for a box whose stored center is [stored] once it is drawn at [boxSize]: where
 * it is drawn now, so a box grown against a margin stays where it was pulled back to. An axis the box
 * is held against a margin on keeps that, which holds at any size, and one it has no room to move on
 * keeps what it had stored, as in a drag.
 */
fun WalkShareLayout.Companion.settledCenter(
    stored: WalkSharePoint,
    boxSize: WalkShareSize,
    canvas: WalkShareSize
): WalkSharePoint {
    if (canvas.width <= 0.0 || canvas.height <= 0.0) return stored
    val drawn = drawnCenter(stored, boxSize, canvas)
    val safe = safeFrame(canvas)
    val movesAcross = stored.x > 0.0 && stored.x < 1.0 && hasRoom(boxSize.width, safe.width)
    val movesDown = stored.y > 0.0 && stored.y < 1.0 && hasRoom(boxSize.height, safe.height)
    return WalkSharePoint(
        x = if (movesAcross) drawn.x / canvas.width else stored.x,
        y = if (movesDown) drawn.y / canvas.height else stored.y
    )
}

/**
 * Scale multiplier (`<= 1.0`) needed so a box of [measuredBoxSize] fits wholly inside [canvas]'s
 * safe frame.
 */
fun WalkShareLayout.Companion.fitFactor(measuredBoxSize: WalkShareSize, canvas: WalkShareSize): Double {
    val safe = safeFrame(canvas)
    val validBox = measuredBoxSize.width > 0.0 && measuredBoxSize.height > 0.0
    val validCanvas = safe.width > 0.0 && safe.height > 0.0
    return if (validBox && validCanvas) {
        min(1.0, min(safe.width / measuredBoxSize.width, safe.height / measuredBoxSize.height))
    } else {
        1.0
    }
}

/**
 * The center to store for a box moved one accessibility step (`min(width, height) * STEP_FRACTION`)
 * from where it is drawn. Never snapped: a step smaller than the pull would leave the box stuck on a
 * line, and *Center* is the way to the middle. A step that comes to a margin holds the box against
 * it, and the axis the step is not on keeps what it had stored.
 */
fun WalkShareLayout.Companion.stepped(
    center: WalkSharePoint,
    step: WalkShareStep,
    boxSize: WalkShareSize,
    canvas: WalkShareSize
): WalkSharePoint {
    val dx = step.direction.dx
    val dy = step.direction.dy
    val distance = min(canvas.width, canvas.height) * STEP_FRACTION
    val margin = max(0.0, dx + dy)
    val drawn = drawnCenter(center, boxSize, canvas)
    val held = drawnCenter(WalkSharePoint(x = margin, y = margin), boxSize, canvas)
    return if (dx != 0.0) {
        val reached = abs(held.x - drawn.x) <= distance + STEP_TOLERANCE
        center.copy(x = if (reached) margin else (drawn.x + dx * distance) / canvas.width)
    } else {
        val reached = abs(held.y - drawn.y) <= distance + STEP_TOLERANCE
        center.copy(y = if (reached) margin else (drawn.y + dy * distance) / canvas.height)
    }
}

/**
 * The center to store for a box put on the card's vertical middle, at the height it had.
 */
fun WalkShareLayout.Companion.centered(center: WalkSharePoint): WalkSharePoint = center.copy(x = 1.0 / HALF)

/**
 * Which ninth of the usable card a box drawn at [center] is in, which is what TalkBack reads back
 * after a step.
 */
fun WalkShareLayout.Companion.region(center: WalkSharePoint, canvas: WalkShareSize): WalkShareRegion {
    if (canvas.width <= 0.0 || canvas.height <= 0.0) return WalkShareRegion.CENTER
    val usableHeight = canvas.height * (1.0 - WORDMARK_BAND)
    val row = thirdIndex(center.y, usableHeight)
    val col = thirdIndex(center.x, canvas.width)
    return WalkShareRegion.grid[row][col]
}

/**
 * Where the bar of a selected box's options goes: above the box, or under it when there is no room
 * above, and over it when there is room for neither. Kept on the [stage] the card stands on, which
 * is wider than a narrow card, and a little in from the stage's edges.
 *
 * @param box the selected box as drawn, in the stage's dp.
 */
fun WalkShareLayout.Companion.controlsCenter(
    box: WalkShareRect,
    barSize: WalkShareSize,
    stage: WalkShareSize
): WalkSharePoint {
    val halfHeight = barSize.height / HALF
    val above = box.minY - CONTROLS_GAP - halfHeight
    val below = box.maxY + CONTROLS_GAP + halfHeight
    val y = when {
        above - halfHeight >= CONTROLS_MARGIN -> above
        below + halfHeight <= stage.height - CONTROLS_MARGIN -> below
        else -> min(
            max(box.midY, halfHeight + CONTROLS_MARGIN),
            max(halfHeight + CONTROLS_MARGIN, stage.height - halfHeight - CONTROLS_MARGIN)
        )
    }
    val halfWidth = barSize.width / HALF
    val x = if ((halfWidth + CONTROLS_MARGIN) * HALF < stage.width) {
        min(max(box.midX, halfWidth + CONTROLS_MARGIN), stage.width - halfWidth - CONTROLS_MARGIN)
    } else {
        stage.width / HALF
    }
    return WalkSharePoint(x = x, y = y)
}

private fun clampAxis(value: Double, half: Double, lower: Double, upper: Double): Double =
    if (half * HALF >= upper - lower) {
        (lower + upper) / HALF
    } else {
        min(max(value, lower + half), upper - half)
    }

/** Whether a box of [length] can be moved in [room]. One that cannot has nothing to line up. */
private fun hasRoom(length: Double, room: Double): Boolean = room - length >= LEAST_ROOM

/**
 * One axis of [target], for a box with room to move on it: the center on this axis, the line it sits
 * on if any, and 0 or 1 when that line is a margin, which is what is stored for it.
 */
private fun snappedAxis(
    proposed: Double,
    half: Double,
    room: AxisSpan,
    others: List<AxisSpan>,
    snapDistance: Double
): AxisLine {
    val first = room.lower + half
    val last = room.upper - half
    return when {
        // Dragged to a margin or past it: stopped there, and held against it.
        proposed <= first -> AxisLine(center = first, guide = room.lower, held = 0.0)
        proposed >= last -> AxisLine(center = last, guide = room.upper, held = 1.0)
        else -> nearestLine(proposed, half, room, others, snapDistance)
            ?: AxisLine(center = proposed, guide = null, held = null)
    }
}

/**
 * The line nearest [proposed] within [snapDistance] that a box of half-length [half] can sit on: the
 * margins, the card's middle, and the other boxes' edges and middles. The first listed wins a tie,
 * which puts the card's own lines ahead of another box's.
 */
private fun nearestLine(
    proposed: Double,
    half: Double,
    room: AxisSpan,
    others: List<AxisSpan>,
    snapDistance: Double
): AxisLine? {
    val first = room.lower + half
    val last = room.upper - half
    val lines = buildList {
        add(AxisLine(center = first, guide = room.lower, held = 0.0))
        add(AxisLine(center = last, guide = room.upper, held = 1.0))
        add(AxisLine(center = room.middle, guide = room.middle, held = null))
        for (other in others) {
            add(AxisLine(center = other.lower + half, guide = other.lower, held = null))
            add(AxisLine(center = other.middle, guide = other.middle, held = null))
            add(AxisLine(center = other.upper - half, guide = other.upper, held = null))
        }
    }
    return lines
        .filter { it.center in first..last }
        .minByOrNull { abs(it.center - proposed) }
        ?.takeIf { abs(it.center - proposed) <= snapDistance }
}

private fun thirdIndex(value: Double, length: Double): Int {
    if (length <= 0.0) return 1
    return (value / length * GRID_THIRDS).toInt().coerceIn(0, GRID_THIRDS - 1)
}
