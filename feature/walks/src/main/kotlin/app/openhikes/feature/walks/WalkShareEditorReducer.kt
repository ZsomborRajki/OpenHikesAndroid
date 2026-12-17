package app.openhikes.feature.walks

import androidx.compose.ui.graphics.ImageBitmap
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareGround
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.WalkShareWidgetPlacement
import app.openhikes.core.model.centered
import app.openhikes.core.model.fitFactor
import app.openhikes.core.model.settledCenter
import app.openhikes.core.model.stepped

internal data class WalkShareSessionData(
    val picture: ImageBitmap? = null,
    val pictureSize: WalkShareSize = WalkShareSize.Zero,
    val pictureSource: WalkSharePictureSource? = null,
    /** How bright [picture] is, read when it was opened. */
    val ground: WalkShareGround? = null,
    val loadingSource: WalkSharePictureSource? = null,
    /** The shape the map on the card was drawn for, or `null` for a picture that is not a map. */
    val mapFormat: WalkShareFormat? = null,
    /** The credit a real map on the card carries, or `null` for any other picture. */
    val mapCredit: String? = null,
    /** The shape the map still on its way is drawn for, while one is. */
    val pendingMapFormat: WalkShareFormat? = null,
    val layoutOverride: WalkShareLayout? = null,
    val photoFrame: WalkSharePhotoFrame = WalkSharePhotoFrame(),
    val selectedWidget: WalkShareWidget? = null,
    val canvasSize: WalkShareSize = WalkShareSize.Zero,
    val photoLoadFailed: Boolean = false,
    val isExporting: Boolean = false,
    val exportFailed: Boolean = false,
    val pendingSharePhoto: PreparedSharePhoto? = null,
    val announcementEvent: WalkShareAnnouncement? = null
) {
    val canFramePicture: Boolean
        get() = picture != null && mapFormat == null
}

internal data class WalkShareMutation(val session: WalkShareSessionData, val persistedLayout: WalkShareLayout? = null)

/**
 * Pure state transitions for the card's shape, settled box placement, scaling, styling, photo
 * framing, and TalkBack step actions in [WalkShareViewModel].
 */
internal object WalkShareEditorReducer {
    fun reduce(
        session: WalkShareSessionData,
        currentLayout: WalkShareLayout,
        action: WalkShareAction,
        nextToken: () -> Long
    ): WalkShareMutation = when (action) {
        is WalkShareAction.SetFormat -> mutateLayout(session, currentLayout) { it.copy(format = action.format) }
        is WalkShareAction.SetCanvasSize -> setCanvasSize(session, action.size)
        is WalkShareAction.SelectWidget -> WalkShareMutation(session.copy(selectedWidget = action.widget))
        is WalkShareAction.PlaceWidget -> placeStored(session, currentLayout, action.widget, action.stored)
        is WalkShareAction.ResizeWidget -> resizeAndSettle(
            session = session,
            layout = currentLayout,
            widget = action.widget,
            scale = action.scale,
            boxSize = action.boxSize
        )
        is WalkShareAction.StepWidget -> stepWidget(session, currentLayout, action, nextToken)
        is WalkShareAction.CenterWidget -> centerWidget(session, currentLayout, action, nextToken)
        is WalkShareAction.RescaleWidget -> rescaleWidget(session, currentLayout, action, nextToken)
        else -> reduceContent(session, currentLayout, action)
    }

    /** What the boxes show and which are on the card: their styles, the figures, the date. */
    private fun reduceContent(
        session: WalkShareSessionData,
        currentLayout: WalkShareLayout,
        action: WalkShareAction
    ): WalkShareMutation = when (action) {
        is WalkShareAction.SetBoxStyle -> mutateLayout(session, currentLayout) {
            it.withStyle(action.widget, action.style)
        }
        is WalkShareAction.SetLineColor -> mutateLayout(session, currentLayout) {
            it.copy(lineColor = action.color)
        }
        is WalkShareAction.ToggleStat -> mutateLayout(session, currentLayout) {
            it.toggling(action.stat)
        }
        is WalkShareAction.SetShowsDate -> mutateLayout(session, currentLayout) {
            it.copy(showsDate = action.showsDate)
        }
        is WalkShareAction.SetBoxHidden -> {
            // A box taken off the card takes its options with it.
            val deselected = if (action.hidden && session.selectedWidget == action.widget) {
                session.copy(selectedWidget = null)
            } else {
                session
            }
            mutateLayout(deselected, currentLayout) { it.withHidden(action.widget, action.hidden) }
        }
        WalkShareAction.ResetLayout -> mutateLayout(session.copy(selectedWidget = null), currentLayout) {
            it.reset()
        }
        else -> reducePicture(session, action)
    }

    private fun setCanvasSize(session: WalkShareSessionData, size: WalkShareSize): WalkShareMutation {
        if (size.width <= 0.0 || size.height <= 0.0 || session.canvasSize == size) {
            return WalkShareMutation(session)
        }
        return WalkShareMutation(session.copy(canvasSize = size))
    }

    private fun placeStored(
        session: WalkShareSessionData,
        layout: WalkShareLayout,
        widget: WalkShareWidget,
        stored: WalkSharePoint
    ): WalkShareMutation = mutateLayout(session, layout) { current ->
        current.withPlacement(widget, current.placement(widget).copy(center = stored))
    }

    /** Lets [widget] go at [center], in the card's dp: stored as a fraction, held against no margin. */
    private fun placeAt(
        session: WalkShareSessionData,
        layout: WalkShareLayout,
        widget: WalkShareWidget,
        center: WalkSharePoint
    ): WalkShareMutation {
        val canvas = session.canvasSize
        if (canvas.width <= 0.0 || canvas.height <= 0.0) return WalkShareMutation(session)
        val fraction = WalkSharePoint(x = center.x / canvas.width, y = center.y / canvas.height)
        return placeStored(session, layout, widget, fraction)
    }

