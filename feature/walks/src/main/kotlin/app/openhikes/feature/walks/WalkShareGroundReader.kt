package app.openhikes.feature.walks

import android.graphics.Bitmap
import androidx.core.graphics.scale
import app.openhikes.core.model.WalkShareGround
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Reads how bright a share card's picture is ([WalkShareGround]), off the main thread, once when the
 * picture is opened.
 *
 * The picture is halved, each step averaging four pixels into one, until it is about
 * [WalkShareGround.SIDE] pixels along its longer side, so each cell is the average of the picture
 * under it rather than one pixel picked from it.
 */
internal object WalkShareGroundReader {
    private const val HALF = 2

    fun read(picture: Bitmap): WalkShareGround? {
        if (picture.isRecycled || picture.width <= 0 || picture.height <= 0) return null
        var current = picture
        while (max(current.width, current.height) > WalkShareGround.SIDE * HALF) {
            val next = current.scale(max(1, current.width / HALF), max(1, current.height / HALF), filter = true)
            if (current !== picture) current.recycle()
            current = next
        }
        val longer = max(current.width, current.height)
        if (longer > WalkShareGround.SIDE) {
            val ratio = WalkShareGround.SIDE.toDouble() / longer
            val width = max(1, (current.width * ratio).roundToInt())
            val height = max(1, (current.height * ratio).roundToInt())
            val next = current.scale(width, height, filter = true)
            if (current !== picture) current.recycle()
            current = next
        }
        val pixels = IntArray(current.width * current.height)
        current.getPixels(pixels, 0, current.width, 0, 0, current.width, current.height)
        val ground = WalkShareGround.fromPixels(pixels, current.width, current.height)
        if (current !== picture) current.recycle()
        return ground
    }
}
