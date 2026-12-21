package app.openhikes.core.map

import android.view.View
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireLayoutDirection
import androidx.compose.ui.node.requireView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.LayoutDirection

/**
 * The tappable markers of one map overlay, which decide together which of them accessibility
 * services are offered; see [accessibleMapMarker].
 *
 * Android trims a node's accessibility bounds to what the map's edge and the nodes drawn over it
 * leave showing, so a marker cut short by either becomes a button whose target is a sliver of its
 * 48 dp, too small to find or press. A marker is therefore offered, read by its label, only while
 * all of its target lies in the usable map (the overlay less its usable padding) and no offered
 * marker stacked above it overlaps it. The others keep drawing and still answer a touch on what
 * shows of them, but clear their semantics. Screen readers and switches can reach the same
 * content in the sheet or once the map is panned to show the whole target.
 *
 * A bottom sheet over the map bounds the usable map too, at its actual edge rather than the camera
 * insets, which stop at half height while an expanded sheet reaches higher.
 *
 * The markers re-decide once after each layout pass that moves one of them, when the usable
 * padding or the sheet's edge changes, and when markers or floating controls move, appear or
 * disappear. The decision runs after the pass, since during it a marker laid out later still
 * reports where it was a frame earlier.
 */
internal class MapMarkerTargets {
    private val markers = ArrayList<MapMarkerTargetNode>()
    private var host: MapMarkerHostNode? = null
    private var view: View? = null
    private var isDecisionPending = false

    /** Where a bottom sheet over the map begins, in pixels from the overlay's top; see [TrackSheetTop]. */
    var sheetTop: Float = Float.POSITIVE_INFINITY
        private set
    private val decide = Runnable {
        isDecisionPending = false
        decideAccessibleMarkers()
    }

    fun add(marker: MapMarkerTargetNode) {
        if (markers.isEmpty()) {
            host = marker.markerHost()
            host?.overlays?.add(this)
        }
        markers += marker
        view = marker.requireView()
        scheduleDecision()
    }

    fun remove(marker: MapMarkerTargetNode) {
        markers -= marker
        if (markers.isEmpty()) {
            host?.overlays?.remove(this)
            host = null
        }
        scheduleDecision()
    }

    fun onSheetTopChanged(top: Float) {
        if (top == sheetTop) return
        sheetTop = top
        scheduleDecision()
    }

    fun scheduleDecision() {
        if (isDecisionPending) return
        isDecisionPending = view?.post(decide) == true
    }

    private fun decideAccessibleMarkers() {
        markers.sortWith(TopmostFirst)
        for (index in markers.indices) {
            val marker = markers[index]
            marker.updateAccessible(
                marker.liesWithinUsableMap() &&
                    host?.covers(marker.boundsInRoot) != true &&
                    !isCoveredFromAbove(index)
            )
        }
    }

    /** Only offered markers count: Android trims bounds by what is drawn above only for those. */
    private fun isCoveredFromAbove(index: Int): Boolean {
        val marker = markers[index]
        for (above in 0 until index) {
            if (markers[above].isAccessible && markers[above].overlaps(marker)) return true
        }
        return false
    }

    private companion object {
        val TopmostFirst = compareByDescending<MapMarkerTargetNode> { it.stackIndex }
    }
}

/**
 * Keeps [targets] told where the bottom sheet over the map begins, read from [sheetTopProvider] in
 * pixels from the map's top. The provider reads snapshot state, such as the sheet's drag offset, so
 * dragging the sheet re-decides the markers without recomposing anything.
 */
@Composable
internal fun TrackSheetTop(targets: MapMarkerTargets, sheetTopProvider: () -> Float) {
    val currentProvider by rememberUpdatedState(sheetTopProvider)
    LaunchedEffect(targets) {
        snapshotFlow { currentProvider() }.collect(targets::onSheetTopChanged)
    }
}

/**
 * Lets [targets] decide whether this marker's touch target is offered to accessibility services,
 * read as [label]: only while all of it shows in the usable map, the overlay less [usablePadding],
 * and no offered marker with a higher [stackIndex] (drawn later, so on top) overlaps it.
 *
 * Apply it to a direct child of the map overlay, after the target's size and test tag and before
 * its `clickable`, so clearing the semantics drops the click action too.
 */
