package app.openhikes.feature.trailmaker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.TrailTravelMode
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The selector draws each mode by its symbol beside its word, and a symbol that two modes share
 * says nothing, so no two offered modes may look the same.
 * Compares the pixels each symbol draws, not its resource: two resources with one drawing in them
 * are exactly how Hiking and Walking once looked alike.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailTravelModeIconTest {
    @Test
    fun everyOfferedModeDrawsItsOwnSymbol() {
        val drawn = TrailTravelMode.offered.associateWith { mode -> pixels(travelModeIcon(mode)) }

        drawn.forEach { (mode, pixels) ->
            assertWithMessage("$mode draws nothing").that(pixels.any { it != 0 }).isTrue()
        }
        val modes = drawn.keys.toList()
        for (i in modes.indices) {
            for (j in i + 1 until modes.size) {
                assertWithMessage("${modes[i]} and ${modes[j]} draw the same symbol")
                    .that(drawn.getValue(modes[i]).contentEquals(drawn.getValue(modes[j])))
                    .isFalse()
            }
        }
    }

    private fun pixels(drawableRes: Int): IntArray {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val drawable = requireNotNull(ContextCompat.getDrawable(context, drawableRes))
        val bitmap = Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, SIZE_PX, SIZE_PX)
        drawable.draw(Canvas(bitmap))
        return IntArray(SIZE_PX * SIZE_PX).also { bitmap.getPixels(it, 0, SIZE_PX, 0, 0, SIZE_PX, SIZE_PX) }
    }

    private companion object {
        const val SIZE_PX = 96
    }
}
