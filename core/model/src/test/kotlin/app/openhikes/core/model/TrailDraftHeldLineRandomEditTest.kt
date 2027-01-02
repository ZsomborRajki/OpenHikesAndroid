package app.openhikes.core.model

import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Test

/**
 * Any order of edits while drawn lines wait for their paths, are answered, or are refused. The test
 * keeps its own account of where on its line each stop stands and which parts were drawn anew, and
 * so knows which bends every leg has to show, and in which order: a leg that no later line or choice
 * touched keeps its shape, and a way that was drawn anew never shows again.
 */
class TrailDraftHeldLineRandomEditTest {
    @Test
    fun everyLegKeepsItsPartOfTheLineItWasDrawnOn() {
        repeat(SEQUENCES) { seed -> RandomEdits(seed).run() }
    }

    private class Line(val stroke: TrailStroke) {
        /** The line as the route has to show it now: the drawn points, or those of the path. */
        var shown = stroke.coordinates
        var isWaiting = true

        /** Where its stops stand, by their ids: 1.5 is halfway between its second point and its third. */
        val spots = mutableMapOf<String, Double>()

        /** The parts that a later line took the place of. */
        val redrawn = mutableListOf<Part>()
        val bends get() = shown.drop(1).dropLast(1)
        val end = stroke.coordinates.lastIndex.toDouble()
        val hasBothEnds get() = 0.0 in spots.values && end in spots.values

        fun partBetween(from: TrailWaypoint, to: TrailWaypoint): Part? {
            val start = spots[from.id]
            val end = spots[to.id]
            return if (start == null || end == null || start >= end) null else Part(this, start, end)
        }
    }

    private data class Part(val line: Line, val start: Double, val end: Double) {
        fun overlaps(other: Part) = line === other.line && start < other.end && other.start < end
    }

    /** What the hiker chose for a leg while there were these [lines]. */
    private class Choice(val way: List<GeoCoordinate>, val lines: List<Line>)

    private class RandomEdits(seed: Int) {
        private val random = Random(seed)

        /** Every other sequence is mostly about loops, whose way back is drawn again and again. */
        private val kinds = if (seed % 2 == 0) (0 until EDIT_KINDS).toList() else LOOP_EDITS
        private val engine = TrailDraftEngine()
        private val drawing = TrailDraftDrawing(engine)
        private val lines = mutableListOf<Line>()
        private val choices = mutableMapOf<TrailLegEnds, Choice>()
        private val log = mutableListOf("seed $seed")
        private var isStraightened = false
        private val pairs: List<Pair<TrailWaypoint, TrailWaypoint>>
            get() = engine.waypoints.let { stops ->
                stops.zipWithNext() + if (engine.returnsToStart) listOf(stops.last() to stops.first()) else emptyList()
            }

        fun run() {
            draw()
            repeat(if (kinds == LOOP_EDITS) 2 * EDITS else EDITS) {
                edit(kinds.random(random))
                check()
                if (random.nextInt(4) == 0) {
                    answer()
                    check()
                }
            }
            repeat(lines.size) { answer() }
            lines.toList().forEach(::giveToOneLeg)
        }

        private fun edit(kind: Int) {
            val size = engine.waypoints.size
            when {
                kind < 4 -> putIntoALine()
                kind == 4 -> append(spot())
                kind < 7 && size > 0 -> remove(random.nextInt(size))
                kind == 7 && size > 0 -> move(random.nextInt(size))
                kind == 8 -> draw()
                kind == 9 -> askTheRouter()
                kind == 10 && size > 1 && random.nextBoolean() -> reorder(random.nextInt(size), random.nextInt(size))
                kind == 11 -> changeOption()
                else -> editALoop(kind)
            }
        }

        private fun editALoop(kind: Int) {
            when (kind) {
                12 -> drawTheWayBack()
                13 -> chooseAWay()
                14 -> drawAWayBackAndTakeItOff()
                15 -> reorder(from = 0, to = engine.waypoints.lastIndex)
            }
        }

        private fun changeOption() {
            when (random.nextInt(5)) {
                0 -> {
                    log += "refuse"
                    drawing.refuseHeld(TrailLegOutage.UNAVAILABLE)
                    lines.forEach { it.isWaiting = false }
                }
                1 -> {
                    log += "follow paths off and on"
                    engine.setSnapsToPaths(false)
                    drawing.settleWithoutPaths()
                    assertWithMessage(told()).that(engine.legs.all { it.coordinates.size == 2 }).isTrue()
                    engine.setSnapsToPaths(true)
                    isStraightened = true
                    lines.clear()
                    choices.clear()
                }
                2 -> {
                    log += "travel mode"
                    val other = TrailTravelMode.offered.first { it != engine.travelMode }
                    engine.setTravelMode(other)
                    lines.removeAll { !it.isWaiting }
                    choices.clear()
                }
                else -> {
                    log += "loop"
                    engine.setReturnsToStart(!engine.returnsToStart)
                }
            }
        }

