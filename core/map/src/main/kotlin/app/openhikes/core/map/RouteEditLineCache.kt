package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTrimSpan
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

/** One block of the edited line: what of it is kept, cut off, and picked, or `null` for none. */
internal class RouteEditBlock(val kept: RouteEditLinePart?, val cut: RouteEditLinePart?, val picked: RouteEditLinePart?)

/** The edited line as the map is sent it. The pauses kept are few and share one source. */
internal class RouteEditGeometry(val blocks: List<RouteEditBlock>, val keptPauses: RouteEditLinePart?)

/**
 * Turns the line of a [MapRouteEditOverlay] into the [RouteEditGeometry] the map is sent. The map takes
 * a source's data whole, so the line is split, once, into blocks of at most [legsPerBlock] legs that are
 * drawn from sources of their own, as a live recording is ([LiveSealedGeoJsonCache]). A moved handle then
 * makes anew only the runs it stands in or crossed, within their blocks: everything else keeps its
 * instance and is not sent again, however long the recording. No line bridges a pause.
 *
 * Not a line gradient, which would move the cut by one number: MapLibre draws no dashes with one, so
 * neither a dashed hike nor the picked stretch could use it, and stretches 256 colors over the whole
 * line, 78 m each on a 20 km recording. Nor gray laid over the whole line, as iOS does it: that hides
 * the way out wherever a cut way back runs along it.
 */
internal class RouteEditLineCache(private val legsPerBlock: Int = DEFAULT_LEGS_PER_BLOCK) {
    init {
        require(legsPerBlock >= 1) { "legsPerBlock must be at least 1, got $legsPerBlock" }
    }

    private var line: RouteProfile? = null
    private var walkedRunsByBlock: List<List<IntRange>> = emptyList()
    private var geometry = RouteEditGeometry(blocks = emptyList(), keptPauses = null)

    fun update(line: RouteProfile, kept: RouteTrimSpan, picked: RouteTrimSpan?): RouteEditGeometry {
        if (line !== this.line) {
            this.line = line
            walkedRunsByBlock = splitIntoBlocks(line)
            geometry = RouteEditGeometry(blocks = emptyList(), keptPauses = null)
        }
        val previous = geometry
        val keptSpans = listOf(kept)
        val cutSpans = kept.cutEnds(lastPoint = line.coordinates.lastIndex)
        val pickedSpans = listOfNotNull(picked)
        return RouteEditGeometry(
            blocks = walkedRunsByBlock.mapIndexed { index, runs ->
                val block = previous.blocks.getOrNull(index)
                RouteEditBlock(
                    kept = part(line, runs, keptSpans, block?.kept),
                    cut = part(line, runs, cutSpans, block?.cut),
                    picked = part(line, runs, pickedSpans, block?.picked)
                )
            },
            keptPauses = part(line, line.trailRuns.pausedStretches, keptSpans, previous.keptPauses)
        ).also { geometry = it }
    }

    private fun splitIntoBlocks(line: RouteProfile): List<List<IntRange>> {
        val legCount = line.coordinates.size - 1
        val blocks = List((legCount + legsPerBlock - 1) / legsPerBlock) { ArrayList<IntRange>() }
        for (run in line.trailRuns.walkedRuns) {
            var from = run.first
            while (from < run.last) {
                val block = from / legsPerBlock
                val to = minOf(run.last, (block + 1) * legsPerBlock)
                blocks[block].add(from..to)
                from = to
            }
        }
        return blocks
    }

    private fun part(
        line: RouteProfile,
        runs: List<IntRange>,
        spans: List<RouteTrimSpan>,
        previous: RouteEditLinePart?
    ): RouteEditLinePart? {
        val clips = runs.flatMap { run -> spans.mapNotNull { it.within(run) } }
        return when {
            clips.isEmpty() -> null
            clips.toSet() == previous?.clips -> previous
            else -> RouteEditLinePart(
                clips.associateWith { clip -> previous?.lineThrough(clip) ?: line.positionsThrough(clip) }
            )
        }
    }

    companion object {
        const val DEFAULT_LEGS_PER_BLOCK: Int = 1_024
    }
}

/** What a cut takes off a line that ends at [lastPoint]: all of it before this span, and all after. */
private fun RouteTrimSpan.cutEnds(lastPoint: Int): List<RouteTrimSpan> = listOf(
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

private fun RouteProfile.positionsThrough(clip: RouteTrimSpan): List<Position> =
    ArrayList<Position>(clip.pointCount).apply {
        clip.startSpot?.let { add(it.toPosition()) }
        for (index in clip.firstIndex..clip.lastIndex) add(coordinates[index].toPosition())
        clip.endSpot?.let { add(it.toPosition()) }
    }

private fun GeoCoordinate.toPosition(): Position = Position(longitude = longitude, latitude = latitude)
