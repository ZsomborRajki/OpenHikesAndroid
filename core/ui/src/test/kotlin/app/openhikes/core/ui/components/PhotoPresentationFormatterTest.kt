package app.openhikes.core.ui.components

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.ui.format.PhotoPinWords
import app.openhikes.core.ui.format.ResourceFormatterWords
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The English here is what `EnglishPhotoPinWords` (`:core:testing-android`) says for view model
 * tests: change one, change the other.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhotoPresentationFormatterTest {
    private val words: PhotoPinWords
        get() = ResourceFormatterWords(RuntimeEnvironment.getApplication())

    private val place = GeoCoordinate(47.6, 12.9)
    private val photo = HikePhoto(id = "p1", hikeId = HikeId("h"), capturedAtEpochMillis = 0L, coordinate = place)
    private val timestamp = PhotoPresentationFormatter.formatTimestamp(photo.capturedAtEpochMillis)

    @Test
    fun englishPinsSayWhenAndHowManyPhotosWereTakenThere() {
        val single = PhotoMapPin(photo, listOf("p1"), place)
        val group = PhotoMapPin(photo, listOf("p1", "p2", "p3"), place)

        assertThat(PhotoPresentationFormatter.pinSpokenLabel(single, words)).isEqualTo("Photo taken $timestamp")
        assertThat(PhotoPresentationFormatter.pinSubtitle(single, words)).isNull()
        assertThat(PhotoPresentationFormatter.pinPreviewLabel(single, words)).isEqualTo("Open photo taken $timestamp")
        assertThat(PhotoPresentationFormatter.pinSpokenLabel(group, words))
            .isEqualTo("3 photos taken here, first on $timestamp")
        assertThat(PhotoPresentationFormatter.pinSubtitle(group, words)).isEqualTo("First of 3 photos taken here")
        assertThat(PhotoPresentationFormatter.pinPreviewLabel(group, words))
            .isEqualTo("Open photo taken $timestamp, first of 3 taken here")
        assertThat(
            PhotoPresentationFormatter.pinPreviewLabel(single.copy(photo = photo.copy(isPlaceOnly = true)), words)
        )
            .isEqualTo("Open photo taken $timestamp, no photo in the file")
    }

    @Test
    fun englishStripTilesSayTheirPlaceAndWhetherTheyArePinned() {
        assertThat(PhotoPresentationFormatter.stripTileDescription(1, 5, photo, words))
            .isEqualTo("Photo 2 of 5, pinned to the trail")
        assertThat(PhotoPresentationFormatter.stripTileDescription(0, 1, photo.copy(coordinate = null), words))
            .isEqualTo("Photo 1 of 1, not pinned to the trail")
    }

    @Test
    @Config(qualifiers = "ru")
    fun russianPinsUseTheCountsPluralForm() {
        val group = PhotoMapPin(photo, List(5) { "p$it" }, place)
        assertThat(PhotoPresentationFormatter.pinSpokenLabel(group, words))
            .isEqualTo("5 фото снято здесь, первое — $timestamp")
        assertThat(PhotoPresentationFormatter.stripTileDescription(1, 5, photo, words))
            .isEqualTo("Фото 2 из 5, привязано к тропе")
    }
}