        /** Up and across in bends too wide to be left out, and half the time back beside itself. */
        private fun draw() {
            if (lines.size > 2) return
            val last = engine.waypoints.lastOrNull()
            // Not from a lone destination: the line would get a stop of its own on the very same point.
            val from = last?.coordinate?.takeIf { random.nextBoolean() && !engine.startIsOpen } ?: spot()
            val out = List(random.nextInt(2, 5)) { index ->
                val side = if (index % 2 == 0) 1 else -1
                GeoCoordinate(
                    from.latitude + (index + 1) * 0.003,
                    from.longitude + side * random.nextDouble(0.001, 0.003)
                )
            }
            val back = out.reversed().map { it.copy(longitude = it.longitude + BESIDE) }.takeIf { random.nextBoolean() }
            val stroke = TrailStroke(listOf(from) + out + back.orEmpty(), 30.0)
            // Only the way back closes a loop here: between two stops it would get one more on the way.
            val closes = engine.waypoints.firstOrNull()?.let {
                stroke.reaches(stroke.coordinates.last(), it.coordinate)
            }
            if (closes != true) hold(Line(stroke))
        }

        /** From the last stop to the first, instead of the way back there was, which may be a line too. */
        private fun drawTheWayBack() {
            if (engine.waypoints.size < 3) return
            val from = engine.waypoints.last().coordinate
            val to = engine.waypoints.first().coordinate
            val length = RouteGeometry.distanceMeters(from, to)
            if (length < 1_000.0) return
            if (random.nextBoolean()) {
                log += "take the way back off"
                engine.setReturnsToStart(false)
            }
            // One bend on either side, far enough off the straight line to be kept.
            val bends = listOf(0.3 to 1, 0.7 to -1).map { (fraction, side) ->
                val on = RouteGeometry.interpolate(from, to, fraction)
                val off = side * random.nextDouble(100.0, 300.0) / length
                GeoCoordinate(
                    on.latitude - (to.longitude - from.longitude) * off * COS_LATITUDE,
                    on.longitude + (to.latitude - from.latitude) * off / COS_LATITUDE
                )
            }
            val stroke = TrailStroke(listOf(from) + bends + to, 30.0)
            // A longer one gets stops of its own on the way.
            if (stroke.lengthMeters < 8_000.0) hold(Line(stroke))
        }

        /** Its bends or the ends of its path are stops once it has its answer, and are taken out one by one. */
        private fun drawAWayBackAndTakeItOff() {
            val before = engine.waypoints
            drawTheWayBack()
            check()
            repeat(lines.size) {
                answer()
                check()
            }
            for (id in engine.waypoints.map { it.id } - before.map { it.id }.toSet()) {
                remove(engine.waypoints.indexOfFirst { it.id == id })
                check()
            }
        }

        private fun hold(line: Line) {
            val from = line.stroke.coordinates.first()
            log += "draw ${line.stroke.coordinates}"
            val before = engine.waypoints
            val legs = parts().values
            drawing.hold(line.stroke)
            val added = engine.waypoints.filter { it !in before }
            // An end of the line within its reach of an end of the route is that stop, and no new one.
            val start = added.firstOrNull { it.coordinate == from } ?: before.last()
            val end = added.lastOrNull { it.coordinate == line.stroke.coordinates.last() } ?: before.first()
            line.spots[start.id] = 0.0
            line.spots[end.id] = line.end
            redraw(start, end, legs)
            lines += line
        }

        /** Whatever a line had between these stops is gone, but for the parts that were other [legs] of the route. */
        private fun redraw(start: TrailWaypoint, end: TrailWaypoint, legs: Collection<Part>) {
            choices -= TrailLegEnds.between(start, end)
            for (line in lines) {
                val part = line.partBetween(start, end)?.takeIf { line.redrawn.none(it::overlaps) } ?: continue
                val cuts = legs.filter { part.overlaps(it) && it != part }.flatMap { listOf(it.start, it.end) }
                line.redrawn += (listOf(part.start) + cuts.sorted() + part.end).chunked(2)
                    .filter { (from, to) -> from < to }
                    .map { (from, to) -> Part(line, from, to) }
            }
        }

