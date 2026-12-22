package app.openhikes.core.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileSource
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WalkShareMapView
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.network.VectorTileArchivesManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.map.MapCleanupException
import org.maplibre.compose.map.MapSnapshotException
import org.maplibre.compose.map.MapSnapshotter
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider
import org.maplibre.spatialk.geojson.Position

/**
 * [TrailMapPictureRenderer] drawing the OpenHikes map with MapLibre's snapshotter: the same layers,
 * map squares, downloaded maps and names as the visible map, rendered off screen and flat.
 *
 * The map is only drawn when all of it can be had. With no connection allowed (offline, or Data
 * Saver on a metered network) every square the picture needs must be in a downloaded map before
 * anything starts ([trailMapPictureSourceSpec]). While drawing, any map square that cannot be had
 * fails the picture rather than leaving a hole in it.
 *
 * MapLibre runs the drawing on its own threads; here only the finished picture is copied, on
 * [defaultDispatcher], into an opaque bitmap of the size asked for (RGB 565: a map has no
 * transparency, and half the memory of a full-color bitmap on a large card). One drawing runs at a
 * time, and each snapshotter is closed and waited for before the next starts, also when its caller
 * was cancelled (leaving the editor, another shape), so its native map and textures are let go. A
 * device with no off-screen renderer fails the capture, and the card keeps the line alone.
 */
