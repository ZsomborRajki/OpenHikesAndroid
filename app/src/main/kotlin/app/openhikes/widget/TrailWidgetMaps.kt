package app.openhikes.widget

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.glance.LocalContext
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.TrailMapPictureRenderer
import app.openhikes.core.map.TrailMapPictureRequest
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWidgetProjection
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WalkShareMapView
import app.openhikes.core.model.WalkShareRect
import app.openhikes.core.model.WalkShareSize
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Only a placed Trail widget asks for a map. Keep a few bare pictures in memory across Glance
 * sessions so a new minute, position or temperature can reuse the same ground. No line, fix,
 * name or other part of the hike is drawn into a cached picture.
 */
@Singleton
internal class TrailWidgetMaps @Inject constructor(
    private val renderer: TrailMapPictureRenderer,
    private val walks: TrailWalkController,
    @DefaultDispatcher private val dispatcher: CoroutineDispatcher
) {
    val credit = renderer.attribution.compactText
    private val pictures = LruCache<TrailMapPictureRequest, Bitmap>(PICTURES)
    private val drawing = Mutex()

    fun cached(request: TrailMapPictureRequest): Bitmap? = pictures.get(request)

    suspend fun load(request: TrailMapPictureRequest, hasWalk: Boolean): Bitmap? = withContext(dispatcher) {
        withTimeoutOrNull(DRAWING_LIMIT_MILLIS) {
            drawing.withLock {
                cached(request) ?: draw(request, hasWalk)?.also { pictures.put(request, it) }
            }
        }
    }

    private suspend fun draw(request: TrailMapPictureRequest, hasWalk: Boolean): Bitmap? {
        val session = walks.sessionState.value
        val onDeviceOnly = (hasWalk || session.isWalkActive || session.isConfirmingArrival) &&
            walks.keepsPositionOnPhone()
        return try {
            renderer.render(if (onDeviceOnly) request.copy(onDeviceOnly = true) else request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            // A device unable to start the offscreen renderer still gets the line and clock.
            null
        }
    }

    private companion object {
        // Two sizes each for a trail and a recording. Each picture is at most 360,000 RGB565 pixels.
        const val PICTURES = 4

        // Allow a cold renderer the same time as a share picture, leaving Glance time to
        // publish the result before its 45-second session ends.
        const val DRAWING_LIMIT_MILLIS = 30_000L
    }
}

internal data class TrailWidgetMap(
    val bitmap: Bitmap,
    val view: WalkShareMapView,
    val credit: String,
    val foot: TrailWidgetFoot
) {
    val creditLines: Int get() = if (foot.creditHeightDp == TrailWidgetFoot.CREDIT_ONE_LINE_DP) 1 else 2
    val creditText: String get() = if (creditLines == 1) credit else credit.replace(", ", "\n")

    /** Fade to the launcher's own surface under the text, even if it changes theme between updates. */
    fun drawBackground(canvas: Canvas) {
        val bounds = Rect(0, 0, canvas.width, canvas.height)
        canvas.drawBitmap(bitmap, null, bounds, null)
        val height = view.card.height.toFloat()
        val top = foot.lineTopInsetDp / height
        val bottom = 1f - foot.lineBottomInsetDp / height
        val fade = FADE_DP / height
        val mask = Paint().apply {
            blendMode = BlendMode.DST_IN
            shader = LinearGradient(
                0f,
                0f,
                0f,
                canvas.height.toFloat(),
                intArrayOf(EDGE, EDGE, Color.BLACK, Color.BLACK, EDGE, EDGE),
                floatArrayOf(0f, maxOf(0f, top - fade), top, bottom, minOf(1f, bottom + fade), 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(bounds, mask)
    }

    private companion object {
        const val EDGE = 0x30000000
        const val FADE_DP = 12f
    }
}

/**
 * Publish the line immediately. The picture's state belongs to this camera and size alone:
 * when a recording takes over, a pin changes or the widget resizes, no old map can show through.
 */
@Composable
internal fun rememberTrailWidgetMap(
    maps: TrailWidgetMaps?,
    size: DpSize,
    foot: TrailWidgetFoot,
    trail: SharedTrailSnapshot? = null,
    recording: SharedRecordingSnapshot? = null
): TrailWidgetMap? {
    val polyline = trail?.polyline ?: requireNotNull(recording).polyline
    if (maps == null || polyline.isEmpty()) return null
    val liveFix = trail?.liveFix?.coordinate ?: recording?.polyline?.lastOrNull()
    val resources = LocalContext.current.resources
    val density = resources.displayMetrics.density
    val dark = resources.configuration.isNightModeActive
    val credit = maps.credit
    val mapFoot = remember(foot, size, credit) { foot.withCredit(size.width.value, size.height.value, credit) }
    val request = remember(size, mapFoot, polyline, liveFix, density, dark) {
        val pixels = TrailWidgetPixels.map(size.width.value, size.height.value, density)
        mapFoot.mapView(size, polyline, liveFix)?.let { view ->
            TrailMapPictureRequest(
                view = view,
                look = if (dark) WalkShareMapLook.DARK else WalkShareMapLook.LIGHT,
                pixelWidth = pixels.widthPx,
                pixelHeight = pixels.heightPx
            )
        }
    }
    return request?.let { picture ->
        // Retry an unavailable map on the next snapshot, even if its line has not moved.
        val updatedAt = trail?.updatedAtEpochMillis ?: recording?.updatedAtEpochMillis
        val hasWalk = trail?.walk != null || trail?.liveFix != null
        var bitmap by remember(maps, picture) { mutableStateOf(maps.cached(picture)) }
        LaunchedEffect(maps, picture, hasWalk, updatedAt) {
            if (bitmap == null) bitmap = maps.load(picture, hasWalk)
        }
        bitmap?.let { TrailWidgetMap(it, picture.view, credit, mapFoot) }
    }
}

internal fun TrailWidgetFoot.mapView(
    size: DpSize,
    polyline: List<GeoCoordinate>,
    fix: GeoCoordinate?
): WalkShareMapView? {
    val card = WalkShareSize(size.width.value.toDouble(), size.height.value.toDouble())
    val side = (sizeClass.paddingDp + TrailWidgetFoot.LINE_EXTRA_INSET_DP).toDouble()
    val frame = WalkShareRect(
        x = side,
        y = lineTopInsetDp.toDouble(),
        width = card.width - side * 2,
        height = card.height - lineTopInsetDp - lineBottomInsetDp
    )
    return TrailWidgetProjection.mapView(polyline, fix, card, frame)
}
