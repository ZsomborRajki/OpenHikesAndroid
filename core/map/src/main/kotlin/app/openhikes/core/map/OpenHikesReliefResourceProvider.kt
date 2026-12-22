package app.openhikes.core.map

import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.ReliefHeightsAnswer
import app.openhikes.core.data.ReliefSquaresSource
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.maplibre.compose.resource.MapResourceError
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.resource.MapResourceLoadRequest
import org.maplibre.compose.resource.MapResourceProvider
import org.maplibre.compose.resource.MapResourceRequest

/**
 * In-process MapLibre [MapResourceProvider] serving on-device shaded relief and contour elevation
 * figure tiles for OpenHikes Terrain and OpenHikes Terrain Dark under the `openhikes-relief://`
 * scheme.
 *
 * Works identically online and in `ForceOffline` mode by delegating directly to
 * [ReliefSquaresSource] and respecting [TileNetworkPolicy]. Provisional partial tiles on the border
 * of downloaded countries are marked `mustRevalidate = true` with an expired timestamp so they
 * render without pinning incomplete terrain into MapLibre's ambient cache.
 *
 * MapLibre asks once for a tile in view and cannot be told to replace a raster tile it was answered,
 * so with a connection a tile missing any of its squares is first kept waiting and asked for again
 * ([LiveMapTileRetries]). One whose server fails it a second time is drawn with what there is: on a
 * poor signal, part of the relief is worth more than none. While its server asks to be left alone,
 * it goes on waiting, since what is drawn then would keep its gap after the pause.
 *
 * A picture of the map ([ParsedReliefRequest.isPicture]) is drawn once: it hears at once that a tile
 * failed, so its map is not held open for the minutes those retries take, and what it lacks is not
 * noted as missing from the live map.
 */
