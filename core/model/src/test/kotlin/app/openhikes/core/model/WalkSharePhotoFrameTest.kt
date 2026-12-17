package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkSharePhotoFrameTest {
    private val photo = WalkShareSize(width = 4_000.0, height = 3_000.0)
    private val canvas = WalkShareSize(width = 400.0, height = 800.0)

    @Test
    fun zoomOneAspectFillsCanvasExactly() {
        val drawn = WalkSharePhotoFrame().drawnSize(image = photo, canvas = canvas)

        assertThat(drawn.height).isWithin(1e-9).of(800.0)
        assertThat(drawn.width).isGreaterThan(canvas.width)
    }

    @Test
    fun clampsZoomBetweenOneAndFour() {
        val small = WalkSharePhotoFrame(zoom = 0.2).clamped(image = photo, canvas = canvas)
        val huge = WalkSharePhotoFrame(zoom = 40.0).clamped(image = photo, canvas = canvas)

        assertThat(small.zoom).isEqualTo(WalkSharePhotoFrame.MIN_ZOOM)
        assertThat(huge.zoom).isEqualTo(WalkSharePhotoFrame.MAX_ZOOM)
    }

    @Test
    fun clampsPanAtPhotoEdges() {
        val frame = WalkSharePhotoFrame(offset = WalkShareVector(dx = 5.0, dy = 5.0))
            .clamped(image = photo, canvas = canvas)
        val drawn = frame.drawnSize(image = photo, canvas = canvas)
        val slackX = (drawn.width - canvas.width) / 2.0 / canvas.width

        assertThat(frame.offset.dx).isWithin(1e-9).of(slackX)
        assertThat(frame.offset.dy).isWithin(1e-9).of(0.0)
    }

    @Test
    fun stepAndZoomActionsRespectEdgesAndResetSlackWhenZoomingOut() {
        val initial = WalkSharePhotoFrame()
        assertThat(initial.stepped(WalkShareStep.UP, image = photo, canvas = canvas)).isEqualTo(initial)

        val steppedLeft = initial.stepped(WalkShareStep.LEFT, image = photo, canvas = canvas)
        assertThat(steppedLeft.offset.dx).isWithin(1e-9).of(-WalkShareLayout.STEP_FRACTION)

        var zoomed = steppedLeft.zoomed(zoomIn = true, image = photo, canvas = canvas)
        assertThat(zoomed.zoom).isWithin(1e-9).of(WalkShareLayout.SCALE_STEP)

        zoomed = zoomed.stepped(WalkShareStep.UP, image = photo, canvas = canvas)
        assertThat(zoomed.offset.dy).isWithin(1e-9).of(-WalkShareLayout.STEP_FRACTION)

        repeat(40) { zoomed = zoomed.stepped(WalkShareStep.UP, image = photo, canvas = canvas) }
        assertThat(zoomed.offset.dy).isWithin(1e-9).of(-100.0 / canvas.height)

        repeat(10) { zoomed = zoomed.zoomed(zoomIn = false, image = photo, canvas = canvas) }
        assertThat(zoomed.zoom).isEqualTo(WalkSharePhotoFrame.MIN_ZOOM)
        assertThat(zoomed.offset.dy).isWithin(1e-9).of(0.0)
    }

    @Test
    fun theShareUnderABoxIsThePartOfThePhotoDrawnThere() {
        // Filling the card, the photo's middle is under the card's middle.
        val whole = WalkSharePhotoFrame().share(
            rect = WalkShareRect(0.0, 0.0, canvas.width, canvas.height),
            image = photo,
            canvas = canvas
        )
        val drawn = WalkSharePhotoFrame().drawnSize(image = photo, canvas = canvas)
        assertThat(whole.width).isWithin(1e-9).of(canvas.width / drawn.width)
        assertThat(whole.height).isWithin(1e-9).of(canvas.height / drawn.height)
        assertThat(whole.midX).isWithin(1e-9).of(0.5)
        assertThat(whole.midY).isWithin(1e-9).of(0.5)

        // Zoomed in twice over and moved, a box in the top left corner is over less of the photo.
        val moved = WalkSharePhotoFrame(zoom = 2.0, offset = WalkShareVector(dx = 0.1, dy = 0.0))
            .clamped(image = photo, canvas = canvas)
        val corner = moved.share(WalkShareRect(0.0, 0.0, 10.0, 10.0), image = photo, canvas = canvas)
        val zoomedDrawn = moved.drawnSize(image = photo, canvas = canvas)
        assertThat(corner.width).isWithin(1e-9).of(10.0 / zoomedDrawn.width)
        val originX = canvas.width / 2.0 + moved.offset.dx * canvas.width - zoomedDrawn.width / 2.0
        assertThat(corner.x).isWithin(1e-9).of(-originX / zoomedDrawn.width)
    }
}