        private fun putIntoALine() {
            val held = parts().filterValues { it.line.isWaiting }.toList().filter {
                it.first <
                    engine.waypoints.lastIndex
            }
            val (index, part) = held.randomOrNull(random) ?: return
            val (from, to) = pairs[index]
            val line = part.line
            val drawn = line.stroke.coordinates
            val within = part.start..part.end
            // Not on the short way across to the way back, nor so close to another stop that either could be first.
            val after = List(5) { random.nextInt(drawn.lastIndex) + random.nextDouble(0.2, 0.8) }.firstOrNull {
                it in within &&
                    drawn[it.toInt()].latitude != drawn[it.toInt() + 1].latitude &&
                    line.spots.values.none { spot -> abs(spot - it) < 0.1 }
            } ?: return
            val on = RouteGeometry.interpolate(drawn[after.toInt()], drawn[after.toInt() + 1], after % 1)
            val stop = on.copy(longitude = on.longitude + random.nextDouble(-0.0001, 0.0001))
            log += "put $stop into ${from.id} to ${to.id} at $after"
            engine.addStop(stop, preferredLegEnds = TrailLegEnds.between(from, to))
            line.spots[engine.waypoints.single { it.coordinate == stop }.id] = after
        }

        private fun append(stop: GeoCoordinate) {
            log += "append $stop"
            engine.append(stop)
        }

        private fun remove(index: Int) {
            log += "remove $index"
            leaveItsLine(engine.waypoints[index])
            engine.removeAt(index)
        }

        private fun move(index: Int) {
            val stop = engine.waypoints[index]
            val by = if (random.nextBoolean()) 0.0001 else 0.02
            log += "move $index by $by"
            leaveItsLine(stop)
            engine.move(index, stop.coordinate.copy(longitude = stop.longitude + by))
        }

        private fun leaveItsLine(stop: TrailWaypoint) {
            lines.forEach { it.spots.remove(stop.id) }
        }

        private fun reorder(from: Int, to: Int) {
            log += "reorder $from to $to"
            engine.moveWaypoint(from, to)
        }

        /** Moves the last stop of a line right behind its first, whose leg then has all of it, and back again. */
        private fun giveToOneLeg(line: Line) {
            val stops = engine.waypoints.indices.filter { engine.waypoints[it].id in line.spots }
            if (stops.size < 4) return
            reorder(stops.last(), stops.first() + 1)
            check()
            reorder(stops.first() + 1, stops.last())
            check()
        }

        private fun askTheRouter() {
            val snap = listOf(
                TrailLegSnap.Snapped,
                TrailLegSnap.Refused(TrailLegOutage.OFFLINE),
                TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)
            ).random(random)
            log += "router answers $snap"
            val asked = engine.legsAwaitingRoutes(true)
            engine.beginRouting(asked)
            for (ends in asked) {
                val around = GeoCoordinate(ends.start.latitude, ends.end.longitude)
                val other = TrailLegPath(listOf(ends.start, around, ends.end), distanceMeters = 2_000.0)
                val others = if (snap == TrailLegSnap.Snapped) listOf(other) else emptyList()
                engine.applyRoute(ends, TrailLegRoute.straight(ends, snap).copy(alternatives = others))
            }
        }

        private fun chooseAWay() {
            val index = engine.legs.indices.filter { engine.legs[it].alternatives.isNotEmpty() }.randomOrNull(random)
                ?: return
            val alternative = random.nextInt(engine.legs[index].alternatives.size)
            log += "choose way $alternative for leg $index"
            engine.chooseAlternative(index, alternative)
            choices[engine.legs[index].ends] = Choice(engine.legs[index].coordinates, lines.toList())
        }