@Singleton
internal class OpenHikesReliefResourceProvider @Inject constructor(
    private val reliefSquaresSource: ReliefSquaresSource,
    private val renderer: OpenHikesReliefTileRenderer,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val missingTiles: MissingReliefTiles,
    private val retries: LiveMapTileRetries,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : MapResourceProvider {
    override fun accepts(request: MapResourceRequest): Boolean = acceptsUrl(request.url)

    override suspend fun load(request: MapResourceLoadRequest): MapResourceLoad = loadUrl(request.url)

    internal fun acceptsUrl(url: String): Boolean = url.startsWith(SCHEME_PREFIX, ignoreCase = true)

    internal suspend fun loadUrl(url: String): MapResourceLoad {
        val parsed = parseUrl(url) ?: return MapResourceLoad.NoContent()
        return try {
            if (parsed.isPicture) {
                loadOnce(parsed, hasFailed = false)
            } else {
                retries.untilReadable { hasFailed -> loadOnce(parsed, hasFailed) }
            }
        } catch (unavailable: TileUnavailableException) {
            MapResourceLoad.Failed(reason = MapResourceError.Connection, message = unavailable.message)
        }
    }

    private suspend fun loadOnce(parsed: ParsedReliefRequest, hasFailed: Boolean): MapResourceLoad {
        val missing = if (parsed.isPicture) MissingMapTiles() else missingTiles.live
        val asked = missing.asked()
        val allowNetwork = tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed
        return when (val answer = reliefSquaresSource.heights(parsed.tile, allowNetwork = allowNetwork)) {
            ReliefHeightsAnswer.Unshaded -> MapResourceLoad.NoContent()
            is ReliefHeightsAnswer.Heights -> renderResponse(parsed, answer.heights, isProvisional = false)
            is ReliefHeightsAnswer.Unavailable -> {
                missing.note(asked)
                val pausedForMillis = answer.pausedForMillis
                val partial = answer.partial?.takeIf { !allowNetwork || (hasFailed && pausedForMillis == null) }
                    ?: throw TileUnavailableException(
                        message = "Elevation squares unavailable for ${parsed.tile}",
                        isOffline = !allowNetwork,
                        pausedForMillis = pausedForMillis
                    )
                renderResponse(parsed, partial, isProvisional = true)
            }
        }
    }

    private suspend fun renderResponse(
        parsed: ParsedReliefRequest,
        heights: app.openhikes.core.model.ReliefHeights,
        isProvisional: Boolean
    ): MapResourceLoad {
        val pngBytes = withContext(defaultDispatcher) {
            when (parsed) {
                is ParsedReliefRequest.Shading -> renderer.renderShadingPng(heights, parsed.style)
                is ParsedReliefRequest.ContourLabels -> renderer.renderContourLabelsPng(
                    tile = parsed.tile,
                    heights = heights,
                    style = parsed.style,
                    unit = parsed.unit
                )
            }
        }
        return if (pngBytes == null) {
            MapResourceLoad.NoContent()
        } else if (isProvisional) {
            MapResourceLoad.Bytes(
                bytes = pngBytes,
                mustRevalidate = true,
                expires = EXPIRED_INSTANT
            )
        } else {
            MapResourceLoad.Bytes(bytes = pngBytes)
        }
    }

    internal sealed interface ParsedReliefRequest {
        val tile: TileAddress
        val style: MapReliefStyle

        /** Whether a picture of the map asks, not the live map. */
        val isPicture: Boolean

        data class Shading(
            override val tile: TileAddress,
            override val style: MapReliefStyle,
            override val isPicture: Boolean = false
        ) : ParsedReliefRequest

        data class ContourLabels(
            override val tile: TileAddress,
            override val style: MapReliefStyle,
            val unit: ReliefContours.Unit,
            override val isPicture: Boolean = false
        ) : ParsedReliefRequest
    }

    companion object {
        const val SCHEME = "openhikes-relief"
        private const val SCHEME_PREFIX = "$SCHEME://"
        private const val SHADE_HOST = "shade"
        private const val LABELS_HOST = "labels"
        private const val LIGHT_SLUG = "light"
        private const val DARK_SLUG = "dark"
        private const val METERS_SLUG = "m"
        private const val FEET_SLUG = "ft"
        private const val PNG_SUFFIX = ".png"
        private const val SHADE_PART_COUNT = 6
        private const val LABELS_PART_COUNT = 7
        private const val IDX_KIND = 0
        private const val IDX_STYLE = 1
        private const val IDX_SHADE_REVISION = 2
        private const val IDX_SHADE_Z = 3
        private const val IDX_SHADE_X = 4
        private const val IDX_SHADE_Y = 5
        private const val IDX_LABELS_UNIT = 2
        private const val IDX_LABELS_REVISION = 3
        private const val IDX_LABELS_Z = 4
        private const val IDX_LABELS_X = 5
        private const val IDX_LABELS_Y = 6
        private val EXPIRED_INSTANT: Instant = Instant.fromEpochMilliseconds(0L)

        fun shadingUrlTemplate(style: MapReliefStyle, revision: String): String {
            val slug = styleSlug(style)
            return "$SCHEME_PREFIX$SHADE_HOST/$slug/$revision/{z}/{x}/{y}$PNG_SUFFIX"
        }

        fun contourLabelsUrlTemplate(style: MapReliefStyle, distanceUnit: DistanceUnit, revision: String): String {
            val slug = styleSlug(style)
            val unitSlug = if (distanceUnit == DistanceUnit.IMPERIAL) FEET_SLUG else METERS_SLUG
            // Keep the old 512 dp checkerboard out of the new figures' ambient cache entries.
            return "$SCHEME_PREFIX$LABELS_HOST/$slug/$unitSlug/v2-$revision/{z}/{x}/{y}$PNG_SUFFIX"
        }

        internal fun parseUrl(url: String): ParsedReliefRequest? {
            val parts = if (url.startsWith(SCHEME_PREFIX, ignoreCase = true)) {
                url.substring(SCHEME_PREFIX.length).split('/')
            } else {
                emptyList()
            }
            val kind = parts.getOrNull(IDX_KIND)
            val style = parseStyle(parts.getOrNull(IDX_STYLE))
            return when {
                style == null -> null
                kind == SHADE_HOST && parts.size == SHADE_PART_COUNT ->
                    parseTile(parts[IDX_SHADE_Z], parts[IDX_SHADE_X], parts[IDX_SHADE_Y])
                        ?.let { ParsedReliefRequest.Shading(it, style, isPicture(parts[IDX_SHADE_REVISION])) }
                kind == LABELS_HOST && parts.size == LABELS_PART_COUNT -> {
                    val unit = parseUnit(parts[IDX_LABELS_UNIT])
                    val tile = parseTile(parts[IDX_LABELS_Z], parts[IDX_LABELS_X], parts[IDX_LABELS_Y])
                    if (unit != null && tile != null) {
                        ParsedReliefRequest.ContourLabels(tile, style, unit, isPicture(parts[IDX_LABELS_REVISION]))
                    } else {
                        null
                    }
                }
                else -> null
            }
        }

        private fun isPicture(revision: String): Boolean = OpenHikesVectorSourceSpec.PICTURE_RELIEF_MARK in revision

        private fun styleSlug(style: MapReliefStyle): String = when (style) {
            MapReliefStyle.LIGHT -> LIGHT_SLUG
            MapReliefStyle.DARK -> DARK_SLUG
        }

        private fun parseStyle(slug: String?): MapReliefStyle? = when (slug) {
            LIGHT_SLUG -> MapReliefStyle.LIGHT
            DARK_SLUG -> MapReliefStyle.DARK
            else -> null
        }

        private fun parseUnit(slug: String?): ReliefContours.Unit? = when (slug) {
            METERS_SLUG -> ReliefContours.Unit.METERS
            FEET_SLUG -> ReliefContours.Unit.FEET
            else -> null
        }

        private fun parseTile(zPart: String, xPart: String, yPart: String): TileAddress? {
            if (!yPart.endsWith(PNG_SUFFIX)) return null
            val z = zPart.toIntOrNull()
            val x = xPart.toIntOrNull()
            val y = yPart.removeSuffix(PNG_SUFFIX).toIntOrNull()
            val tile = if (z != null && x != null && y != null) TileAddress(z = z, x = x, y = y) else null
            return tile?.takeIf { it.isValid }
        }
    }
}