    /**
     * Resizes [widget] to [scale] and stores where it is drawn at [boxSize], so a box grown against
     * a margin stays where it was pulled back to, and one held against a margin stays held.
     */
    private fun resizeAndSettle(
        session: WalkShareSessionData,
        layout: WalkShareLayout,
        widget: WalkShareWidget,
        scale: Double,
        boxSize: WalkShareSize
    ): WalkShareMutation = mutateLayout(session, layout) { current ->
        val placement = current.placement(widget)
        val settled = WalkShareLayout.settledCenter(placement.center, boxSize, session.canvasSize)
        current.withPlacement(
            widget,
            WalkShareWidgetPlacement(center = settled, scale = WalkShareWidgetPlacement.clampedScale(scale))
        )
    }

    private fun stepWidget(
        session: WalkShareSessionData,
        layout: WalkShareLayout,
        action: WalkShareAction.StepWidget,
        nextToken: () -> Long
    ): WalkShareMutation {
        val canvas = session.canvasSize
        if (canvas.width <= 0.0 || canvas.height <= 0.0) return WalkShareMutation(session)
        val moved = WalkShareLayout.stepped(layout.placement(action.widget).center, action.step, action.boxSize, canvas)
        return withSelectionAndAnnouncement(
            placeAt(session, layout, action.widget, moved),
            layout,
            action.widget,
            nextToken
        )
    }

    private fun centerWidget(
        session: WalkShareSessionData,
        layout: WalkShareLayout,
        action: WalkShareAction.CenterWidget,
        nextToken: () -> Long
    ): WalkShareMutation {
        val canvas = session.canvasSize
        if (canvas.width <= 0.0 || canvas.height <= 0.0) return WalkShareMutation(session)
        val centered = WalkShareLayout.centered(layout.placement(action.widget).center, action.boxSize, canvas)
        return withSelectionAndAnnouncement(
            placeAt(session, layout, action.widget, centered),
            layout,
            action.widget,
            nextToken
        )
    }

    private fun rescaleWidget(
        session: WalkShareSessionData,
        layout: WalkShareLayout,
        action: WalkShareAction.RescaleWidget,
        nextToken: () -> Long
    ): WalkShareMutation {
        val before = action.currentScale?.takeIf { it > 0.0 } ?: layout.placement(action.widget).scale
        val proposed = if (action.larger) before * WalkShareLayout.SCALE_STEP else before / WalkShareLayout.SCALE_STEP
        val clampedScale = WalkShareWidgetPlacement.clampedScale(proposed)
        val ratio = clampedScale / before
        val grownBox = WalkShareSize(width = action.boxSize.width * ratio, height = action.boxSize.height * ratio)
        val fit = WalkShareLayout.fitFactor(grownBox, session.canvasSize)
        val fittedScale = WalkShareWidgetPlacement.clampedScale(clampedScale * fit)
        val fittedBox = WalkShareSize(width = grownBox.width * fit, height = grownBox.height * fit)
        val resized = resizeAndSettle(session, layout, action.widget, fittedScale, fittedBox)
        return withSelectionAndAnnouncement(resized, layout, action.widget, nextToken)
    }

    private fun withSelectionAndAnnouncement(
        mutation: WalkShareMutation,
        previousLayout: WalkShareLayout,
        widget: WalkShareWidget,
        nextToken: () -> Long
    ): WalkShareMutation {
        val updatedLayout = mutation.persistedLayout ?: mutation.session.layoutOverride ?: previousLayout
        val placement = updatedLayout.placement(widget)
        val announcement = WalkShareAnnouncement(
            token = nextToken(),
            widget = widget,
            centerFraction = placement.center,
            scale = placement.scale
        )
        return mutation.copy(
            session = mutation.session.copy(
                selectedWidget = widget,
                announcementEvent = announcement
            )
        )
    }

    private fun mutateLayout(
        session: WalkShareSessionData,
        layout: WalkShareLayout,
        transform: (WalkShareLayout) -> WalkShareLayout
    ): WalkShareMutation {
        val updated = transform(layout).sanitized()
        if (updated == layout) return WalkShareMutation(session)
        return WalkShareMutation(
            session = session.copy(layoutOverride = updated),
            persistedLayout = updated
        )
    }
}

private fun reducePicture(session: WalkShareSessionData, action: WalkShareAction): WalkShareMutation = when (action) {
    is WalkShareAction.SetPhotoFrame -> framePicture(session) { _ ->
        action.frame.clamped(session.pictureSize, session.canvasSize)
    }
    is WalkShareAction.StepPhoto -> framePicture(session) { frame ->
        frame.stepped(action.step, session.pictureSize, session.canvasSize)
    }
    is WalkShareAction.ZoomPhoto -> framePicture(session) { frame ->
        frame.zoomed(action.zoomIn, session.pictureSize, session.canvasSize)
    }
    else -> WalkShareMutation(session)
}

/** A map is drawn to the card's shape, so it is neither moved nor zoomed. */
private fun framePicture(
    session: WalkShareSessionData,
    change: (WalkSharePhotoFrame) -> WalkSharePhotoFrame
): WalkShareMutation {
    if (!session.canFramePicture) return WalkShareMutation(session)
    val current = session.photoFrame.clamped(session.pictureSize, session.canvasSize)
    return WalkShareMutation(session.copy(photoFrame = change(current)))
}
