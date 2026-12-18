package app.openhikes.core.ui.photo

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import kotlin.math.max

/**
 * How far a full-screen photo has been pulled toward closing, by a drag down on a photo that is
 * not zoomed in or by the system back gesture.
 *
 * The photo follows the finger down and shrinks a little while the black behind it fades, so the
 * screen it opened from shows through before it closes. Let go far enough down, or flicked down,
 * the photo closes; otherwise it springs back. The back gesture plays the same fade and shrink
 * without moving the photo, and the system decides whether it closes.
 *
 * A plain state holder: the viewer's gestures change it, its draw layers read it, and it decides
 * nothing about animation, so the decisions are testable on their own.
 */
@Stable
class PhotoDismissState {
    /** How far down the photo has been dragged, in pixels. */
    var dragOffset: Float by mutableFloatStateOf(0f)
        private set

    /** How far the system back gesture has gone, from 0 to 1. */
    var backProgress: Float by mutableFloatStateOf(0f)
        private set

    /** How tall the page is, in pixels: how far down a closing photo goes. */
    var pageHeight: Float = 0f
        private set

    private var flingVelocity = Float.MAX_VALUE

    /**
     * Sizes the gesture: the page is [pageHeight] pixels tall, and a release moving down at least
     * [flingVelocity] pixels a second closes the photo however short the drag.
     */
    fun setLayout(pageHeight: Float, flingVelocity: Float) {
        this.pageHeight = pageHeight
        this.flingVelocity = flingVelocity
    }

    /** How far toward closed the photo is, from 0 to 1, whichever way it is being closed. */
    val progress: Float
        get() {
            val dragged = if (pageHeight > 0f) dragOffset / (pageHeight * FULL_FADE_FRACTION) else 0f
            return max(dragged, backProgress).coerceIn(0f, 1f)
        }

    /** The opacity of the black behind the photo. */
    val backdropAlpha: Float
        get() = 1f - progress

    /** The opacity of the bars over the photo, which leave first. */
    val chromeAlpha: Float
        get() = (1f - progress * CHROME_FADE_SPEED).coerceIn(0f, 1f)

    /** How big the photo is drawn, shrinking toward [CLOSED_SCALE]. */
    val photoScale: Float
        get() = 1f - progress * (1f - CLOSED_SCALE)

    /** Follows the finger [delta] pixels down, or back up, but never above where it started. */
    fun dragBy(delta: Float) {
        dragOffset = (dragOffset + delta).coerceAtLeast(0f)
    }

    /** Puts the photo [offset] pixels down, as an animation toward closed or back does. */
    fun snapDrag(offset: Float) {
        dragOffset = offset.coerceAtLeast(0f)
    }

    /**
     * Whether letting go now, moving down at [velocity] pixels a second, closes the photo: dragged
     * past [DISMISS_FRACTION] of the page, or flicked down. Flicked back up, it stays.
     */
    fun shouldDismiss(velocity: Float): Boolean {
        if (dragOffset <= 0f || velocity <= -flingVelocity) return false
        val farEnough = pageHeight > 0f && dragOffset >= pageHeight * DISMISS_FRACTION
        return farEnough || velocity >= flingVelocity
    }

    /** The system back gesture has gone [progress] of the way. */
    fun onBackProgress(progress: Float) {
        backProgress = progress.coerceIn(0f, 1f)
    }

    /** The system back gesture was called off. */
    fun onBackCancelled() {
        backProgress = 0f
    }

    /** Back where it started. */
    fun reset() {
        dragOffset = 0f
        backProgress = 0f
    }

    companion object {
        /** The share of the page height a drag must pass to close the photo when let go. */
        const val DISMISS_FRACTION = 0.15f

        /** The share of the page height over which the black behind the photo fades out. */
        const val FULL_FADE_FRACTION = 0.5f

        /** How big the photo is drawn once it is all the way toward closed. */
        const val CLOSED_SCALE = 0.8f

        private const val CHROME_FADE_SPEED = 3f
    }
}
