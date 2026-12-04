package app.openhikes.feature.walks

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareStep
import app.openhikes.core.model.WalkShareWidget

/**
 * Active stage within [WalkShareRoute]: photo selection first, then the interactive card editor.
 */
enum class WalkShareStage {
    PICKER,
    EDITOR
}

/**
 * Immutable UI state for the walk share flow (photo chooser and interactive card editor).
 */
@Immutable
data class WalkShareUiState(
    val hikeId: HikeId,
    val walkId: String,
    val hikeTitle: String = "",
    val tintHex: String = RouteTint.DEFAULT_HEX,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val isRouteReady: Boolean = false,
    val isMissingWalk: Boolean = false,
    val offeredPhotos: List<HikePhoto> = emptyList(),
    val stage: WalkShareStage = WalkShareStage.PICKER,
    val editorPhoto: ImageBitmap? = null,
    val editorPhotoSize: WalkShareSize = WalkShareSize.Zero,
    val figures: WalkShareFigures? = null,
    val shape: WalkShareRouteShape = WalkShareRouteShape.Empty,
    val layout: WalkShareLayout = WalkShareLayout.Standard,
    val photoFrame: WalkSharePhotoFrame = WalkSharePhotoFrame(),
    val selectedWidget: WalkShareWidget? = null,
    val canvasSize: WalkShareSize = WalkShareSize.Zero,
    val isLoadingPhoto: Boolean = false,
    val photoLoadFailed: Boolean = false,
    val isExporting: Boolean = false,
    val exportFailed: Boolean = false,
    val pendingSharePhoto: PreparedSharePhoto? = null,
    val announcementEvent: WalkShareAnnouncement? = null
) {
    val isPickerInteractive: Boolean
        get() = isRouteReady && !isLoadingPhoto

    val canShare: Boolean
        get() = stage == WalkShareStage.EDITOR &&
            editorPhoto != null &&
            figures != null &&
            canvasSize.width > 0.0 &&
            canvasSize.height > 0.0 &&
            !isExporting
}

/**
 * One-shot accessibility placement feedback posted after a TalkBack step/center/rescale action.
 */
@Immutable
data class WalkShareAnnouncement(
    val token: Long,
    val widget: WalkShareWidget,
    val centerFraction: WalkSharePoint,
    val scale: Double
)

/**
 * User events dispatched from [WalkSharePickerScreen] and [WalkShareEditorScreen] into
 * [WalkShareViewModel].
 */
sealed interface WalkShareAction {
    data class SelectHikePhoto(val photo: HikePhoto) : WalkShareAction

    data class SelectLibraryPhoto(val uriString: String) : WalkShareAction

    data class SelectLibraryBytes(val bytes: ByteArray) : WalkShareAction {
        override fun equals(other: Any?): Boolean = this === other ||
            (other is SelectLibraryBytes && bytes.contentEquals(other.bytes))

        override fun hashCode(): Int = bytes.contentHashCode()
    }

    data object PhotoPickFailed : WalkShareAction

    data object DismissPhotoLoadError : WalkShareAction

    data object BackToPicker : WalkShareAction

    data class SetCanvasSize(val size: WalkShareSize) : WalkShareAction

    data class SelectWidget(val widget: WalkShareWidget?) : WalkShareAction

    data class PlaceWidget(val widget: WalkShareWidget, val center: WalkSharePoint) : WalkShareAction

    data class ResizeWidget(val widget: WalkShareWidget, val scale: Double, val boxSize: WalkShareSize) :
        WalkShareAction

    data class SetBoxStyle(val widget: WalkShareWidget, val style: WalkShareBoxStyle) : WalkShareAction

    data class SetLineColor(val color: WalkShareLineColor) : WalkShareAction

    data class ToggleStat(val stat: WalkShareStat) : WalkShareAction

    data class SetPhotoFrame(val frame: WalkSharePhotoFrame) : WalkShareAction

    data class StepWidget(val widget: WalkShareWidget, val step: WalkShareStep, val boxSize: WalkShareSize) :
        WalkShareAction

    data class CenterWidget(val widget: WalkShareWidget, val boxSize: WalkShareSize) : WalkShareAction

    data class RescaleWidget(
        val widget: WalkShareWidget,
        val larger: Boolean,
        val boxSize: WalkShareSize,
        val currentScale: Double? = null
    ) : WalkShareAction

    data class StepPhoto(val step: WalkShareStep) : WalkShareAction

    data class ZoomPhoto(val zoomIn: Boolean) : WalkShareAction

    data object ShareCard : WalkShareAction

    data object ConsumeSharePhoto : WalkShareAction

    data object DismissExportError : WalkShareAction

    data class ConsumeAnnouncement(val token: Long) : WalkShareAction
}
