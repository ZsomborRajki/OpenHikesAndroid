package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareMapTrack
import app.openhikes.core.model.WalkShareMapView
import app.openhikes.core.model.WalkShareSize
import kotlin.math.ceil

/**
 * Draws the trail onto a real map picture for a share card, exactly where the map shows the ground
 * it crosses: [WalkShareMapView] places each coordinate as MapLibre drew it, flat and north up.
 *
 * The line is the poster's (one line per walked run, nothing across a pause or a GPX break, faint
 * where the walk did not cover it), in the hike's own color with a white edge, as iOS draws a trail
 * on its map: the edge keeps it apart from a light map and a dark one alike.
 */
internal object WalkShareMapPictureComposer {
    /** Points closer than this to the last one drawn, in card units, are left out. */
    private const val MINIMUM_STEP = 0.75

    /** A full-color copy of [map] with [track] on it, [map]'s own size. Off the main thread. */
    fun compose(map: Bitmap, view: WalkShareMapView, track: WalkShareMapTrack, tintArgb: Int): Bitmap {
        val picture = createBitmap(map.width, map.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        canvas.drawBitmap(map, null, Rect(0, 0, map.width, map.height), Paint(Paint.FILTER_BITMAP_FLAG))
        val factor = map.width / view.card.width
        WalkShareTrailPainter.draw(
            canvas = canvas,
            trail = view.place(track.lines, factor, MINIMUM_STEP * factor),
            walked = view.place(track.walked, factor, MINIMUM_STEP * factor),
            colors = WalkShareTrailColors(lineArgb = tintArgb, casingArgb = Color.WHITE),
            stroke = WalkShareTrailStroke.Poster,
            metric = WalkShareLayout.unit(WalkShareSize(map.width.toDouble(), map.height.toDouble())).toFloat()
        )
        return picture
    }
}

/**
 * Prints a real map's credit across the top of a share card, over everything else on it, so no box
 * moved there can hide it: the picture leaves the app, and its credit has to go with it. White on a
 * dark band, which reads on a light map and a dark one.
 *
 * The text is the card's smallest, the figures' captions' size ([WalkShareCardMetrics.STATS_LABEL_SIZE]):
 * measured on the 1080-pixel picture shrunk to a 260 dp chat bubble on a 2.625x phone and sent as a
 * JPEG at quality 70, it keeps every letter apart, where 7 units ran "rn" into "m". The band is three
 * lines and 47 units deep on every shape (402 units across), within [WalkShareMapView.CREDIT_DEPTH],
 * which the trail on the map stays below.
 */
internal object WalkShareMapCreditPainter {
    const val TEXT_SIZE = WalkShareCardMetrics.STATS_LABEL_SIZE
    private const val MARGIN = 8f
    private const val PADDING_X = 6f
    private const val PADDING_Y = 3f
    private const val CORNER = 5f
    private const val BAND_OPACITY = 0.65f
    private const val TEXT_OPACITY = 0.95f
    private const val HALF = 2f

    /** Draws [credit] on a canvas scaled to the reference [card]. */
    fun draw(canvas: Canvas, credit: String, card: WalkShareSize) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            textSize = TEXT_SIZE
            color = withAlpha(Color.WHITE, TEXT_OPACITY)
        }
        val room = (card.width - HALF * (MARGIN + PADDING_X)).toFloat().coerceAtLeast(1f)
        val widest = credit.lines().maxOf { paint.measureText(it) }
        val width = ceil(minOf(room, widest)).toInt().coerceAtLeast(1)
        val layout = StaticLayout.Builder.obtain(credit, 0, credit.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
        var textWidth = 0f
        for (line in 0 until layout.lineCount) textWidth = maxOf(textWidth, layout.getLineWidth(line))
        val bandWidth = textWidth + HALF * PADDING_X
        val left = (card.width.toFloat() - bandWidth) / HALF
        val band = RectF(left, MARGIN, left + bandWidth, MARGIN + layout.height + HALF * PADDING_Y)
        canvas.drawRoundRect(
            band,
            CORNER,
            CORNER,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(Color.BLACK, BAND_OPACITY) }
        )
        canvas.withTranslation((card.width.toFloat() - width) / HALF, MARGIN + PADDING_Y) { layout.draw(this) }
    }
}
