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
import app.openhikes.core.model.OpenHikesVectorPaletteId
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
import kotlinx.coroutines.withContext
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.map.DefaultMapRuntime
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
 * anything starts. While drawing, a base map square that cannot be had fails the picture rather than
 * leaving a hole in it.
 *
 * MapLibre runs the drawing on its own threads; here only the finished picture is copied, on
 * [defaultDispatcher], into an opaque bitmap of the size asked for (RGB 565: a map has no
 * transparency, and half the memory of a full-color bitmap on a large card).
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
    override suspend fun render(request: TrailMapPictureRequest): Bitmap? {
        val sourceSpec = if (request.pixelWidth > 0 && request.pixelHeight > 0) sourceSpecFor(request.view) else null
        return sourceSpec?.let { draw(request, it) }
    }

    /** Where the map squares come from, or `null` when the map may not be drawn now. */
    private fun sourceSpecFor(view: WalkShareMapView): OpenHikesVectorSourceSpec? {
        val online = tileNetworkPolicy.allowsInteractiveRequests.value
        val active = vectorTileArchivesManager.activeSource.value
        val (basemapMaxZoom, extrasMaxZoom) = resolveOpenHikesVectorZooms(
            allowRemoteRequests = online,
            onlineMaxZoom = active?.maximumZoom,
            offlineBasemapMaxZoom = offlineTileArchives.maximumBasemapZoom.value,
            offlineExtrasMaxZoom = offlineTileArchives.maximumExtrasZoom.value
        )
        val spec = OpenHikesVectorSourceSpec(
            archiveRevision = offlineTileArchives.archiveRevision.value,
            onlineRecoveryGeneration = 0L,
            activeBasemapArchive = active?.basemapArchiveName,
            activeExtrasArchive = active?.extras?.archiveName,
            basemapMaxZoom = basemapMaxZoom,
            extrasMaxZoom = extrasMaxZoom
        )
        return spec.takeIf { online || isDownloaded(view, basemapMaxZoom) }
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
            null
        } catch (_: IllegalStateException) {
            null
        } finally {
            snapshotter.close()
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
                    sourceSpec = sourceSpec
                )
            }
        }
    }

    /** Whether every base map square the picture needs is in a downloaded map. */
    private fun isDownloaded(view: WalkShareMapView, basemapMaxZoom: Int): Boolean {
        val squares = if (offlineTileArchives.maximumBasemapZoom.value > 0) {
            view.squares(floor(view.zoom).toInt().coerceIn(0, basemapMaxZoom))
        } else {
            null
        }
        return squares != null && squares.all(offlineTileArchives::containsTile)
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
        if (readable !== source) readable.recycle()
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
}
