package app.openhikes.core.map

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.UnplacedAwareModifierNode
import androidx.compose.ui.node.findNearestAncestor
import androidx.compose.ui.platform.InspectorInfo

/** Place on the common parent of one map and its floating controls. */
fun Modifier.mapMarkerHost(): Modifier = this then MapMarkerHostElement

/**
 * Marks a control that can cut into a map marker's accessibility target. Measure the actual
 * control, including its tap target, so zooming, large fonts and right-to-left layouts all work.
 */
fun Modifier.mapMarkerObstruction(): Modifier = this then MapMarkerObstructionElement

internal fun DelegatableNode.markerHost(): MapMarkerHostNode? =
    findNearestAncestor(MapMarkerHostElement) as? MapMarkerHostNode

private data object MapMarkerHostElement : ModifierNodeElement<MapMarkerHostNode>() {
    override fun create() = MapMarkerHostNode()

    override fun update(node: MapMarkerHostNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "mapMarkerHost"
    }
}

/** Only recheck the overlays when a control changes its bounds. No camera or composition updates. */
internal class MapMarkerHostNode :
    Modifier.Node(),
    TraversableNode {
    override val traverseKey: Any = MapMarkerHostElement
    val overlays = mutableSetOf<MapMarkerTargets>()
    private val controls = mutableMapOf<Modifier.Node, Rect>()

    fun covers(bounds: Rect) = controls.values.any { it.overlaps(bounds) }

    fun update(control: Modifier.Node, bounds: Rect?) {
        val previous = if (bounds == null) controls.remove(control) else controls.put(control, bounds)
        if (previous != bounds) overlays.forEach { it.scheduleDecision() }
    }
}

private data object MapMarkerObstructionElement : ModifierNodeElement<MapMarkerObstructionNode>() {
    override fun create() = MapMarkerObstructionNode()

    override fun update(node: MapMarkerObstructionNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "mapMarkerObstruction"
    }
}

private class MapMarkerObstructionNode :
    Modifier.Node(),
    GlobalPositionAwareModifierNode,
    UnplacedAwareModifierNode {
    private var host: MapMarkerHostNode? = null

    override fun onAttach() {
        host = markerHost()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        host?.update(this, coordinates.boundsInRoot())
    }

    override fun onUnplaced() {
        host?.update(this, null)
    }

    override fun onDetach() {
        host?.update(this, null)
        host = null
    }
}
