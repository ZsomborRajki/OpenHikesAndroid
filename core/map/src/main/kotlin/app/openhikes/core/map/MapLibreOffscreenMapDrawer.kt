package app.openhikes.core.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.model.DistanceUnit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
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
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position

/**
 * [OffscreenMapDrawer] drawing with MapLibre's snapshotter: the same layers, map squares, downloaded
 * maps and names as the visible map, rendered off screen and flat.
 *
 * MapLibre runs the drawing on its own threads; here only the finished picture is copied, on
 * [defaultDispatcher], into an opaque bitmap of the size asked for (RGB 565: a map has no
 * transparency, and half the memory of a full-color bitmap on a large card). One drawing runs at a
 * time, and each snapshotter is closed and waited for before the next starts, also when its caller
 * was cancelled (leaving the editor, another shape), so its native map and textures are let go. A
 * drawing still waiting for a tile after [DRAWING_LIMIT_MILLIS] is given up, so it never keeps the
 * others from starting. A device with no off-screen renderer fails the capture.
 *
 * MapLibre lets a map go only once what it waits for has answered or failed. The OpenHikes maps' own
 * tiles always do, soon. Another provider's requests have no time limit ([MapHttpFetcher]), so on a
 * dead connection its map can outlive the drawing: until it is gone, no other provider's map is
 * drawn, and there is never more than one such map left behind.
 */
@Singleton
@Suppress("LongParameterList")
internal class MapLibreOffscreenMapDrawer @Inject constructor(
    @ApplicationContext private val context: Context,
    basemapTileProvider: OpenHikesBasemapTileProvider,
    extrasTileProvider: OpenHikesExtrasTileProvider,
    contourTileProviderFactory: OpenHikesReliefContourTileProviderFactory,
    private val waterTileProviderFactory: OpenHikesWaterTileProviderFactory,
    private val labelTileProviderFactory: OpenHikesLabelTileProviderFactory,
    private val pathTileProviderFactory: OpenHikesPathTileProviderFactory,
    private val mapRuntimeConfigurator: MapRuntimeConfigurator,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : OffscreenMapDrawer {
    /** One snapshotter at a time: a new one waits until the last has let its native map go. */
    private val drawing = Mutex()

    /** The last other provider's map MapLibre had not let go of in time. Guarded by [drawing]. */
    private var leftBehind: MapSnapshotter? = null

    private val pictureBasemap = basemapTileProvider.forPictures()
    private val pictureExtras = extrasTileProvider.forPictures()
    private val pictureContours = contourTileProviderFactory.forPictures()

    override suspend fun draw(request: OffscreenMapRequest): Bitmap? = drawing.withLock {
        if (request.ground is OffscreenMapGround.RemoteStyle && isOneLeftBehind()) null else drawNow(request)
    }

    private suspend fun isOneLeftBehind(): Boolean {
        if (leftBehind?.isGoneWithin(ALREADY_GONE_MILLIS) == true) leftBehind = null
        return leftBehind != null
    }

    private suspend fun drawNow(request: OffscreenMapRequest): Bitmap? {
        mapRuntimeConfigurator.ensureConfigured()
        val failed = AtomicBoolean(false)
        val snapshotter = createSnapshotter(request.ground, failed)
        return try {
            val image = withTimeoutOrNull(DRAWING_LIMIT_MILLIS) { snapshotter.capture(request) }
            if (image == null || failed.get()) {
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
            val isGone = release(snapshotter)
            if (!isGone && request.ground is OffscreenMapGround.RemoteStyle) leftBehind = snapshotter
        }
    }

    private suspend fun MapSnapshotter.capture(request: OffscreenMapRequest): ImageBitmap =
        capture(DpSize(request.width.toFloat().dp, request.height.toFloat().dp)) {
            cameraPosition = CameraPosition(
                center = Position(longitude = request.center.longitude, latitude = request.center.latitude),
                zoom = request.zoom
            )
            density = Density((request.pixelWidth / request.width).toFloat())
        }

    /**
     * Closes [snapshotter] and waits, even for a caller that was cancelled, until its native map is
     * gone, so rapid shape changes never hold several off-screen maps at once. Returns whether it
     * went in time.
     */
    private suspend fun release(snapshotter: MapSnapshotter): Boolean {
        snapshotter.close()
        return withContext(NonCancellable) { snapshotter.isGoneWithin(RELEASE_LIMIT_MILLIS) }
    }

    private suspend fun MapSnapshotter.isGoneWithin(limitMillis: Long): Boolean = withTimeoutOrNull(limitMillis) {
        try {
            awaitClosed()
        } catch (_: MapCleanupException) {
            // Nothing more to release.
        }
        true
    } ?: false

    private fun createSnapshotter(ground: OffscreenMapGround, failed: AtomicBoolean): MapSnapshotter = when (ground) {
        is OffscreenMapGround.OpenHikes -> createOpenHikesSnapshotter(ground, failed)
        is OffscreenMapGround.RemoteStyle ->
            DefaultMapRuntime.instance.createSnapshotter(BaseStyle.Uri(ground.url)) {}
    }

    /**
     * The visible map's base layers, without hiking routes, with the locals a map on screen would get
     * from its window.
     */
    private fun createOpenHikesSnapshotter(
        ground: OffscreenMapGround.OpenHikes,
        failed: AtomicBoolean
    ): MapSnapshotter {
        val basemap = FailureWatchingTileProvider(pictureBasemap, failed)
        return DefaultMapRuntime.instance.createSnapshotter(OpenHikesGlyphs.baseStyle) {
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides context.resources.configuration,
                LocalResources provides context.resources
            ) {
                OpenHikesVectorBaseLayers(
                    paletteId = ground.paletteId,
                    reliefStyle = ground.reliefStyle,
                    distanceUnit = DistanceUnit.METRIC,
                    basemapProvider = basemap,
                    extrasProvider = pictureExtras,
                    contourTileProviderFactory = pictureContours,
                    waterTileProviderFactory = waterTileProviderFactory,
                    labelTileProviderFactory = labelTileProviderFactory,
                    pathTileProviderFactory = pathTileProviderFactory,
                    sourceSpec = ground.sourceSpec.copy(isPicture = true),
                    retries = null
                )
            }
        }
    }

    private fun opaqueCopy(source: Bitmap, request: OffscreenMapRequest): Bitmap {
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
        // The snapshot is this drawer's alone: its memory goes now, not at the next collection.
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
        /** How long one drawing may take, its turn not counted: what a share card waits for its map at most. */
        const val DRAWING_LIMIT_MILLIS = 30_000L

        /** How long a cancelled or finished drawing waits for MapLibre to let its native map go. */
        const val RELEASE_LIMIT_MILLIS = 5_000L

        /** Only asks whether a map is gone: one that is answers without waiting. */
        const val ALREADY_GONE_MILLIS = 1L
    }
}
