package app.openhikes.core.ui.photo

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PhotoZoomStateTest {
    // A 3:2 photo on a portrait page fits its width: 1000 × 667 pixels, centered.
    private val page = Size(1000f, 2000f)
    private val photo = Size(3000f, 2000f)

    @Test
    fun aPageWithoutAPhotoNeverZooms() {
        val state = PhotoZoomState()

        state.zoomBy(2f, Offset(500f, 1000f))
        assertThat(state.zoomIn()).isFalse()

        assertThat(state.isZoomable).isFalse()
        assertThat(state.scale).isEqualTo(1f)
        assertThat(state.doubleTapTarget(Offset(100f, 100f))).isEqualTo(PhotoZoom.Fitted)
    }

    @Test
    fun aPinchKeepsTheSpotBetweenTheFingersInPlaceAndStopsAtFittedAndTheMaximum() {
        val state = laidOut()
        val focus = Offset(800f, 1000f)

        state.zoomBy(2f, focus)

        assertThat(state.scale).isEqualTo(2f)
        // The photo spot under the focus, 300 px right of the center, stays put.
        assertThat(state.offset.x).isWithin(0.01f).of(-300f)
        assertThat(state.offset.y).isWithin(0.01f).of(0f)

        state.zoomBy(0.1f, focus)
        assertThat(state.scale).isEqualTo(1f)
        assertThat(state.offset).isEqualTo(Offset.Zero)

        state.zoomBy(100f, focus)
        assertThat(state.scale).isEqualTo(state.maxScale)
    }

    @Test
    fun aPhotoWithPixelsToSpareZoomsInUntilOnePixelFillsOne() {
        val state = laidOut()

        // 3000 photo pixels across a 1000-pixel fit give a factor of 3, under the least maximum.
        assertThat(state.maxScale).isEqualTo(PhotoZoomState.LEAST_MAXIMUM_SCALE)

        state.setLayout(page, Size(6000f, 4000f))
        assertThat(state.maxScale).isEqualTo(6f)
    }

    @Test
    fun aZoomedPhotoPansOnlyAsFarAsItsEdgesAndHandsTheRestBack() {
        val state = laidOut()
        state.zoomBy(2f, Offset(500f, 1000f))

        // At twice the size the photo is 2000 × 1333: 500 px to spare each side, none up or down.
        val used = state.panBy(Offset(800f, 300f))

        assertThat(used.x).isWithin(0.01f).of(500f)
        assertThat(used.y).isWithin(0.01f).of(0f)
        assertThat(state.offset.x).isWithin(0.01f).of(500f)
        // Its left edge shows, so a drag further right is the pager's; a drag left still pans.
        assertThat(state.canPan(Offset(20f, 2f))).isFalse()
        assertThat(state.canPan(Offset(-20f, 2f))).isTrue()
    }

    @Test
    fun aFittedPhotoNeverPansSoTheDragGoesToThePagerOrToClosing() {
        val state = laidOut()

        assertThat(state.panBy(Offset(-40f, 0f))).isEqualTo(Offset.Zero)
        assertThat(state.canPan(Offset(-40f, 0f))).isFalse()
        assertThat(state.canPan(Offset(0f, 40f))).isFalse()
    }

    @Test
    fun aDoubleTapZoomsInAroundTheTapAndAnotherFitsThePhotoAgain() {
        val state = laidOut()
        val tap = Offset(700f, 1000f)

        val zoomedIn = state.doubleTapTarget(tap)
        assertThat(zoomedIn.scale).isEqualTo(PhotoZoomState.DOUBLE_TAP_SCALE)
        // 200 px right of the center at 2.5× keeps the tapped spot under the finger.
        assertThat(zoomedIn.offset.x).isWithin(0.01f).of(-300f)

        state.snapTo(zoomedIn)
        assertThat(state.isZoomed).isTrue()
        assertThat(state.doubleTapTarget(tap)).isEqualTo(PhotoZoom.Fitted)
    }

    @Test
    fun accessibilityZoomStepsAroundTheCenterAndReportsWhenItCannotGoFurther() {
        val state = laidOut()

        assertThat(state.zoomOut()).isFalse()
        assertThat(state.zoomIn()).isTrue()
        assertThat(state.scale).isEqualTo(2f)
        assertThat(state.offset).isEqualTo(Offset.Zero)
        assertThat(state.zoomIn()).isTrue()
        assertThat(state.scale).isEqualTo(4f)
        assertThat(state.zoomIn()).isFalse()

        assertThat(state.zoomOut()).isTrue()
        assertThat(state.zoomOut()).isTrue()
        assertThat(state.isZoomed).isFalse()
        assertThat(state.zoomOut()).isFalse()
    }

    @Test
    fun aNewPageSizeStartsThePhotoOverFittedAndTheSameSizeKeepsTheZoom() {
        val state = laidOut()
        state.zoomBy(3f, Offset(900f, 1000f))

        state.setLayout(page, photo)
        assertThat(state.scale).isEqualTo(3f)

        state.setLayout(Size(2000f, 1000f), photo)
        assertThat(state.scale).isEqualTo(1f)
        assertThat(state.offset).isEqualTo(Offset.Zero)
    }

    @Test
    fun lerpMovesScaleAndOffsetTogether() {
        val halfway = lerp(PhotoZoom.Fitted, PhotoZoom(3f, Offset(-200f, 100f)), 0.5f)

        assertThat(halfway).isEqualTo(PhotoZoom(2f, Offset(-100f, 50f)))
    }

    private fun laidOut(): PhotoZoomState = PhotoZoomState().apply { setLayout(page, photo) }
}
