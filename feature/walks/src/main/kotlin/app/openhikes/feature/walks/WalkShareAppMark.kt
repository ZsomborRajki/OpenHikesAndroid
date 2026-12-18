package app.openhikes.feature.walks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import kotlin.math.max

/**
 * The launcher icon as the share card's signature draws it: the launcher's own two layers, cut to a
 * rounded square, so the signature is the icon a viewer would look for and changes when it does.
 *
 * An adaptive icon's layers are 108 units with the middle 72 shown, so each is drawn a quarter of
 * the mark's side past each edge and only that middle is kept.
 *
 * The layers are pictures several times the mark's size. They are drawn at their own size first and
 * that is halved until it is under twice the mark's: a halving averages every pixel, where one long
 * reduction steps over most of them and breaks a line as thin as the sphere's rim.
 */
internal class WalkShareAppMark(private val background: Drawable, private val foreground: Drawable) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val placement = Matrix()
    private var picture: Bitmap? = null

    override fun onBoundsChange(bounds: Rect) {
        picture?.recycle()
        picture = if (bounds.isEmpty) null else shownMiddle(bounds.width(), bounds.height())
        paint.shader = picture?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    }

    override fun draw(canvas: Canvas) {
        val area = bounds
        val picture = picture ?: return
        placement.setScale(area.width().toFloat() / picture.width, area.height().toFloat() / picture.height)
        placement.postTranslate(area.left.toFloat(), area.top.toFloat())
        paint.shader?.setLocalMatrix(placement)
        val corner = area.width() * CORNER_SHARE
        canvas.drawRoundRect(RectF(area), corner, corner, paint)
    }

    /** The middle of both layers that a launcher shows, reduced toward a mark [width] by [height]. */
    private fun shownMiddle(width: Int, height: Int): Bitmap {
        val drawnWidth = max(width, max(background.intrinsicWidth, foreground.intrinsicWidth) * SHOWN / LAYER)
        val drawnHeight = max(height, max(background.intrinsicHeight, foreground.intrinsicHeight) * SHOWN / LAYER)
        var shown = createBitmap(drawnWidth, drawnHeight)
        val canvas = Canvas(shown)
        val overhangX = drawnWidth / OVERHANG_DIVISOR
        val overhangY = drawnHeight / OVERHANG_DIVISOR
        for (layer in arrayOf(background, foreground)) {
            layer.setBounds(-overhangX, -overhangY, drawnWidth + overhangX, drawnHeight + overhangY)
            layer.draw(canvas)
        }
        while (shown.width >= width * 2 && shown.height >= height * 2) {
            val halved = shown.scale(shown.width / 2, shown.height / 2)
            shown.recycle()
            shown = halved
        }
        return shown
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        /** A launcher's rounded square: its corner as a share of its side. */
        private const val CORNER_SHARE = 16.6f / 72f

        /** An adaptive icon layer's side, and the middle of it that is shown. */
        private const val LAYER = 108
        private const val SHOWN = 72

        /** (108 − 72) / 2 of 72: a layer's overhang on each side, as a divisor of the side. */
        private const val OVERHANG_DIVISOR = 4

        /** The mark for [context], or `null` where the launcher's layers cannot be loaded. */
        fun create(context: Context): Drawable? {
            val background = ContextCompat.getDrawable(context, OpenHikesIcons.LauncherBackground)?.mutate()
            val foreground = ContextCompat.getDrawable(context, OpenHikesIcons.LauncherForeground)?.mutate()
            return if (background != null && foreground != null) WalkShareAppMark(background, foreground) else null
        }
    }
}
