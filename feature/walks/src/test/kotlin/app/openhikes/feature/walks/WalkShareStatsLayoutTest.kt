package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFormat
import com.google.common.truth.Truth.assertThat
import kotlin.math.ceil
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkShareStatsLayoutTest {
    private val card = WalkShareCardGeometry.referenceCanvas(WalkShareFormat.STORY)

    private fun inkColumns(title: String): Pair<Int, Int> {
        val content = WalkShareStatsContent(
            title = title,
            date = null,
            figures = listOf(WalkShareFigureCell(caption = "DISTANCE", value = "5 km")),
            spoken = title
        )
        val layout = WalkShareStatsLayout.fitted(content, WalkShareBoxStyle.CARD, scale = 1f, canvas = card)
        val bitmap = createBitmap(card.width.toInt(), ceil(layout.size.height).toInt(), Bitmap.Config.ARGB_8888)
        layout.draw(Canvas(bitmap))
        val boxWidth = ceil(layout.size.width).toInt()
        var outside = 0
        var inside = 0
        for (x in 0 until bitmap.width) {
            for (y in 0 until bitmap.height) {
                if (Color.alpha(bitmap.getPixel(x, y)) > 0) {
                    if (x > boxWidth) outside++ else inside++
                }
            }
        }
        bitmap.recycle()
        return inside to outside
    }

    @Test
    fun aRightToLeftNameStaysInsideItsBox() {
        val (inside, outside) = inkColumns("טיול סביב האגם")

        assertThat(inside).isGreaterThan(0)
        assertThat(outside).isEqualTo(0)
    }

    @Test
    fun aLeftToRightNameStaysInsideItsBox() {
        val (inside, outside) = inkColumns("Ridge Loop")

        assertThat(inside).isGreaterThan(0)
        assertThat(outside).isEqualTo(0)
    }
}
