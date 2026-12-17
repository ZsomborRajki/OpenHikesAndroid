package app.openhikes.feature.walks

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import app.openhikes.core.designsystem.icon.OpenHikesIcons

/**
 * The launcher icon as the share card's signature draws it: the launcher's own foreground on its
 * ground, cut to a rounded square, so the signature is the icon a viewer would look for and changes
 * when it does.
 *
 * An adaptive icon's foreground is 108 units with the middle 72 shown, so it is drawn a quarter of
 * the mark's side past each edge. Nothing is clipped: the foreground's drawing lies inside the part
 * that is shown.
 */
internal class WalkShareAppMark(private val foreground: Drawable, groundArgb: Int) : Drawable() {
    private val ground = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = groundArgb }

    override fun draw(canvas: Canvas) {
        val area = bounds
        if (area.isEmpty) return
        val corner = area.width() * CORNER_SHARE
        canvas.drawRoundRect(RectF(area), corner, corner, ground)
        val overhangX = area.width() / OVERHANG_DIVISOR
        val overhangY = area.height() / OVERHANG_DIVISOR
        foreground.setBounds(
            area.left - overhangX,
            area.top - overhangY,
            area.right + overhangX,
            area.bottom + overhangY
        )
        foreground.draw(canvas)
    }

    override fun setAlpha(alpha: Int) {
        ground.alpha = alpha
        foreground.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        ground.colorFilter = colorFilter
        foreground.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        /** A launcher's rounded square: its corner as a share of its side. */
        private const val CORNER_SHARE = 16.6f / 72f

        /** (108 − 72) / 2 of 72: the foreground's overhang on each side, as a divisor of the side. */
        private const val OVERHANG_DIVISOR = 4

        /** The mark for [context], or `null` where the launcher's foreground cannot be loaded. */
        fun create(context: Context): Drawable? {
            val foreground = ContextCompat.getDrawable(context, OpenHikesIcons.LauncherForeground)?.mutate()
                ?: return null
            return WalkShareAppMark(foreground, ContextCompat.getColor(context, OpenHikesIcons.LauncherBackground))
        }
    }
}