        /** The paths run ten meters beside the line, so beside its way back they are nearer to its way out. */
        private fun answer() {
            val line = lines.firstOrNull { it.stroke === drawing.next } ?: return
            val drawn = line.stroke.coordinates
            val path = drawn.map { it.copy(longitude = it.longitude + ASIDE) }
            val matched = random.nextInt(drawn.size)
            val trace = when {
                matched == 0 -> TrailTrace.loose(line.stroke)
                matched == drawn.lastIndex -> TrailTrace(listOf(TrailTracePiece(path, true)))
                else -> {
                    val gap = listOf(path[matched]) + drawn.drop(matched + 1)
                    TrailTrace(
                        listOf(
                            TrailTracePiece(path.take(matched + 1), true),
                            TrailTracePiece(line.stroke.simplify(gap), false)
                        )
                    )
                }
            }
            log += "answer up to $matched for ${drawn.first()}"
            val before = engine.waypoints
            val next = lines.filter { it !== line && it.isWaiting }
            val withLegs = parts().values.map { it.line }
            drawing.settle(trace)
            line.isWaiting = false
            if (matched > 0) line.shown = path.take(matched + 1) + drawn.drop(matched + 1)
            val after = engine.waypoints
            // A line whose first or last stop moved only a little was laid down again from where it is now.
            lines -= (next + line).filter { it !in withLegs && it.redrawn.isEmpty() && !it.hasBothEnds }.toSet()
            if (after != before) {
                // Laid down again: its bends or the ends of its path became stops of their own.
                lines -= line
                lines -= next.filter { other -> after.none { (other.spots[it.id] ?: other.end) < other.end } }.toSet()
            }
            // A line without a leg on the route is not laid down again with a stop that moved onto its path.
            val moved = before.map { it.id }.toSet() - before.intersect(after.toSet()).map { it.id }.toSet()
            lines -= next.filter { other -> other !in withLegs && moved.any(other.spots::containsKey) }.toSet()
            val kept = after.map { it.id }.filter { id -> before.any { it.id == id } }
            assertWithMessage(told()).that(kept).isEqualTo(before.map { it.id }.filter { it in kept })
        }

        /** The part of a line that each leg has. Of two legs on the same part, the first has it. */
        private fun parts(): Map<Int, Part> {
            val parts = mutableMapOf<Int, Part>()
            for ((index, pair) in pairs.withIndex()) {
                val (from, to) = pair
                val part = lines.filter { it !in choices[TrailLegEnds.between(from, to)]?.lines.orEmpty() }
                    .firstNotNullOfOrNull { line ->
                        line.partBetween(from, to)?.takeIf { line.redrawn.none(it::overlaps) }
                    }
                if (part != null && parts.values.none(part::overlaps)) parts[index] = part
            }
            return parts
        }

        private fun check() {
            assertWithMessage(told()).that(engine.legs.map { it.ends })
                .isEqualTo(pairs.map { (from, to) -> TrailLegEnds.between(from, to) })
            if (drawing.next == null) assertWithMessage(told()).that(engine.isRouting).isFalse()
            val parts = parts()
            for ((index, leg) in engine.legs.withIndex()) {
                assertWithMessage(told()).that(leg.coordinates.first()).isEqualTo(leg.ends.start)
                assertWithMessage(told()).that(leg.coordinates.last()).isEqualTo(leg.ends.end)
                val chosen = choices[leg.ends].takeIf { index !in parts }
                if (chosen == null) {
                    checkBends(leg, parts[index])
                } else {
                    assertWithMessage(told("$leg")).that(leg.coordinates).isEqualTo(chosen.way)
                }
            }
            val again = TrailDraftEngine().apply { replace(engine.toStoredDraft()) }
            // Back on Follow Paths a leg is straight, with its way kept, until the router has answered.
            val chosen = if (isStraightened) emptyList() else engine.chosenLegs.map { it.ends }
            assertWithMessage(told()).that(again.legs.filter { it.ends in chosen }.map { it.coordinates })
                .isEqualTo(engine.legs.filter { it.ends in chosen }.map { it.coordinates })
        }

        /** A leg shows the bends of its [part], each once and in order, and no other of any line. */
        private fun checkBends(leg: TrailLeg, part: Part?) {
            for (line in lines) {
                val shown = leg.coordinates.drop(1).dropLast(1).filter { it in line.bends }
                val own = line.bends.filterIndexed { index, _ ->
                    part?.line === line && index + 1 > part.start && index + 1 < part.end
                }
                assertWithMessage(told("$leg")).that(shown).isEqualTo(own)
            }
        }

        private fun told(more: String = "") = (log + engine.waypoints.map { "${it.id} ${it.coordinate}" } + more)
            .joinToString("\n")

        private fun spot() = GeoCoordinate(47.0 + random.nextDouble(0.05), 12.0 + random.nextDouble(0.05))
    }

    private companion object {
        const val SEQUENCES = 3_000
        const val EDITS = 14
        const val EDIT_KINDS = 15
        val LOOP_EDITS = listOf(0, 0, 0, 5, 9, 10, 10, 12, 13, 14, 15)
        const val BESIDE = 0.0003
        const val ASIDE = 0.00013
        const val COS_LATITUDE = 0.68
    }
}
