package app.openhikes.core.model

import kotlin.math.max

/**
 * Framing of the background photograph inside the walk share card: zoom multiplier past aspect-fill
 * and fractional pan offset from the card's center.
 *
 * The card never reveals empty space past any edge of the photograph: [clamped] enforces
 * `zoom in [MIN_ZOOM, MAX_ZOOM]` and clamps [offset] to the photo's overhang slack.
 */
data class WalkSharePhotoFrame(val zoom: Double = MIN_ZOOM, val offset: WalkShareVector = WalkShareVector.Zero) {
    /**
     * Size in canvas units at which [image] is drawn so it fills [canvas] multiplied by [zoom].
     */
    fun drawnSize(image: WalkShareSize, canvas: WalkShareSize): WalkShareSize {
        if (image.width <= 0.0 || image.height <= 0.0) return canvas
        val fill = max(canvas.width / image.width, canvas.height / image.height) * zoom
        return WalkShareSize(width = image.width * fill, height = image.height * fill)
    }

    /**
     * The part of [image] drawn at [rect] on a card of [canvas], as shares of the image's width and
     * height: what the picture under a box is.
     */
    fun share(rect: WalkShareRect, image: WalkShareSize, canvas: WalkShareSize): WalkShareRect {
        val drawn = drawnSize(image = image, canvas = canvas)
        if (drawn.width <= 0.0 || drawn.height <= 0.0) return WalkShareRect(0.0, 0.0, 0.0, 0.0)
        val originX = canvas.width / HALF_FACTOR + offset.dx * canvas.width - drawn.width / HALF_FACTOR
        val originY = canvas.height / HALF_FACTOR + offset.dy * canvas.height - drawn.height / HALF_FACTOR
        return WalkShareRect(
            x = (rect.minX - originX) / drawn.width,
            y = (rect.minY - originY) / drawn.height,
            width = rect.width / drawn.width,
            height = rect.height / drawn.height
        )
    }

    /**
     * Returns the nearest valid frame keeping zoom in bounds and every edge of [image] at or
     * outside the edges of [canvas].
     */
    fun clamped(image: WalkShareSize, canvas: WalkShareSize): WalkSharePhotoFrame {
        if (canvas.width <= 0.0 || canvas.height <= 0.0) return this
        val clampedZoom = if (zoom.isFinite()) zoom.coerceIn(MIN_ZOOM, MAX_ZOOM) else MIN_ZOOM
        val zoomAdjusted = copy(zoom = clampedZoom)
        val drawn = zoomAdjusted.drawnSize(image = image, canvas = canvas)
        val slackX = max(0.0, (drawn.width - canvas.width) / HALF_FACTOR) / canvas.width
        val slackY = max(0.0, (drawn.height - canvas.height) / HALF_FACTOR) / canvas.height
        val safeDx = if (offset.dx.isFinite()) offset.dx else 0.0
        val safeDy = if (offset.dy.isFinite()) offset.dy else 0.0
        val clampedDx = safeDx.coerceIn(-slackX, slackX).let { if (it == 0.0) 0.0 else it }
        val clampedDy = safeDy.coerceIn(-slackY, slackY).let { if (it == 0.0) 0.0 else it }
        return zoomAdjusted.copy(
            offset = WalkShareVector(
                dx = clampedDx,
                dy = clampedDy
            )
        )
    }

    /**
     * Applies a drag [translation] (in canvas units) and multiplicative [zoomFactor], clamped to
     * keep the photograph filling [canvas].
     */
    fun moved(
        translation: WalkShareSize,
        zoomFactor: Double,
        image: WalkShareSize,
        canvas: WalkShareSize
    ): WalkSharePhotoFrame {
        if (canvas.width <= 0.0 || canvas.height <= 0.0) return this
        return WalkSharePhotoFrame(
            zoom = zoom * zoomFactor,
            offset = WalkShareVector(
                dx = offset.dx + translation.width / canvas.width,
                dy = offset.dy + translation.height / canvas.height
            )
        ).clamped(image = image, canvas = canvas)
    }

    /**
     * Pans the photograph by one accessibility step (`WalkShareLayout.STEP_FRACTION`), clamped.
     */
    fun stepped(step: WalkShareStep, image: WalkShareSize, canvas: WalkShareSize): WalkSharePhotoFrame = copy(
        offset = WalkShareVector(
            dx = offset.dx + step.direction.dx * WalkShareLayout.STEP_FRACTION,
            dy = offset.dy + step.direction.dy * WalkShareLayout.STEP_FRACTION
        )
    ).clamped(image = image, canvas = canvas)

    /**
     * Zooms the photograph in or out by one accessibility scale step, clamped.
     */
    fun zoomed(zoomIn: Boolean, image: WalkShareSize, canvas: WalkShareSize): WalkSharePhotoFrame {
        val nextZoom = if (zoomIn) zoom * WalkShareLayout.SCALE_STEP else zoom / WalkShareLayout.SCALE_STEP
        return copy(zoom = nextZoom).clamped(image = image, canvas = canvas)
    }

    companion object {
        const val MIN_ZOOM = 1.0
        const val MAX_ZOOM = 4.0
        private const val HALF_FACTOR = 2.0
    }
}
