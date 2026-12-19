package app.openhikes.core.ui.photo

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A zoom of a full-screen photo: how far in, and where the photo's center sits from the page's.
 */
@Immutable
data class PhotoZoom(val scale: Float, val offset: Offset) {
    companion object {
        val Fitted = PhotoZoom(scale = 1f, offset = Offset.Zero)
    }
}

/** The zoom [fraction] of the way from [start] to [stop], for animating between them. */
fun lerp(start: PhotoZoom, stop: PhotoZoom, fraction: Float): PhotoZoom = PhotoZoom(
    scale = start.scale + (stop.scale - start.scale) * fraction,
    offset = start.offset + (stop.offset - start.offset) * fraction
)

/**
 * How far one page of a full-screen photo viewer is zoomed in, and where it is panned to.
 *
 * At [scale] 1 the photo fits the page. It zooms in up to [maxScale], which is at least
 * [LEAST_MAXIMUM_SCALE] and more for a photo with pixels to spare, so its detail can be seen pixel
 * for pixel. It never zooms out past fitting, and a zoomed photo pans only as far as its edges:
 * a drag past an edge is not this photo's to use, so the pager can turn to the next one.
 *
 * Pinches, drags and double taps on the page drive it, and so do the zoom actions TalkBack and
 * Switch Access offer, which cannot pinch. A page without a photo, such as one whose file is
 * missing, has no layout and zooms nowhere. A new page size, after a rotation or a resized
 * window, starts the photo over fitted, since an old offset means nothing on a new page.
 *
 * A plain state holder: the page's gestures change it and the photo's draw layer reads it.
 */
@Stable
class PhotoZoomState {
    /** How many times bigger than fitted the photo is drawn. */
    var scale: Float by mutableFloatStateOf(1f)
        private set

    /** How far the photo's center sits from the page's, in pixels. */
    var offset: Offset by mutableStateOf(Offset.Zero)
        private set

    /** The furthest [scale] goes for the photo laid out now. */
    var maxScale: Float by mutableFloatStateOf(LEAST_MAXIMUM_SCALE)
        private set

    private var page: Size by mutableStateOf(Size.Zero)
    private var photo: Size by mutableStateOf(Size.Zero)
    private var fitted: Size by mutableStateOf(Size.Zero)

    /** Whether the page shows a photo that can zoom. */
    val isZoomable: Boolean
        get() = fitted.width > 0f && fitted.height > 0f

    /** Whether the photo is drawn bigger than fitted. */
    val isZoomed: Boolean
        get() = scale > 1f + SCALE_TOLERANCE

    /** The zoom drawn now. */
    val zoom: PhotoZoom
        get() = PhotoZoom(scale, offset)

    /**
     * Lays out a photo of [photoSize] pixels on a page of [pageSize] pixels. Laying out the same
     * again changes nothing; anything else starts the photo over, fitted.
     */
    fun setLayout(pageSize: Size, photoSize: Size) {
        if (pageSize == page && photoSize == photo) return
        val fittedSize = fittedSize(pageSize, photoSize)
        page = pageSize
        photo = photoSize
        fitted = fittedSize
        maxScale = if (fittedSize.width > 0f) {
            max(LEAST_MAXIMUM_SCALE, photoSize.width / fittedSize.width)
        } else {
            LEAST_MAXIMUM_SCALE
        }
        reset()
    }

    /** The page shows no photo, so nothing zooms. */
    fun clearLayout() {
        page = Size.Zero
        photo = Size.Zero
        fitted = Size.Zero
        reset()
    }

    /** Back to fitted. */
    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    /**
     * Zooms by [factor] around [focus], a point on the page that stays over the same spot of the
     * photo, as the middle of two pinching fingers does.
     */
    fun zoomBy(factor: Float, focus: Offset) {
        if (!isZoomable || factor <= 0f || factor.isNaN()) return
        applyScale((scale * factor).coerceIn(1f, maxScale), focus)
    }