@Singleton
@Suppress("LongParameterList")
internal class MapLibreTrailMapPictureRenderer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val basemapTileProvider: OpenHikesBasemapTileProvider,
    private val extrasTileProvider: OpenHikesExtrasTileProvider,
    private val contourTileProviderFactory: OpenHikesReliefContourTileProviderFactory,
    private val waterTileProviderFactory: OpenHikesWaterTileProviderFactory,
    private val labelTileProviderFactory: OpenHikesLabelTileProviderFactory,
    private val pathTileProviderFactory: OpenHikesPathTileProviderFactory,
    private val offlineTileArchives: OfflineTileArchiveSource,
    private val vectorTileArchivesManager: VectorTileArchivesManager,
    private val mapRuntimeConfigurator: MapRuntimeConfigurator,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : TrailMapPictureRenderer {
    /** The OpenHikes map's credits: [draw] draws its base layers, with no relief and no hiking routes. */
    override val attribution: MapAttribution = MapAttribution.forStyle(MapStyleId.OPENHIKES, showsHikingRoutes = false)

    /** One snapshotter at a time: a new one waits until the last has let its native map go. */
    private val drawing = Mutex()

    override suspend fun render(request: TrailMapPictureRequest): Bitmap? {
        val sourceSpec = if (request.pixelWidth > 0 && request.pixelHeight > 0) {
            trailMapPictureSourceSpec(
                view = request.view,
                allowsNetwork = tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed,
                active = vectorTileArchivesManager.activeSource.value,
                offline = offlineTileArchives
            )
        } else {
            null
        }
        return sourceSpec?.let { spec -> drawing.withLock { draw(request, spec) } }
    }

    private suspend fun draw(request: TrailMapPictureRequest, sourceSpec: OpenHikesVectorSourceSpec): Bitmap? {
        mapRuntimeConfigurator.ensureConfigured()
        val failed = AtomicBoolean(false)
        val snapshotter = createSnapshotter(request.look, sourceSpec, failed)
        return try {
            val view = request.view
            val center = view.center
            val image = snapshotter.capture(DpSize(view.card.width.toFloat().dp, view.card.height.toFloat().dp)) {
                cameraPosition = CameraPosition(
                    center = Position(longitude = center.longitude, latitude = center.latitude),
                    zoom = view.zoom
                )
                density = Density((request.pixelWidth / view.card.width).toFloat())
            }
            if (failed.get()) {
                null
            } else {
                withContext(defaultDispatcher) { opaqueCopy(image.asAndroidBitmap(), request) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: MapSnapshotException) {
            // No offscreen renderer on this device, or a map square or resource that failed.
            null
        } catch (_: IllegalArgumentException) {
            // A request this device's renderer cannot draw, such as a picture past its texture size.
            null
        } catch (_: IllegalStateException) {
            null
        } finally {
            release(snapshotter)
        }
    }

    /**
     * Closes [snapshotter] and waits, even for a caller that was cancelled, until its native map is
     * gone, so rapid shape changes never hold several off-screen maps at once.
     */
    private suspend fun release(snapshotter: MapSnapshotter) {
        snapshotter.close()
        withContext(NonCancellable) {
            withTimeoutOrNull(RELEASE_LIMIT_MILLIS) {
                try {
                    snapshotter.awaitClosed()
                } catch (_: MapCleanupException) {
                    // Nothing more to release.
                }
            }
        }
    }

    /**
     * The visible map's base layers, without relief or hiking routes, with the locals a map on screen
     * would get from its window.
     */
    private fun createSnapshotter(
        look: WalkShareMapLook,
        sourceSpec: OpenHikesVectorSourceSpec,
        failed: AtomicBoolean
    ): MapSnapshotter {
        val palette = when (look) {
            WalkShareMapLook.LIGHT -> OpenHikesVectorPaletteId.CARTO_LIGHT
            WalkShareMapLook.DARK -> OpenHikesVectorPaletteId.DARK
        }
        val basemap = FailureWatchingTileProvider(basemapTileProvider, failed)
        return DefaultMapRuntime.instance.createSnapshotter(OpenHikesGlyphs.baseStyle) {
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides context.resources.configuration,
                LocalResources provides context.resources
            ) {
                OpenHikesVectorBaseLayers(
                    paletteId = palette,
                    reliefStyle = null,
                    distanceUnit = DistanceUnit.METRIC,
                    basemapProvider = basemap,
                    extrasProvider = extrasTileProvider,
                    contourTileProviderFactory = contourTileProviderFactory,
                    waterTileProviderFactory = waterTileProviderFactory,
                    labelTileProviderFactory = labelTileProviderFactory,
                    pathTileProviderFactory = pathTileProviderFactory,
                    sourceSpec = sourceSpec,
                    retries = null
                )
            }
        }
    }

    private fun opaqueCopy(source: Bitmap, request: TrailMapPictureRequest): Bitmap {
        val readable = if (source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            source
        }
        val copy = createBitmap(request.pixelWidth, request.pixelHeight, Bitmap.Config.RGB_565)
        Canvas(copy).drawBitmap(
            readable,
            null,
            Rect(0, 0, request.pixelWidth, request.pixelHeight),
            Paint(Paint.FILTER_BITMAP_FLAG)
        )
        // The snapshot is this renderer's alone: its memory goes now, not at the next collection.
        if (readable !== source) readable.recycle()
        source.recycle()
        return copy
    }

    /** Notes a map square that could not be had, so a picture with a hole in it is not kept. */
    private class FailureWatchingTileProvider(
        private val delegate: VectorTileProvider,
        private val failed: AtomicBoolean
    ) : VectorTileProvider {
        override suspend fun loadTile(tile: TileCoordinate): ByteArray = try {
            delegate.loadTile(tile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unavailable: TileUnavailableException) {
            failed.set(true)
            throw unavailable
        }
    }

    private companion object {
        /** How long a cancelled or finished drawing waits for MapLibre to let its native map go. */
        const val RELEASE_LIMIT_MILLIS = 5_000L
    }
}

/**
 * Where a share card's map squares come from, or `null` when the map may not be drawn now.
 *
 * With [allowsNetwork] false (no connection, or Data Saver on a metered network) every base map
 * square the picture needs must be in a downloaded map, read at the zoom MapLibre draws it at, so
 * nothing is asked of the network the hiker has not allowed. A trail too long for its squares to be
 * listed ([WalkShareMapView.MAXIMUM_SQUARES]) is then not drawn.
 */
internal fun trailMapPictureSourceSpec(
    view: WalkShareMapView,
    allowsNetwork: Boolean,
    active: VectorTileSource?,
    offline: OfflineTileArchiveSource
): OpenHikesVectorSourceSpec? {
    val (basemapMaxZoom, extrasMaxZoom) = resolveOpenHikesVectorZooms(
        allowRemoteRequests = allowsNetwork,
        onlineMaxZoom = active?.maximumZoom,
        offlineBasemapMaxZoom = offline.maximumBasemapZoom.value,
        offlineExtrasMaxZoom = offline.maximumExtrasZoom.value
    )
    val spec = OpenHikesVectorSourceSpec(
        archiveRevision = offline.archiveRevision.value,
        onlineRecoveryGeneration = 0L,
        activeBasemapArchive = active?.basemapArchiveName,
        activeExtrasArchive = active?.extras?.archiveName,
        basemapMaxZoom = basemapMaxZoom,
        extrasMaxZoom = extrasMaxZoom
    )
    val isDownloaded = !allowsNetwork &&
        offline.maximumBasemapZoom.value > 0 &&
        view.squares(floor(view.zoom).toInt().coerceIn(0, basemapMaxZoom))?.all(offline::containsTile) == true
    return spec.takeIf { allowsNetwork || isDownloaded }
}
