package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTrimSpan
import app.openhikes.core.model.partitionPoint
import kotlin.math.abs
import kotlin.math.log2
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.MultiLineString
import org.maplibre.spatialk.geojson.Position

/** The [Feature] property that says which [RouteEditRole] its lines have. */
internal const val ROUTE_EDIT_ROLE_PROPERTY = "role"

/** What lines of a [RouteEditBlock] are drawn as: one feature of its source each, which the layers over it pick by. */
internal enum class RouteEditRole {
    CUT,

    /** The line kept, under its arrowheads. */
    KEPT,

    /** The line kept in a block, where its arrowheads are placed along [ARROWS] instead. */
    KEPT_WITHOUT_ARROWS,

    /** All of a short stretch kept that several blocks share: in the overview, for its arrowheads close up. */
    ARROWS,
    PAUSED,
    PICKED;

    val properties: JsonObject = JsonObject(mapOf(ROUTE_EDIT_ROLE_PROPERTY to JsonPrimitive(name)))
}

/** The stretch of the line a block draws, which no handle changes: through all its points, or the [sampled] ones. */
internal class RouteEditStretch(
    val zooms: MapZoomRange,
    val points: IntRange,
    val runs: List<IntRange>,
    val pauses: List<IntRange>,
    val sampled: List<Int>? = null
)

/** A source of the edited line: what each role has of its stretch, and its lines, each keyed by its points. */
internal class RouteEditBlock(
    val stretch: RouteEditStretch,
    val spans: Map<RouteEditRole, List<RouteTrimSpan>>,
    private val lineByClip: Map<RouteEditRole, Map<RouteTrimSpan, List<Position>>>
) {
    val data: GeoJsonData = GeoJsonData.Features(
        FeatureCollection(
            lineByClip.map { (role, lines) -> Feature(MultiLineString(lines.values.toList()), role.properties) }
        )
    )

    fun lines(role: RouteEditRole): List<List<Position>> = lineByClip[role]?.values.orEmpty().toList()

    fun lineThrough(clip: RouteTrimSpan, role: RouteEditRole): List<Position>? = lineByClip[role]?.get(clip)
}

/**
 * The edited line as the map is sent it: whole in its [blocks], and once more in its [overview] for the
 * zooms below theirs, unless it is short enough for one block.
 */
internal class RouteEditGeometry(val blocks: List<RouteEditBlock>, val overview: RouteEditBlock?)

/**
 * Turns the line of a [MapRouteEditOverlay] into the [RouteEditGeometry] the map is sent. The map takes
 * a source's data whole, so the line is split, once, into blocks that are sources of their own. A moved
 * handle then sends again only the block it stands in, the one it left, and the overview: every other
 * block keeps its instance. No line bridges a pause.
 *
 * What a block keeps, cuts and picks is one source, because MapLibre Compose prepares each source on its
 * own and MapLibre shows its new tiles as they are ready: in two sources, a stretch just cut would be
 * gone from the one before it was in the other.
 *
 * ## A few long blocks, and an overview
 *
 * There are never more than [MAX_BLOCKS] blocks, because on every frame MapLibre goes over all layers of
 * the map for each of its sources: a longer line gets longer blocks. Blocks of [MIN_LEGS_PER_BLOCK] legs
 * would be 489 at the 500,000 points a GPX file may hold.
 *
 * MapLibre starts the dashes and the arrowheads of every line anew, and leaves out an arrowhead longer
 * than its line. Close up that looks as it does at the edges of the map's own tiles, where they start anew
 * too. Zoomed out, a block may be shorter than an arrowhead, so there the line is drawn from the overview
 * instead: one line for each walked run, through about [OVERVIEW_POINTS] points in all. The blocks take
 * over where those points stand [OVERVIEW_STEP_DP] apart, which is where the line is some 2,000 dp long.
 * It also has the points at the [OVERVIEW_POINTS] pauses with the longest jumps. The runs and the pauses
 * none of its points is in are left out, which takes more pauses than that.
 *
 * The parts blocks have of a stretch kept that is short itself ([SHORT_STRETCH_STEPS]) may be shorter than
 * an arrowhead at closer zooms too. Its arrowheads are then placed along the whole of it, which the
 * overview's source holds for that: a move sends the overview anyway.
 *
 * ## Neither a gradient nor a cover
 *
 * A line gradient would move the cut by one number, but MapLibre draws no dashes with one, so neither a
 * dashed hike nor the picked stretch could use it, and it stretches 256 colors over the whole line, 78 m
 * each on a 20 km recording. Gray laid over the whole line, as iOS does it, hides the way out wherever a
 * cut way back runs along it.
 */
