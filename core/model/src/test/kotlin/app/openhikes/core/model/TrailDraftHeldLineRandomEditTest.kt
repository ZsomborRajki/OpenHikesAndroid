package app.openhikes.core.model

import com.google.common.truth.Truth.assertWithMessage
import kotlin.random.Random
import org.junit.Test

/**
 * Any order of edits while drawn lines wait for their paths, are answered, or are refused. The test
 * keeps its own account of where on its line each stop stands, and so knows which bends every leg
 * between two of them has to show, and in which order.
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
    }

    /** Between the points [after] and [after] + 1 of [line], or on a point of it. */
    private data class Spot(val line: Line, val after: Double)

    private class RandomEdits(seed: Int) {
        private val random = Random(seed)
        private val engine = TrailDraftEngine()
        private val drawing = TrailDraftDrawing(engine)
        private val departures = mutableMapOf<String, Spot>()
        private val arrivals = mutableMapOf<String, Spot>()
        private val lines = mutableListOf<Line>()
        private val log = mutableListOf("seed $seed")
        private var isReordered = false
        private var isStraightened = false

        fun run() {
            draw()
            repeat(EDITS) {
                edit(random.nextInt(EDIT_KINDS))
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
                kind == 12 -> drawTheWayBack()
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
                    lines.toList().forEach(::forget)
                }
                2 -> {
                    log += "travel mode"
                    val other = TrailTravelMode.offered.first { it != engine.travelMode }
                    engine.setTravelMode(other)
                    lines.filter { !it.isWaiting }.forEach(::forget)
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
            hold(Line(TrailStroke(listOf(from) + out + back.orEmpty(), 30.0)))
        }

        /** From the last stop to the first, instead of the way back there was, which may be a line too. */
        private fun drawTheWayBack() {
            if (engine.waypoints.size < 3) return
            val from = engine.waypoints.last().coordinate
            val to = engine.waypoints.first().coordinate
            val length = RouteGeometry.distanceMeters(from, to)
            if (length < 1_000.0) return
            log += "take the way back off"
            engine.setReturnsToStart(false)
            // One bend on either side, far enough off the straight line to be kept.
            val bends = listOf(0.3 to 1, 0.7 to -1).map { (fraction, side) ->
                val on = RouteGeometry.interpolate(from, to, fraction)
                val off = side * random.nextDouble(100.0, 300.0) / length
                GeoCoordinate(
                    on.latitude - (to.longitude - from.longitude) * off * COS_LATITUDE,
                    on.longitude + (to.latitude - from.latitude) * off / COS_LATITUDE
                )
            }
            hold(Line(TrailStroke(listOf(from) + bends + to, 30.0)))
        }

        private fun hold(line: Line) {
            val from = line.stroke.coordinates.first()
            log += "draw ${line.stroke.coordinates}"
            val before = engine.waypoints
            drawing.hold(line.stroke)
            val added = engine.waypoints.filter { it !in before }
            lines += line
            // An end of the line within its reach of an end of the route is that stop, and no new one.
            val start = added.firstOrNull { it.coordinate == from } ?: before.last()
            val end = added.lastOrNull { it.coordinate == line.stroke.coordinates.last() } ?: before.first()
            departures[start.id] = Spot(line, 0.0)
            arrivals[end.id] = Spot(line, line.stroke.coordinates.lastIndex.toDouble())
        }

        private fun putIntoALine() {
            val held = engine.waypoints.zipWithNext().filter { (from, to) -> partOf(from, to)?.line?.isWaiting == true }
            val (from, to) = held.randomOrNull(random) ?: return
            val line = departures.getValue(from.id).line
            val drawn = line.stroke.coordinates
            val within = departures.getValue(from.id).after..arrivals.getValue(to.id).after
            // Not on the short way across to the way back.
            val after = List(5) { random.nextInt(drawn.lastIndex) + random.nextDouble(0.2, 0.8) }
                .firstOrNull { it in within && drawn[it.toInt()].latitude != drawn[it.toInt() + 1].latitude }
                ?: return
            val on = RouteGeometry.interpolate(drawn[after.toInt()], drawn[after.toInt() + 1], after % 1)
            val stop = on.copy(longitude = on.longitude + random.nextDouble(-0.0001, 0.0001))
            log += "put $stop into ${from.id} to ${to.id} at $after"
            engine.addStop(stop, preferredLegEnds = TrailLegEnds.between(from, to))
            val id = engine.waypoints.single { it.coordinate == stop }.id
            departures[id] = Spot(line, after)
            arrivals[id] = Spot(line, after)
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
            departures.remove(stop.id)
            arrivals.remove(stop.id)
        }

        private fun reorder(from: Int, to: Int) {
            log += "reorder $from to $to"
            if (engine.moveWaypoint(from, to)) isReordered = true
        }

        /** Moves the last stop of a line right behind its first, whose leg then has all of it, and back again. */
        private fun giveToOneLeg(line: Line) {
            val stops = engine.waypoints.indices.filter { index ->
                val id = engine.waypoints[index].id
                departures[id]?.line === line || arrivals[id]?.line === line
            }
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
            asked.forEach { engine.applyRoute(it, TrailLegRoute.straight(it, snap)) }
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
            val takenOff = next.filter { other -> before.zipWithNext().none { (a, b) -> partOf(a, b)?.line === other } }
                .filter { !engine.returnsToStart }
            drawing.settle(trace)
            line.isWaiting = false
            if (matched > 0) line.shown = path.take(matched + 1) + drawn.drop(matched + 1)
            val after = engine.waypoints
            if (after != before) {
                // Laid down again: its bends or the ends of its path became stops of their own.
                forget(line)
                next.filter { other -> after.none { departures[it.id]?.line === other } }.forEach(::forget)
            }
            // A way back taken off the route is not laid down again with a stop that moved onto its path.
            val moved = before.map { it.id }.toSet() - before.intersect(after.toSet()).map { it.id }.toSet()
            takenOff.filter { other -> moved.any { departures[it]?.line === other || arrivals[it]?.line === other } }
                .forEach(::forget)
            val kept = after.map { it.id }.filter { id -> before.any { it.id == id } }
            assertWithMessage(told()).that(kept).isEqualTo(before.map { it.id }.filter { it in kept })
        }

        private fun forget(line: Line) {
            lines -= line
            departures.values.removeAll { it.line === line }
            arrivals.values.removeAll { it.line === line }
        }

        private fun partOf(from: TrailWaypoint, to: TrailWaypoint): Spot? {
            val start = departures[from.id]
            val end = arrivals[to.id]
            return start?.takeIf { end != null && end.line === it.line && it.after < end.after }
        }

        private fun check() {
            val stops = engine.waypoints
            val pairs = stops.zipWithNext() +
                if (engine.returnsToStart) listOf(stops.last() to stops.first()) else emptyList()
            assertWithMessage(told()).that(engine.legs.map { it.ends })
                .isEqualTo(pairs.map { (from, to) -> TrailLegEnds.between(from, to) })
            if (drawing.next == null) assertWithMessage(told()).that(engine.isRouting).isFalse()
            for ((leg, pair) in engine.legs.zip(pairs)) {
                assertWithMessage(told()).that(leg.coordinates.first()).isEqualTo(leg.ends.start)
                assertWithMessage(told()).that(leg.coordinates.last()).isEqualTo(leg.ends.end)
                checkBends(leg, partOf(pair.first, pair.second), arrivals[pair.second.id])
            }
            for (line in lines) {
                val bends = line.shown.drop(1).dropLast(1)
                assertWithMessage(told("walked twice")).that(
                    engine.legs.flatMap {
                        it.coordinates
                    }.filter { it in bends }
                )
                    .containsNoDuplicates()
            }
            val again = TrailDraftEngine().apply { replace(engine.toStoredDraft()) }
            // Back on Follow Paths a leg is straight, with its way kept, until the router has answered.
            val chosen = if (isStraightened) emptyList() else engine.chosenLegs.map { it.ends }
            assertWithMessage(told()).that(again.legs.filter { it.ends in chosen }.map { it.coordinates })
                .isEqualTo(engine.legs.filter { it.ends in chosen }.map { it.coordinates })
        }

        /** A leg shows the bends between its two stops, each once and in order, and no other of any line. */
        private fun checkBends(leg: TrailLeg, start: Spot?, end: Spot?) {
            for (line in lines) {
                val bends = line.shown.drop(1).dropLast(1)
                val shown = leg.coordinates.drop(1).dropLast(1).filter { it in bends }.map { bends.indexOf(it) + 1 }
                assertWithMessage(told("$leg")).that(shown).isInStrictOrder()
                // With its stops in another order, a line has legs that only the router can answer.
                if (start?.line === line && end != null && !isReordered) {
                    val between = (1..bends.size).filter { it > start.after && it < end.after }
                    assertWithMessage(told("$leg")).that(shown).isEqualTo(between)
                }
            }
        }

        private fun told(more: String = "") = (log + engine.waypoints.map { "${it.id} ${it.coordinate}" } + more)
            .joinToString("\n")

        private fun spot() = GeoCoordinate(47.0 + random.nextDouble(0.05), 12.0 + random.nextDouble(0.05))
    }

    private companion object {
        const val SEQUENCES = 300
        const val EDITS = 14
        const val EDIT_KINDS = 13
        const val BESIDE = 0.0003
        const val ASIDE = 0.00013
        const val COS_LATITUDE = 0.68
    }
}
