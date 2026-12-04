package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.graphics.createBitmap
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import com.android.tools.screenshot.PreviewTest
import java.time.ZoneId

@PreviewTest
@Preview(name = "Walk Share Picker Light", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkSharePickerLightPreview() {
    WalkSharePickerPreviewHost(darkTheme = false)
}

@PreviewTest
@Preview(name = "Walk Share Picker Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkSharePickerDarkPreview() {
    WalkSharePickerPreviewHost(darkTheme = true)
}

@PreviewTest
@Preview(name = "Walk Share Editor Standard", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkShareEditorStandardPreview() {
    WalkShareEditorPreviewHost(selectedWidget = null, layout = WalkShareLayout.Standard)
}

@PreviewTest
@Preview(name = "Walk Share Editor Stats Controls", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkShareEditorStatsControlsPreview() {
    WalkShareEditorPreviewHost(
        selectedWidget = WalkShareWidget.STATS,
        layout = WalkShareLayout.Standard
    )
}

@PreviewTest
@Preview(name = "Walk Share Editor Route Controls", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkShareEditorRouteControlsPreview() {
    WalkShareEditorPreviewHost(
        selectedWidget = WalkShareWidget.ROUTE,
        layout = WalkShareLayout.Standard.copy(
            statsStyle = WalkShareBoxStyle.BARE,
            routeStyle = WalkShareBoxStyle.CARD,
            lineColor = WalkShareLineColor.TRAIL
        )
    )
}

@PreviewTest
@Preview(name = "Walk Share Editor Landscape", showBackground = true, widthDp = 891, heightDp = 411)
@Composable
fun WalkShareEditorLandscapePreview() {
    WalkShareEditorPreviewHost(
        selectedWidget = null,
        layout = WalkShareLayout.Standard,
        canvasSize = WalkShareSize(width = 891.0, height = 411.0)
    )
}

@Composable
private fun WalkSharePickerPreviewHost(darkTheme: Boolean) {
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        Surface {
            WalkSharePickerScreen(
                uiState = WalkShareUiState(
                    hikeId = HikeId("preview-thumsee"),
                    walkId = "preview-walk",
                    hikeTitle = "Thumsee Loop",
                    isRouteReady = true,
                    offeredPhotos = listOf(
                        HikePhoto(id = "p1", hikeId = HikeId("preview-thumsee"), capturedAtEpochMillis = 1_767_269_000_000L),
                        HikePhoto(id = "p2", hikeId = HikeId("preview-thumsee"), capturedAtEpochMillis = 1_767_270_000_000L),
                        HikePhoto(id = "p3", hikeId = HikeId("preview-thumsee"), capturedAtEpochMillis = 1_767_271_000_000L)
                    )
                ),
                loadThumbnailBytes = { null },
                onPickFromLibrary = {},
                onSelectPhoto = {},
                onDismissLoadError = {},
                onClose = {}
            )
        }
    }
}

@Composable
private fun WalkShareEditorPreviewHost(
    selectedWidget: WalkShareWidget?,
    layout: WalkShareLayout,
    canvasSize: WalkShareSize = WalkShareSize(width = 411.0, height = 891.0)
) {
    val backdrop = remember { createPreviewMountainPhoto() }
    OpenHikesTheme(darkTheme = false, dynamicColor = false) {
        WalkShareEditorScreen(
            uiState = WalkShareUiState(
                hikeId = HikeId("preview-thumsee"),
                walkId = "preview-walk",
                hikeTitle = "Thumsee Loop",
                tintHex = "#2E7D32",
                distanceUnit = DistanceUnit.METRIC,
                isRouteReady = true,
                stage = WalkShareStage.EDITOR,
                editorPhoto = backdrop,
                editorPhotoSize = WalkShareSize(width = 600.0, height = 800.0),
                figures = WalkShareFigures(
                    title = "Thumsee Loop",
                    walkedMeters = 5_420.0,
                    activeSeconds = 5_400.0,
                    ascentMeters = 240.0,
                    descentMeters = 240.0,
                    completion = 0.68,
                    startedAtEpochMillis = 1_767_268_800_000L
                ),
                shape = WalkShareRouteShape(
                    trail = listOf(
                        listOf(
                            WalkSharePoint(0.10, 0.85),
                            WalkSharePoint(0.28, 0.55),
                            WalkSharePoint(0.55, 0.20),
                            WalkSharePoint(0.85, 0.45),
                            WalkSharePoint(0.70, 0.82),
                            WalkSharePoint(0.15, 0.88)
                        )
                    ),
                    walked = listOf(
                        listOf(
                            WalkSharePoint(0.10, 0.85),
                            WalkSharePoint(0.28, 0.55),
                            WalkSharePoint(0.55, 0.20),
                            WalkSharePoint(0.85, 0.45)
                        )
                    )
                ),
                layout = layout,
                selectedWidget = selectedWidget,
                canvasSize = canvasSize
            ),
            onAction = {},
            zoneId = ZoneId.of("UTC")
        )
    }
}

private fun createPreviewMountainPhoto(): ImageBitmap {
    val width = 600
    val height = 800
    val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val skyPaint = Paint().apply {
        shader = LinearGradient(
            0f,
            0f,
            0f,
            height.toFloat(),
            intArrayOf(0xFF1F4E79.toInt(), 0xFF5B8FA8.toInt(), 0xFF8EB8A5.toInt(), 0xFF284635.toInt()),
            floatArrayOf(0f, 0.45f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
    }
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), skyPaint)

    val farRidge = Path().apply {
        moveTo(0f, 520f)
        lineTo(140f, 360f)
        lineTo(290f, 440f)
        lineTo(440f, 300f)
        lineTo(600f, 450f)
        lineTo(600f, 800f)
        lineTo(0f, 800f)
        close()
    }
    canvas.drawPath(farRidge, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF314D4A.toInt() })

    val nearRidge = Path().apply {
        moveTo(0f, 610f)
        lineTo(210f, 460f)
        lineTo(390f, 560f)
        lineTo(600f, 490f)
        lineTo(600f, 800f)
        lineTo(0f, 800f)
        close()
    }
    canvas.drawPath(nearRidge, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1D3528.toInt() })
    return bitmap.asImageBitmap()
}