internal class RouteEditLineCache(private val minLegsPerBlock: Int = MIN_LEGS_PER_BLOCK) {
    init {
        require(minLegsPerBlock >= 1) { "minLegsPerBlock must be at least 1, got $minLegsPerBlock" }
    }

    private var line: RouteProfile? = null
    private var positions: List<Position> = emptyList()
    private var stretches: List<RouteEditStretch> = emptyList()
    private var overview: RouteEditStretch? = null
    private var geometry: RouteEditGeometry? = null

    fun update(line: RouteProfile, kept: RouteTrimSpan?, picked: RouteTrimSpan?): RouteEditGeometry {
        if (line !== this.line) split(line)
        val previous = geometry
        val shared = kept?.takeIf {
            overview != null && it.isShortOn(line) && stretches.none { block -> it.within(block.points) == it }
        }
        val drawn = mapOf(
            RouteEditRole.CUT to kept.cutEnds(lastPoint = positions.lastIndex),
            RouteEditRole.KEPT to listOfNotNull(kept.takeIf { shared == null }),
            RouteEditRole.KEPT_WITHOUT_ARROWS to listOfNotNull(shared),
            RouteEditRole.PAUSED to listOfNotNull(kept),
            RouteEditRole.PICKED to listOfNotNull(picked)
        )
        val drawnFarOut = drawn + mapOf(
            RouteEditRole.KEPT to listOfNotNull(kept),
            RouteEditRole.KEPT_WITHOUT_ARROWS to emptyList(),
            RouteEditRole.ARROWS to listOfNotNull(shared)
        )
        return RouteEditGeometry(
            blocks = stretches.mapIndexed { index, stretch ->
                block(line, stretch, drawn, previous?.blocks?.get(index))
            },
            overview = overview?.let { block(line, it, drawnFarOut, previous?.overview) }
        ).also { geometry = it }
    }

    private fun split(line: RouteProfile) {
        this.line = line
        geometry = null
        positions = line.coordinates.map { it.toPosition() }
        val runs = line.trailRuns.walkedRuns
        val pauses = line.trailRuns.pausedStretches
        val legCount = positions.size - 1
        val legsPerBlock = maxOf(minLegsPerBlock, ceilDiv(legCount, MAX_BLOCKS))
        val blockCount = ceilDiv(legCount, legsPerBlock)
        val overviewZooms = if (blockCount > 1) MapZoomRange(max = line.overviewMaxZoom()) else null
        overview = overviewZooms?.let { zooms ->
            val sampled = line.overviewPoints()
            fun List<IntRange>.drawn() = filter { sampled.within(it).isNotEmpty() }
            RouteEditStretch(zooms, positions.indices, runs = runs.drawn(), pauses = pauses.drawn(), sampled = sampled)
        }
        val blockZooms = MapZoomRange(min = overviewZooms?.max ?: MapZoomRange.MIN)
        stretches = List(blockCount) { block ->
            val points = block * legsPerBlock..minOf((block + 1) * legsPerBlock, legCount)
            RouteEditStretch(
                zooms = blockZooms,
                points = points,
                runs = runs.onLegsOf(points).map { it.clippedTo(points) },
                pauses = pauses.onLegsOf(points).map { it.clippedTo(points) }
            )
        }
    }

    /** [stretch] with what is [drawn] of the line on it, or [previous] where that is the same. */
    private fun block(
        line: RouteProfile,
        stretch: RouteEditStretch,
        drawn: Map<RouteEditRole, List<RouteTrimSpan>>,
        previous: RouteEditBlock?
    ): RouteEditBlock {
        val spans = drawn
            .mapValues { (_, spansOfRole) -> spansOfRole.mapNotNull { it.within(stretch.points) } }
            .filterValues { it.isNotEmpty() }
        if (spans == previous?.spans) return previous
        val lineByClip = spans.mapValues { (role, spansOfRole) ->
            val runs = when (role) {
                RouteEditRole.PAUSED -> stretch.pauses
                RouteEditRole.ARROWS -> line.trailRuns.walkedRuns
                else -> stretch.runs
            }
            spansOfRole.flatMap { runs.clippedTo(it) }.associateWith { clip ->
                previous?.lineThrough(clip, role)
                    ?: positions.through(clip, stretch.sampled.takeIf { role != RouteEditRole.ARROWS })
            }
        }
        return RouteEditBlock(stretch, spans, lineByClip.filterValues { it.isNotEmpty() })
    }

    companion object {
        const val MIN_LEGS_PER_BLOCK: Int = 1_024
        const val MAX_BLOCKS: Int = 6
        const val OVERVIEW_POINTS: Int = 1_024
        const val OVERVIEW_STEP_DP: Double = 2.0

        /** How many of the overview's steps make a stretch short: 256 dp of it where the blocks take over. */
        const val SHORT_STRETCH_STEPS: Int = 128
    }
}

