package app.openhikes.core.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeMapRoute
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.LibraryLine
import app.openhikes.core.model.RecordingTraceChunk
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteShadeStretch
import app.openhikes.core.model.toTrailRuns

/**
 * Immutable completed-and-tail geometry split for a live recording overlay so map layers can
 * keep sealed chunks untouched while redrawing only the active tail on each fix.
 */
@Immutable
data class MapLiveRouteGeometry(
    val sealedChunks: List<RecordingTraceChunk>,
    val tail: RecordingTraceChunk,
    val sealedRevision: Long,
    val revision: Long
)

/**
 * Rendered polyline state for a single hike route on [TrailMapHost].
 *
 * [isStandIn] is true for a thinned line drawn in place of the hike's full route until that has been
 * read. It is drawn like any other, but a point of the full route may lie beside it.
 */
@Immutable
class MapRouteOverlay(
    val hikeId: HikeId,
    walkedSegments: List<List<GeoCoordinate>>,
    pausedSegments: List<List<GeoCoordinate>>,
    val tintHex: String,
    val borderHex: String,
    val widthDp: Float,
    val linePattern: RouteLinePattern,
    val isSelected: Boolean,
    val shadedStretches: List<RouteShadeStretch> = emptyList(),
    val liveGeometry: MapLiveRouteGeometry? = null,
    val isStandIn: Boolean = false
) {
    private val explicitWalkedSegments: List<List<GeoCoordinate>>? =
        if (liveGeometry == null) walkedSegments else null
    private val explicitPausedSegments: List<List<GeoCoordinate>>? =
        if (liveGeometry == null) pausedSegments else null

    val walkedSegments: List<List<GeoCoordinate>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        explicitWalkedSegments ?: collectChunkSegments(requireNotNull(liveGeometry)) { it.walkedSegments }
    }

    val pausedSegments: List<List<GeoCoordinate>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        explicitPausedSegments ?: collectChunkSegments(requireNotNull(liveGeometry)) { it.pausedSegments }
    }

    @Suppress("LongParameterList")
    fun copy(
        hikeId: HikeId = this.hikeId,
        walkedSegments: List<List<GeoCoordinate>> = this.explicitWalkedSegments.orEmpty(),
        pausedSegments: List<List<GeoCoordinate>> = this.explicitPausedSegments.orEmpty(),
        tintHex: String = this.tintHex,
        borderHex: String = this.borderHex,
        widthDp: Float = this.widthDp,
        linePattern: RouteLinePattern = this.linePattern,
        isSelected: Boolean = this.isSelected,
        shadedStretches: List<RouteShadeStretch> = this.shadedStretches,
        liveGeometry: MapLiveRouteGeometry? = this.liveGeometry,
        isStandIn: Boolean = this.isStandIn
    ): MapRouteOverlay = MapRouteOverlay(
        hikeId = hikeId,
        walkedSegments = walkedSegments,
        pausedSegments = pausedSegments,
        tintHex = tintHex,
        borderHex = borderHex,
        widthDp = widthDp,
        linePattern = linePattern,
        isSelected = isSelected,
        shadedStretches = shadedStretches,
        liveGeometry = liveGeometry,
        isStandIn = isStandIn
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MapRouteOverlay) return false
        return matchesStyle(other) && matchesGeometry(other)
    }

    private fun matchesStyle(other: MapRouteOverlay): Boolean = hikeId == other.hikeId &&
        tintHex == other.tintHex &&
        borderHex == other.borderHex &&
        widthDp == other.widthDp &&
        linePattern == other.linePattern &&
        isSelected == other.isSelected &&
        isStandIn == other.isStandIn &&
        shadedStretches == other.shadedStretches

    private fun matchesGeometry(other: MapRouteOverlay): Boolean {
        val thisLive = liveGeometry
        val otherLive = other.liveGeometry
        return when {
            thisLive == null && otherLive == null ->
                walkedSegments == other.walkedSegments && pausedSegments == other.pausedSegments
            thisLive == null || otherLive == null -> false
            else -> thisLive.revision == otherLive.revision && thisLive.sealedRevision == otherLive.sealedRevision
        }
    }

    override fun hashCode(): Int {
        var result = hikeId.hashCode()
        result = 31 * result + tintHex.hashCode()
        result = 31 * result + borderHex.hashCode()
        result = 31 * result + widthDp.hashCode()
        result = 31 * result + linePattern.hashCode()
        result = 31 * result + isSelected.hashCode()
        result = 31 * result + isStandIn.hashCode()
        result = 31 * result + shadedStretches.hashCode()
        val live = liveGeometry
        if (live != null) {
            result = 31 * result + live.revision.hashCode()
            result = 31 * result + live.sealedRevision.hashCode()
        } else {
            result = 31 * result + walkedSegments.hashCode()
            result = 31 * result + pausedSegments.hashCode()
        }
        return result
    }

    companion object {
        /**
         * The live recording's overlay. A trace from [app.openhikes.core.model.RecordingTraceBuilder]
         * keeps its chunks, so the map redraws only what changed and equality stays constant-time
         * by revision; a trace built from a flat point list is drawn and compared by its points.
         */
        fun fromLiveTrace(snapshot: RecordingTraceSnapshot): MapRouteOverlay {
            val id = requireNotNull(snapshot.hikeId) { "Live recording trace requires a hikeId" }
            val liveGeometry = if (snapshot.isRevisioned) {
                MapLiveRouteGeometry(
                    sealedChunks = snapshot.sealedChunks,
                    tail = snapshot.tail,
                    sealedRevision = snapshot.sealedRevision,
                    revision = snapshot.revision
                )
            } else {
                null
            }
            val flatChunk = if (liveGeometry == null) snapshot.tail else null
            return MapRouteOverlay(
                hikeId = id,
                walkedSegments = flatChunk?.walkedSegments.orEmpty(),
                pausedSegments = flatChunk?.pausedSegments.orEmpty(),
                tintHex = snapshot.tintHex,
                borderHex = RouteBorder.NONE_HEX,
                widthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP.toFloat(),
                linePattern = RouteLinePattern.Default,
                isSelected = true,
                liveGeometry = liveGeometry
            )
        }

        private fun collectChunkSegments(
            geometry: MapLiveRouteGeometry,
            selector: (RecordingTraceChunk) -> List<List<GeoCoordinate>>
        ): List<List<GeoCoordinate>> {
            val segments = ArrayList<List<GeoCoordinate>>()
            for (chunk in geometry.sealedChunks) {
                segments.addAll(selector(chunk))
            }
            segments.addAll(selector(geometry.tail))
            return segments
        }
    }
}

