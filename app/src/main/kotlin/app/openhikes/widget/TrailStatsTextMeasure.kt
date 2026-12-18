package app.openhikes.widget

import android.graphics.Paint
import android.graphics.Typeface

/**
 * How wide one line of text comes out, in dp, set at [sizeDp] in [weight]: the one thing about its
 * text a home screen widget cannot ask the launcher, so [TrailStatsLayout] asks this instead.
 */
internal fun interface TrailStatsTextMeasure {
    fun widthDp(text: String, sizeDp: Float, weight: Weight): Float

    /** The weights the Trail Stats widget sets its text in. */
    enum class Weight(val value: Int) {
        NORMAL(value = 400),
        MEDIUM(value = 500),
        BOLD(value = 700)
    }
}

/**
 * Measures with the system's own sans-serif, in the app's process. The launcher draws the widget's
 * text in the same font on the same phone, so the width is what the launcher will need, give or
 * take the rounding [TrailStatsLayout] leaves room for.
 */
internal object PaintTextMeasure : TrailStatsTextMeasure {
    private val paints = TrailStatsTextMeasure.Weight.entries.associateWith { weight ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, weight.value, false) }
    }

    override fun widthDp(text: String, sizeDp: Float, weight: TrailStatsTextMeasure.Weight): Float {
        val paint = checkNotNull(paints[weight])
        // Measured at one pixel to the dp, so the width comes back in dp.
        return synchronized(paint) {
            paint.textSize = sizeDp
            paint.measureText(text)
        }
    }
}
