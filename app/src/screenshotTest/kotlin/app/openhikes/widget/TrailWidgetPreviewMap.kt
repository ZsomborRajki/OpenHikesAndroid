package app.openhikes.widget

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.core.graphics.createBitmap
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapAttribution

/** A lake, woods and a road stand in for the map. The device test exercises the actual tiles. */
@Composable
internal fun rememberPreviewMap(
    size: DpSize,
    plainFoot: TrailWidgetFoot,
    line: List<GeoCoordinate>,
    fix: GeoCoordinate?,
    dark: Boolean
): TrailWidgetMap = remember(size, plainFoot, line, fix, dark) {
    val credit = MapAttribution.forMapPictures.compactText
    val foot = plainFoot.withCredit(size.width.value, size.height.value, credit)
    val view = checkNotNull(foot.mapView(size, line, fix))
    val bitmap = createBitmap(300, 200)
    val canvas = Canvas(bitmap)
    canvas.drawColor(if (dark) 0xFF22262B.toInt() else 0xFFEEEBE3.toInt())
    val paint = Paint()
    paint.color = if (dark) 0xFF284034.toInt() else 0xFFC6DFBD.toInt()
    canvas.drawPath(
        Path().apply {
            moveTo(178f, 0f)
            lineTo(300f, 0f)
            lineTo(300f, 149f)
            lineTo(232f, 131f)
            lineTo(211f, 103f)
            lineTo(152f, 81f)
            lineTo(168f, 33f)
            close()
        },
        paint
    )
    paint.color = if (dark) 0xFF215275.toInt() else 0xFFAAD3DF.toInt()
    canvas.drawPath(
        Path().apply {
            moveTo(0f, 44f)
            lineTo(53f, 65f)
            lineTo(61f, 93f)
            lineTo(95f, 98f)
            lineTo(101f, 117f)
            lineTo(57f, 153f)
            lineTo(0f, 141f)
            close()
        },
        paint
    )
    paint.color = if (dark) 0xFF4A4F57.toInt() else android.graphics.Color.WHITE
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 3f
    canvas.drawPath(
        Path().apply {
            moveTo(96f, 200f)
            lineTo(127f, 144f)
            lineTo(102f, 81f)
            lineTo(40f, 0f)
            moveTo(127f, 144f)
            lineTo(196f, 130f)
            lineTo(300f, 166f)
        },
        paint
    )
    TrailWidgetMap(bitmap, view, credit, foot)
}