/**
 * Live chart scrub or follow highlight dot drawn over the active route on the map.
 */
@Immutable
data class MapRouteHighlight(val hikeId: HikeId, val coordinate: GeoCoordinate, val tintHex: String)

/**
 * Converts a domain [HikeMapRoute] into a [MapRouteOverlay] respecting pause boundaries.
 */
fun HikeMapRoute.toMapRouteOverlay(
    isSelected: Boolean,
    shadedStretches: List<RouteShadeStretch> = emptyList()
): MapRouteOverlay {
    val runs = route.toTrailRuns()
    val walked = runs.walkedRuns.map { range ->
        route.subList(range.first, range.last + 1).map { it.coordinate }
    }
    val paused = runs.pausedStretches.map { range ->
        route.subList(range.first, range.last + 1).map { it.coordinate }
    }
    return MapRouteOverlay(
        hikeId = hikeId,
        walkedSegments = walked,
        pausedSegments = paused,
        tintHex = tintHex,
        borderHex = routeBorderHex,
        widthDp = routeWidthDp.toFloat(),
        linePattern = linePattern,
        isSelected = isSelected,
        shadedStretches = shadedStretches
    )
}

/**
 * This hike's thinned line in the look of the selected route, for as long as its full route is
 * still being read. A pause is a gap here; the line across it comes with the full route.
 */
fun LibraryLine.toSelectedRouteOverlay(): MapRouteOverlay = MapRouteOverlay(
    hikeId = hikeId,
    walkedSegments = runs,
    pausedSegments = emptyList(),
    tintHex = tintHex,
    borderHex = routeBorderHex,
    widthDp = routeWidthDp.toFloat(),
    linePattern = linePattern,
    isSelected = true,
    isStandIn = true
)

/**
 * Thinned background polyline state for an unselected hike in the user's library, drawn faded
 * underneath the selected route on [TrailMapHost].
 */
@Immutable
data class MapLibraryLineOverlay(
    val hikeId: HikeId,
    val tintHex: String,
    val runs: List<List<GeoCoordinate>>,
    val bounds: GeoBoundingBox? = null
)

fun LibraryLine.toMapLibraryLineOverlay(): MapLibraryLineOverlay = MapLibraryLineOverlay(
    hikeId = hikeId,
    tintHex = tintHex,
    runs = runs,
    bounds = bounds
)
