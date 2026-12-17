package app.openhikes.core.map

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.withClip
import app.openhikes.core.common.hikingroutes.OsmcSymbol
import app.openhikes.core.common.hikingroutes.OsmcSymbol.Shape

/**
 * The marks an `osmc:symbol` foreground names, drawn into a sign's frame with Android graphics
 * (`WaymarkShapes.swift` on iOS).
 *
 * Laid out on the sign's height, in thirds, quarters, sixths and eighths, after the drawings on the
 * OpenStreetMap wiki's *Key:osmc:symbol* page. A band or a stripe spans the sign however wide its
 * text made it; a shape (a dot, a diamond, a triangle) keeps to the square in its middle, so a wide
 * sign does not stretch it.
 */
internal object WaymarkShapePainter {
    private const val HALF = 2f
    private const val THIRD = 3f
    private const val QUARTER = 4f
    private const val SIXTH = 6f
    private const val EIGHTH = 8f
    private const val HALF_TURN = 180f

    /** The square in the middle of [frame], as tall as it. */
    fun square(frame: RectF): RectF {
        val half = frame.height() / HALF
        return RectF(frame.centerX() - half, frame.top, frame.centerX() + half, frame.bottom)
    }

    fun draw(canvas: Canvas, shape: Shape, color: Int, frame: RectF) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
            strokeJoin = Paint.Join.MITER
            strokeCap = Paint.Cap.BUTT
        }
        canvas.withClip(frame) {
            drawShape(this, shape, frame, paint)
        }
    }

    private fun drawShape(canvas: Canvas, shape: Shape, frame: RectF, paint: Paint) {
        val side = frame.height()
        val box = square(frame)
        when (shape) {
            Shape.BAR, Shape.STRIPE, Shape.CROSS, Shape.LOWER, Shape.RIGHT -> fillBands(canvas, shape, frame, paint)
            Shape.SLASH, Shape.BACKSLASH, Shape.X_SHAPE -> strokeDiagonals(canvas, shape, frame, paint)
            Shape.DOT -> canvas.drawOval(box.insetBy(side / QUARTER), paint)
            Shape.CIRCLE -> canvas.drawOval(box.insetBy(side / QUARTER), paint.stroked(side / EIGHTH))
            Shape.DIAMOND, Shape.DIAMOND_LINE, Shape.DIAMOND_LEFT, Shape.DIAMOND_RIGHT ->
                drawDiamond(canvas, shape, box, paint)
            Shape.RED_DIAMOND -> {
                drawDiamond(canvas, Shape.DIAMOND, box, paint)
                paint.color = HikingRouteSignRenderer.paintColor(OsmcSymbol.Paint.RED)
                drawDiamond(canvas, Shape.DIAMOND_RIGHT, box, paint)
            }
            Shape.RECTANGLE -> canvas.drawRect(box.insetBy(side / QUARTER), paint)
            Shape.RECTANGLE_LINE -> canvas.drawRect(box.insetBy(side / QUARTER), paint.stroked(side / EIGHTH))
            Shape.TRIANGLE, Shape.TRIANGLE_LINE, Shape.TRIANGLE_TURNED, Shape.POINTER, Shape.CORNER ->
                drawTriangle(canvas, shape, box, paint)
            Shape.L_SHAPE, Shape.TURNED_T, Shape.FORK, Shape.ARCH -> strokeFigure(canvas, shape, box, paint)
        }
    }

    private fun fillBands(canvas: Canvas, shape: Shape, frame: RectF, paint: Paint) {
        val side = frame.height()
        when (shape) {
            Shape.BAR -> canvas.drawRect(
                frame.left,
                frame.top + side / THIRD,
                frame.right,
                frame.top + 2 * side / THIRD,
                paint
            )
            Shape.STRIPE -> canvas.drawRect(
                frame.centerX() - side / SIXTH,
                frame.top,
                frame.centerX() + side / SIXTH,
                frame.bottom,
                paint
            )
            Shape.CROSS -> {
                canvas.drawRect(
                    frame.left,
                    frame.centerY() - side / EIGHTH,
                    frame.right,
                    frame.centerY() + side / EIGHTH,
                    paint
                )
                canvas.drawRect(
                    frame.centerX() - side / EIGHTH,
                    frame.top,
                    frame.centerX() + side / EIGHTH,
                    frame.bottom,
                    paint
                )
            }
            Shape.LOWER -> canvas.drawRect(frame.left, frame.centerY(), frame.right, frame.bottom, paint)
            else -> canvas.drawRect(frame.centerX(), frame.top, frame.right, frame.bottom, paint)
        }
    }

    private fun strokeDiagonals(canvas: Canvas, shape: Shape, frame: RectF, paint: Paint) {
        paint.stroked(frame.height() / QUARTER)
        if (shape != Shape.BACKSLASH) canvas.drawLine(frame.left, frame.bottom, frame.right, frame.top, paint)
        if (shape != Shape.SLASH) canvas.drawLine(frame.left, frame.top, frame.right, frame.bottom, paint)
    }

    private fun drawDiamond(canvas: Canvas, shape: Shape, box: RectF, paint: Paint) {
        val inset = box.height() / EIGHTH
        val path = Path().apply {
            moveTo(box.centerX(), box.top + inset)
            when (shape) {
                Shape.DIAMOND_LEFT -> lineTo(box.left + inset, box.centerY())
                Shape.DIAMOND_RIGHT -> lineTo(box.right - inset, box.centerY())
                else -> {
                    lineTo(box.right - inset, box.centerY())
                    lineTo(box.centerX(), box.bottom - inset)
                    lineTo(box.left + inset, box.centerY())
                }
            }
            if (shape == Shape.DIAMOND_LEFT || shape == Shape.DIAMOND_RIGHT) lineTo(box.centerX(), box.bottom - inset)
            close()
        }
        canvas.drawPath(path, if (shape == Shape.DIAMOND_LINE) paint.stroked(box.height() / EIGHTH) else paint)
    }

    private fun drawTriangle(canvas: Canvas, shape: Shape, box: RectF, paint: Paint) {
        val inner = box.insetBy(box.height() / SIXTH)
        val corners = when (shape) {
            Shape.TRIANGLE_TURNED -> listOf(
                inner.left to inner.top,
                inner.right to inner.top,
                inner.centerX() to inner.bottom
            )
            Shape.POINTER -> listOf(inner.left to inner.top, inner.right to inner.centerY(), inner.left to inner.bottom)
            Shape.CORNER -> listOf(box.left to box.top, box.centerX() to box.top, box.left to box.centerY())
            else -> listOf(inner.centerX() to inner.top, inner.right to inner.bottom, inner.left to inner.bottom)
        }
        val path = Path().apply {
            moveTo(corners[0].first, corners[0].second)
            for ((x, y) in corners.drop(1)) lineTo(x, y)
            close()
        }
        canvas.drawPath(path, if (shape == Shape.TRIANGLE_LINE) paint.stroked(box.height() / EIGHTH) else paint)
    }

    private fun strokeFigure(canvas: Canvas, shape: Shape, box: RectF, paint: Paint) {
        val inner = box.insetBy(box.height() / SIXTH)
        paint.stroked(box.height() / SIXTH)
        val path = Path()
        when (shape) {
            Shape.L_SHAPE -> {
                path.moveTo(inner.left + inner.width() / QUARTER, inner.top)
                path.lineTo(inner.left + inner.width() / QUARTER, inner.bottom)
                path.lineTo(inner.right, inner.bottom)
            }
            Shape.TURNED_T -> {
                path.moveTo(inner.centerX(), inner.top)
                path.lineTo(inner.centerX(), inner.bottom)
                path.moveTo(inner.left, inner.bottom)
                path.lineTo(inner.right, inner.bottom)
            }
            Shape.FORK -> {
                path.moveTo(inner.centerX(), inner.bottom)
                path.lineTo(inner.centerX(), inner.centerY())
                path.moveTo(inner.left, inner.top)
                path.lineTo(inner.centerX(), inner.centerY())
                path.lineTo(inner.right, inner.top)
            }
            else -> {
                // An arch over the top: half a circle standing on the inner square's foot.
                val radius = inner.width() / HALF
                val circle = RectF(
                    inner.centerX() - radius,
                    inner.bottom - radius,
                    inner.centerX() + radius,
                    inner.bottom + radius
                )
                path.arcTo(circle, HALF_TURN, HALF_TURN)
            }
        }
        canvas.drawPath(path, paint)
    }

    private fun RectF.insetBy(amount: Float): RectF =
        RectF(left + amount, top + amount, right - amount, bottom - amount)

    private fun Paint.stroked(width: Float): Paint = apply {
        style = Paint.Style.STROKE
        strokeWidth = width
    }
}
