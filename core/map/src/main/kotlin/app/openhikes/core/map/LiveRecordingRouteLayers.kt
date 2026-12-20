package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingTraceChunk
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.value.IconPitchAlignment
import org.maplibre.compose.expressions.value.IconRotationAlignment
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.expressions.value.SymbolPlacement
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.GeoJsonSource
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.MultiLineString
import org.maplibre.spatialk.geojson.Position

/**
 * One block of a live recording's sealed chunks, drawn from its own GeoJSON sources. A full block
 * ([chunkIds] holds [LiveSealedGeoJsonCache.chunksPerBlock] chunks) never changes again, so its
 * data, and the sources fed from it, are never sent to the map a second time.
 */
internal class LiveSealedBlock(
    val id: Long,
    val chunkIds: List<Long>,
    val pointCount: Int,
    val walkedData: GeoJsonData,
    val pausedData: GeoJsonData,
    val hasWalked: Boolean,
    val hasPaused: Boolean
)

/**
 * Turns a live recording's sealed chunks into [LiveSealedBlock]s. Ordinary appends and tail
 * rematches leave the sealed revision alone and return the same blocks. When a chunk seals, only
 * the open (last, not yet full) block is rebuilt from cached positions: every full block keeps its
 * instance, so what the map is sent on a rollover is bounded by the block size, however long the
 * walk, while the number of sources stays a small fraction of the chunk count.
 */
internal class LiveSealedGeoJsonCache(val chunksPerBlock: Int = DEFAULT_CHUNKS_PER_BLOCK) {
    init {
        require(chunksPerBlock >= 1) { "chunksPerBlock must be at least 1, got $chunksPerBlock" }
    }

    private var lastSealedRevision: Long = Long.MIN_VALUE
    private val openPositionsByChunkId = HashMap<Long, ChunkPositions>()
    private var blocks: List<LiveSealedBlock> = emptyList()

    fun update(sealedChunks: List<RecordingTraceChunk>, sealedRevision: Long): List<LiveSealedBlock> {
        if (sealedRevision == lastSealedRevision) {
            return blocks
        }
        val previous = if (extendsCachedBlocks(sealedChunks)) blocks else emptyList()
        if (previous.isEmpty()) openPositionsByChunkId.clear()
        val updated = ArrayList<LiveSealedBlock>((sealedChunks.size + chunksPerBlock - 1) / chunksPerBlock)
        var start = 0
        while (start < sealedChunks.size) {
            val end = minOf(start + chunksPerBlock, sealedChunks.size)
            val blockChunks = sealedChunks.subList(start, end)
            val existing = previous.getOrNull(updated.size)
            updated.add(
                if (existing != null && existing.chunkIds.size == blockChunks.size) {
                    existing
                } else {
                    buildBlock(blockChunks)
                }
            )
            start = end
        }
        blocks = updated
        lastSealedRevision = sealedRevision
        return updated
    }

    private fun extendsCachedBlocks(sealedChunks: List<RecordingTraceChunk>): Boolean {
        var index = 0
        for (block in blocks) {
            for (chunkId in block.chunkIds) {
                if (index >= sealedChunks.size || sealedChunks[index].id != chunkId) return false
                index++
            }
        }
        return true
    }

    private fun buildBlock(chunks: List<RecordingTraceChunk>): LiveSealedBlock {
        val walkedLines = ArrayList<List<Position>>()
        val pausedLines = ArrayList<List<Position>>()
        var pointCount = 0
        for (chunk in chunks) {
            val positions = openPositionsByChunkId.getOrPut(chunk.id) {
                ChunkPositions(
                    walked = toPositionLines(chunk.walkedSegments),
                    paused = toPositionLines(chunk.pausedSegments)
                )
            }
            walkedLines.addAll(positions.walked)
            pausedLines.addAll(positions.paused)
            pointCount += chunk.points.size
        }
        if (chunks.size == chunksPerBlock) {
            for (chunk in chunks) openPositionsByChunkId.remove(chunk.id)
        }
        return LiveSealedBlock(
            id = chunks.first().id,
            chunkIds = chunks.map { it.id },
            pointCount = pointCount,
            walkedData = toMultiLineGeoJson(walkedLines),
            pausedData = toMultiLineGeoJson(pausedLines),
            hasWalked = walkedLines.isNotEmpty(),
            hasPaused = pausedLines.isNotEmpty()
        )
    }

