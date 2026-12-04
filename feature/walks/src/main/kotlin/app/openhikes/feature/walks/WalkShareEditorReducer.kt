package app.openhikes.feature.walks

import androidx.compose.ui.graphics.ImageBitmap
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.WalkShareWidgetPlacement

internal data class WalkShareSessionData(
    val stage: WalkShareStage = WalkShareStage.PICKER,
    val editorPhoto: ImageBitmap? = null,
    val editorPhotoSize: WalkShareSize = WalkShareSize.Zero,
    val layoutOverride: WalkShareLayout? = null,
    val photoFrame: WalkSharePhotoFrame = WalkSharePhotoFrame(),
    val selectedWidget: WalkShareWidget? = null,
    val canvasSize: WalkShareSize = WalkShareSize.Zero,
    val isLoadingPhoto: Boolean = false,
    val photoLoadFailed: Boolean = false,
    val isExporting: Boolean = false,
    val exportFailed: Boolean = false,
    val pendingSharePhoto: PreparedSharePhoto? = null,
    val announcementEvent: WalkShareAnnouncement? = null
)

internal data class WalkShareMutation(val session: WalkShareSessionData, val persistedLayout: WalkShareLayout? = null)

/**
 * Pure state transitions for settled box placement, scaling, styling, photo framing, and TalkBack
 * step actions in [WalkShareViewModel].
 */
internal object WalkShareEditorReducer {
    fun reduce(
        session: WalkShareSessionData,
        currentLayout: WalkShareLayout,
        action: WalkShareAction,
        nextToken: () -> Long
    ): WalkShareMutation = when (action) {
        is WalkShareAction.SetCanvasSize -> setCanvasSize(session, action.size)
        is WalkShareAction.SelectWidget -> WalkShareMutation(session.copy(selectedWidget = action.widget))
        is WalkShareAction.PlaceWidget -> place(session, currentLayout, action.widget, action.center)
        is WalkShareAction.ResizeWidget -> resizeAndClamp(
            session = session,
            layout = currentLayout,
            widget = action.widget,
            scale = action.scale,
            boxSize = action.boxSize
        )
        is WalkShareAction.SetBoxStyle -> mutateLayout(session, currentLayout) {
            it.withStyle(action.widget, action.style)
        }
        is WalkShareAction.SetLineColor -> mutateLayout(session, currentLayout) {
            it.copy(lineColor = action.color)
        }
        is WalkShareAction.ToggleStat -> mutateLayout(session, currentLayout) {
            it.toggling(action.stat)
        }
        is WalkShareAction.SetPhotoFrame -> WalkShareMutation(
            session.copy(photoFrame = action.frame.clamped(session.editorPhotoSize, session.canvasSize))
        )
        is WalkShareAction.StepWidget -> stepWidget(session, currentLayout, action, nextToken)
        is WalkShareAction.CenterWidget -> centerWidget(session, currentLayout, action, nextToken)
        is WalkShareAction.RescaleWidget -> rescaleWidget(session, currentLayout, action, nextToken)
        is WalkShareAction.StepPhoto -> WalkShareMutation(
            session.copy(
                photoFrame = session.photoFrame
                    .clamped(session.editorPhotoSize, session.canvasSize)
                    .stepped(action.step, session.editorPhotoSize, session.canvasSize)
            )
        )
        is WalkShareAction.ZoomPhoto -> WalkShareMutation(
            session.copy(
                photoFrame = session.photoFrame
                    .clamped(session.editorPhotoSize, session.canvasSize)
                    .zoomed(action.zoomIn, session.editorPhotoSize, session.canvasSize)
            )
        )
        else -> WalkShareMutation(session)
    }

    private fun setCanvasSize(session: WalkShareSessionData, size: WalkShareSize): WalkShareMutation {
        if (size.width <= 0.0 || size.height <= 0.0 || session.canvasSize == size) {
            return WalkShareMutation(session)
        }
        return WalkShareMutation(session.copy(canvasSize = size))
    }

    private fun place(
        session: WalkShareSessionData,
        layout: WalkShareLayout,
        widget: WalkShareWidget,
        center: WalkSharePoint
    ): WalkShareMutation {
        val canvas = session.canvasSize
        if (canvas.width <= 0.0 || canvas.height <= 0.0) return WalkShareMutation(session)
        val fractional = WalkSharePoint(x = center.x / canvas.width, y = center.y / canvas.height)
        return mutateLayout(session, layout) { current ->
            current.withPlacement(widget, current.placement(widget).copy(center = fractional))
        }
    }

    private fun resizeAndClamp(
        session: WalkShareSessionData,
        layout: WalkShareLayout,
        widget: WalkShareWidget,
        scale: Double,
        boxSize: WalkShareSize
    ): WalkShareMutation {
        val canvas = session.canvasSize
        return mutateLayout(session, layout) { current ->
            val resized = current.withPlacement(
                widget,
                current.placement(widget).copy(scale = WalkShareWidgetPlacement.clampedScale(scale))
            )
            if (canvas.width <= 0.0 || canvas.height <= 0.0) {
                resized
            } else {
                val placement = resized.placement(widget)
                val stored = WalkSharePoint(
                    x = placement.center.x * canvas.width,
                    y = placement.center.y * canvas.height
                )
                val clamped = WalkShareLayout.clampedCenter(stored, boxSize = boxSize, canvas = canvas)
                resized.withPlacement(
                    widget,
                    placement.copy(center = WalkSharePoint(clamped.x / canvas.width, clamped.y / canvas.height))
                )
            }
        }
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
            place(session, layout, action.widget, moved),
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
            place(session, layout, action.widget, centered),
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
        val resized = resizeAndClamp(session, layout, action.widget, fittedScale, fittedBox)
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
