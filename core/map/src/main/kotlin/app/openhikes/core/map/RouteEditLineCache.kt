package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTrimSpan
import kotlin.math.abs
import kotlin.math.log2
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.spatialk.geojson.Position

/** Lines the map is sent as one source, each under the points of the edited line it runs through. */
internal class RouteEditLinePart(private val lineByClip: Map<RouteTrimSpan, List<Position>>) {
    val clips: Set<RouteTrimSpan>
        get() = lineByClip.keys

    val lines: List<List<Position>> = lineByClip.values.toList()
    val data: GeoJsonData = toMultiLineGeoJson(lines)

    fun lineThrough(clip: RouteTrimSpan): List<Position>? = lineByClip[clip]
}

/** What of its stretch of the line a block draws as kept, cut off, and picked, or `null` for none. */
internal class RouteEditBlock(
    val zooms: MapZoomRange,
    val keptHere: RouteTrimSpan?,
    val pickedHere: RouteTrimSpan?,
    val kept: RouteEditLinePart?,
    val cut: RouteEditLinePart?,
    val picked: RouteEditLinePart?
)

/**
 * The edited line as the map is sent it: whole in its [blocks], and once more in its [overview] for the
 * zooms below theirs, unless it is short enough for one block. The pauses kept are few and share one source.
 */
internal class RouteEditGeometry(
    val blocks: List<RouteEditBlock>,
    val overview: RouteEditBlock?,
    val keptPauses: RouteEditLinePart?
)

/**
 * Turns the line of a [MapRouteEditOverlay] into the [RouteEditGeometry] the map is sent. The map takes
 * a source's data whole, so the line is split, once, into blocks that are drawn from sources of their
 * own. A moved handle then sends again only the block it stands in, the one it left, and the overview:
 * every other block keeps its instance. No line bridges a pause.
 *
 * ## A few long blocks, and an overview
 *
 * There are never more than [MAX_BLOCKS] blocks, because each costs the map a source and up to three
 * layers on every frame: a longer line gets longer blocks. Blocks of [MIN_LEGS_PER_BLOCK] legs would be
 * 489 at the 500,000 points a GPX file may hold.
 *
 * MapLibre starts the dashes and the arrowheads of every line anew, and leaves out an arrowhead longer
 * than its line. Close up that looks as it does at the edges of the map's own tiles, where they start anew
 * too. Zoomed out, a block may be shorter than an arrowhead, so there the line is drawn from the overview
 * instead: one line for each walked run, through about [OVERVIEW_POINTS] points in all. The blocks take
 * over where those points stand [OVERVIEW_STEP_DP] apart, which is where the line is some 2,000 dp long.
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
        return RouteEditGeometry(
            blocks = stretches.mapIndexed { index, stretch ->
                block(stretch, kept, picked, previous?.blocks?.get(index))
            },
            overview = overview?.let { block(it, kept, picked, previous?.overview) },
            keptPauses = part(line.trailRuns.pausedStretches, listOfNotNull(kept), previous?.keptPauses)
        ).also { geometry = it }
    }

    private fun split(line: RouteProfile) {
        this.line = line
        geometry = null
        positions = line.coordinates.map { it.toPosition() }
        val runs = line.trailRuns.walkedRuns
        val legCount = positions.size - 1
        val legsPerBlock = maxOf(minLegsPerBlock, ceilDiv(legCount, MAX_BLOCKS))
        val blockCount = ceilDiv(legCount, legsPerBlock)
        val overviewZooms = if (blockCount > 1) MapZoomRange(max = line.overviewMaxZoom()) else null
        overview = overviewZooms?.let { zooms ->
            RouteEditStretch(zooms, points = positions.indices, runs = runs, sampled = line.overviewPoints())
        }
        val blockZooms = MapZoomRange(min = overviewZooms?.max ?: MapZoomRange.MIN)
        stretches = List(blockCount) { block ->
            val points = block * legsPerBlock..minOf((block + 1) * legsPerBlock, legCount)
            RouteEditStretch(blockZooms, points, runs = runs.mapNotNull { it.legsWithin(points) })
        }
    }

    private fun block(
        stretch: RouteEditStretch,
        kept: RouteTrimSpan?,
        picked: RouteTrimSpan?,
        previous: RouteEditBlock?
    ): RouteEditBlock {
        val keptHere = kept?.within(stretch.points)
        val pickedHere = picked?.within(stretch.points)
        if (previous != null && previous.keptHere == keptHere && previous.pickedHere == pickedHere) return previous
        val cut = kept.cutEnds(lastPoint = positions.lastIndex)
        return RouteEditBlock(
            zooms = stretch.zooms,
            keptHere = keptHere,
            pickedHere = pickedHere,
            kept = part(stretch.runs, listOfNotNull(kept), previous?.kept, stretch.sampled),
            cut = part(stretch.runs, cut, previous?.cut, stretch.sampled),
            picked = part(stretch.runs, listOfNotNull(picked), previous?.picked, stretch.sampled)
        )
    }

    private fun part(
        runs: List<IntRange>,
        spans: List<RouteTrimSpan>,
        previous: RouteEditLinePart?,
        sampled: List<Int>? = null
    ): RouteEditLinePart? {
        val clips = runs.flatMap { run -> spans.mapNotNull { it.within(run) } }
        return when {
            clips.isEmpty() -> null
            clips.toSet() == previous?.clips -> previous
            else -> RouteEditLinePart(
                clips.associateWith { clip -> previous?.lineThrough(clip) ?: positions.through(clip, sampled) }
            )
        }
    }

    companion object {
        const val MIN_LEGS_PER_BLOCK: Int = 1_024
        const val MAX_BLOCKS: Int = 8
        const val OVERVIEW_POINTS: Int = 1_024
        const val OVERVIEW_STEP_DP: Double = 2.0
    }
}

/** A stretch of the line drawn as one block, which no handle changes: through all its points, or [sampled] ones. */
private class RouteEditStretch(
    val zooms: MapZoomRange,
    val points: IntRange,
    val runs: List<IntRange>,
    val sampled: List<Int>? = null
)

private fun ceilDiv(count: Int, size: Int): Int = (count + size - 1) / size

private fun IntRange.legsWithin(points: IntRange): IntRange? =
    (maxOf(first, points.first)..minOf(last, points.last)).takeIf { it.first < it.last }

private val RouteProfile.overviewStepMeters: Double
    get() = totalDistanceMeters / RouteEditLineCache.OVERVIEW_POINTS

/** Points about [overviewStepMeters] apart along the line, however far apart it was recorded. */
private fun RouteProfile.overviewPoints(): List<Int> {
    var next = 0.0
    return distances.indices.filter { index ->
        (distances[index] >= next).also { isDrawn -> if (isDrawn) next = distances[index] + overviewStepMeters }
    }
}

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
    listOf(first) + sampled.filter { it > first && it < last } + last
}

private fun GeoCoordinate.toPosition(): Position = Position(longitude = longitude, latitude = latitude)