    private class ChunkPositions(val walked: List<List<Position>>, val paused: List<List<Position>>)

    companion object {
        const val DEFAULT_CHUNKS_PER_BLOCK: Int = 8
    }
}

internal enum class LiveRecordingLayerKind { BORDER, LINE, CHEVRONS, PAUSED }

internal data class LiveRecordingLayerSpec(val id: String, val kind: LiveRecordingLayerKind, val sourceKey: String)

internal fun liveWalkedSourceKey(blockId: Long?): String =
    if (blockId == null) "tail-walked" else "sealed-walked-$blockId"

internal fun livePausedSourceKey(blockId: Long?): String =
    if (blockId == null) "tail-paused" else "sealed-paused-$blockId"

/**
 * Every layer the live recording draws, bottom to top, the same stack a saved hike's line gets:
 * all casings, then all strokes, then the direction chevrons, then the paused stretches, each
 * drawn once per sealed block and once for the tail.
 */
internal fun liveRecordingLayerSpecs(
    hikeKey: String,
    plan: WalkedRouteRenderPlan,
    blocks: List<LiveSealedBlock>,
    tailHasWalked: Boolean,
    tailHasPaused: Boolean
): List<LiveRecordingLayerSpec> {
    val walkedSources = blocks.filter { it.hasWalked }.map { "sealed-${it.id}" to liveWalkedSourceKey(it.id) } +
        if (tailHasWalked) listOf("tail" to liveWalkedSourceKey(null)) else emptyList()
    val pausedSources = blocks.filter { it.hasPaused }.map { "sealed-${it.id}" to livePausedSourceKey(it.id) } +
        if (tailHasPaused) listOf("tail" to livePausedSourceKey(null)) else emptyList()
    val specs = ArrayList<LiveRecordingLayerSpec>()
    fun addAll(kind: LiveRecordingLayerKind, name: String, sources: List<Pair<String, String>>) {
        for ((label, sourceKey) in sources) {
            specs.add(LiveRecordingLayerSpec("route-$label-$name-$hikeKey", kind, sourceKey))
        }
    }
    if (plan.drawsLine && plan.borderColor != null && plan.borderWidthDp != null) {
        addAll(LiveRecordingLayerKind.BORDER, "border", walkedSources)
    }
    if (plan.drawsLine) addAll(LiveRecordingLayerKind.LINE, "line", walkedSources)
    if (plan.chevronSpec != null) addAll(LiveRecordingLayerKind.CHEVRONS, "chevrons", walkedSources)
    addAll(LiveRecordingLayerKind.PAUSED, "paused", pausedSources)
    return specs
}

@Composable
@MaplibreComposable
internal fun LiveRecordingRouteLayers(liveOverlayState: StateFlow<MapRouteOverlay?>, outline: MapLineOutline) {
    val liveRoute by liveOverlayState.collectAsStateWithLifecycle()
    val current = liveRoute ?: return
    val liveGeometry = current.liveGeometry
    if (liveGeometry == null) {
        RouteOverlayLayers(routes = listOf(current), outline = outline)
    } else {
        ChunkedLiveRecordingLayers(route = current, geometry = liveGeometry, outline = outline)
    }
}

