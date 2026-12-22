package app.openhikes.core.map

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoMapPin
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoCalloutThumbnailTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val later = photo("later")
    private val earlier = photo("earlier")

    private val handler = object : TrailPhotosMapInteractionHandler {
        override suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? =
            if (photo == later) jpegBytes() else awaitCancellation()
    }

    @Test
    fun anOpenCalloutDropsThePictureOfThePhotoThatNoLongerLeadsItsPin() {
        var item by mutableStateOf(pinOf(later))
        var thumbnail: ImageBitmap? = null
        composeRule.setContent { thumbnail = rememberDecodedCalloutThumbnail(item) { handler } }
        composeRule.waitUntil { thumbnail != null }

        item = pinOf(earlier, later)
        composeRule.waitForIdle()

        assertThat(thumbnail).isNull()
    }

    private fun pinOf(vararg photos: HikePhoto) = MapPhotoPinItem(
        pin = PhotoMapPin.pinsFor(photos.toList()).single(),
        tintHex = "#2E7D32",
        spokenLabel = "Photo taken here"
    )

    private fun photo(id: String) = HikePhoto(
        id = id,
        hikeId = HikeId("hike"),
        capturedAtEpochMillis = 0L,
        coordinate = GeoCoordinate(47.72, 12.82)
    )

    private fun jpegBytes(): ByteArray = ByteArrayOutputStream().use { out ->
        Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, out)
        out.toByteArray()
    }
}
