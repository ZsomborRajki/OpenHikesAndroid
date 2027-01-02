package app.openhikes.core.ui.components

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.graphics.createBitmap
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StoredPictureTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var key by mutableStateOf("first")
    private var isShown by mutableStateOf(true)
    private var picture: ImageBitmap? = null

    @Test
    fun aNewKeyKeepsThePictureBeforeItUntilItsOwnIsRead() {
        val second = CompletableDeferred<ByteArray?>()
        show { if (key == "first") jpegBytes(width = 4) else second.await() }
        composeRule.waitUntil { picture?.width == 4 }

        key = "second"
        composeRule.waitForIdle()
        assertThat(picture?.width).isEqualTo(4)

        second.complete(jpegBytes(width = 8))
        composeRule.waitUntil { picture?.width == 8 }
    }

    @Test
    fun theSameKeyIsReadOnceHoweverOftenItsScreenIsDrawn() {
        var round by mutableIntStateOf(0)
        val roundsRead = mutableListOf<Int>()
        composeRule.setContent {
            val drawn = round
            picture = rememberStoredPicture(key = key) {
                roundsRead += drawn
                jpegBytes(width = 4)
            }
        }
        composeRule.waitUntil { picture != null }

        round = 1
        composeRule.waitForIdle()
        assertThat(roundsRead).containsExactly(0)
    }

    @Test
    fun anAnswerWithNoPictureInItClearsTheOneBeforeIt() {
        val answers = mapOf("missing" to null, "empty" to byteArrayOf(), "damaged" to byteArrayOf(1, 2, 3))
        show { if (key in answers) answers[key] else jpegBytes(width = 4) }

        for (unreadable in answers.keys) {
            key = "before $unreadable"
            composeRule.waitForIdle()
            composeRule.waitUntil { picture != null }
            key = unreadable
            composeRule.waitForIdle()
            composeRule.waitUntil { picture == null }
        }
    }

    @Test
    fun aPictureThatLeavesTheScreenIsNoLongerRead() {
        var isReading = false
        show {
            isReading = true
            try {
                awaitCancellation()
            } finally {
                isReading = false
            }
        }
        composeRule.waitUntil { isReading }

        isShown = false
        composeRule.waitForIdle()
        assertThat(isReading).isFalse()
    }

    private fun show(loadBytes: suspend () -> ByteArray?) {
        composeRule.setContent { if (isShown) picture = rememberStoredPicture(key = key, loadBytes = loadBytes) }
    }

    private fun jpegBytes(width: Int): ByteArray = ByteArrayOutputStream().use { out ->
        createBitmap(width, height = 4).compress(Bitmap.CompressFormat.JPEG, 90, out)
        out.toByteArray()
    }
}
