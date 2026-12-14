package app.openhikes.core.model

import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/**
 * The share card's shape: a story's 9:16, a feed's 4:5, or a square.
 *
 * The card used to be the screen's shape, which is no shape a picture is sent in: taller than a
 * story on a phone and landscape on a phone turned on its side, so the same walk left two devices
 * as two pictures, and the app that received one cropped it. A format is the same picture from
 * every device, and the hiker's choice of where it is going.
 *
 * The editor draws the card inset at whatever size fits ([cardSize]) and the export draws the same
 * card [PIXEL_WIDTH] pixels across ([pixelHeight]), so nothing here is a size in dp, only a ratio.
 * The entry names are stored in the remembered layout, so they are a storage contract.
 */
@Serializable
enum class WalkShareFormat(val rawValue: String, val ratio: String) {
    PORTRAIT("portrait", "4:5"),
    SQUARE("square", "1:1"),
    STORY("story", "9:16");

    /** Width over height. */
    val aspect: Double
        get() = when (this) {
            STORY -> STORY_WIDTH / STORY_HEIGHT
            PORTRAIT -> PORTRAIT_WIDTH / PORTRAIT_HEIGHT
            SQUARE -> 1.0
        }

    /** The exported picture's height in pixels, at [PIXEL_WIDTH] across. */
    val pixelHeight: Int
        get() = (PIXEL_WIDTH / aspect).roundToInt()

    /**
     * The largest card of this shape that fits [available], or [WalkShareSize.Zero] for a room with
     * no size yet.
     */
    fun cardSize(available: WalkShareSize): WalkShareSize {
        if (available.width <= 0.0 || available.height <= 0.0) return WalkShareSize.Zero
        val width = min(available.width, available.height * aspect)
        return WalkShareSize(width = width, height = width / aspect)
    }

    companion object {
        /** The exported picture's width in pixels, whatever its shape: what a story or a feed shows. */
        const val PIXEL_WIDTH = 1080

        /** The order the editor offers them in: tallest first, the card a hiker who never chooses gets. */
        val pickerOrder: List<WalkShareFormat> = listOf(STORY, PORTRAIT, SQUARE)

        private const val STORY_WIDTH = 9.0
        private const val STORY_HEIGHT = 16.0
        private const val PORTRAIT_WIDTH = 4.0
        private const val PORTRAIT_HEIGHT = 5.0
    }
}