private fun ceilDiv(count: Int, size: Int): Int = (count + size - 1) / size

/**
 * Those of these runs or pauses, in their order along the line, that are on the legs of [points]. A file
 * may hold a hundred thousand of them, so they are sought and not gone through.
 */
private fun List<IntRange>.onLegsOf(points: IntRange): List<IntRange> =
    subList(partitionPoint { it.last <= points.first }, partitionPoint { it.first < points.last })

private fun IntRange.clippedTo(points: IntRange): IntRange = maxOf(first, points.first)..minOf(last, points.last)

private fun List<IntRange>.clippedTo(span: RouteTrimSpan): List<RouteTrimSpan> =
    onLegsOf(span.firstIndex - 1..span.lastIndex + 1).mapNotNull(span::within)

private val RouteProfile.overviewStepMeters: Double
    get() = totalDistanceMeters / RouteEditLineCache.OVERVIEW_POINTS

/** Whether this is a short stretch of [line], measured without the pieces of a leg it may have at its ends. */
private fun RouteTrimSpan.isShortOn(line: RouteProfile): Boolean =
    line.distances[lastIndex] - line.distances[firstIndex] <=
        line.overviewStepMeters * RouteEditLineCache.SHORT_STRETCH_STEPS

/**
 * The points the overview runs through, in order: those about [overviewStepMeters] apart along the line,
 * however far apart it was recorded, and those on both sides of its pauses, the longest jumps first.
 */
private fun RouteProfile.overviewPoints(): List<Int> {
    var next = 0.0
    val steps = distances.indices.filter { index ->
        (distances[index] >= next).also { isDrawn -> if (isDrawn) next = distances[index] + overviewStepMeters }
    }
    val jumps = trailRuns.pausedLegs.associateWith { leg ->
        RouteGeometry.distanceMeters(coordinates[leg], coordinates[leg + 1])
    }
    val longest = jumps.entries.sortedByDescending { it.value }.take(RouteEditLineCache.OVERVIEW_POINTS)
    return (steps + longest.flatMap { (leg, _) -> listOf(leg, leg + 1) }).distinct().sorted()
}

/** Those of these points, in order, that are in [points]. */
private fun List<Int>.within(points: IntRange): List<Int> =
    subList(partitionPoint { it < points.first }, partitionPoint { it <= points.last })

/** The zoom at which the overview's points stand [RouteEditLineCache.OVERVIEW_STEP_DP] apart. */
private fun RouteProfile.overviewMaxZoom(): Float {
    val metersPerDp = MapScaleBarPolicy.metersPerDp(latitude = coordinates.maxOf { abs(it.latitude) }, zoom = 0.0)
    val zoom = log2(metersPerDp * RouteEditLineCache.OVERVIEW_STEP_DP / overviewStepMeters)
    return zoom.toFloat().coerceIn(MapZoomRange.MIN, MapZoomRange.MAX)
}

/** What a cut takes off a line that ends at [lastPoint]: all of it before this span and all after, or the line. */
private fun RouteTrimSpan?.cutEnds(lastPoint: Int): List<RouteTrimSpan> = if (this == null) {
    listOf(RouteTrimSpan(firstIndex = 0, lastIndex = lastPoint))
} else {
    listOf(
        RouteTrimSpan(
            firstIndex = 0,
            lastIndex = if (startSpot == null) firstIndex else firstIndex - 1,
            endSpot = startSpot
        ),
        RouteTrimSpan(
            firstIndex = if (endSpot == null) lastIndex else lastIndex + 1,
            lastIndex = lastPoint,
            startSpot = endSpot
        )
    )
}

/** This line through [clip]: all its points there, or its ends and the [sampled] points between them. */
private fun List<Position>.through(clip: RouteTrimSpan, sampled: List<Int>?): List<Position> {
    val line = this
    val points = clip.firstIndex..clip.lastIndex
    return buildList(if (sampled == null) clip.pointCount else 0) {
        clip.startSpot?.let { add(it.toPosition()) }
        if (sampled == null) {
            addAll(line.subList(points.first, points.last + 1))
        } else {
            for (index in points.sampledWith(sampled)) add(line[index])
        }
        clip.endSpot?.let { add(it.toPosition()) }
    }
}

private fun IntRange.sampledWith(sampled: List<Int>): List<Int> = if (first >= last) {
    toList()
} else {
    listOf(first) + sampled.within(first + 1..<last) + last
}

private fun GeoCoordinate.toPosition(): Position = Position(longitude = longitude, latitude = latitude)
