package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.graphics.createBitmap
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkShareMapCredit
import app.openhikes.core.model.WalkShareMapTrack
import app.openhikes.core.model.WalkShareMapView
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import com.android.tools.screenshot.PreviewTest
import java.time.ZoneId

@PreviewTest
@Preview(name = "Walk Share Story Light", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkShareStoryLightPreview() {
    WalkSharePreviewHost(darkTheme = false)
}

@PreviewTest
@Preview(name = "Walk Share Story Dark", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkShareStoryDarkPreview() {
    WalkSharePreviewHost(darkTheme = true)
}

@PreviewTest
@Preview(name = "Walk Share Portrait Stats Controls", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkSharePortraitStatsControlsPreview() {
    WalkSharePreviewHost(
        layout = WalkShareLayout.Standard.copy(format = WalkShareFormat.PORTRAIT),
        selectedWidget = WalkShareWidget.STATS
    )
}

@PreviewTest
@Preview(name = "Walk Share Square Route Controls", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkShareSquareRouteControlsPreview() {
    WalkSharePreviewHost(
        layout = WalkShareLayout.Standard.copy(
            format = WalkShareFormat.SQUARE,
            statsStyle = WalkShareBoxStyle.CARD,
            routeStyle = WalkShareBoxStyle.CARD,
            lineColor = WalkShareLineColor.TRAIL
        ),
        selectedWidget = WalkShareWidget.ROUTE
    )
}

@PreviewTest
@Preview(name = "Walk Share Map", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkShareMapPreview() {
    WalkSharePreviewHost(onMap = true)
}

@PreviewTest
@Preview(name = "Walk Share Real Light Map Dark Theme", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkShareRealLightMapPreview() {
    WalkSharePreviewHost(darkTheme = true, onMap = true, realMap = PreviewMapLook.LIGHT)
}

@PreviewTest
@Preview(name = "Walk Share Real Dark Map Light Theme", showBackground = true, widthDp = 411, heightDp = 891)
@Composable
fun WalkShareRealDarkMapPreview() {
    WalkSharePreviewHost(
        layout = WalkShareLayout.Standard.copy(format = WalkShareFormat.SQUARE, statsStyle = WalkShareBoxStyle.CARD),
        onMap = true,
        realMap = PreviewMapLook.DARK
    )
}

@PreviewTest
@Preview(name = "Walk Share Landscape", showBackground = true, widthDp = 891, heightDp = 411)
@Composable
fun WalkShareLandscapePreview() {
    WalkSharePreviewHost()
}

@PreviewTest
@Preview(name = "Walk Share Large Font 200%", showBackground = true, widthDp = 411, heightDp = 891, fontScale = 2f)
@Composable
fun WalkShareLargeFontPreview() {
    WalkSharePreviewHost(selectedWidget = WalkShareWidget.ROUTE)
}

@PreviewTest
@Preview(name = "Walk Share Profile Long Title", showBackground = true, widthDp = 411, heightDp = 891, fontScale = 2f)
@Composable
fun WalkShareProfileLongTitlePreview() {
    WalkSharePreviewHost(
        layout = WalkShareLayout.Standard.copy(
            format = WalkShareFormat.PORTRAIT,
            statsStyle = WalkShareBoxStyle.CARD,
            elevationStyle = WalkShareBoxStyle.CARD,
            hidden = emptySet()
        ),
        selectedWidget = WalkShareWidget.ELEVATION,
        title = "Rundwanderung über den Hohen Göll und das Purtschellerhaus zum Kehlsteinhaus"
    )
}

private val PreviewElevation = WalkShareElevationShape(
    profile = listOf(
        listOf(
            WalkSharePoint(0.0, 0.9),
            WalkSharePoint(0.2, 0.55),
            WalkSharePoint(0.38, 0.2),
            WalkSharePoint(0.45, 0.3)
        ),
        listOf(
            WalkSharePoint(0.52, 0.25),
            WalkSharePoint(0.6, 0.0),
            WalkSharePoint(0.8, 0.5),
            WalkSharePoint(1.0, 1.0)
        )
    ),
    walked = listOf(0.0..0.68)
)

private val PreviewShape = WalkShareRouteShape(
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
)

private const val PREVIEW_TINT_ARGB = 0xFF2E7D32.toInt()

@Composable
private fun WalkSharePreviewHost(
    darkTheme: Boolean = false,
    layout: WalkShareLayout = WalkShareLayout.Standard,
    selectedWidget: WalkShareWidget? = null,
    onMap: Boolean = false,
    realMap: PreviewMapLook? = null,
    title: String = "Thumsee Loop"
) {
    val picture = remember(onMap, realMap, layout.format) {
        if (onMap && realMap != null) {
            val view = requireNotNull(WalkShareMapView.around(PreviewTrack, layout.format))
            WalkShareMapPictureComposer.compose(
                createPreviewMap(layout.format, realMap),
                view,
                PreviewTrack,
                PREVIEW_TINT_ARGB
            )
        } else if (onMap) {
            WalkShareMapPosterRenderer.render(PreviewShape, PREVIEW_TINT_ARGB, layout.format)
        } else {
            createPreviewMountainPhoto()
        }
    }
    val hikeId = HikeId("preview-thumsee")
    OpenHikesTheme(darkTheme = darkTheme, dynamicColor = false) {
        WalkShareScreen(
            uiState = WalkShareUiState(
                hikeId = hikeId,
                walkId = "preview-walk",
                hikeTitle = "Thumsee Loop",
                tintHex = "#2E7D32",
                distanceUnit = DistanceUnit.METRIC,
                isRouteReady = true,
                offeredPhotos = listOf(
                    HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_767_269_000_000L),
                    HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 1_767_270_000_000L),
                    HikePhoto(id = "p3", hikeId = hikeId, capturedAtEpochMillis = 1_767_271_000_000L)
                ),
                picture = picture.asImageBitmap(),
                pictureSize = WalkShareSize(width = picture.width.toDouble(), height = picture.height.toDouble()),
                pictureSource = if (onMap) WalkSharePictureSource.Map else WalkSharePictureSource.Photo("p1"),
                mapFormat = if (onMap) layout.format else null,
                mapCredit = realMap?.let {
                    WalkShareMapCredit.text(MapAttribution.forOpenHikes(showsHikingRoutes = false))
                },
                figures = WalkShareFigures(
                    title = title,
                    walkedMeters = 5_420.0,
                    activeSeconds = 5_400.0,
                    ascentMeters = 240.0,
                    descentMeters = 240.0,
                    completion = 0.68,
                    startedAtEpochMillis = 1_767_268_800_000L
                ),
                shape = PreviewShape,
                elevation = PreviewElevation,
                layout = layout,
                selectedWidget = selectedWidget
            ),
            loadThumbnailBytes = { null },
            onPickFromLibrary = {},
            onAction = {},
            onClose = {},
            zoneId = ZoneId.of("UTC")
        )
    }
}

private const val PREVIEW_ROAD_WIDTH = 14

/** The look of a stand-in map: no map is drawn in a screenshot test. */
private enum class PreviewMapLook(val ground: Int, val water: Int, val road: Int) {
    LIGHT(ground = 0xFFEEEBE3.toInt(), water = 0xFFAAD3DF.toInt(), road = 0xFFFFFFFF.toInt()),
    DARK(ground = 0xFF22262B.toInt(), water = 0xFF1B3A4B.toInt(), road = 0xFF4A4F57.toInt())
}

/** A loop by a lake, a few kilometers across. */
private val PreviewTrack = WalkShareMapTrack(
    lines = listOf(
        listOf(
            GeoCoordinate(47.580, 10.700),
            GeoCoordinate(47.595, 10.712),
            GeoCoordinate(47.610, 10.735),
            GeoCoordinate(47.602, 10.760)
        ),
        listOf(
            GeoCoordinate(47.596, 10.758),
            GeoCoordinate(47.585, 10.740),
            GeoCoordinate(47.578, 10.705)
        )
    ),
    walked = listOf(
        listOf(
            GeoCoordinate(47.580, 10.700),
            GeoCoordinate(47.595, 10.712),
            GeoCoordinate(47.610, 10.735)
        )
    )
)

/**
 * A flat stand-in map the export's size: ground, a lake and two roads. Every edge is upright or
 * level, since macOS and Linux smooth a slanted one differently, enough to fail the comparison.
 */
private fun createPreviewMap(format: WalkShareFormat, look: PreviewMapLook): Bitmap {
    val width = WalkShareFormat.PIXEL_WIDTH
    val height = format.pixelHeight
    val bitmap = createBitmap(width, height, Bitmap.Config.RGB_565)
    val canvas = Canvas(bitmap)
    canvas.drawColor(look.ground)
    val water = Paint().apply { color = look.water }
    canvas.drawRect(Rect(width * 7 / 20, height * 19 / 50, width * 7 / 10, height / 2), water)
    val road = Paint().apply { color = look.road }
    canvas.drawRect(Rect(0, height / 4, width, height / 4 + PREVIEW_ROAD_WIDTH), road)
    canvas.drawRect(Rect(width / 5, 0, width / 5 + PREVIEW_ROAD_WIDTH, height), road)
    return bitmap
}

private fun createPreviewMountainPhoto(): Bitmap {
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
    return bitmap
}