@Composable
@MaplibreComposable
private fun ChunkedLiveRecordingLayers(
    route: MapRouteOverlay,
    geometry: MapLiveRouteGeometry,
    outline: MapLineOutline
) {
    key(route.hikeId.value) {
        val plan = remember(
            route.tintHex,
            route.borderHex,
            route.widthDp,
            route.linePattern,
            route.isSelected,
            outline
        ) {
            buildWalkedRouteRenderPlan(route, outline)
        }
        val sealedCache = remember(route.hikeId.value) { LiveSealedGeoJsonCache() }
        val blocks = remember(geometry.sealedRevision) {
            sealedCache.update(geometry.sealedChunks, geometry.sealedRevision)
        }
        val tail = geometry.tail
        val tailWalkedData = remember(tail) { buildMultiLineFeatureCollection(tail.walkedSegments) }
        val tailPausedData = remember(tail) { buildMultiLineFeatureCollection(tail.pausedSegments) }
        val tailHasWalked = tail.walkedSegments.any { it.size >= 2 }
        val tailHasPaused = tail.pausedSegments.any { it.size >= 2 }

        val sources = HashMap<String, GeoJsonSource>()
        for (block in blocks) {
            key(block.id) {
                rememberOptionalGeoJsonSource(block.hasWalked, block.walkedData)?.let {
                    sources[liveWalkedSourceKey(block.id)] = it
                }
                rememberOptionalGeoJsonSource(block.hasPaused, block.pausedData)?.let {
                    sources[livePausedSourceKey(block.id)] = it
                }
            }
        }
        rememberOptionalGeoJsonSource(tailHasWalked, tailWalkedData)?.let { sources[liveWalkedSourceKey(null)] = it }
        rememberOptionalGeoJsonSource(tailHasPaused, tailPausedData)?.let { sources[livePausedSourceKey(null)] = it }

        val specs = remember(route.hikeId.value, plan, blocks, tailHasWalked, tailHasPaused) {
            liveRecordingLayerSpecs(route.hikeId.value, plan, blocks, tailHasWalked, tailHasPaused)
        }
        for (spec in specs) {
            val source = sources[spec.sourceKey] ?: continue
            key(spec.id) {
                LiveRecordingLayer(spec = spec, plan = plan, source = source)
            }
        }
    }
}

@Composable
@MaplibreComposable
private fun rememberOptionalGeoJsonSource(enabled: Boolean, data: GeoJsonData): GeoJsonSource? =
    if (enabled) rememberGeoJsonSource(data = data) else null

@Composable
@MaplibreComposable
private fun LiveRecordingLayer(spec: LiveRecordingLayerSpec, plan: WalkedRouteRenderPlan, source: GeoJsonSource) {
    when (spec.kind) {
        LiveRecordingLayerKind.BORDER -> LineLayer(
            id = spec.id,
            source = source,
            color = const(requireNotNull(plan.borderColor)),
            width = const(requireNotNull(plan.borderWidthDp).dp),
            opacity = const(SELECTED_OPACITY),
            cap = const(plan.lineCap),
            join = const(LineJoin.Round),
            dasharray = plan.borderDashArray?.let { const(it) }
        )
        LiveRecordingLayerKind.LINE -> LineLayer(
            id = spec.id,
            source = source,
            color = const(plan.lineColor),
            width = const(plan.lineWidthDp.dp),
            opacity = const(SELECTED_OPACITY),
            cap = const(plan.lineCap),
            join = const(LineJoin.Round),
            dasharray = plan.lineDashArray?.let { const(it) }
        )
        LiveRecordingLayerKind.CHEVRONS -> {
            val chevron = requireNotNull(plan.chevronSpec)
            val chevronPainter = remember(chevron) { RouteChevronPainter(chevron) }
            SymbolLayer(
                id = spec.id,
                source = source,
                placement = const(SymbolPlacement.Line),
                spacing = const(chevron.spacingDp.dp),
                iconImage = image(
                    value = chevronPainter,
                    size = DpSize(chevron.iconWidthDp.dp, chevron.iconHeightDp.dp)
                ),
                iconOpacity = const(SELECTED_OPACITY),
                iconRotationAlignment = const(IconRotationAlignment.Map),
                iconPitchAlignment = const(IconPitchAlignment.Map),
                iconKeepUpright = const(false),
                iconAllowOverlap = const(true),
                iconIgnorePlacement = const(true)
            )
        }
        LiveRecordingLayerKind.PAUSED -> LineLayer(
            id = spec.id,
            source = source,
            color = const(plan.lineColor),
            width = const(plan.lineWidthDp.dp),
            opacity = const(PAUSED_SEGMENT_OPACITY),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
            dasharray = const(listOf<Number>(PAUSED_DASH_LENGTH, PAUSED_GAP_LENGTH))
        )
    }
}

internal fun toPositionLines(segments: List<List<GeoCoordinate>>): List<List<Position>> =
    segments.mapNotNull { segment ->
        if (segment.size < 2) {
            null
        } else {
            segment.map { Position(longitude = it.longitude, latitude = it.latitude) }
        }
    }

internal fun toMultiLineGeoJson(lines: List<List<Position>>): GeoJsonData {
    val geometry = MultiLineString(lines)
    return GeoJsonData.Features(FeatureCollection(listOf(Feature<MultiLineString, JsonObject?>(geometry, null))))
}
