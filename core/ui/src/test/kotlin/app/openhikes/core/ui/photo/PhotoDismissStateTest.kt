package app.openhikes.core.ui.photo

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PhotoDismissStateTest {
    private val pageHeight = 2000f
    private val flingVelocity = 3000f

    @Test
    fun aDragFollowsTheFingerDownButNeverAboveWhereItStarted() {
        val state = laidOut()

        state.dragBy(120f)
        state.dragBy(-40f)
        assertThat(state.dragOffset).isEqualTo(80f)

        state.dragBy(-500f)
        assertThat(state.dragOffset).isEqualTo(0f)
    }

    @Test
    fun lettingGoFarEnoughDownOrFlickingClosesThePhotoAndAShortSlowDragDoesNot() {
        val state = laidOut()

        // Nothing dragged closes nothing, however fast.
        assertThat(state.shouldDismiss(velocity = 10_000f)).isFalse()

        // The line is 15% of the page: 300 px.
        state.dragBy(290f)
        assertThat(state.shouldDismiss(velocity = 0f)).isFalse()
        assertThat(state.shouldDismiss(velocity = flingVelocity)).isTrue()

        state.dragBy(20f)
        assertThat(state.shouldDismiss(velocity = 0f)).isTrue()
        // Flung back up, it stays open however far it was pulled.
        assertThat(state.shouldDismiss(velocity = -flingVelocity)).isFalse()
    }

    @Test
    fun theBackdropAndBarsFadeAndThePhotoShrinksAsItIsPulledAway() {
        val state = laidOut()
        assertThat(state.backdropAlpha).isEqualTo(1f)
        assertThat(state.chromeAlpha).isEqualTo(1f)
        assertThat(state.photoScale).isEqualTo(1f)

        state.dragBy(pageHeight * PhotoDismissState.FULL_FADE_FRACTION / 2f)

        assertThat(state.progress).isWithin(0.001f).of(0.5f)
        assertThat(state.backdropAlpha).isWithin(0.001f).of(0.5f)
        assertThat(state.chromeAlpha).isEqualTo(0f)
        assertThat(state.photoScale).isWithin(0.001f).of(1f - (1f - PhotoDismissState.CLOSED_SCALE) / 2f)

        state.dragBy(pageHeight)
        assertThat(state.progress).isEqualTo(1f)
        assertThat(state.photoScale).isWithin(0.001f).of(PhotoDismissState.CLOSED_SCALE)
    }

    @Test
    fun theBackGesturePlaysTheSameFadeWithoutMovingThePhotoAndCancellingRestoresIt() {
        val state = laidOut()

        state.onBackProgress(0.3f)
        assertThat(state.progress).isWithin(0.001f).of(0.3f)
        assertThat(state.dragOffset).isEqualTo(0f)

        state.onBackProgress(4f)
        assertThat(state.backProgress).isEqualTo(1f)

        state.onBackCancelled()
        assertThat(state.progress).isEqualTo(0f)
        assertThat(state.backdropAlpha).isEqualTo(1f)
    }

    @Test
    fun resetPutsThePhotoBack() {
        val state = laidOut()
        state.dragBy(300f)
        state.onBackProgress(0.2f)

        state.reset()

        assertThat(state.dragOffset).isEqualTo(0f)
        assertThat(state.progress).isEqualTo(0f)
    }

    private fun laidOut(): PhotoDismissState = PhotoDismissState().also { it.setLayout(pageHeight, flingVelocity) }
}