internal fun Modifier.accessibleMapMarker(
    targets: MapMarkerTargets,
    stackIndex: Int,
    usablePadding: PaddingValues,
    label: String
): Modifier = this then MapMarkerTargetElement(
    targets = targets,
    stackIndex = stackIndex,
    usablePadding = usablePadding,
    label = label
)

private data class MapMarkerTargetElement(
    val targets: MapMarkerTargets,
    val stackIndex: Int,
    val usablePadding: PaddingValues,
    val label: String
) : ModifierNodeElement<MapMarkerTargetNode>() {
    override fun create() = MapMarkerTargetNode(
        targets = targets,
        stackIndex = stackIndex,
        usablePadding = usablePadding,
        label = label
    )

    override fun update(node: MapMarkerTargetNode) {
        node.update(targets = targets, stackIndex = stackIndex, usablePadding = usablePadding, label = label)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "accessibleMapMarker"
        properties["stackIndex"] = stackIndex
        properties["usablePadding"] = usablePadding
        properties["label"] = label
    }
}

internal class MapMarkerTargetNode(
    private var targets: MapMarkerTargets,
    stackIndex: Int,
    private var usablePadding: PaddingValues,
    private var label: String
) : Modifier.Node(),
    GlobalPositionAwareModifierNode,
    SemanticsModifierNode {
    var stackIndex: Int = stackIndex
        private set
    var isAccessible: Boolean = false
        private set

    var boundsInRoot: Rect = Rect.Zero
        private set

    private var isPositioned = false
    private var left = 0f
    private var top = 0f
    private var right = 0f
    private var bottom = 0f
    private var mapWidth = 0
    private var mapHeight = 0

    override val shouldClearDescendantSemantics: Boolean
        get() = !isAccessible

    override fun SemanticsPropertyReceiver.applySemantics() {
        if (isAccessible) contentDescription = label
    }

    override fun onAttach() {
        targets.add(this)
    }

    override fun onDetach() {
        targets.remove(this)
        isPositioned = false
        isAccessible = false
    }

    /** Updating the element invalidates this node's semantics on its own; the markers then re-decide. */
    fun update(targets: MapMarkerTargets, stackIndex: Int, usablePadding: PaddingValues, label: String) {
        if (targets !== this.targets) {
            this.targets.remove(this)
            this.targets = targets
            targets.add(this)
        }
        this.stackIndex = stackIndex
        this.usablePadding = usablePadding
        this.label = label
        targets.scheduleDecision()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val map = coordinates.parentLayoutCoordinates ?: return
        boundsInRoot = coordinates.boundsInRoot()
        val topLeft = map.localPositionOf(coordinates, Offset.Zero)
        left = topLeft.x
        top = topLeft.y
        right = topLeft.x + coordinates.size.width
        bottom = topLeft.y + coordinates.size.height
        mapWidth = map.size.width
        mapHeight = map.size.height
        isPositioned = true
        targets.scheduleDecision()
    }

    fun updateAccessible(accessible: Boolean) {
        if (accessible == isAccessible) return
        isAccessible = accessible
        invalidateSemantics()
    }

    fun overlaps(other: MapMarkerTargetNode): Boolean = isPositioned &&
        other.isPositioned &&
        left < other.right &&
        other.left < right &&
        top < other.bottom &&
        other.top < bottom

    fun liesWithinUsableMap(): Boolean {
        if (!isPositioned) return false
        val layoutDirection = requireLayoutDirection()
        val startPx: Float
        val endPx: Float
        val topPx: Float
        val bottomPx: Float
        with(requireDensity()) {
            startPx = usablePadding.calculateStartPadding(layoutDirection).toPx()
            endPx = usablePadding.calculateEndPadding(layoutDirection).toPx()
            topPx = usablePadding.calculateTopPadding().toPx()
            bottomPx = usablePadding.calculateBottomPadding().toPx()
        }
        val leftPx = if (layoutDirection == LayoutDirection.Ltr) startPx else endPx
        val rightPx = if (layoutDirection == LayoutDirection.Ltr) endPx else startPx
        val usableBottom = minOf(mapHeight - bottomPx, targets.sheetTop)
        return left >= leftPx && top >= topPx && right <= mapWidth - rightPx && bottom <= usableBottom
    }
}
