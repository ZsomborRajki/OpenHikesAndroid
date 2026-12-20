package app.openhikes.feature.walks

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareElevationShape
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareGround
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WalkShareMapTrack
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareStep
import app.openhikes.core.model.WalkShareWidget

/**
 * Where a share card's picture came from, which the picture strip marks as chosen.
 */
sealed interface WalkSharePictureSource {
    /** The trail drawn on the card's own shape — see [app.openhikes.core.model.WalkShareMapPoster]. */
    data object Map : WalkSharePictureSource

    /** A picture from the photo library that the app never filed. */
    data object Library : WalkSharePictureSource

    /** One of the hike's own photographs, by its id. */
    data class Photo(val id: String) : WalkSharePictureSource
}

/**
 * Immutable UI state for the walk share card editor: the card in its chosen shape, the pictures it
 * can be drawn on in a strip beside it, and the boxes arranged on it.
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
    val picture: ImageBitmap? = null,
    val pictureSize: WalkShareSize = WalkShareSize.Zero,
    val pictureSource: WalkSharePictureSource? = null,
    val loadingSource: WalkSharePictureSource? = null,
    val mapFormat: WalkShareFormat? = null,
    /** The credit the picture carries when it is a real map, printed on the card; `null` otherwise. */
    val mapCredit: String? = null,
    val figures: WalkShareFigures? = null,
    val shape: WalkShareRouteShape = WalkShareRouteShape.Empty,
    val elevation: WalkShareElevationShape = WalkShareElevationShape.Empty,
    /** The trail as coordinates, which a real map is drawn under. */
    val mapTrack: WalkShareMapTrack = WalkShareMapTrack.Empty,
    /** Which OpenHikes map a real map picture is drawn in, after the hiker's own map. */
    val mapLook: WalkShareMapLook = WalkShareMapLook.LIGHT,
    /** How bright the picture is, which the figures' card backing is darkened for. */
    val ground: WalkShareGround? = null,
    val layout: WalkShareLayout = WalkShareLayout.Standard,
    val photoFrame: WalkSharePhotoFrame = WalkSharePhotoFrame(),
    val selectedWidget: WalkShareWidget? = null,
    val canvasSize: WalkShareSize = WalkShareSize.Zero,
    val photoLoadFailed: Boolean = false,
    val isExporting: Boolean = false,
    val exportFailed: Boolean = false,
    val pendingSharePhoto: PreparedSharePhoto? = null,
    val announcementEvent: WalkShareAnnouncement? = null
) {
    /** Whether the card is on the trail's map, which is drawn to its shape and never moved. */
    val isMapPicture: Boolean
        get() = mapFormat != null

    /** Whether the picture can be moved and zoomed under the card: a photograph can, a map cannot. */
    val canFramePicture: Boolean
        get() = picture != null && !isMapPicture

    /** Whether the route box is drawn: there is a trail to draw, and no map drawing it already. */
    val isRouteShown: Boolean
        get() = shape.trail.isNotEmpty() && !isMapPicture

    /**
     * The boxes with something to draw on this card: a trail with no heights has no profile, and a
     * map draws the route already. The Layout menu offers only these.
     */
    val availableBoxes: Set<WalkShareWidget>
        get() = WalkShareBoxes.availableBoxes(hasRoute = isRouteShown, hasElevation = !elevation.isEmpty)

    fun isAvailable(widget: WalkShareWidget): Boolean = widget in availableBoxes

    /** Whether [widget] is on the card: it has something to draw, and the hiker has not hidden it. */
    fun isShown(widget: WalkShareWidget): Boolean = isAvailable(widget) && widget !in layout.hidden

    /**
     * Whether the card can be sent as it stands: on a picture, and not on a map drawn for another
     * shape, which would be cut. A card in that state has a map of its own shape on the way.
     */
    val canShare: Boolean
        get() = picture != null &&
            figures != null &&
            !isExporting &&
            (mapFormat == null || mapFormat == layout.format)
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
 * User events dispatched from [WalkShareScreen] into [WalkShareViewModel].
 */
sealed interface WalkShareAction {
    data object ShowMap : WalkShareAction

    data class SelectHikePhoto(val photo: HikePhoto) : WalkShareAction

    data class SelectLibraryPhoto(val uriString: String) : WalkShareAction

    data class SelectLibraryBytes(val bytes: ByteArray) : WalkShareAction {
        override fun equals(other: Any?): Boolean = this === other ||
            (other is SelectLibraryBytes && bytes.contentEquals(other.bytes))

        override fun hashCode(): Int = bytes.contentHashCode()
    }

    data object PhotoPickFailed : WalkShareAction

    data object DismissPhotoLoadError : WalkShareAction

    data class SetFormat(val format: WalkShareFormat) : WalkShareAction

    data class SetCanvasSize(val size: WalkShareSize) : WalkShareAction

    data class SelectWidget(val widget: WalkShareWidget?) : WalkShareAction

    /** Lets [widget] go at [stored], a fraction of the card, 0 or 1 on an axis held against a margin. */
    data class PlaceWidget(val widget: WalkShareWidget, val stored: WalkSharePoint) : WalkShareAction

    data class ResizeWidget(val widget: WalkShareWidget, val scale: Double, val boxSize: WalkShareSize) :
        WalkShareAction

    data class SetBoxStyle(val widget: WalkShareWidget, val style: WalkShareBoxStyle) : WalkShareAction

    data class SetLineColor(val color: WalkShareLineColor) : WalkShareAction

    data class ToggleStat(val stat: WalkShareStat) : WalkShareAction

    /** Prints the walk's date under the trail's name, or leaves it off. */
    data class SetShowsDate(val showsDate: Boolean) : WalkShareAction

    /** Takes [widget] off the card, or puts it back where it was. */
    data class SetBoxHidden(val widget: WalkShareWidget, val hidden: Boolean) : WalkShareAction

    /** Puts every box back where a new card has it, in the card's current shape. */
    data object ResetLayout : WalkShareAction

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

    data object ShareSheetFailed : WalkShareAction

    data object DismissExportError : WalkShareAction

    data class ConsumeAnnouncement(val token: Long) : WalkShareAction
}