    /**
     * Pans a zoomed photo by [delta] as far as its edges allow, and returns the part of [delta]
     * it used. A fitted photo does not pan.
     */
    fun panBy(delta: Offset): Offset {
        if (!isZoomed) return Offset.Zero
        val target = clamped(offset + delta, scale)
        val used = target - offset
        offset = target
        return used
    }

    /**
     * Whether a drag along [delta] would move the photo along the drag's main direction. A photo
     * whose edge already shows that way leaves the drag to whatever holds the page.
     */
    fun canPan(delta: Offset): Boolean {
        if (!isZoomed) return false
        val moved = clamped(offset + delta, scale) - offset
        return if (abs(delta.x) >= abs(delta.y)) abs(moved.x) > PAN_TOLERANCE else abs(moved.y) > PAN_TOLERANCE
    }

    /**
     * Where a double tap at [tap] takes the photo: back to fitted when it is zoomed in, otherwise
     * in to [DOUBLE_TAP_SCALE] with the tapped spot staying under the finger.
     */
    fun doubleTapTarget(tap: Offset): PhotoZoom = when {
        !isZoomable -> zoom
        isZoomed -> PhotoZoom.Fitted
        else -> {
            val targetScale = min(DOUBLE_TAP_SCALE, maxScale)
            PhotoZoom(targetScale, clamped(scaledOffset(targetScale, tap), targetScale))
        }
    }

    /** Draws the photo at [target], kept within what this photo allows. */
    fun snapTo(target: PhotoZoom) {
        if (!isZoomable) return
        val targetScale = target.scale.coerceIn(1f, maxScale)
        scale = targetScale
        offset = clamped(target.offset, targetScale)
    }

    /**
     * Zooms in twice as far around the page's center, the step TalkBack and Switch Access take.
     * Returns whether the photo could zoom in any further.
     */
    fun zoomIn(): Boolean {
        if (!isZoomable || scale >= maxScale - SCALE_TOLERANCE) return false
        applyScale(min(scale * ACCESSIBILITY_ZOOM_STEP, maxScale), page.center)
        return true
    }

    /**
     * Zooms out to half as far around the page's center. Returns whether the photo was zoomed in
     * to zoom out from.
     */
    fun zoomOut(): Boolean {
        if (!isZoomed) return false
        val targetScale = scale / ACCESSIBILITY_ZOOM_STEP
        if (targetScale <= 1f + SCALE_TOLERANCE) reset() else applyScale(targetScale, page.center)
        return true
    }

    private fun applyScale(targetScale: Float, focus: Offset) {
        val nextOffset = scaledOffset(targetScale, focus)
        scale = targetScale
        offset = clamped(nextOffset, targetScale)
    }

    /** The offset that keeps the spot of the photo under [focus] there at [targetScale]. */
    private fun scaledOffset(targetScale: Float, focus: Offset): Offset {
        val fromCenter = focus - page.center
        return fromCenter - (fromCenter - offset) * (targetScale / scale)
    }

    private fun clamped(candidate: Offset, atScale: Float): Offset {
        val maxX = max((fitted.width * atScale - page.width) / 2f, 0f)
        val maxY = max((fitted.height * atScale - page.height) / 2f, 0f)
        return Offset(candidate.x.coerceIn(-maxX, maxX), candidate.y.coerceIn(-maxY, maxY))
    }

    companion object {
        /** How far a double tap zooms in. */
        const val DOUBLE_TAP_SCALE = 2.5f

        /** The furthest zoom of a photo with no pixels to spare. */
        const val LEAST_MAXIMUM_SCALE = 4f

        private const val ACCESSIBILITY_ZOOM_STEP = 2f
        private const val SCALE_TOLERANCE = 0.01f
        private const val PAN_TOLERANCE = 0.5f

        private fun fittedSize(page: Size, photo: Size): Size {
            if (page.minDimension <= 0f || photo.minDimension <= 0f) return Size.Zero
            val fit = min(page.width / photo.width, page.height / photo.height)
            return Size(photo.width * fit, photo.height * fit)
        }
    }
}
